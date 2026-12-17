package org.operaton.examples.liabilityclaimsopenshift.process;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.operaton.bpm.engine.authorization.Authorization;
import org.operaton.bpm.engine.authorization.Permissions;
import org.operaton.bpm.engine.authorization.Resources;
import org.operaton.bpm.engine.impl.persistence.entity.AuthorizationEntity;

/** The merge rule of the seeder, on real authorization objects (the seeding itself runs in the engine IT). */
class AuthorizationSeederTest {

    private static AuthorizationEntity grantWith(Permissions... permissions) {
        AuthorizationEntity entity = new AuthorizationEntity(Authorization.AUTH_TYPE_GRANT);
        entity.setResource(Resources.PROCESS_DEFINITION);
        entity.setPermissions(permissions);
        return entity;
    }

    @Test
    void completeGrantIsLeftAlone() {
        AuthorizationEntity existing = grantWith(Permissions.READ, Permissions.READ_HISTORY);

        assertThat(AuthorizationSeeder.mergePermissions(existing, Permissions.READ, Permissions.READ_HISTORY)).isFalse();
    }

    @Test
    void missingPermissionsAreAddedAndExistingOnesKept() {
        AuthorizationEntity existing = grantWith(Permissions.DELETE);

        assertThat(AuthorizationSeeder.mergePermissions(existing, Permissions.READ, Permissions.UPDATE)).isTrue();

        assertThat(existing.isPermissionGranted(Permissions.READ)).isTrue();
        assertThat(existing.isPermissionGranted(Permissions.UPDATE)).isTrue();
        assertThat(existing.isPermissionGranted(Permissions.DELETE)).isTrue();
    }

    @Test
    void allIsStableWhenWantedAgain() {
        AuthorizationEntity existing = grantWith(Permissions.ALL);

        assertThat(AuthorizationSeeder.mergePermissions(existing, Permissions.ALL)).isFalse();
    }

    @Test
    void grantsAllOnlyWhenEveryWantedPermissionIsGranted() {
        AuthorizationEntity existing = grantWith(Permissions.READ, Permissions.UPDATE);

        assertThat(AuthorizationSeeder.grantsAll(existing, Permissions.READ, Permissions.UPDATE)).isTrue();
        assertThat(AuthorizationSeeder.grantsAll(existing, Permissions.READ, Permissions.CREATE)).isFalse();
    }
}
