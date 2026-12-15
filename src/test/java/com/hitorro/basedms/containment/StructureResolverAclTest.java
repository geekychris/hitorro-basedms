package com.hitorro.basedms.containment;

import com.hitorro.base.objects.Acl;
import com.hitorro.base.objects.AclLevel;
import com.hitorro.base.objects.Document;
import com.hitorro.base.objects.VersionableObject;
import com.hitorro.basedms.exceptions.AccessDeniedException;
import com.hitorro.basedms.session.DMSSession;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class StructureResolverAclTest extends ContainmentTestBase {

    private Document docAt(String title, AclLevel level) {
        Acl a = acl("lvl-" + level, "world", level);
        return doc(title, "r1", a, "carol");
    }

    /** Book (read) -> Open (read), Secret (none) -> Hidden section (read), Peek (browse). */
    private String[] tree() {
        Document book = docAt("Book", AclLevel.READ);
        Document open = docAt("Open Chapter", AclLevel.READ);
        Document secret = docAt("Secret Chapter Title", AclLevel.NONE);
        Document inner = docAt("Secret Section Title", AclLevel.READ);
        Document peek = docAt("Peek Chapter", AclLevel.BROWSE);
        add(book.getGuid(), open.getGuid());
        add(book.getGuid(), secret.getGuid());
        add(book.getGuid(), peek.getGuid());
        add(secret.getGuid(), inner.getGuid());
        add(open.getGuid(), inner.getGuid());
        return new String[]{book.getGuid(), open.getGuid(), secret.getGuid(), inner.getGuid(), peek.getGuid()};
    }

    /** Everything a node says, as one string. */
    private static String dump(Node n) {
        StringBuilder sb = new StringBuilder();
        for (Node x : n.flatten()) {
            sb.append(x.path()).append('|').append(x.containmentId()).append('|').append(x.orderNo()).append('|').append(x.state())
                    .append('|').append(x.version() == null ? null : x.version().getGuid()).append('|').append(x.childCanonicalGuid())
                    .append('|').append(x.nodeName()).append('|').append(x.reason()).append('|').append(x.contentAvailable()).append('\n');
        }
        return sb.toString();
    }

    @Test
    void aNodeBelowBrowseIsHiddenAtItsPositionAndTellsNothing() {
        String[] t = tree();
        DMSSession s = as(ALICE);
        Node r = StructureResolver.resolve(s, (VersionableObject) s.getObjectFromGuid(t[0]), null, 5);
        Node secret = nodeAt(r, "/2000");
        assertEquals(Node.State.HIDDEN, secret.state());
        assertEquals(2000, secret.orderNo());
        assertNotNull(secret.containmentId());
        assertNull(secret.version());
        assertNull(secret.childCanonicalGuid());
        assertNull(secret.nodeName());
        assertNull(secret.reason());
        assertTrue(secret.children().isEmpty(), "the sections of a hidden chapter are not listed");
        String all = dump(r);
        for (String leak : new String[]{"Secret Chapter Title", t[2]}) {
            assertFalse(all.contains(leak), leak);
        }
        assertFalse(r.flatten().stream().anyMatch(n -> n.path().startsWith("/2000/")));
        assertEquals(3, r.children().size());
        assertEquals("Book(Open Chapter(Secret Section Title),#,Peek Chapter)", shape(r));
    }

    @Test
    void browseGivesMetadataWithoutContentAndReadGivesContent() {
        String[] t = tree();
        DMSSession s = as(ALICE);
        Node r = StructureResolver.resolve(s, (VersionableObject) s.getObjectFromGuid(t[0]), null, 5);
        Node peek = nodeAt(r, "/3000");
        assertEquals(Node.State.RESOLVED, peek.state());
        assertNotNull(peek.version());
        assertFalse(peek.contentAvailable());
        assertTrue(nodeAt(r, "/1000").contentAvailable());
    }

    @Test
    void anUnresolvableLabelUnderATreeTheUserCannotBrowseIsHiddenNotUnresolved() {
        String[] t = tree();
        add(t[0], t[2], Position.last(), "label", "NOPE");   // again Secret, bound by a label it does not have
        DMSSession s = as(ALICE);
        Node r = StructureResolver.resolve(s, (VersionableObject) s.getObjectFromGuid(t[0]), null, 5);
        Node n = nodeAt(r, "/4000");
        assertEquals(Node.State.HIDDEN, n.state());
        assertNull(n.reason());
        assertFalse(dump(r).contains("NOPE"));
        // the same row in a tree the user can browse says what is wrong
        add(t[0], t[1], Position.last(), "label", "NOPE");
        Node r2 = StructureResolver.resolve(system2(), r(t[0]), null, 5);
        assertEquals(Node.State.UNRESOLVED, nodeAt(r2, "/5000").state());
        assertTrue(nodeAt(r2, "/5000").reason().contains("NOPE"));
    }

    private DMSSession system2() {
        return system();
    }

    private VersionableObject r(String guid) {
        return (VersionableObject) system().getObjectFromGuid(guid);
    }

    @Test
    void anAdministratorSeesTheWholeTree() {
        String[] t = tree();
        DMSSession s = as(ADMIN);
        Node r = StructureResolver.resolve(s, (VersionableObject) s.getObjectFromGuid(t[0]), null, 5);
        assertEquals("Book(Open Chapter(Secret Section Title),Secret Chapter Title(Secret Section Title),Peek Chapter)", shape(r));
    }

    @Test
    void theRootNeedsBrowse() {
        Document closed = docAt("Closed", AclLevel.NONE);
        DMSSession s = as(ALICE);
        assertThrows(AccessDeniedException.class, () -> StructureResolver.resolve(s, (VersionableObject) system().getObjectFromGuid(closed.getGuid()), null, 3));
    }
}
