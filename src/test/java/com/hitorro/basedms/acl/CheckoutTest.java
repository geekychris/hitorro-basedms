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
import com.hitorro.base.objects.ObjectLockedException;
import com.hitorro.base.objects.SecurityTestSupport;
import com.hitorro.base.objects.VersionableObject;
import com.hitorro.basedms.exceptions.AccessDeniedException;
import com.hitorro.basedms.security.CheckoutService;
import com.hitorro.basedms.session.DMSSession;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

/** Check-out locks the CURRENT version for one user; check-in makes one version and moves CURRENT. */
class CheckoutTest extends AclTestBase {
    private Acl worldDelete;
    private Acl worldRead;

    @BeforeAll
    void acls() {
        worldDelete = acl("co-wd", "world", AclLevel.DELETE);
        worldRead = acl("co-wr", "world", AclLevel.READ);
    }

    private String newDoc(Acl acl) {
        return doc("co", "r1", acl, "system").getGuid();
    }

    private int versions(String guid) {
        int[] n = {0};
        DMSSession s = system();
        ((VersionableObject) s.getObjectFromGuid(guid)).visitVersionTree(s, v -> {
            n[0]++;
            return true;
        });
        return n[0];
    }

    private void checkout(com.hitorro.basedms.security.DMSPrincipal who, String guid) {
        DMSSession s = as(who);
        CheckoutService.checkout(s, (VersionableObject) s.getObjectFromGuid(guid), "laptop");
        s.commit();
    }

    @Test
    void checkoutNeedsVersionAndTheCurrentVersionOrABranchHead() throws Exception {
        String ro = newDoc(worldRead);
        DMSSession s = as(CAROL);
        assertThrows(AccessDeniedException.class, () -> CheckoutService.checkout(s, (VersionableObject) s.getObjectFromGuid(ro), null));
        String v1 = newDoc(worldDelete);
        String v2 = newMinor(v1);
        DMSSession s2 = as(ALICE);
        assertThrows(IllegalStateException.class, () -> CheckoutService.checkout(s2, (VersionableObject) s2.getObjectFromGuid(v1), null),
                "v1 is not CURRENT any more");
        CheckoutService.checkout(s2, (VersionableObject) s2.getObjectFromGuid(v2), "m1");
        s2.commit();
        VersionableObject locked = load(v2);
        assertEquals("alice", locked.getLockOwner());
        assertEquals("m1", locked.getLockMachine());
        assertNotNull(locked.getLockDate());
        // a branch head can be checked out although it is not CURRENT
        String b = newBranch(v2);
        checkout(BOB, b);
        assertEquals("bob", load(b).getLockOwner());
    }

    @Test
    void aSecondUserCannotCheckOutOrSaveAndTheOwnerCan() throws Exception {
        String g = newDoc(worldDelete);
        checkout(ALICE, g);
        DMSSession b = as(BOB);
        VersionableObject ob = (VersionableObject) b.getObjectFromGuid(g);
        ObjectLockedException e = assertThrows(ObjectLockedException.class, () -> CheckoutService.checkout(b, ob, null));
        assertEquals("alice", e.getLockOwner());
        ob.setNote("bob");
        assertThrows(ObjectLockedException.class, () -> b.update(ob));
        // an in-place change committed without update() is refused too
        DMSSession b2 = as(BOB);
        VersionableObject ob2 = (VersionableObject) b2.getObjectFromGuid(g);
        ob2.setNote("bob again");
        assertThrows(ObjectLockedException.class, b2::commit);
        // deleting is refused
        DMSSession b3 = as(BOB);
        assertThrows(ObjectLockedException.class, () -> b3.delete(b3.getObjectFromGuid(g)));
        // the owner saves
        DMSSession a = as(ALICE);
        VersionableObject oa = (VersionableObject) a.getObjectFromGuid(g);
        oa.setNote("alice");
        a.update(oa);
        a.commit();
        assertEquals("alice", load(g).getNote());
        assertEquals("alice", load(g).getLockOwner());
    }

    @Test
    void checkinCreatesExactlyOneVersionMovesCurrentAndClearsTheLock() throws Exception {
        for (CheckoutService.Kind kind : new CheckoutService.Kind[]{CheckoutService.Kind.MAJOR, CheckoutService.Kind.MINOR}) {
            String g = newDoc(worldDelete);
            checkout(ALICE, g);
            assertEquals(1, versions(g));
            DMSSession a = as(ALICE);
            Content c = SecurityTestSupport.content("new.txt");
            a.persist(c);
            VersionableObject created = CheckoutService.checkin(a, (VersionableObject) a.getObjectFromGuid(g), c, kind, false);
            a.commit();
            assertEquals(2, versions(g), "exactly one new version");
            assertEquals(kind == CheckoutService.Kind.MAJOR ? "2.0" : "1.1", created.getVersionLabel());
            assertEquals(created.getGuid(), labelled(g, "CURRENT"));
            assertNull(load(g).getLockOwner(), "the old version is released");
            assertNull(load(created.getGuid()).getLockOwner(), "and so is the new one");
            assertEquals(1, load(created.getGuid()).getContents().size());
            assertEquals("new.txt", load(created.getGuid()).getContents().iterator().next().getOriginalFileName());
        }
    }

    @Test
    void aContentWriterStoresOnTheNewVersionAndLeavesTheCheckedOutOneAlone() throws Exception {
        String g = newDoc(worldDelete);
        checkout(ALICE, g);
        DMSSession a = as(ALICE);
        VersionableObject created = CheckoutService.checkinWith(a, (VersionableObject) a.getObjectFromGuid(g), target -> {
            Content c = SecurityTestSupport.content("written.txt");
            target.getContents().add(c);
            c.incrementRefCount();
            return c;
        }, CheckoutService.Kind.MINOR, false);
        a.commit();
        assertEquals(2, versions(g));
        assertEquals(load(g).getClass(), load(created.getGuid()).getClass(), "a new version keeps its type");
        assertEquals(1, load(created.getGuid()).getContents().size());
        assertEquals("written.txt", load(created.getGuid()).getContents().iterator().next().getOriginalFileName());
        assertTrue(load(g).getContents().stream().noneMatch(c -> "written.txt".equals(c.getOriginalFileName())));
    }

    @Test
    void sameVersionKeepsTheVersionCountAndKeepLockMovesTheLock() throws Exception {
        String g = newDoc(worldDelete);
        checkout(ALICE, g);
        DMSSession a = as(ALICE);
        Content c = SecurityTestSupport.content("same.txt");
        a.persist(c);
        VersionableObject same = CheckoutService.checkin(a, (VersionableObject) a.getObjectFromGuid(g), c, CheckoutService.Kind.SAME, false);
        a.commit();
        assertEquals(g, same.getGuid());
        assertEquals(1, versions(g));
        assertNull(load(g).getLockOwner());
        assertEquals("same.txt", load(g).getContents().iterator().next().getOriginalFileName());
        // keep the lock on the new version
        checkout(ALICE, g);
        DMSSession a2 = as(ALICE);
        VersionableObject kept = CheckoutService.checkin(a2, (VersionableObject) a2.getObjectFromGuid(g), null, CheckoutService.Kind.MINOR, true);
        a2.commit();
        assertEquals(2, versions(g));
        assertNull(load(g).getLockOwner());
        assertEquals("alice", load(kept.getGuid()).getLockOwner());
        assertEquals(kept.getGuid(), labelled(g, "CURRENT"));
    }

    @Test
    void cancelLeavesNoVersionBehind() throws Exception {
        String g = newDoc(worldDelete);
        checkout(ALICE, g);
        DMSSession b = as(BOB);
        VersionableObject ob = (VersionableObject) b.getObjectFromGuid(g);
        assertThrows(ObjectLockedException.class, () -> CheckoutService.cancelCheckout(b, ob), "only the lock owner cancels");
        DMSSession a = as(ALICE);
        CheckoutService.cancelCheckout(a, (VersionableObject) a.getObjectFromGuid(g));
        a.commit();
        assertEquals(1, versions(g));
        assertNull(load(g).getLockOwner());
        assertEquals(g, labelled(g, "CURRENT"));
        // and somebody else can check it out now
        checkout(BOB, g);
        assertEquals("bob", load(g).getLockOwner());
    }

    @Test
    void anAdminBreaksTheLockAndItIsAudited() throws Exception {
        String g = newDoc(worldDelete);
        checkout(ALICE, g);
        DMSSession b = as(BOB);
        assertThrows(AccessDeniedException.class, () -> CheckoutService.breakLock(b, (VersionableObject) b.getObjectFromGuid(g)));
        DMSSession root = as(ADMIN);
        CheckoutService.breakLock(root, (VersionableObject) root.getObjectFromGuid(g));
        root.commit();
        assertNull(load(g).getLockOwner());
        List<AuditEvent> events = system().createUnsecuredQuery("from AuditEvent e where e.objectGuid = :g and e.action = :a", AuditEvent.class)
                .setParameter("g", g).setParameter("a", AuditEvent.BreakLock).list();
        assertEquals(1, events.size());
        assertEquals("root", events.get(0).getPrincipal());
        assertTrue(events.get(0).getDetails().contains("alice"), events.get(0).getDetails());
    }

    @Test
    void racingCheckoutsLeaveExactlyOneWinner() throws Exception {
        String g = newDoc(worldDelete);
        int n = 6;
        ExecutorService pool = Executors.newFixedThreadPool(n);
        CountDownLatch go = new CountDownLatch(1);
        AtomicInteger won = new AtomicInteger();
        AtomicInteger lost = new AtomicInteger();
        try {
            List<Future<?>> fs = new ArrayList<>();
            for (int i = 0; i < n; i++) {
                final com.hitorro.basedms.security.DMSPrincipal who = i % 2 == 0 ? ALICE : BOB;
                fs.add(pool.submit(() -> {
                    DMSSession s = as(who);
                    try {
                        VersionableObject v = (VersionableObject) s.getObjectFromGuid(g);
                        go.await();
                        CheckoutService.checkout(s, v, "t");
                        s.commit();
                        won.incrementAndGet();
                    } catch (ObjectLockedException e) {
                        lost.incrementAndGet();
                    } finally {
                        s.rollbackAndClose();
                    }
                    return null;
                }));
            }
            go.countDown();
            for (Future<?> f : fs) {
                f.get(60, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }
        assertEquals(1, won.get());
        assertEquals(n - 1, lost.get());
        assertNotNull(load(g).getLockOwner());
    }
}
