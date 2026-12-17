package org.operaton.examples.liabilityclaimsopenshift.process;

import org.operaton.bpm.application.PostDeploy;
import org.operaton.bpm.application.ProcessApplication;
import org.operaton.bpm.application.impl.JakartaServletProcessApplication;
import org.operaton.bpm.engine.ProcessEngine;

/**
 * Process application of the Capitol claims example. Deployed as a WAR into the WildFly engine;
 * the deployment of the process archive ({@code META-INF/processes.xml}) is followed by the
 * authorization seeding. WildFly's Operaton subsystem detects {@code JakartaServletProcessApplication} subclasses.
 */
@ProcessApplication("Capitol Schadenregulierung")
public class CapitolProcessApplication extends JakartaServletProcessApplication {

    @PostDeploy
    public void seedAuthorizations(ProcessEngine processEngine) {
        AuthorizationSeeder.seed(processEngine);
    }
}
