package com.hitorro.basedms.folder;

import com.hitorro.base.objects.AclLevel;
import com.hitorro.base.objects.Folder;
import com.hitorro.basedms.session.DMSSession;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class FolderServicePathTest extends FolderTestBase {

    @Test
    void mkdirsCreatesTheChainWithPathsAndParents() {
        mkdirs(p("/A/B/C"));
        DMSSession s = system();
        Folder a = FolderService.resolvePath(s, p("/A"));
        Folder b = FolderService.resolvePath(s, p("/A/B"));
        Folder c = FolderService.resolvePath(s, p("/A/B/C"));
        assertEquals(p("/A"), a.getPath());
        assertEquals(p("/A/B"), b.getPath());
        assertEquals(p("/A/B/C"), c.getPath());
        assertNull(a.getParentFolder().getParentFolder());   // /root is a cabinet
        assertEquals(a.getId(), b.getParentFolder().getId());
        assertEquals(b.getId(), c.getParentFolder().getId());
        assertEquals(b.getId(), c.getOwningContainer().getId(), "for a folder the owning container is the parent");
        assertEquals("C", c.getName());
        assertEquals(64, c.getPathHash().length());
    }

    @Test
    void mkdirsAgainChangesNothingAndResolveIgnoresCase() {
        String first = mkdirs(p("/A/B/C"));
        String second = mkdirs(p("/A/B/C"));
        assertEquals(first, second);
        DMSSession s = system();
        assertEquals(first, FolderService.resolvePath(s, p("/a/b/c").toLowerCase()).getGuid());
        assertEquals(4L, s.createUnsecuredQuery("select count(f) from Folder f where f.path like :p", Long.class)
                .setParameter("p", p("%")).uniqueResult(), "the cabinet and three folders");
    }

    @Test
    void aMissingPathResolvesToNull() {
        mkdirs(p("/A"));
        assertNull(FolderService.resolvePath(system(), p("/A/nothing")));
        assertNull(FolderService.resolvePath(system(), "/" + root + "-missing"));
    }

    @Test
    void anInvisiblePathResolvesToNullAndCannotBeRecreated() {
        mkdirs(p("/Secret/Inner"));
        setAcl(mkdirs(p("/Secret")), acl("hidden", "owner", AclLevel.DELETE, "world", AclLevel.NONE));
        DMSSession carol = as(CAROL);
        assertNull(FolderService.resolvePath(carol, p("/Secret")));
        assertThrows(com.hitorro.basedms.exceptions.AccessDeniedException.class, () -> FolderService.mkdirs(carol, p("/Secret")));
    }

    @Test
    void paths_arePartsWithoutDotsAndAreNormalised() {
        assertEquals("/a/b", FolderService.normalize("a//b/"));
        assertThrows(IllegalArgumentException.class, () -> FolderService.normalize("/a/../b"));
        assertThrows(IllegalArgumentException.class, () -> FolderService.normalize("/"));
        assertThrows(IllegalArgumentException.class, () -> FolderService.normalize(null));
    }
}
