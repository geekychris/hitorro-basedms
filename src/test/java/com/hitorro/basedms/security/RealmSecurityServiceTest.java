package com.hitorro.basedms.security;

import com.hitorro.base.objects.Content;
import com.hitorro.base.objects.SecurityTestSupport;
import com.hitorro.base.objects.VersionableObject;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class RealmSecurityServiceTest {
    private final SecurityService svc = RealmSecurityService.INSTANCE;
    private final DMSPrincipal alice = new DMSPrincipal("alice", "alice", Set.of("editor"), "r1");
    private final DMSPrincipal noRealm = new DMSPrincipal("nr", "nr", Set.of(), null);
    private final DMSPrincipal admin = new DMSPrincipal("root", "root", Set.of("Admin"), "other");

    private static VersionableObject inRealm(String realm) {
        VersionableObject v = SecurityTestSupport.vo();
        v.setRealm(realm);
        return v;
    }

    @Test
    void sameRealmIsReadableOtherIsNot() {
        assertTrue(svc.canRead(alice, inRealm("r1")));
        assertFalse(svc.canRead(alice, inRealm("r2")));
    }

    @Test
    void anObjectWithoutARealmIsReadableByAnyone() {
        assertTrue(svc.canRead(alice, inRealm(null)));
        assertTrue(svc.canRead(noRealm, inRealm(null)));
        assertFalse(svc.canRead(noRealm, inRealm("r1")));
    }

    @Test
    void adminIsAllowedEverywhereCaseInsensitively() {
        assertTrue(admin.isAdmin());
        assertTrue(svc.canRead(admin, inRealm("r1")));
        assertTrue(svc.canWrite(admin, inRealm("r1")));
        assertTrue(svc.canDelete(admin, inRealm("r1")));
    }

    @Test
    void anonymousIsDeniedEvenForRealmlessObjects() {
        assertTrue(DMSPrincipal.ANONYMOUS.isAnonymous());
        assertFalse(svc.canRead(DMSPrincipal.ANONYMOUS, inRealm(null)));
        assertFalse(svc.canRead(null, inRealm(null)));
        assertFalse(svc.canWrite(DMSPrincipal.ANONYMOUS, inRealm(null)));
        assertFalse(svc.canDelete(DMSPrincipal.ANONYMOUS, inRealm(null)));
    }

    @Test
    void writeAndDeleteFollowTheSameRealmRule() {
        assertTrue(svc.canWrite(alice, inRealm("r1")));
        assertFalse(svc.canWrite(alice, inRealm("r2")));
        assertTrue(svc.canDelete(alice, inRealm("r1")));
        assertFalse(svc.canDelete(alice, inRealm("r2")));
    }

    @Test
    void contentIsJudgedByItsOwnerAndOwnerlessContentIsAdminOnly() {
        Content c = SecurityTestSupport.content("a.txt");
        assertTrue(svc.canRead(alice, c, inRealm("r1")));
        assertFalse(svc.canRead(alice, c, inRealm("r2")));
        assertTrue(svc.canRead(alice, c, inRealm(null)));
        assertFalse(svc.canRead(alice, c, null));
        assertTrue(svc.canRead(admin, c, null));
        assertFalse(svc.canRead(DMSPrincipal.ANONYMOUS, c, inRealm(null)));
        // without an owner to look at, the object form is conservative
        assertFalse(svc.canRead(alice, c));
    }

    @Test
    void objectsThatAreNotVersionableAreNotRestricted() {
        assertTrue(svc.canRead(alice, "some other entity"));
    }

    @Test
    void openServiceAllowsEverything() {
        SecurityService open = OpenSecurityService.INSTANCE;
        assertTrue(open.canRead(DMSPrincipal.ANONYMOUS, inRealm("r9")));
        assertTrue(open.canWrite(null, inRealm("r9")));
        assertTrue(open.canDelete(DMSPrincipal.ANONYMOUS, inRealm("r9")));
        assertTrue(open.canRead(null, SecurityTestSupport.content("a"), null));
        String hql = "from VersionableObject s where s.id = :id order by s.id";
        assertSame(hql, open.applyReadFilter(hql, "s", DMSPrincipal.ANONYMOUS));
    }

    @Test
    void theDeprecatedRewritingHooksNowReturnTheQueryUnchanged() {
        // since 4.3.0 the dmsAccess Hibernate filter does what the HQL rewriting did
        String hql = "from VersionableObject s where s.id = :id order by s.id";
        assertSame(hql, svc.applyReadFilter(hql, "s", alice));
        assertSame(hql, svc.applyReadFilter(hql, "s", admin));
        assertSame(hql, svc.applyReadFilter(hql, null, DMSPrincipal.ANONYMOUS));
    }

    @Test
    void principalRolesAreLowerCasedAndEmptyRealmBecomesNull() {
        DMSPrincipal p = new DMSPrincipal("s", "u", Set.of("Admin", "Editor"), "");
        assertTrue(p.hasRole("ADMIN"));
        assertTrue(p.isAdmin());
        assertNull(p.realm());
    }
}
