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
import com.hitorro.base.objects.AuditEvent;
import com.hitorro.base.objects.Content;
import com.hitorro.base.objects.SecurityTestSupport;
import com.hitorro.base.objects.User;
import com.hitorro.base.objects.VersionableObject;
import com.hitorro.basedms.queue.AuditQueue;
import com.hitorro.basedms.security.CheckoutService;
import com.hitorro.basedms.security.LabelService;
import com.hitorro.basedms.session.DMSSession;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * HITORRO-75 acceptance: every listed action writes exactly one {@link AuditEvent}, with the principal, the guids, the
 * version label, the details and the client address of the request.
 */
class AuditEveryActionTest extends AclTestBase {
    private static final String IP = "203.0.113.7";
    private Acl worldDelete;

    @BeforeAll
    void acls() {
        worldDelete = acl("ae-wd", "world", AclLevel.DELETE);
    }

    private DMSSession alice() {
        DMSSession s = as(ALICE);
        s.setClientIp(IP);
        return s;
    }

    private DMSSession admin() {
        DMSSession s = as(ADMIN);
        s.setClientIp(IP);
        return s;
    }

    private String newDoc() {
        return doc("ae", "r1", worldDelete, "system").getGuid();
    }

    private List<AuditEvent> of(String guid, String action) {
        return events(guid).stream().filter(e -> e.getAction().equals(action)).toList();
    }

    private List<AuditEvent> events(String guid) {
        return system().createUnsecuredQuery("from AuditEvent e where e.objectGuid = :g order by e.id", AuditEvent.class)
                .setParameter("g", guid).list();
    }

    /** Exactly one event of the action on the object, from the principal, carrying every field. */
    private AuditEvent one(String guid, String action, String principal, boolean withDetails) {
        List<AuditEvent> found = of(guid, action);
        assertEquals(1, found.size(), action + " on " + guid + " in " + events(guid).stream().map(AuditEvent::getAction).toList());
        AuditEvent e = found.get(0);
        assertEquals(principal, e.getPrincipal());
        assertEquals(guid, e.getObjectGuid());
        assertNotNull(e.getTime());
        assertNotNull(e.getVersionLabel(), "the version label");
        assertEquals(IP, e.getClientIp());
        if (withDetails) {
            assertNotNull(e.getDetails(), "details");
            assertTrue(e.getDetails().startsWith("{") && e.getDetails().endsWith("}"), e.getDetails());
        }
        return e;
    }

    @Test
    void create() {
        DMSSession s = alice();
        VersionableObject d = SecurityTestSupport.document("created");
        d.setAcl(AclServiceHelper.reload(s, worldDelete));
        s.persist(d);
        s.commit();
        AuditEvent e = one(d.getGuid(), AuditEvent.Create, "alice", false);
        assertEquals(d.getGuid(), e.getCanonicalGuid() == null ? d.getGuid() : e.getCanonicalGuid());
    }

    @Test
    void readContent() throws Exception {
        String g = newDoc();
        DMSSession sys = system();
        VersionableObject v = (VersionableObject) sys.getObjectFromGuid(g);
        Content c = SecurityTestSupport.content("read.txt");
        sys.persist(c);
        v.getContents().add(c);
        sys.update(v);
        sys.commit();
        DMSSession a = alice();
        Content mine = ((VersionableObject) a.getObjectFromGuid(g)).getContents().iterator().next();
        try {
            a.openContent(mine).close();
        } catch (java.io.IOException | com.hitorro.util.io.StoreException | RuntimeException ignored) {
            // the test store has no bytes: the read was audited before the store was asked
        }
        AuditQueue.get().flush();
        AuditEvent e = one(g, AuditEvent.ReadContent, "alice", true);
        assertTrue(e.getDetails().contains("read.txt"));
    }

    @Test
    void update() {
        String g = newDoc();
        DMSSession a = alice();
        VersionableObject v = (VersionableObject) a.getObjectFromGuid(g);
        v.setNote("changed");
        a.update(v);
        a.commit();
        AuditEvent e = one(g, AuditEvent.Update, "alice", true);
        assertTrue(e.getDetails().contains("note"));
    }

    @Test
    void delete() {
        String g = newDoc();
        DMSSession a = admin(); // deleting a whole object needs the delete-object permit, which administrators have
        a.delete(a.getObjectFromGuid(g));
        a.commit();
        List<AuditEvent> found = of(g, AuditEvent.Delete);
        assertEquals(1, found.size());
        assertEquals("root", found.get(0).getPrincipal());
        assertEquals(IP, found.get(0).getClientIp());
        assertNotNull(found.get(0).getVersionLabel());
    }

    @Test
    void newVersion() throws Exception {
        String g = newDoc();
        DMSSession a = alice();
        VersionableObject v = ((VersionableObject) a.getObjectFromGuid(g)).createMinorVersion();
        v.setGuid(SecurityTestSupport.typeCode(v.getClass()) + ":" + java.util.UUID.randomUUID());
        a.persist(v);
        a.commit();
        one(v.getGuid(), AuditEvent.NewVersion, "alice", true);
    }

    @Test
    void checkout() {
        String g = newDoc();
        DMSSession a = alice();
        CheckoutService.checkout(a, (VersionableObject) a.getObjectFromGuid(g), "laptop");
        a.commit();
        AuditEvent e = one(g, AuditEvent.Checkout, "alice", true);
        assertTrue(e.getDetails().contains("laptop"));
    }

    @Test
    void checkin() throws Exception {
        String g = newDoc();
        DMSSession a = alice();
        CheckoutService.checkout(a, (VersionableObject) a.getObjectFromGuid(g), null);
        a.commit();
        DMSSession a2 = alice();
        VersionableObject created = CheckoutService.checkin(a2, (VersionableObject) a2.getObjectFromGuid(g), null,
                CheckoutService.Kind.MINOR, false);
        a2.commit();
        one(created.getGuid(), AuditEvent.Checkin, "alice", true);
    }

    @Test
    void cancelCheckout() {
        String g = newDoc();
        DMSSession a = alice();
        CheckoutService.checkout(a, (VersionableObject) a.getObjectFromGuid(g), null);
        a.commit();
        DMSSession a2 = alice();
        CheckoutService.cancelCheckout(a2, (VersionableObject) a2.getObjectFromGuid(g));
        a2.commit();
        one(g, AuditEvent.CancelCheckout, "alice", false);
    }

    @Test
    void breakLock() {
        String g = newDoc();
        DMSSession a = alice();
        CheckoutService.checkout(a, (VersionableObject) a.getObjectFromGuid(g), null);
        a.commit();
        DMSSession root = admin();
        CheckoutService.breakLock(root, (VersionableObject) root.getObjectFromGuid(g));
        root.commit();
        AuditEvent e = one(g, AuditEvent.BreakLock, "root", true);
        assertTrue(e.getDetails().contains("alice"), "the previous owner is recorded");
    }

    @Test
    void labelAssignAndRemove() {
        String g = newDoc();
        DMSSession a = alice();
        LabelService.assignLabel(a, (VersionableObject) a.getObjectFromGuid(g), "approved");
        a.commit();
        AuditEvent e = one(g, AuditEvent.LabelAssign, "alice", true);
        assertTrue(e.getDetails().contains("approved"));
        DMSSession a2 = alice();
        assertTrue(LabelService.removeLabel(a2, (VersionableObject) a2.getObjectFromGuid(g), "approved"));
        a2.commit();
        one(g, AuditEvent.LabelRemove, "alice", true);
    }

    @Test
    void aclChange() {
        String g = newDoc();
        Acl other = acl("ae-other", "world", AclLevel.READ);
        DMSSession root = admin();
        root.setAcl((VersionableObject) root.getObjectFromGuid(g), AclServiceHelper.reload(root, other));
        root.commit();
        AuditEvent e = one(g, AuditEvent.AclChange, "root", true);
        assertTrue(e.getDetails().contains(other.getName()));
    }

    @Test
    void ownerChange() {
        String g = newDoc();
        User newOwner = user("ae-owner", "r1");
        DMSSession root = admin();
        User u = root.createQuery("from User u where u.name = 'ae-owner'", User.class).uniqueResult();
        root.setOwner((VersionableObject) root.getObjectFromGuid(g), u);
        root.commit();
        AuditEvent e = one(g, AuditEvent.OwnerChange, "root", true);
        assertTrue(e.getDetails().contains(newOwner.getName()));
    }
}
