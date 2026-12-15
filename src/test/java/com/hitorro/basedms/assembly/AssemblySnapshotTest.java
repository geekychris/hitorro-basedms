package com.hitorro.basedms.assembly;

import com.hitorro.base.objects.Acl;
import com.hitorro.base.objects.AclLevel;
import com.hitorro.base.objects.Assembly;
import com.hitorro.base.objects.AssemblyNode;
import com.hitorro.base.objects.AuditEvent;
import com.hitorro.base.objects.Document;
import com.hitorro.base.objects.Folder;
import com.hitorro.base.objects.VersionableObject;
import com.hitorro.basedms.containment.ContainmentTestBase;
import com.hitorro.basedms.containment.Node;
import com.hitorro.basedms.folder.FolderService;
import com.hitorro.basedms.security.AclService;
import com.hitorro.basedms.security.AuditService;
import com.hitorro.basedms.session.DMSSession;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;

class AssemblySnapshotTest extends ContainmentTestBase {

    @AfterEach
    void noHook() {
        AssemblyService.beforeNodePersist = null;
    }

    protected String snapshot(String rootGuid, String label) {
        DMSSession s = system();
        Assembly a = AssemblyService.snapshot(s, (VersionableObject) s.getObjectFromGuid(rootGuid), label, "Snap " + label, null);
        s.commit();
        return a.getGuid();
    }

    /** path=version pairs of an assembly in path order, read as the system. */
    protected List<String> content(String assemblyGuid) {
        DMSSession s = system();
        Assembly a = (Assembly) s.getObjectFromGuid(assemblyGuid);
        return AssemblyService.nodesOf(s, a).stream().sorted((x, y) -> x.getPath().compareTo(y.getPath()))
                .map(n -> n.getPath() + "=" + (n.getResolvedVersion() == null ? null : n.getResolvedVersion().getGuid()))
                .collect(Collectors.toList());
    }

    private void approveAll(Book b) {
        for (String g : List.of(b.ch1, b.ch2, b.s11, b.s12, b.s21, b.s22)) {
            label(g, "APPROVED");
        }
    }

    @Test
    void anApprovedSnapshotStaysIdenticalWhileTheChildrenMoveOn() throws Exception {
        Book b = book();
        approveAll(b);
        String a1 = snapshot(b.book, "APPROVED");
        List<String> first = content(a1);
        assertEquals(List.of("/1000=" + b.ch1, "/1000/1000=" + b.s11, "/1000/2000=" + b.s12, "/2000=" + b.ch2,
                "/2000/1000=" + b.s21, "/2000/2000=" + b.s22), first);
        // every child gets new versions, and the label moves
        String s11b = newMinor(b.s11);
        newMinor(b.ch1);
        newMinor(b.s22);
        label(s11b, "APPROVED");
        assertEquals(first, content(a1));
        String a2 = snapshot(b.book, "APPROVED");
        assertNotEquals(first, content(a2));
        assertEquals(s11b, content(a2).get(1).substring("/1000/1000=".length()));
        DMSSession s = system();
        AssemblyService.View v = AssemblyService.get(s, (Assembly) s.getObjectFromGuid(a1));
        assertEquals("Book(Ch1(S11,S12),Ch2(S21,S22))", shape(v.root()));
    }

    @Test
    void theWholeSnapshotIsOneTransaction() {
        Book b = book();
        DMSSession before = system();
        long assemblies = before.createUnsecuredQuery("select count(a) from Assembly a", Long.class).uniqueResult();
        long nodes = before.createUnsecuredQuery("select count(n) from AssemblyNode n", Long.class).uniqueResult();
        int[] seen = {0};
        AssemblyService.beforeNodePersist = n -> {
            if (++seen[0] == 6) {
                throw new IllegalStateException("injected failure on the last node");
            }
        };
        DMSSession s = system();
        assertThrows(IllegalStateException.class, () -> AssemblyService.snapshot(s, (VersionableObject) s.getObjectFromGuid(b.book), null, "x", null));
        s.rollback();
        DMSSession after = system();
        assertEquals(assemblies, (long) after.createUnsecuredQuery("select count(a) from Assembly a", Long.class).uniqueResult());
        assertEquals(nodes, (long) after.createUnsecuredQuery("select count(n) from AssemblyNode n", Long.class).uniqueResult());
    }

    @Test
    void unresolvedNodesRefuseTheSnapshotUnlessAllowed() {
        Book b = book();
        label(b.ch1, "REL");
        DMSSession s = system();
        VersionableObject root = (VersionableObject) s.getObjectFromGuid(b.book);
        IllegalStateException e = assertThrows(IllegalStateException.class, () -> AssemblyService.snapshot(s, root, "REL", "x", null));
        assertTrue(e.getMessage().contains("REL"), e.getMessage());
        s.rollback();
        DMSSession s2 = system();
        Assembly a = AssemblyService.snapshot(s2, (VersionableObject) s2.getObjectFromGuid(b.book), "REL", "partial", null, true);
        s2.commit();
        DMSSession r = system();
        List<AssemblyNode> nodes = AssemblyService.nodesOf(r, (Assembly) r.getObjectFromGuid(a.getGuid()));
        assertTrue(nodes.stream().anyMatch(n -> n.getUnresolvedReason() != null && n.getResolvedVersion() == null));
    }

    @Test
    void aUserWithoutBrowseOnANodeGetsACountAndNoTitle() {
        Acl open = acl("open", "world", AclLevel.READ);
        Acl shut = acl("shut", "world", AclLevel.NONE);
        Document root = doc("Root", "r1", open, "carol");
        Document ok = doc("Fine", "r1", open, "carol");
        Document secret = doc("Secret Plans", "r1", shut, "carol");
        add(root.getGuid(), ok.getGuid());
        add(root.getGuid(), secret.getGuid());
        DMSSession s = as(ALICE);
        AssemblyIncompleteException e = assertThrows(AssemblyIncompleteException.class,
                () -> AssemblyService.snapshot(s, (VersionableObject) s.getObjectFromGuid(root.getGuid()), null, "x", null));
        assertEquals(1, e.getNodes());
        assertFalse(e.getMessage().contains("Secret Plans"));
        assertFalse(e.getMessage().contains(secret.getGuid()));
    }

    @Test
    void anAssemblyHasAnAclAnOwnerAnAuditEventAndAFolder() {
        Acl open = acl("open", "world", AclLevel.READ);
        Acl relate = acl("relate", "world", AclLevel.RELATE);
        user("alice", "r1");
        Document root = doc("Root", "r1", open, "carol");
        Document child = doc("Child", "r1", open, "carol");
        add(root.getGuid(), child.getGuid());
        DMSSession sys = system();
        Folder f = FolderService.mkdirs(sys, "/asm-" + root.getGuid().substring(root.getGuid().length() - 8));
        sys.setAcl(f, AclService.findById(sys, relate.getId()));
        sys.commit();
        DMSSession s = as(ALICE);
        Folder folder = (Folder) s.getObjectFromGuid(f.getGuid());
        Assembly a = AssemblyService.snapshot(s, (VersionableObject) s.getObjectFromGuid(root.getGuid()), null, "Release 1", folder);
        s.commit();
        DMSSession r = system();
        Assembly got = (Assembly) r.getObjectFromGuid(a.getGuid());
        assertNotNull(got.getAcl());
        assertNotNull(got.getOwner());
        assertEquals("alice", got.getOwner().getName());
        assertEquals(f.getGuid(), got.getOwningContainer().getGuid());
        assertTrue(got.isFrozen());
        assertEquals("alice", got.getCreatedBy());
        assertNotNull(got.getCreatedAt());
        assertTrue(AuditService.list(r, got.getGuid()).stream().anyMatch(e -> e.getAction().equals(AuditEvent.AssemblySnapshot)));
    }

    @Test
    void aReaderWithLessAccessSeesHiddenNodesWithoutTitles() {
        Acl open = acl("open", "world", AclLevel.READ);
        Acl shut = acl("shut", "world", AclLevel.NONE);
        Document root = doc("Root", "r1", open, "carol");
        Document ok = doc("Fine", "r1", open, "carol");
        Document secret = doc("Secret Plans", "r1", shut, "carol");
        add(root.getGuid(), ok.getGuid());
        add(root.getGuid(), secret.getGuid());
        String a = snapshot(root.getGuid(), null);
        DMSSession sys = system();
        sys.setAcl((VersionableObject) sys.getObjectFromGuid(a), AclService.findById(sys, open.getId()));
        sys.commit();
        DMSSession s = as(ALICE);
        AssemblyService.View v = AssemblyService.get(s, (Assembly) s.getObjectFromGuid(a));
        assertEquals("Root(Fine,#)", shape(v.root()));
        Node hidden = nodeAt(v.root(), "/2000");
        assertNull(hidden.version());
        assertNull(hidden.childCanonicalGuid());
        assertFalse(v.root().flatten().stream().map(n -> String.valueOf(n.version())).collect(Collectors.joining()).contains("Secret"));
    }

    @Test
    void aFrozenAssemblyCannotBeVersioned() {
        Book b = book();
        String a = snapshot(b.book, null);
        DMSSession s = system();
        Assembly asm = (Assembly) s.getObjectFromGuid(a);
        assertThrows(com.hitorro.basedms.SystemVersionException.class, asm::createMinorVersion);
        assertThrows(com.hitorro.basedms.SystemVersionException.class, asm::createMajorVersion);
        List<String> paths = new ArrayList<>();
        AssemblyService.nodesOf(s, asm).forEach(n -> paths.add(n.getPath()));
        assertEquals(6, paths.size());
    }
}
