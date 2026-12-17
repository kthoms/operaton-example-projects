package org.operaton.examples.liabilityclaimsopenshift.engine;

import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.logging.Logger;
import org.operaton.bpm.engine.ProcessEngine;
import org.operaton.bpm.engine.ProcessEngineException;
import org.operaton.bpm.engine.impl.cfg.AbstractProcessEnginePlugin;
import org.operaton.bpm.engine.impl.cfg.ProcessEngineConfigurationImpl;

/**
 * Lets the engine replicas sharing one PostgreSQL database build their engines one after the other. Operaton
 * creates its schema and the rows its own startup locks rely on when the first engine starts; two replicas doing
 * that at the same time on an empty database collide (duplicate key on {@code ACT_GE_PROPERTY}) and one engine
 * fails to start. This plugin holds a PostgreSQL advisory lock from {@code postInit} (the data source is ready,
 * the schema operations follow) to {@code postProcessEngineBuild}; register it as the last plugin so the
 * {@code postProcessEngineBuild} work of the other plugins (Keycloak administrator grants) runs under it too.
 *
 * <p>A replica waits at most {@link #LOCK_TIMEOUT} and then fails to start. If an engine fails to build while
 * holding the lock, the lock is released when its server stops.
 */
public class EngineStartupLockPlugin extends AbstractProcessEnginePlugin {

    private static final Logger LOG = Logger.getLogger(EngineStartupLockPlugin.class.getName());

    /** Key of the advisory lock, the same for every replica. */
    static final long LOCK_KEY = 0x4361706974_6f6cL; // "Capitol"

    static final String LOCK_TIMEOUT = "5min";

    private Connection connection;

    @Override
    public void postInit(ProcessEngineConfigurationImpl configuration) {
        try {
            connection = configuration.getDataSource().getConnection();
            try (Statement statement = connection.createStatement()) {
                statement.execute("SET lock_timeout = '" + LOCK_TIMEOUT + "'");
                LOG.info("Waiting for the engine startup lock");
                statement.execute("SELECT pg_advisory_lock(" + LOCK_KEY + ")");
                statement.execute("RESET lock_timeout");
            }
            LOG.info("Engine startup lock acquired");
        } catch (SQLException e) {
            ProcessEngineException failure =
                    new ProcessEngineException("Could not acquire the engine startup lock within " + LOCK_TIMEOUT, e);
            try {
                close();
            } catch (ProcessEngineException closeFailure) {
                failure.addSuppressed(closeFailure);
            }
            throw failure;
        }
    }

    @Override
    public void postProcessEngineBuild(ProcessEngine processEngine) {
        try (Statement statement = connection.createStatement()) {
            statement.execute("SELECT pg_advisory_unlock(" + LOCK_KEY + ")");
            LOG.info("Engine startup lock released");
        } catch (SQLException e) {
            throw new ProcessEngineException("Could not release the engine startup lock", e);
        } finally {
            close();
        }
    }

    private void close() {
        if (connection == null) {
            return;
        }
        try {
            connection.close();
        } catch (SQLException e) {
            throw new ProcessEngineException("Could not close the connection of the engine startup lock", e);
        } finally {
            connection = null;
        }
    }
}
