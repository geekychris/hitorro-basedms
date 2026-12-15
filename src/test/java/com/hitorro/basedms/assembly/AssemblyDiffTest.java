package com.hitorro.basedms.assembly;

import com.hitorro.base.objects.Acl;
import com.hitorro.base.objects.AclLevel;
import com.hitorro.base.objects.Assembly;
import com.hitorro.base.objects.Containment;
import com.hitorro.base.objects.Document;
import com.hitorro.base.objects.VersionableObject;
import com.hitorro.basedms.containment.ContainmentService;
import com.hitorro.basedms.containment.ContainmentTestBase;
import com.hitorro.basedms.containment.Position;
import com.hitorro.basedms.exceptions.AccessDeniedException;
import com.hitorro.basedms.security.AclService;
import com.hitorro.basedms.session.DMSSession;
import org.junit.jupiter.api.Test;

import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

class AssemblyDiffTest extends ContainmentTestBase {

    private String snapshot(String root) {
        DMSSession s = system();
        Assembly a = AssemblyService.snapshot(s, (VersionableObject) s.getObjectFromGuid(root), null, "Snap", null);
        s.commit();
        return a.getGuid();
    }

    private DiffResult diff(String a, String b) {
        DMSSession s = system();
        return AssemblyService.diff(s, (Assembly) s.getObjectFromGuid(a), (Assembly) s.getObjectFromGuid(b));
    }

    private static Set<String> trees(java.util.List<DiffResult.Entry> l) {
        return l.stream().map(DiffResult.Entry::canonicalGuid).collect(Collectors.toSet());
    }

    @Test
    void listsExactlyWhatWasAddedRemovedMovedAndChanged() throws Exception {
        Book b = book();
        String s23 = newRoot("S23");
        add(b.ch2, s23);
        String a1 = snapshot(b.book);
        // version everything that changes its structure: the rows are copied with their keys and get new ids
        String bookB = newMinor(b.book);
        String ch1B = newMinor(b.ch1);
        String ch2B = newMinor(b.ch2);
        String newCh = newRoot("New");
        add(bookB, newCh);                                            // added
        DMSSession s = system();
        for (Containment c : ContainmentService.rows(s, (VersionableObject) s.getObjectFromGuid(ch2B))) {
            if (c.getChildCanonicalGuid().equals(s23)) {
                ContainmentService.removeChild(s, c);               // removed
            } else if (c.getChildCanonicalGuid().equals(b.s21)) {
                ContainmentService.reorder(s, c, Position.last());  // moved
            }
        }
        for (Containment c : ContainmentService.rows(s, (VersionableObject) s.getObjectFromGuid(ch1B))) {
            if (c.getChildCanonicalGuid().equals(b.s12)) {
                ContainmentService.reorder(s, c, Position.first()); // moved ...
            }
        }
        s.commit();
        newMinor(b.s12);                                              // ... and changed
        newMinor(b.s22);                                              // changed
        String a2 = snapshot(bookB);
        DiffResult d = diff(a1, a2);
        assertEquals(Set.of(newCh), trees(d.added()));
        assertEquals(Set.of(s23), trees(d.removed()));
        assertEquals(Set.of(b.s21, b.s12), trees(d.moved()));
        // the two chapters have new versions too
        assertEquals(Set.of(b.ch1, b.ch2, b.s12, b.s22), trees(d.changed()));
        for (DiffResult.Entry e : d.changed()) {
            assertNotNull(e.nodeKey());
            assertNotEquals(e.versionA(), e.versionB());
        }
        assertTrue(d.moved().stream().anyMatch(e -> e.canonicalGuid().equals(b.s12))
                && d.changed().stream().anyMatch(e -> e.canonicalGuid().equals(b.s12)), "moved and changed is in both lists");
        // the unchanged nodes are in no list
        Set<String> all = d.added().stream().map(DiffResult.Entry::canonicalGuid).collect(Collectors.toSet());
        all.addAll(trees(d.removed()));
        all.addAll(trees(d.moved()));
        all.addAll(trees(d.changed()));
        assertFalse(all.contains(b.s11));
        // nothing differs between an assembly and itself
        assertTrue(diff(a1, a1).isEmpty());
    }

    @Test
    void hiddenNodesAppearOpaqueAndBrowseIsNeededOnBoth() throws Exception {
        Acl open = acl("open", "world", AclLevel.READ);
        Acl shut = acl("shut", "world", AclLevel.NONE);
        Document root = doc("Root", "r1", open, "carol");
        Document secret = doc("Secret Plans", "r1", shut, "carol");
        add(root.getGuid(), secret.getGuid());
        String a1 = snapshot(root.getGuid());
        newMinor(secret.getGuid());
        String a2 = snapshot(root.getGuid());
        DMSSession sys = system();
        Acl browse = acl("browse", "world", AclLevel.BROWSE);
        sys.setAcl((VersionableObject) sys.getObjectFromGuid(a1), AclService.findById(sys, browse.getId()));
        sys.setAcl((VersionableObject) sys.getObjectFromGuid(a2), AclService.findById(sys, browse.getId()));
        sys.commit();
        DMSSession s = as(ALICE);
        DiffResult d = AssemblyService.diff(s, (Assembly) s.getObjectFromGuid(a1), (Assembly) s.getObjectFromGuid(a2));
        assertEquals(1, d.changed().size());
        DiffResult.Entry e = d.changed().get(0);
        assertTrue(e.hidden());
        assertNull(e.canonicalGuid());
        assertNull(e.versionA());
        assertNull(e.versionB());
        assertNotNull(e.nodeKey());
        // BROWSE on both assemblies is needed
        DMSSession sys2 = system();
        sys2.setAcl((VersionableObject) sys2.getObjectFromGuid(a2), AclService.findById(sys2, shut.getId()));
        sys2.commit();
        DMSSession s2 = as(ALICE);
        assertThrows(AccessDeniedException.class, () -> AssemblyService.diff(s2, (Assembly) s2.getObjectFromGuid(a1), (Assembly) system().getObjectFromGuid(a2)));
    }
}
