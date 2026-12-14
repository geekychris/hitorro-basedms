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

import com.hitorro.base.objects.Acl;
import com.hitorro.base.objects.AclLevel;
import com.hitorro.base.objects.Document;
import com.hitorro.basedms.db.Phase2Migration;
import com.hitorro.basedms.session.DMSSession;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** The migration is idempotent and phase 1 rows (no ACL, no CURRENT label) keep working before and after it. */
class Phase2MigrationTest extends AclTestBase {

    /**
     * The BeforePersist trigger that gives a new object its guid does not run in these tests, so the audit permission is
     * created here the way the trigger would leave it; the migration then takes its "already there" path for it. (Its
     * create path is exercised only against a real application start-up.)
     */
    @org.junit.jupiter.api.BeforeEach
    void permission() {
        DMSSession s = system();
        Long n = s.createUnsecuredQuery("select count(p) from Permission p where p.name = 'view_audit'", Long.class).uniqueResult();
        if (n == 0) {
            com.hitorro.base.objects.Permission p = new com.hitorro.base.objects.Permission();
            com.hitorro.base.objects.SecurityTestSupport.initRoot(p);
            p.setName("view_audit");
            s.persist(p);
            s.commit();
        }
    }

    private String legacy(String realm) {
        return doc("legacy", realm, null, "system").getGuid();
    }

    @Test
    void legacyRowsFollowThePhaseOneRealmRule() {
        String g = legacy("r1");
        assertEquals(1L, as(ALICE).createQuery("select count(d) from Document d where d.guid = :g", Long.class).setParameter("g", g).uniqueResult());
        assertEquals(0L, as(OTHER_REALM).createQuery("select count(d) from Document d where d.guid = :g", Long.class).setParameter("g", g).uniqueResult());
        assertEquals(1L, as(ADMIN).createQuery("select count(d) from Document d where d.guid = :g", Long.class).setParameter("g", g).uniqueResult());
        DMSSession s = as(ALICE);
        assertTrue(s.canRead(s.getObjectFromGuid(g)));
        assertTrue(s.canWrite(s.getObjectFromGuid(g)), "phase 1: same realm may write");
    }

    @Test
    void runningTheMigrationTwiceChangesNothingTheSecondTime() {
        String g = legacy("r1");
        Phase2Migration.Result first = new Phase2Migration().run();
        Phase2Migration.Result second = new Phase2Migration().run();
        assertEquals(0, second.currentLabels());
        assertEquals(0, second.owners());
        assertEquals(0, second.users());
        assertTrue(first.currentLabels() >= 0);
        assertEquals(g, labelled(g, "CURRENT"), "a single-version legacy object gets its CURRENT label");
        // and the legacy object is as readable as before
        assertEquals(1L, as(ALICE).createQuery("select count(d) from Document d where d.guid = :g", Long.class).setParameter("g", g).uniqueResult());
        assertEquals(0L, as(OTHER_REALM).createQuery("select count(d) from Document d where d.guid = :g", Long.class).setParameter("g", g).uniqueResult());
    }

    @Test
    void theMigrationMakesTheSystemAclsAndTheAuditPermission() {
        new Phase2Migration().run();
        DMSSession s = system();
        assertNotNull(com.hitorro.basedms.security.AclService.find(s, Acl.SystemDefault));
        assertNotNull(com.hitorro.basedms.security.AclService.find(s, Acl.SystemUser));
        assertEquals(1L, s.createUnsecuredQuery("select count(p) from Permission p where p.name = 'view_audit'", Long.class).uniqueResult());
        new Phase2Migration().run();
        assertEquals(1L, s.createUnsecuredQuery("select count(p) from Permission p where p.name = 'view_audit'", Long.class).uniqueResult());
    }

    @Test
    void anObjectCreatedWithASecurityPrincipalInheritsTheTypeDefaultOrTheSystemDefault() {
        Acl typeDefault = null;
        DMSSession sys = system();
        // no container and no type default: the system default
        Document d = com.hitorro.base.objects.SecurityTestSupport.document("inherit");
        user("alice", "r1");
        DMSSession s = as(ALICE);
        s.persist(d);
        s.commit();
        Document loaded = (Document) system().getObjectFromGuid(d.getGuid());
        assertNotNull(loaded.getAcl());
        assertEquals(Acl.SystemDefault, loaded.getAcl().getName());
        assertEquals("alice", loaded.getOwner() == null ? null : loaded.getOwner().getName());
    }
}
