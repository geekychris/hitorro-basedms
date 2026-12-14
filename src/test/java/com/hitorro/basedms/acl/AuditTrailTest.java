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
import com.hitorro.base.objects.VersionableObject;
import com.hitorro.basedms.queue.AuditQueue;
import com.hitorro.basedms.security.AuditService;
import com.hitorro.basedms.session.DMSSession;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** One audit event per action, written in the action's transaction, append-only, with a bounded queue for reads. */
class AuditTrailTest extends AclTestBase {

    private List<AuditEvent> events(String guid) {
        return system().createUnsecuredQuery("from AuditEvent e where e.objectGuid = :g order by e.id", AuditEvent.class)
                .setParameter("g", guid).list();
    }

    private long count(String guid, String action) {
        return events(guid).stream().filter(e -> e.getAction().equals(action)).count();
    }

    @Test
    void createAndVersionAreAuditedOnceEach() throws Exception {
        String v1 = newRoot("audit");
        assertEquals(1, count(v1, AuditEvent.Create));
        String v2 = newMinor(v1);
        assertEquals(1, count(v2, AuditEvent.NewVersion));
        assertEquals(0, count(v2, AuditEvent.Create));
        assertEquals(1, count(v1, AuditEvent.Create), "the old version gets no second event");
    }

    @Test
    void aRolledBackActionWritesNothing() throws Exception {
        String v1 = newRoot("rollback");
        long before = events(v1).size();
        DMSSession s = system();
        VersionableObject v = (VersionableObject) s.getObjectFromGuid(v1);
        com.hitorro.basedms.security.LabelService.assignLabel(s, v, "temp");
        s.rollback();
        assertEquals(before, events(v1).size());
        assertNull(labelled(v1, "temp"));
    }

    @Test
    void anUpdateIsAuditedOncePerCommitWithThePrincipal() throws Exception {
        Acl acl = acl("audit-w", "world", AclLevel.WRITE);
        String g = doc("u", "r1", acl, "system").getGuid();
        DMSSession s = as(ALICE);
        VersionableObject v = (VersionableObject) s.getObjectFromGuid(g);
        v.setNote("changed");
        s.update(v);
        s.commit();
        List<AuditEvent> ups = events(g).stream().filter(e -> e.getAction().equals(AuditEvent.Update)).toList();
        assertEquals(1, ups.size());
        assertEquals("alice", ups.get(0).getPrincipal());
        assertNotNull(ups.get(0).getTime());
    }

    @Test
    void auditEventsCannotBeChangedOrDeletedThroughTheSession() throws Exception {
        String g = newRoot("append only");
        DMSSession s = as(ADMIN);
        assertThrows(RuntimeException.class, () -> s.createQuery("update AuditEvent e set e.action = 'x'").executeUpdate());
        assertThrows(RuntimeException.class, () -> s.createQuery("delete from AuditEvent e").executeUpdate());
        assertTrue(count(g, AuditEvent.Create) >= 1);
    }

    @Test
    void auditListingNeedsTheViewAuditPermission() throws Exception {
        String g = newRoot("view");
        DMSSession plain = as(BOB);
        VersionableObject v = (VersionableObject) system().getObjectFromGuid(g);
        assertThrows(com.hitorro.basedms.exceptions.AccessDeniedException.class, () -> plain.listAudit(v));
        assertFalse(as(ADMIN).listAudit(v).isEmpty());
    }

    @Test
    void aFullQueueFallsBackToSynchronousWritesAndLosesNothing() throws Exception {
        String g = newRoot("queue");
        AuditQueue q = AuditQueue.ofCapacity(2);
        try {
            q.pause(true);
            for (int i = 0; i < 6; i++) {
                AuditEvent e = new AuditEvent(new java.util.Date(), "p" + i, AuditEvent.ReadContent, g, g, null, null, null);
                q.submit(e);
            }
            assertTrue(q.synchronousFallbacks() >= 4, "events beyond the capacity are written by the caller");
            q.pause(false);
            q.flush();
            assertEquals(6, count(g, AuditEvent.ReadContent));
        } finally {
            q.pause(false);
        }
    }

    @Test
    void jsonDetailsAreEscaped() {
        String j = AuditService.json(Map.of("k", "a\"b\\c\n"));
        assertTrue(j.contains("a\\\"b\\\\c\\n"), j);
    }
}
