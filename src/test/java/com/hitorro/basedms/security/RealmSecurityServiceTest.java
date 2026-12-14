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
    void readFilterGoesBeforeOrderByAndGroupBy() {
        String f = svc.applyReadFilter("from VersionableObject s join s.containers c where c.id = :id order by s.title", "s", alice);
        assertEquals("from VersionableObject s join s.containers c where (c.id = :id) and "
                + "((s.realm = :__secRealm or s.realm is null)) order by s.title", f);
        String g = svc.applyReadFilter("select s.state, count(s) from VersionableObject s group by s.state", "s", alice);
        assertTrue(g.contains("where (s.realm = :__secRealm or s.realm is null) group by s.state"), g);
    }

    @Test
    void readFilterAddsAWhereWhenThereIsNone() {
        String f = svc.applyReadFilter("from VersionableObject s", "s", alice);
        assertEquals("from VersionableObject s where (s.realm = :__secRealm or s.realm is null)", f);
        String h = svc.applyReadFilter("from VersionableObject s order by s.id", "s", alice);
        assertEquals("from VersionableObject s where (s.realm = :__secRealm or s.realm is null) order by s.id", h);
    }

    @Test
    void anOrInTheExistingConditionCannotEscapeTheFilter() {
        String f = svc.applyReadFilter("from VersionableObject s where s.title = :a or s.title = :b", "s", alice);
        assertTrue(f.contains("where (s.title = :a or s.title = :b) and ("), f);
    }

    @Test
    void keywordsInsideSubqueriesAndStringsAreIgnored() {
        String q = "from VersionableObject s where s.id in (select o.id from VersionableObject o where o.title = 'order by x') order by s.id";
        String f = svc.applyReadFilter(q, "s", alice);
        assertTrue(f.endsWith(" order by s.id"), f);
        assertTrue(f.contains("(s.id in (select o.id from VersionableObject o where o.title = 'order by x')) and ("), f);
    }

    @Test
    void adminHqlIsLeftUnchanged() {
        String hql = "from VersionableObject s where s.id = :id order by s.id";
        assertSame(hql, svc.applyReadFilter(hql, "s", admin));
    }

    @Test
    void aPrincipalWithoutARealmSeesOnlyRealmlessObjectsAndAnonymousNothing() {
        assertEquals("from VersionableObject s where s.realm is null", svc.applyReadFilter("from VersionableObject s", "s", noRealm));
        assertEquals("from VersionableObject s where 1 = 0", svc.applyReadFilter("from VersionableObject s", "s", DMSPrincipal.ANONYMOUS));
    }

    @Test
    void theRootAliasIsDetectedWhenNotGiven() {
        assertEquals("from VersionableObject s where (s.realm = :__secRealm or s.realm is null)",
                svc.applyReadFilter("from VersionableObject s", null, alice));
        assertEquals("select f from Folder as f where (f.realm = :__secRealm or f.realm is null)",
                svc.applyReadFilter("select f from Folder as f", null, alice));
        assertEquals("from Folder where (realm = :__secRealm or realm is null)",
                svc.applyReadFilter("from Folder", null, alice));
    }

    @Test
    void principalRolesAreLowerCasedAndEmptyRealmBecomesNull() {
        DMSPrincipal p = new DMSPrincipal("s", "u", Set.of("Admin", "Editor"), "");
        assertTrue(p.hasRole("ADMIN"));
        assertTrue(p.isAdmin());
        assertNull(p.realm());
    }

    @Test
    void theAclServiceLeavesTheQueryAloneBecauseTheHibernateFilterDoesTheWork() {
        // since 4.3.0 the dmsAccess Hibernate filter does what the HQL rewriting did
        String hql = "from VersionableObject s where s.id = :id order by s.id";
        assertSame(hql, AclSecurityService.INSTANCE.applyReadFilter(hql, "s", alice));
        assertSame(hql, AclSecurityService.INSTANCE.applyReadFilter(hql, null, DMSPrincipal.ANONYMOUS));
    }
}
