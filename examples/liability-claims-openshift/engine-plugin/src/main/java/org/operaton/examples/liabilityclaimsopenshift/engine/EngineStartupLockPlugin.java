package org.operaton.examples.liabilityclaimsopenshift.engine;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.logging.Level;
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
 *
 * <p>The lock belongs to the database session, and the connection comes from the server's pool: it must never go
 * back to the pool still holding a lock, or a later engine operation would carry it forever. Release therefore ends
 * with {@code pg_advisory_unlock_all()}, whatever the unlock answered; if even that fails, the connection is aborted
 * (the session ends, which releases its locks) instead of being returned.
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
            boolean released;
            try (ResultSet result = statement.executeQuery("SELECT pg_advisory_unlock(" + LOCK_KEY + ")")) {
                released = result.next() && result.getBoolean(1);
            }
            // Nothing of this session may reach the pool, also not after an unexpected answer above.
            statement.execute("SELECT pg_advisory_unlock_all()");
            if (released) {
                LOG.info("Engine startup lock released");
            } else {
                LOG.severe("Engine startup lock was not held by its connection when it was released; "
                        + "all advisory locks of the connection were released");
            }
        } catch (SQLException e) {
            LOG.log(Level.SEVERE, "Could not release the engine startup lock; aborting its connection", e);
            abort();
            throw new ProcessEngineException("Could not release the engine startup lock", e);
        }
        close();
    }

    /** Ends the database session (and so its locks) instead of returning the connection to the pool. */
    private void abort() {
        if (connection == null) {
            return;
        }
        try {
            connection.abort(Runnable::run);
        } catch (SQLException | RuntimeException e) {
            LOG.log(Level.SEVERE, "Could not abort the connection of the engine startup lock; closing it", e);
            try {
                connection.close();
            } catch (SQLException closeFailure) {
                LOG.log(Level.SEVERE, "Could not close the connection of the engine startup lock", closeFailure);
            }
        } finally {
            connection = null;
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
