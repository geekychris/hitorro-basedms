package com.hitorro.basedms.assembly;

import com.hitorro.base.objects.Acl;
import com.hitorro.base.objects.AclLevel;
import com.hitorro.base.objects.Assembly;
import com.hitorro.base.objects.Containment;
import com.hitorro.base.objects.Document;
import com.hitorro.base.objects.VersionLabel;
import com.hitorro.base.objects.VersionableObject;
import com.hitorro.basedms.containment.ContainmentTestBase;
import com.hitorro.basedms.security.AclService;
import com.hitorro.basedms.session.DMSSession;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class AssemblyDeleteGuardTest extends ContainmentTestBase {

    private String snapshot(String root, String name) {
        DMSSession s = system();
        Assembly a = AssemblyService.snapshot(s, (VersionableObject) s.getObjectFromGuid(root), null, name, null);
        s.commit();
        return a.getGuid();
    }

    private void delete(DMSSession s, String guid) {
        s.delete(s.getObjectFromGuid(guid));
    }

    @Test
    void aVersionOfAFrozenAssemblyCannotBeDeletedAndTheErrorNamesTheAssembly() throws Exception {
        Book b = book();
        String s11b = newMinor(b.s11);
        String asm = snapshot(b.book, "Release 1.0");
        String currentBefore = labelled(b.s11, "CURRENT");
        assertEquals(s11b, currentBefore);
        DMSSession s = system();
        VersionReferencedException e = assertThrows(VersionReferencedException.class, () -> delete(s, s11b));
        assertTrue(e.getMessage().contains("Release 1.0"), e.getMessage());
        assertEquals(java.util.List.of("Release 1.0"), e.getAssemblies());
        s.rollback();
        // the root of the assembly is just as protected
        DMSSession s2 = system();
        assertThrows(VersionReferencedException.class, () -> delete(s2, b.book));
        s2.rollback();
        // nothing changed: the tree, the labels and CURRENT are as they were
        assertEquals(currentBefore, labelled(b.s11, "CURRENT"));
        VersionableObject v1 = load(b.s11);
        assertEquals(s11b, v1.getNextVersion().getGuid());
        DMSSession r = system();
        assertEquals(1L, (long) r.createUnsecuredQuery("select count(l) from VersionLabel l where l.canonicalGuid = :g and l.label = :c", Long.class)
                .setParameter("g", b.s11).setParameter("c", VersionLabel.Current).uniqueResult());
        assertNotNull(asm);
    }

    @Test
    void anAssemblyTheCallerCannotBrowseIsCountedNotNamed() throws Exception {
        Acl del = acl("del", "world", AclLevel.DELETE);
        Acl shut = acl("shut", "world", AclLevel.NONE);
        Document root = doc("Root", "r1", del, "carol");
        Document s11 = doc("S11", "r1", del, "carol");
        add(root.getGuid(), s11.getGuid());
        String s11b = newMinor(s11.getGuid());
        String asm = snapshot(root.getGuid(), "Secret Release");
        DMSSession sys = system();
        sys.setAcl((VersionableObject) sys.getObjectFromGuid(asm), AclService.findById(sys, shut.getId()));
        sys.commit();
        DMSSession alice = as(ALICE);
        VersionReferencedException e = assertThrows(VersionReferencedException.class, () -> delete(alice, s11b));
        assertFalse(e.getMessage().contains("Secret Release"), e.getMessage());
        assertEquals(1, e.getHiddenAssemblies());
        assertTrue(e.getMessage().contains("1 more you cannot see"));
    }

    @Test
    void afterTheAssemblyIsUnfrozenAndDeletedTheVersionDeletesNormally() throws Exception {
        Book b = book();
        String s11b = newMinor(b.s11);
        String asm = snapshot(b.book, "Release");
        DMSSession u = system();
        assertThrows(IllegalStateException.class, () -> delete(u, asm), "a frozen assembly is not deleted directly");
        u.rollback();
        DMSSession s = system();
        AssemblyService.unfreeze(s, (Assembly) s.getObjectFromGuid(asm));
        s.commit();
        DMSSession d = system();
        delete(d, asm);
        d.commit();
        assertNull(system().getObjectFromGuid(asm));
        DMSSession v = system();
        delete(v, s11b);
        v.commit();
        assertNull(system().getObjectFromGuid(s11b));
        assertEquals(b.s11, labelled(b.s11, "CURRENT"), "CURRENT went back to the first version");
    }

    @Test
    void aVersionThatIsTheFixedVersionOfARowCannotBeDeleted() throws Exception {
        String parent = newRoot("Parent");
        String child = newRoot("Child");
        String child2 = newMinor(child);
        Containment row = add(parent, child, com.hitorro.basedms.containment.Position.last(), "version", child);
        DMSSession s = system();
        VersionReferencedException e = assertThrows(VersionReferencedException.class, () -> delete(s, child));
        assertTrue(e.getMessage().contains(parent), e.getMessage());
        s.rollback();
        // the later version is not referenced
        DMSSession s2 = system();
        delete(s2, child2);
        s2.commit();
        assertNull(system().getObjectFromGuid(child2));
        // once the row is gone the first version can go too
        DMSSession s3 = system();
        com.hitorro.basedms.containment.ContainmentService.removeChild(s3, row);
        s3.commit();
        DMSSession s4 = system();
        delete(s4, child);
        s4.commit();
        assertNull(system().getObjectFromGuid(child));
    }

    @Test
    void deletingAParentVersionRemovesItsRowsAndLeavesTheOthers() throws Exception {
        Book b = book();
        String v2 = newMinor(b.book);
        assertEquals(2, rows(v2).size());
        DMSSession s = system();
        delete(s, v2);
        s.commit();
        assertEquals(2, rows(b.book).size(), "the first version keeps its structure");
        DMSSession r = system();
        assertEquals(2L, (long) r.createUnsecuredQuery("select count(c) from Containment c where c.parent.guid = :g", Long.class)
                .setParameter("g", b.book).uniqueResult());
    }

    @Test
    void anUnreferencedVersionDeletesAsBefore() throws Exception {
        String a = newRoot("A");
        String a2 = newMinor(a);
        DMSSession s = system();
        delete(s, a2);
        s.commit();
        assertNull(system().getObjectFromGuid(a2));
        assertEquals(a, labelled(a, VersionLabel.Current));
    }
}
