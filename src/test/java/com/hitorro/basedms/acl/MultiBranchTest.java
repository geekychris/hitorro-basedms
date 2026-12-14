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

import com.hitorro.base.objects.VersionableObject;
import com.hitorro.basedms.BranchLabels;
import com.hitorro.basedms.VersionTree;
import com.hitorro.basedms.session.DMSSession;
import com.hitorro.util.versioning.VersioningUtil;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/** A version can have several branches, each versioned independently. */
class MultiBranchTest extends AclTestBase {

    @Test
    void branchLabelsAgreeWithVersioningUtilForTheFirstBranch() {
        for (String l : new String[]{"1.0", "1.1", "2.0", "3.7", "1.0.1.0", "1.0.2.3"}) {
            assertEquals(VersioningUtil.getBranch(l), BranchLabels.next(l, List.of()), l);
        }
        assertEquals("1.0.3.0", BranchLabels.next("1.0", List.of("1.0.1.0", "1.0.2.0", "1.0.2.1", "1.0.1.1")));
        assertEquals("1.0.11.0", BranchLabels.next("1.0", List.of("1.0.10.0", "1.0.9.0")), "numeric, not alphabetical");
        assertEquals("1.0.1.1", BranchLabels.nextOnBranch("1.0.1.0"));
    }

    @Test
    void twoBranchesFromOneVersionAreVersionedIndependently() throws Exception {
        String root = newRoot("tree");
        String b1 = newBranch(root);
        String b2 = newBranch(root);
        assertEquals("1.0.1.0", labelOf(b1));
        assertEquals("1.0.2.0", labelOf(b2));
        String b1a = newMinor(b1);
        String b2a = newMinor(b2);
        String b2b = newMajor(b2a);   // a branch has one counter: major continues it
        assertEquals("1.0.1.1", labelOf(b1a));
        assertEquals("1.0.2.1", labelOf(b2a));
        assertEquals("1.0.2.2", labelOf(b2b));
        // the first branch is what getBranchVersion reports
        assertEquals(b1, load(root).getBranchVersion().getGuid());
        // both branch roots hang off the root, and the root's main line is untouched
        DMSSession s = system();
        VersionableObject r = (VersionableObject) s.getObjectFromGuid(root);
        List<String> kids = new ArrayList<>();
        VersionTree.branchChildren(s, r).forEach(c -> kids.add(c.getGuid()));
        assertEquals(List.of(b1, b2), kids);
        assertNull(r.getNextVersion());
    }

    @Test
    void visitVersionTreeVisitsEveryVersionOnce() throws Exception {
        String root = newRoot("visit");
        String v2 = newMinor(root);
        String b1 = newBranch(root);
        String b2 = newBranch(v2);
        String b2a = newMinor(b2);
        String b3 = newBranch(b1);   // a branch of a branch
        List<String> seen = new ArrayList<>();
        DMSSession s = system();
        boolean complete = ((VersionableObject) s.getObjectFromGuid(b2a)).visitVersionTree(s, v -> {
            seen.add(v.getGuid());
            return true;
        });
        assertTrue(complete);
        assertEquals(Set.of(root, v2, b1, b2, b2a, b3), new HashSet<>(seen));
        assertEquals(6, seen.size(), "each version once");
        // the visitor can stop the walk
        List<String> few = new ArrayList<>();
        boolean stopped = !((VersionableObject) s.getObjectFromGuid(root)).visitVersionTree(s, v -> {
            few.add(v.getGuid());
            return few.size() < 2;
        });
        assertTrue(stopped);
        assertEquals(2, few.size());
    }

    @Test
    void aDeletedMiddleBranchNumberIsNotReused() throws Exception {
        String root = newRoot("numbers");
        String b1 = newBranch(root);
        String b2 = newBranch(root);
        String b3 = newBranch(root);
        assertEquals("1.0.3.0", labelOf(b3));
        DMSSession s = system();
        s.delete(s.getObjectFromGuid(b2));
        s.commit();
        String b4 = newBranch(root);
        assertEquals("1.0.4.0", labelOf(b4));
        assertNotNull(load(b1));
    }

    @Test
    void concurrentBranchCreationGivesDistinctNumbers() throws Exception {
        String root = newRoot("race");
        CountDownLatch firstHoldsLock = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<String> a = pool.submit(() -> {
                DMSSession s = newSession();
                try {
                    VersionableObject src = (VersionableObject) s.getObjectFromGuid(root);
                    VersionableObject v = src.createBranchVersion(s, false);
                    v.setGuid("01:" + java.util.UUID.randomUUID());
                    s.persist(v);
                    firstHoldsLock.countDown();
                    Thread.sleep(600);   // the other caller has to wait for our row lock
                    s.commit();
                    return v.getVersionLabel();
                } finally {
                    s.rollbackAndClose();
                }
            });
            assertTrue(firstHoldsLock.await(10, TimeUnit.SECONDS));
            Future<String> b = pool.submit(() -> {
                DMSSession s = newSession();
                try {
                    VersionableObject src = (VersionableObject) s.getObjectFromGuid(root);
                    VersionableObject v = src.createBranchVersion(s, false);
                    v.setGuid("01:" + java.util.UUID.randomUUID());
                    s.persist(v);
                    s.commit();
                    return v.getVersionLabel();
                } finally {
                    s.rollbackAndClose();
                }
            });
            assertEquals(Set.of("1.0.1.0", "1.0.2.0"), Set.of(a.get(30, TimeUnit.SECONDS), b.get(30, TimeUnit.SECONDS)));
        } finally {
            pool.shutdownNow();
        }
    }
}
