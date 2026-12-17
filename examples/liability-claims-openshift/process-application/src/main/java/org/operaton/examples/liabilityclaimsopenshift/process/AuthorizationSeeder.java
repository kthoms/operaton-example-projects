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
 * is extended, nothing is ever removed. Safe for several engine replicas seeding at once: a create
 * that loses against another replica's grant (unique constraint) is merged into that grant, an update
 * that loses is accepted when the winner holds the wanted permissions. Any other failure fails the
 * deployment. Policyholders ({@code versicherungsnehmer}) get nothing.
 * Task access of the case handler groups comes from the candidate group of the task itself, so
 * there is deliberately no blanket task READ for them.
 *
 * <p>The technical users get their instance permissions on the process definition ({@code *_INSTANCE}),
 * which confines them to {@code liability-claim}; the engine accepts those wherever it would accept the
 * same permission on {@code ProcessInstance}. The group {@code operaton-admin} is not seeded here: the
 * Keycloak identity provider plugin grants it everything ({@code administratorGroupName}).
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

        // Portal: start claims (CREATE on ProcessInstance is required in addition to CREATE_INSTANCE),
        // correlate "documents-uploaded" (UPDATE_INSTANCE), read the history of claims; nothing else.
        Identity portal = Identity.user("portal-service");
        grant(authorizations, portal, Resources.PROCESS_DEFINITION, PROCESS_KEY,
                Permissions.READ, Permissions.CREATE_INSTANCE, Permissions.UPDATE_INSTANCE, Permissions.READ_HISTORY);
        grant(authorizations, portal, Resources.PROCESS_INSTANCE, ANY, Permissions.CREATE);

        // Java and Bash workers: fetch and lock (READ_INSTANCE), complete and fail (UPDATE_INSTANCE) the
        // external tasks of the claim process. The engine has no per-topic permission; the topics are bounded by
        // the one process they exist in.
        Identity worker = Identity.user("worker-service");
        grant(authorizations, worker, Resources.PROCESS_DEFINITION, PROCESS_KEY,
                Permissions.READ, Permissions.READ_INSTANCE, Permissions.UPDATE_INSTANCE);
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
                // Each save is its own transaction (no transaction around @PostDeploy of a servlet process
                // application), so the failure leaves nothing behind. Did another replica create the grant first?
                existing = find(service, identity, resource, resourceId);
                if (existing.isEmpty()) {
                    throw new ProcessEngineException("Grant for " + describe(identity, resource, resourceId)
                            + " could not be created", e);
                }
                LOG.log(Level.INFO, "Grant for {0} was created concurrently, merging",
                        describe(identity, resource, resourceId));
            }
        }
        // Duplicates of a grant (prevented by the unique constraint) would be tolerated: the first one is completed.
        Authorization target = existing.get(0);
        if (mergePermissions(target, wanted)) {
            try {
                service.saveAuthorization(target);
            } catch (ProcessEngineException e) {
                // Another replica completing the same grant wins the update (optimistic locking): accept its result.
                if (find(service, identity, resource, resourceId).stream().noneMatch(a -> grantsAll(a, wanted))) {
                    throw new ProcessEngineException("Grant for " + describe(identity, resource, resourceId)
                            + " could not be completed", e);
                }
                LOG.log(Level.INFO, "Grant for {0} was completed concurrently",
                        describe(identity, resource, resourceId));
            }
        }
    }

    private static String describe(Identity identity, Resource resource, String resourceId) {
        return identity.id() + " on " + resource.resourceName() + "/" + resourceId;
    }

    static boolean grantsAll(Authorization authorization, Permission... wanted) {
        for (Permission permission : wanted) {
            if (!authorization.isPermissionGranted(permission)) {
                return false;
            }
        }
        return true;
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
