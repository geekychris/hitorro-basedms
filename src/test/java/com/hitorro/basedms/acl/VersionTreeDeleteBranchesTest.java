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

import com.hitorro.base.objects.AuditEvent;
import com.hitorro.base.objects.VersionableObject;
import com.hitorro.basedms.session.DMSSession;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Deleting a version of a tree with several branches (next to the single-branch cases of VersionTreeDeleteTest, which
 * run unchanged): chains, parents, root, labels and the audit trail.
 */
class VersionTreeDeleteBranchesTest extends AclTestBase {
    /** r (1.0) -> n (1.1); branches of r: b1 (1.0.1.0) -> b1a (1.0.1.1), b2 (1.0.2.0), b3 (1.0.3.0) */
    private String r, n, b1, b1a, b2, b3;

    private void build() throws Exception {
        r = newRoot("tree");
        n = newMinor(r);
        b1 = newBranch(r);
        b1a = newMinor(b1);
        b2 = newBranch(r);
        b3 = newBranch(r);
    }

    private void delete(String guid) {
        DMSSession s = system();
        s.delete(s.getObjectFromGuid(guid));
        s.commit();
    }

    private String parentOf(String g) {
        VersionableObject v = load(g);
        return v.getParentVersion() == null ? null : v.getParentVersion().getGuid();
    }

    private String nextOf(String g) {
        VersionableObject v = load(g);
        return v.getNextVersion() == null ? null : v.getNextVersion().getGuid();
    }

    private void assertTree(String root, String... members) {
        for (String g : members) {
            VersionableObject v = load(g);
            assertNotNull(v, g + " survives");
            assertEquals(root, v.getCanonical().getGuid(), "canonical of " + g);
            assertEquals(root, v.getCanonicalGuid(), "canonicalGuid of " + g);
        }
    }

    @Test
    void deleteTheRootThatHasANextVersionAndThreeBranches() throws Exception {
        build();
        delete(r);
        assertNull(load(r));
        assertTree(n, n, b1, b1a, b2, b3);
        assertNull(parentOf(n), "the next version is the new root");
        for (String b : List.of(b1, b2, b3)) {
            assertEquals(n, parentOf(b), "the branches hang off the new root");
        }
        assertEquals(b1a, nextOf(b1));
        assertEquals(n, labelled(n, "CURRENT"));
        assertEquals(b1, load(n).getBranchVersion().getGuid(), "the compatibility pointer names the first branch");
    }

    @Test
    void deleteTheHeadOfTheMainLineMovesCurrentToTheNewHead() throws Exception {
        build();
        assertEquals(n, labelled(r, "CURRENT"));
        delete(n);
        assertNull(load(n));
        assertTree(r, r, b1, b1a, b2, b3);
        assertNull(nextOf(r));
        assertEquals(r, labelled(r, "CURRENT"));
        assertEquals(b1, load(r).getBranchVersion().getGuid());
    }

    @Test
    void deleteABranchRoot() throws Exception {
        build();
        delete(b2);
        assertTree(r, r, n, b1, b1a, b3);
        assertEquals(r, parentOf(b3));
        assertEquals(b1, load(r).getBranchVersion().getGuid());
        assertEquals(n, labelled(r, "CURRENT"), "a branch does not carry CURRENT");
    }

    @Test
    void deleteTheFirstBranchThatHasANextVersion() throws Exception {
        build();
        delete(b1);
        assertNull(load(b1));
        assertTree(r, r, n, b1a, b2, b3);
        assertEquals(r, parentOf(b1a), "the branch's next version takes its place under the parent");
        assertEquals(b1a, load(r).getBranchVersion().getGuid(), "and becomes the first branch");
    }

    @Test
    void deleteABranchHead() throws Exception {
        build();
        delete(b1a);
        assertTree(r, r, n, b1, b2, b3);
        assertNull(nextOf(b1));
    }

    @Test
    void deleteAMiddleVersionWithBranchesAndANextVersion() throws Exception {
        String root = newRoot("middle");
        String mid = newMinor(root);
        String head = newMinor(mid);
        String x1 = newBranch(mid);
        String x2 = newBranch(mid);
        String x2a = newMinor(x2);
        assertEquals(head, labelled(root, "CURRENT"));
        delete(mid);
        assertNull(load(mid));
        assertTree(root, root, head, x1, x2, x2a);
        assertEquals(head, nextOf(root));
        assertEquals(root, parentOf(head));
        assertEquals(root, parentOf(x1));
        assertEquals(root, parentOf(x2));
        assertEquals(x2a, nextOf(x2));
        assertEquals(head, labelled(root, "CURRENT"));
    }

    @Test
    void deleteTheRootThatHasOnlyBranches() throws Exception {
        String root = newRoot("only branches");
        String x1 = newBranch(root);
        String x2 = newBranch(root);
        delete(root);
        assertNull(load(root));
        // the first branch becomes the root, the second hangs off it
        assertTree(x1, x1, x2);
        assertNull(parentOf(x1));
        assertEquals(x1, parentOf(x2));
        assertEquals(x2, load(x1).getBranchVersion().getGuid(), "the compatibility pointer follows");
    }

    @Test
    void theDeleteIsAuditedWithWhatHappenedToTheLabels() throws Exception {
        String root = newRoot("audited");
        String v2 = newMinor(root);
        DMSSession s = system();
        com.hitorro.basedms.security.LabelService.assignLabel(s, (VersionableObject) s.getObjectFromGuid(v2), "gold");
        s.commit();
        delete(v2);
        List<AuditEvent> events = system().createUnsecuredQuery("from AuditEvent e where e.objectGuid = :g order by e.id", AuditEvent.class)
                .setParameter("g", v2).list();
        assertEquals(1, events.stream().filter(e -> e.getAction().equals(AuditEvent.Delete)).count());
        AuditEvent del = events.stream().filter(e -> e.getAction().equals(AuditEvent.Delete)).findFirst().orElseThrow();
        assertTrue(del.getDetails().contains("gold"), del.getDetails());
        assertTrue(del.getDetails().contains("currentMovedTo"), del.getDetails());
        // the dropped label has its own event
        assertEquals(1, events.stream().filter(e -> e.getAction().equals(AuditEvent.LabelRemove)).count());
    }
}
