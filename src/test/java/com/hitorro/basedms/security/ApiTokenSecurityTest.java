package com.hitorro.basedms.security;

import com.hitorro.base.objects.ApiToken;
import com.hitorro.base.objects.SecurityTestSupport;
import com.hitorro.base.objects.User;
import com.hitorro.basedms.session.DMSRealmSecurityModel;
import com.hitorro.basedms.session.DMSSession;
import com.hitorro.basedms.session.DMSSessionFactory;
import com.hitorro.basedms.session.DbMatrixTest;
import com.hitorro.basedms.session.TestSessionFactory;
import com.hitorro.util.typesystem.BaseSessionFactory;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** Token lookups: authentication finds a token on any session; a user lists and looks up only their own tokens. */
class ApiTokenSecurityTest extends DbMatrixTest {
    private User owner;
    private User other;
    private ApiToken.Created created;
    private final List<DMSSession> opened = new ArrayList<>();

    @BeforeAll
    void seed() {
        owner = user("owner");
        other = user("other");
        DMSSession s = newSession();
        s.persist(owner);
        s.persist(other);
        s.commit();
        created = ApiToken.create(owner, "mine", null);
        s = newSession();
        s.persist(created.token());
        s.commit();
    }

    private static User user(String prefix) {
        User u = new User();
        SecurityTestSupport.initRoot(u);
        u.setName(prefix + "-" + UUID.randomUUID());
        return u;
    }

    @AfterEach
    void close() {
        for (DMSSession s : opened) {
            try {
                s.rollbackAndClose();
            } catch (RuntimeException ignored) {
                // best effort
            }
        }
        opened.clear();
    }

    private DMSSession as(DMSPrincipal p) {
        DMSSession s = TestSessionFactory.newSession(false);
        opened.add(s);
        s.setSecurityModel(DMSRealmSecurityModel.me);
        s.setPrincipal(p);
        return s;
    }

    private DMSSession system(boolean securityOn) {
        DMSSession s = com.hitorro.basedms.session.SystemSessions.open();
        opened.add(s);
        if (securityOn) {
            s.setSecurityModel(DMSRealmSecurityModel.me);
        }
        return s;
    }

    private DMSPrincipal principalOf(User u, String realm, String... roles) {
        return new DMSPrincipal(u.getName(), u.getName(), Set.of(roles), realm);
    }

    @Test
    void rawTokenLookupWorksOnEverySessionAndIsNeverHidden() {
        // authentication runs before the caller is known: anonymous, realm-filtered and open sessions all find it
        for (DMSSession s : List.of(as(DMSPrincipal.ANONYMOUS), as(principalOf(other, "r2")),
                as(principalOf(owner, null, "admin")), TestSessionFactory.newSession(false), system(true), system(false))) {
            opened.add(s);
            assertEquals(created.token().getId(), ApiToken.findByRawToken(s, created.rawToken()).getId());
            assertNull(ApiToken.findByRawToken(s, "hdms_nosuch_token"));
            assertNull(ApiToken.findByRawToken(s, ""));
            assertNull(ApiToken.findByRawToken(s, null));
        }
    }

    @Test
    void prefixLookupForOwnerAdminAndSystemOnly() {
        String prefix = created.token().getPrefix();
        assertEquals(created.token().getId(), ApiToken.findByPrefix(as(principalOf(owner, "r1")), prefix).getId());
        assertEquals(created.token().getId(), ApiToken.findByPrefix(as(principalOf(other, null, "admin")), prefix).getId());
        for (boolean on : new boolean[]{false, true}) {
            assertEquals(created.token().getId(), ApiToken.findByPrefix(system(on), prefix).getId(), "security " + on);
            assertNull(ApiToken.findByPrefix(system(on), "nosuch"));
        }
        // another user, anonymous, no principal, a forged system principal; an unknown prefix cannot be probed either
        assertThrows(SecurityException.class, () -> ApiToken.findByPrefix(as(principalOf(other, "r1")), prefix));
        assertThrows(SecurityException.class, () -> ApiToken.findByPrefix(as(DMSPrincipal.ANONYMOUS), prefix));
        assertThrows(SecurityException.class, () -> ApiToken.findByPrefix(TestSessionFactory.newSession(false), prefix));
        assertThrows(SecurityException.class, () -> ApiToken.findByPrefix(
                as(new DMSPrincipal("system", "system", Set.of(), null)), prefix));
        assertThrows(SecurityException.class, () -> ApiToken.findByPrefix(as(principalOf(other, "r1")), "nosuch"));
    }

    @Test
    void plainQueriesOnTokensAreAdministratorOnly() {
        String hql = "from com.hitorro.base.objects.ApiToken";
        // tokens have no realm: a signed-in non-admin, in any realm, sees none (not even their own) through createQuery
        assertTrue(as(principalOf(owner, "r1")).createQuery(hql).list().isEmpty());
        assertTrue(as(principalOf(other, null)).createQuery(hql, ApiToken.class).list().isEmpty());
        assertTrue(as(principalOf(other, "r2")).findAll(ApiToken.class).isEmpty());
        assertFalse(as(principalOf(other, null, "admin")).createQuery(hql).list().isEmpty());
        // the owner lists their own through forUser
        assertEquals(1, ApiToken.forUser(as(principalOf(owner, "r1")), owner.getId()).size());
    }

    @Test
    void forUserAllowsOwnerAdminAndSystemOnly() {
        long ownerId = owner.getId();
        assertEquals(1, ApiToken.forUser(as(principalOf(owner, "r1")), ownerId).size());
        assertEquals(1, ApiToken.forUser(as(principalOf(other, "r1", "admin")), ownerId).size());
        assertEquals(1, ApiToken.forUser(system(true), ownerId).size());
        assertEquals(1, ApiToken.forUser(system(false), ownerId).size());
        // another user, anonymous, a session with no principal, a forged system principal
        assertThrows(SecurityException.class, () -> ApiToken.forUser(as(principalOf(other, "r1")), ownerId));
        assertThrows(SecurityException.class, () -> ApiToken.forUser(as(DMSPrincipal.ANONYMOUS), ownerId));
        assertThrows(SecurityException.class, () -> ApiToken.forUser(TestSessionFactory.newSession(false), ownerId));
        assertThrows(SecurityException.class, () -> ApiToken.forUser(
                as(new DMSPrincipal("system", "system", Set.of(), null)), ownerId));
        // the other user sees their own (none)
        assertEquals(0, ApiToken.forUser(as(principalOf(other, "r2")), other.getId()).size());
    }

    @Test
    void tokensAreNotHiddenFromTheSystemSessionWhenSecurityIsOn() {
        DMSSession sys = system(true);
        assertFalse(sys.createQuery("from com.hitorro.base.objects.ApiToken").list().isEmpty());
        // while an anonymous principal sees none through a plain query
        assertTrue(as(DMSPrincipal.ANONYMOUS).createQuery("from com.hitorro.base.objects.ApiToken").list().isEmpty());
    }
}
