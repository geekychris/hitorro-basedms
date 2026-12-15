package com.hitorro.basedms.containment;

import com.hitorro.base.objects.Containment;
import com.hitorro.base.objects.VersionableObject;
import com.hitorro.basedms.session.DMSSession;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ContainmentCycleTest extends ContainmentTestBase {

    @Test
    void aDocumentCannotContainItself() {
        String a = newRoot("A");
        assertThrows(ContainmentCycleException.class, () -> add(a, a));
    }

    @Test
    void twoAndThreeStepCyclesAreRefused() {
        String a = newRoot("A");
        String b = newRoot("B");
        String c = newRoot("C");
        add(a, b);
        assertThrows(ContainmentCycleException.class, () -> add(b, a));
        add(b, c);
        ContainmentCycleException e = assertThrows(ContainmentCycleException.class, () -> add(c, a));
        assertTrue(e.getVisiblePath().contains(a));
        assertTrue(rows(c).isEmpty());
    }

    @Test
    void aDiamondIsNotACycle() {
        String a = newRoot("A");
        String b = newRoot("B");
        String c = newRoot("C");
        String d = newRoot("D");
        add(a, b);
        add(a, c);
        add(b, d);
        add(c, d);
        assertEquals("A(B(D),C(D))", shape(resolve(a, null, 5)));
    }

    /** B has a row to C in its first version only; the CURRENT version of B has none. */
    private String[] oldVersionReachesC() throws Exception {
        String a = newRoot("A");
        String b = newRoot("B");
        String c = newRoot("C");
        add(b, c);
        String b2 = newMinor(b);
        DMSSession s = system();
        ContainmentService.removeChild(s, ContainmentService.rows(s, (VersionableObject) s.getObjectFromGuid(b2)).get(0));
        s.commit();
        label(b, "OLD");
        return new String[]{a, b, b2, c};
    }

    @Test
    void aCycleThroughAFixedVersionIsRefused() throws Exception {
        String[] t = oldVersionReachesC();
        add(t[0], t[1], Position.last(), "version", t[1]);   // A -> the old B -> C
        assertThrows(ContainmentCycleException.class, () -> add(t[3], t[0]));   // C -> A would close the loop
    }

    @Test
    void aCycleThroughALabelBoundRowIsRefused() throws Exception {
        String[] t = oldVersionReachesC();
        add(t[0], t[1], Position.last(), "label", "OLD");
        assertThrows(ContainmentCycleException.class, () -> add(t[3], t[0]));
    }

    @Test
    void aRebindThatWouldCloseALoopIsRefused() throws Exception {
        String[] t = oldVersionReachesC();
        Containment ab = add(t[0], t[1]);   // late: A -> CURRENT B, which has no children
        add(t[3], t[0]);                     // C -> A is fine for now
        DMSSession s = system();
        assertThrows(ContainmentCycleException.class, () -> ContainmentService.rebind(s, ab, Binding.label("OLD")));
        s.rollback();
        DMSSession s2 = system();
        assertThrows(ContainmentCycleException.class,
                () -> ContainmentService.rebind(s2, ab, Binding.version((VersionableObject) s2.getObjectFromGuid(t[1]))));
    }

    @Test
    void aCycleWrittenStraightIntoTheTableIsFoundWhenResolving() {
        String a = newRoot("A");
        String b = newRoot("B");
        add(a, b);
        DMSSession s = system();
        Containment c = new Containment();
        c.setParent((VersionableObject) s.getObjectFromGuid(b));
        c.setChildCanonicalGuid(a);
        c.setOrderNo(1000);
        c.setNodeKey("forced-cycle");
        s.persistSupport(c);
        s.commit();
        Node t = resolve(a, null, 10);
        assertEquals(3, t.flatten().size());
        Node loop = nodeAt(t, "/1000/1000");
        assertEquals(Node.State.UNRESOLVED, loop.state());
        assertEquals("cycle", loop.reason());
        assertTrue(loop.children().isEmpty());
    }
}
