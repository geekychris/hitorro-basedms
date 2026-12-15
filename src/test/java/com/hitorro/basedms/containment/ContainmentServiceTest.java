package com.hitorro.basedms.containment;

import com.hitorro.base.objects.Acl;
import com.hitorro.base.objects.AclLevel;
import com.hitorro.base.objects.AuditEvent;
import com.hitorro.base.objects.Containment;
import com.hitorro.base.objects.Document;
import com.hitorro.base.objects.ObjectLockedException;
import com.hitorro.base.objects.VersionableObject;
import com.hitorro.basedms.exceptions.AccessDeniedException;
import com.hitorro.basedms.security.AuditService;
import com.hitorro.basedms.security.CheckoutService;
import com.hitorro.basedms.session.DMSSession;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

class ContainmentServiceTest extends ContainmentTestBase {

    @Test
    void childrenAreAppendedInStepsOfOneThousand() {
        String p = newRoot("P");
        add(p, newRoot("A"));
        add(p, newRoot("B"));
        add(p, newRoot("C"));
        assertEquals(List.of(1000, 2000, 3000), orders(p));
    }

    @Test
    void firstAndAfterTakeTheMiddleAndRenumberWhenThereIsNoGapLeft() {
        String p = newRoot("P");
        String a = newRoot("A");
        String b = newRoot("B");
        Containment ra = add(p, a);
        add(p, b);
        String f = newRoot("F");
        add(p, f, Position.first());
        assertEquals(List.of(500, 1000, 2000), orders(p));
        assertEquals(List.of(f, a, b), childGuids(p));
        // insert after A again and again: the gap between A and B closes, the siblings are renumbered
        List<String> inserted = new ArrayList<>();
        for (int i = 0; i < 14; i++) {
            String x = newRoot("X" + i);
            inserted.add(0, x);
            add(p, x, Position.after(ra.getId()));
        }
        List<String> expected = new ArrayList<>(List.of(f, a));
        expected.addAll(inserted);
        expected.add(b);
        assertEquals(expected, childGuids(p));
        List<Integer> o = orders(p);
        for (int i = 1; i < o.size(); i++) {
            assertTrue(o.get(i) > o.get(i - 1), o.toString());
        }
    }

    @Test
    void anExplicitOrderNumberMustBeFree() {
        String p = newRoot("P");
        add(p, newRoot("A"), Position.at(10));
        assertThrows(IllegalArgumentException.class, () -> add(p, newRoot("B"), Position.at(10)));
        assertThrows(IllegalArgumentException.class, () -> add(p, newRoot("C"), Position.at(0)));
    }

    @Test
    void reorderMovesARow() {
        String p = newRoot("P");
        String a = newRoot("A");
        String b = newRoot("B");
        String c = newRoot("C");
        Containment ra = add(p, a);
        add(p, b);
        add(p, c);
        DMSSession s = system();
        ContainmentService.reorder(s, ra, Position.last());
        s.commit();
        assertEquals(List.of(b, c, a), childGuids(p));
        DMSSession s2 = system();
        Containment rc = ContainmentService.rows(s2, (VersionableObject) s2.getObjectFromGuid(p)).get(1);
        ContainmentService.reorder(s2, rc, Position.first());
        s2.commit();
        assertEquals(List.of(c, b, a), childGuids(p));
    }

    @Test
    void rebindToALabelToAVersionAndBackToLate() throws Exception {
        String p = newRoot("P");
        String a = newRoot("A");
        String a2 = newMinor(a);
        Containment r = add(p, a);
        DMSSession s = system();
        ContainmentService.rebind(s, r, Binding.label("REL"));
        s.commit();
        assertEquals("REL", rows(p).get(0).getBindingLabel());
        DMSSession s2 = system();
        ContainmentService.rebind(s2, r, Binding.version((VersionableObject) s2.getObjectFromGuid(a)));
        s2.commit();
        Containment c = rows(p).get(0);
        assertNull(c.getBindingLabel(), "one binding at a time");
        assertEquals(a, c.getBoundVersion().getGuid());
        DMSSession s3 = system();
        ContainmentService.rebind(s3, r, Binding.late());
        s3.commit();
        c = rows(p).get(0);
        assertNull(c.getBindingLabel());
        assertNull(c.getBoundVersion());
        assertEquals(a2, versionAt(resolve(p, null, 2), "/1000"));
    }

    @Test
    void aVersionOfAnotherTreeAndABadLabelAreRefused() {
        String p = newRoot("P");
        String a = newRoot("A");
        String other = newRoot("Other");
        assertThrows(IllegalArgumentException.class, () -> add(p, a, Position.last(), "version", other));
        assertThrows(IllegalArgumentException.class, () -> add(p, a, Position.last(), "label", "not a label!"));
        assertTrue(rows(p).isEmpty());
    }

    @Test
    void removeChildDeletesTheRowOnly() {
        String p = newRoot("P");
        String a = newRoot("A");
        Containment r = add(p, a);
        add(p, newRoot("B"));
        DMSSession s = system();
        ContainmentService.removeChild(s, r);
        s.commit();
        assertEquals(1, rows(p).size());
        assertNotNull(system().getObjectFromGuid(a));
    }

    @Test
    void childrenListsInOrderAndTheEventsAreAudited() {
        String p = newRoot("P");
        String a = newRoot("A");
        String b = newRoot("B");
        Containment ra = add(p, a);
        add(p, b);
        DMSSession s = system();
        ContainmentService.reorder(s, ra, Position.last());
        ContainmentService.rebind(s, ra, Binding.label("REL"));
        ContainmentService.removeChild(s, ra);
        s.commit();
        DMSSession r = system();
        List<String> actions = AuditService.list(r, p).stream().map(AuditEvent::getAction).collect(Collectors.toList());
        assertTrue(actions.containsAll(List.of(AuditEvent.ContainmentAdd, AuditEvent.ContainmentReorder, AuditEvent.ContainmentRebind,
                AuditEvent.ContainmentRemove)), actions.toString());
        assertEquals(List.of(b), ContainmentService.children(r, (VersionableObject) r.getObjectFromGuid(p)).stream()
                .map(Containment::getChildCanonicalGuid).toList());
    }

    @Test
    void anEarlierVersionOfAParentCannotBeEdited() throws Exception {
        String p = newRoot("P");
        newMinor(p);
        assertThrows(IllegalStateException.class, () -> add(p, newRoot("A")));
    }

    // ---- rights

    private Document docWith(String title, Acl acl) {
        return doc(title, "r1", acl, "alice");
    }

    @Test
    void editingNeedsVersionOnTheParentAndRelateOnTheChild() {
        Acl read = acl("read", "user:alice", AclLevel.READ, "world", AclLevel.NONE);
        Acl version = acl("version", "user:alice", AclLevel.VERSION, "world", AclLevel.NONE);
        Acl relate = acl("relate", "user:alice", AclLevel.RELATE, "world", AclLevel.NONE);
        Acl browse = acl("browse", "user:alice", AclLevel.BROWSE, "world", AclLevel.NONE);
        String readOnly = docWith("ReadOnly", read).getGuid();
        String editable = docWith("Editable", version).getGuid();
        String child = docWith("Child", relate).getGuid();
        String noRelate = docWith("NoRelate", browse).getGuid();
        DMSSession a = as(ALICE);
        assertThrows(AccessDeniedException.class, () -> addIn(a, readOnly, child, Position.last(), "late", null));
        assertThrows(AccessDeniedException.class, () -> addIn(a, editable, noRelate, Position.last(), "late", null));
        Containment c = addIn(a, editable, child, Position.last(), "late", null);
        a.commit();
        assertNotNull(c.getId());
        // a reader of the parent may not list the editor's view of it either
        DMSSession b = as(ALICE);
        assertThrows(AccessDeniedException.class, () -> ContainmentService.children(b, (VersionableObject) b.getObjectFromGuid(readOnly)));
    }

    @Test
    void whoHoldsTheCheckoutNeedsWriteAndOthersAreLockedOut() throws Exception {
        Acl version = acl("v", "user:alice", AclLevel.VERSION, "user:bob", AclLevel.WRITE, "world", AclLevel.NONE);
        Acl writeAlice = acl("w", "user:alice", AclLevel.WRITE, "user:bob", AclLevel.WRITE, "world", AclLevel.NONE);
        Acl relate = acl("relate", "world", AclLevel.RELATE);
        String child = docWith("Child", relate).getGuid();
        String p1 = docWith("P1", version).getGuid();
        String p2 = docWith("P2", writeAlice).getGuid();
        // alice has VERSION on p1 only: checked out by her, editing needs WRITE
        DMSSession a = as(ALICE);
        CheckoutService.checkout(a, (VersionableObject) a.getObjectFromGuid(p1), "m");
        a.commit();
        DMSSession a2 = as(ALICE);
        assertThrows(AccessDeniedException.class, () -> addIn(a2, p1, child, Position.last(), "late", null));
        // with WRITE she may edit her own checkout
        DMSSession a3 = as(ALICE);
        CheckoutService.checkout(a3, (VersionableObject) a3.getObjectFromGuid(p2), "m");
        a3.commit();
        DMSSession a4 = as(ALICE);
        addIn(a4, p2, child, Position.last(), "late", null);
        a4.commit();
        // bob may not edit what alice checked out
        DMSSession bob = as(BOB);
        assertThrows(ObjectLockedException.class, () -> addIn(bob, p2, child, Position.last(), "late", null));
    }
}
