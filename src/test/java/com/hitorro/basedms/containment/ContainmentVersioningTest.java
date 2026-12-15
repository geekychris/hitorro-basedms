package com.hitorro.basedms.containment;

import com.hitorro.base.objects.Containment;
import com.hitorro.base.objects.VersionableObject;
import com.hitorro.basedms.security.CheckoutService;
import com.hitorro.basedms.session.DMSSession;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ContainmentVersioningTest extends ContainmentTestBase {

    private record Copy(Long id, String child, int order, String label, String bound, String key, boolean useNode) {
        static Copy of(Containment c) {
            return new Copy(c.getId(), c.getChildCanonicalGuid(), c.getOrderNo(), c.getBindingLabel(),
                    c.getBoundVersion() == null ? null : c.getBoundVersion().getGuid(), c.getNodeKey(), c.isUseNodeLabel());
        }
    }

    private List<Copy> copies(String guid) {
        return rows(guid).stream().map(Copy::of).toList();
    }

    private String parentWithThreeKindsOfRows() throws Exception {
        String p = newRoot("P");
        String a = newRoot("A");
        String b = newRoot("B");
        String c = newRoot("C");
        label(b, "REL");
        add(p, a, Position.last(), "version", a);
        add(p, b, Position.last(), "label", "REL");
        Containment late = add(p, c);
        DMSSession s = system();
        ContainmentService.rebind(s, late, Binding.late().useNodeLabel(true).named("The C"));
        s.commit();
        return p;
    }

    private void assertCopied(List<Copy> before, List<Copy> after) {
        assertEquals(before.size(), after.size());
        for (int i = 0; i < before.size(); i++) {
            Copy x = before.get(i), y = after.get(i);
            assertEquals(x.child(), y.child());
            assertEquals(x.order(), y.order());
            assertEquals(x.label(), y.label());
            assertEquals(x.bound(), y.bound());
            assertEquals(x.key(), y.key(), "the node keeps its key");
            assertEquals(x.useNode(), y.useNode());
            assertNotEquals(x.id(), y.id(), "a copy is a new row");
        }
    }

    @Test
    void everyWayOfMakingAVersionCopiesTheRows() throws Exception {
        String p = parentWithThreeKindsOfRows();
        List<Copy> v1 = copies(p);
        assertEquals(3, v1.size());
        String minor = newMinor(p);
        assertCopied(v1, copies(minor));
        String major = newMajor(minor);
        assertCopied(v1, copies(major));
        String branch = newBranch(p);   // p has successors: this is a branch
        assertCopied(v1, copies(branch));
        assertEquals("The C", rows(major).get(2).getNodeName());
        assertEquals(v1, copies(p), "the source keeps its rows");
    }

    @Test
    void checkinCopiesForMajorAndMinorButNotForSame() throws Exception {
        String p = parentWithThreeKindsOfRows();
        List<Copy> v1 = copies(p);
        for (CheckoutService.Kind kind : List.of(CheckoutService.Kind.MAJOR, CheckoutService.Kind.MINOR)) {
            String cur = labelled(p, "CURRENT");
            DMSSession s = system();
            VersionableObject v = (VersionableObject) s.getObjectFromGuid(cur);
            CheckoutService.checkout(s, v, "m");
            VersionableObject n = CheckoutService.checkin(s, v, null, kind, false);
            s.commit();
            assertNotEquals(cur, n.getGuid());
            assertCopied(v1, copies(n.getGuid()));
        }
        String cur = labelled(p, "CURRENT");
        long rowsBefore = countRows();
        DMSSession s = system();
        VersionableObject v = (VersionableObject) s.getObjectFromGuid(cur);
        CheckoutService.checkout(s, v, "m");
        VersionableObject same = CheckoutService.checkin(s, v, null, CheckoutService.Kind.SAME, false);
        s.commit();
        assertEquals(cur, same.getGuid());
        assertEquals(rowsBefore, countRows(), "no new version, no copied rows");
    }

    private long countRows() {
        DMSSession s = system();
        return s.createUnsecuredQuery("select count(c) from Containment c", Long.class).uniqueResult();
    }

    @Test
    void changingTheStructureOfANewVersionLeavesTheOldOneAlone() throws Exception {
        Book b = book();
        List<Copy> v1Rows = copies(b.book);
        String shapeBefore = shape(resolve(b.book, null, 5));
        String v2 = newMinor(b.book);
        add(v2, newRoot("Appendix"));
        DMSSession s = system();
        Containment first = ContainmentService.rows(s, (VersionableObject) s.getObjectFromGuid(v2)).get(0);
        ContainmentService.removeChild(s, first);
        s.commit();
        assertEquals(v1Rows, copies(b.book));
        assertEquals("Book(Ch2(S21,S22),Appendix)", shape(resolve(v2, null, 5)));
        // v1 resolved (not as the head any more) is the tree it was
        assertEquals(shapeBefore, shape(resolve(b.book, null, 5)));
    }
}
