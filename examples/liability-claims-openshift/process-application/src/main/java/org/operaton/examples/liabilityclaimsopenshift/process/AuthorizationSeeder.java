package org.operaton.examples.liabilityclaimsopenshift.process;

import static org.operaton.bpm.engine.authorization.Authorization.ANY;

import java.util.List;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.operaton.bpm.engine.AuthorizationService;
import org.operaton.bpm.engine.ProcessEngine;
import org.operaton.bpm.engine.ProcessEngineException;
import org.operaton.bpm.engine.authorization.Authorization;
import org.operaton.bpm.engine.authorization.AuthorizationQuery;
import org.operaton.bpm.engine.authorization.Permission;
import org.operaton.bpm.engine.authorization.Permissions;
import org.operaton.bpm.engine.authorization.Resource;
import org.operaton.bpm.engine.authorization.Resources;

/**
 * Seeds the engine authorizations of the Capitol claims example (design spec section 6.2).
 *
 * <p>Idempotent: a grant that exists is left alone, a grant missing some of the wanted permissions
 * is extended, nothing is ever removed. Safe for several engine replicas seeding at once: a lost
 * create race is merged, a failed save is logged and never fails the deployment. Policyholders ({@code versicherungsnehmer}) get nothing.
 * Task access of the case handler groups comes from the candidate group of the task itself, so
 * there is deliberately no blanket task READ for them.
 */
public final class AuthorizationSeeder {

    private static final Logger LOG = Logger.getLogger(AuthorizationSeeder.class.getName());

    static final String PROCESS_KEY = "liability-claim";

    static final List<String> CASE_HANDLER_GROUPS = List.of(
            "sb-sachschaden", "sb-mietsache", "sb-personenschaden", "sb-schluessel-vermoegen", "sb-sonstiges");

    private AuthorizationSeeder() {
    }

    public static void seed(ProcessEngine engine) {
        AuthorizationService authorizations = engine.getAuthorizationService();

        // Staff reading claims: the definition, all instances and the history of the claims.
        for (String group : CASE_HANDLER_GROUPS) {
            grantClaimReading(authorizations, Identity.group(group));
        }
        grantClaimReading(authorizations, Identity.group("abteilungsleitung"));

        // Portal: start claims, correlate "documents-uploaded", read the history of claims; nothing else.
        Identity portal = Identity.user("portal-service");
        grant(authorizations, portal, Resources.PROCESS_DEFINITION, PROCESS_KEY,
                Permissions.READ, Permissions.CREATE_INSTANCE, Permissions.UPDATE_INSTANCE, Permissions.READ_HISTORY);
        grant(authorizations, portal, Resources.PROCESS_INSTANCE, ANY, Permissions.CREATE, Permissions.UPDATE);

        // Java and Bash workers: fetch and lock, complete and fail external tasks of the claim process.
        // The engine has no per-topic permission; the topics are bounded by the one process they exist in.
        Identity worker = Identity.user("worker-service");
        grant(authorizations, worker, Resources.PROCESS_DEFINITION, PROCESS_KEY,
                Permissions.READ, Permissions.READ_INSTANCE, Permissions.UPDATE_INSTANCE);
        grant(authorizations, worker, Resources.PROCESS_INSTANCE, ANY, Permissions.READ, Permissions.UPDATE);

        // Administrators: everything.
        Identity admin = Identity.group("operaton-admin");
        for (Resources resource : Resources.values()) {
            grant(authorizations, admin, resource, ANY, Permissions.ALL);
        }
    }

    private static void grantClaimReading(AuthorizationService authorizations, Identity identity) {
        grant(authorizations, identity, Resources.PROCESS_DEFINITION, PROCESS_KEY,
                Permissions.READ, Permissions.READ_HISTORY);
        grant(authorizations, identity, Resources.PROCESS_INSTANCE, ANY, Permissions.READ);
    }

    private static void grant(AuthorizationService service, Identity identity, Resource resource,
            String resourceId, Permission... wanted) {
        List<Authorization> existing = find(service, identity, resource, resourceId);
        if (existing.isEmpty()) {
            Authorization created = service.createNewAuthorization(Authorization.AUTH_TYPE_GRANT);
            identity.assignTo(created);
            created.setResource(resource);
            created.setResourceId(resourceId);
            created.setPermissions(wanted);
            try {
                service.saveAuthorization(created);
                return;
            } catch (ProcessEngineException e) {
                // A second engine replica seeds at the same time: its grant won. Merge into it instead.
                LOG.log(Level.INFO, "Grant for {0} on {1}/{2} was created concurrently, merging",
                        new Object[] {identity.id(), resource.resourceName(), resourceId});
                existing = find(service, identity, resource, resourceId);
                if (existing.isEmpty()) {
                    LOG.log(Level.WARNING, "Grant for " + identity.id() + " on " + resource.resourceName() + "/"
                            + resourceId + " could not be created", e);
                    return;
                }
            }
        }
        // Duplicates of a grant (should not exist) are tolerated: the first one is completed.
        Authorization target = existing.get(0);
        if (mergePermissions(target, wanted)) {
            try {
                service.saveAuthorization(target);
            } catch (ProcessEngineException e) {
                LOG.log(Level.WARNING, "Grant for " + identity.id() + " on " + resource.resourceName() + "/"
                        + resourceId + " could not be completed, continuing", e);
            }
        }
    }

    private static List<Authorization> find(AuthorizationService service, Identity identity, Resource resource,
            String resourceId) {
        return identity.query(service).resourceType(resource).resourceId(resourceId).list();
    }

    /** Adds the wanted permissions the authorization lacks; returns whether it changed. Never removes. */
    static boolean mergePermissions(Authorization authorization, Permission... wanted) {
        boolean changed = false;
        for (Permission permission : wanted) {
            if (!authorization.isPermissionGranted(permission)) {
                authorization.addPermission(permission);
                changed = true;
            }
        }
        return changed;
    }

    /** A user or a group, the two kinds of grantee. */
    private record Identity(String id, boolean group) {

        static Identity user(String id) {
            return new Identity(id, false);
        }

        static Identity group(String id) {
            return new Identity(id, true);
        }

        AuthorizationQuery query(AuthorizationService service) {
            var query = service.createAuthorizationQuery().authorizationType(Authorization.AUTH_TYPE_GRANT);
            return group ? query.groupIdIn(id) : query.userIdIn(id);
        }

        void assignTo(Authorization authorization) {
            if (group) {
                authorization.setGroupId(id);
            } else {
                authorization.setUserId(id);
            }
        }
    }
}
