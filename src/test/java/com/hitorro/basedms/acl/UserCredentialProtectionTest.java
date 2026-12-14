/*
 * Copyright (c) 2006-2025 Chris Collins
 *
 * Permission is hereby granted, free of charge, to any person obtaining a copy
 * of this software and associated documentation files (the "Software"), to deal
 * in the Software without restriction, including without limitation the rights
 * to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
 * copies of the Software, and to permit persons to whom the Software is
 * furnished to do so, subject to the following conditions:
 *
 * The above copyright notice and this permission notice shall be included in all
 * copies or substantial portions of the Software.
 *
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
 * IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
 * FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
 * AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
 * LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
 * OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
 * SOFTWARE.
 */
package com.hitorro.basedms.acl;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.hitorro.base.objects.User;
import com.hitorro.basedms.security.DMSPrincipal;
import com.hitorro.basedms.session.DMSSession;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** HITORRO-80 item 1: a user row is readable by the user, administrators and the system; the hash never leaves. */
class UserCredentialProtectionTest extends AclTestBase {

    private String pw() {
        return "pw-" + UUID.randomUUID();
    }

    private String makeUser(String name, String raw) {
        DMSSession s = system();
        User u = new User();
        com.hitorro.base.objects.SecurityTestSupport.initRoot(u);
        u.setName(name);
        u.setRealm("r1");
        u.setPassword(raw);
        s.persist(u);
        s.commit();
        return u.getGuid();
    }

    private List<User> usersNamed(DMSSession s, String name) {
        return s.createQuery("from User u where u.name = :n", User.class).setParameter("n", name).list();
    }

    @Test
    void onlyTheUserItselfAdministratorsAndTheSystemSeeTheRow() {
        String raw = pw();
        makeUser("victim", raw);
        DMSPrincipal self = new DMSPrincipal("victim", "victim", Set.of(), "r1");
        DMSPrincipal peerSameRealm = new DMSPrincipal("peer", "peer", Set.of("editor"), "r1");
        DMSPrincipal noRealm = new DMSPrincipal("nr", "nr", Set.of(), null);
        assertEquals(1, usersNamed(as(self), "victim").size(), "itself");
        assertEquals(1, usersNamed(as(ADMIN), "victim").size(), "an administrator");
        assertEquals(1, usersNamed(system(), "victim").size(), "the system");
        for (DMSPrincipal p : new DMSPrincipal[]{peerSameRealm, OTHER_REALM, noRealm, ALICE}) {
            assertEquals(0, usersNamed(as(p), "victim").size(), p.userName());
        }
    }

    @Test
    void existenceAndCountDoNotLeakEither() {
        makeUser("victim2", pw());
        DMSSession peer = as(BOB);
        assertEquals(0L, peer.createQuery("select count(u) from User u where u.name = 'victim2'", Long.class).uniqueResult());
        assertEquals(0L, peer.createQuery("select count(d) from Document d where exists (select 1 from User u where u.name = 'victim2')", Long.class).uniqueResult());
        assertTrue(peer.createQuery("select u.name from User u where u.name = 'victim2'", String.class).list().isEmpty());
    }

    @Test
    void theHashIsNeverSerializedNotEvenForAnAdministrator() throws Exception {
        String raw = pw();
        makeUser("victim3", raw);
        User u = usersNamed(as(ADMIN), "victim3").get(0);
        assertNull(u.getPasswordHash(), "an entity loaded by a non-system session does not carry the hash");
        assertNull(u.getActivationToken());
        assertTrue(u.isCredentialsMasked());
        assertNotNull(usersNamed(system(), "victim3").get(0).getPasswordHash(), "the row has one, the system session sees it");
        // no JSON mapper on this module's classpath: every accessor the mappers use is excluded by annotation
        for (String m : new String[]{"getPasswordHash", "setPasswordHash", "getActivationToken", "setActivationToken", "getPassword"}) {
            java.lang.reflect.Method method = java.util.Arrays.stream(User.class.getMethods())
                    .filter(x -> x.getName().equals(m)).findFirst().orElseThrow();
            assertNotNull(method.getAnnotation(JsonIgnore.class), m);
        }
    }

    @Test
    void credentialColumnsCannotBeNamedInAQueryByAnOrdinarySession() {
        makeUser("victim4", pw());
        assertThrows(RuntimeException.class, () -> as(BOB).createQuery("select u.passwordHash from User u", String.class).list());
        assertThrows(RuntimeException.class, () -> as(ADMIN).createQuery("select u.passwordHash from User u", String.class).list());
        assertEquals(1, system().createQuery("select u.passwordHash from User u where u.name = 'victim4'", String.class).list().size());
    }

    @Test
    void theSystemAuthenticationHelperStillWorks() {
        String raw = pw();
        makeUser("victim5", raw);
        DMSSession sys = system();
        assertNotNull(User.authenticate(sys, "victim5", raw));
        assertNull(User.authenticate(sys, "victim5", raw + "x"));
        assertNull(User.authenticate(sys, "nobody", raw));
        assertThrows(SecurityException.class, () -> User.authenticate(as(ADMIN), "victim5", raw));
    }

    @Test
    void anEntityLoadedByAnAdminOrByTheUserItselfNeverCarriesTheCredentials() throws Exception {
        String raw = pw();
        makeUser("victim6", raw);
        DMSPrincipal self = new DMSPrincipal("victim6", "victim6", Set.of(), "r1");
        for (DMSSession s : new DMSSession[]{as(ADMIN), as(self)}) {
            User u = usersNamed(s, "victim6").get(0);
            assertNull(u.getPasswordHash());
            assertNull(u.getActivationToken());
        }
    }

    @Test
    void savingAMaskedUserDoesNotWriteNullOverTheStoredHash() {
        String raw = pw();
        makeUser("victim7", raw);
        DMSSession admin = as(ADMIN);
        User u = usersNamed(admin, "victim7").get(0);
        u.setDisplayName("renamed");
        admin.commit();
        assertNotNull(User.authenticate(system(), "victim7", raw), "the password still works");
    }
}
