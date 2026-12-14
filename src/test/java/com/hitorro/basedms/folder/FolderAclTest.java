package com.hitorro.basedms.folder;

import com.hitorro.base.objects.Acl;
import com.hitorro.base.objects.AclLevel;
import com.hitorro.base.objects.Document;
import com.hitorro.base.objects.ExtendedPermit;
import com.hitorro.base.objects.Folder;
import com.hitorro.base.objects.VersionableObject;
import com.hitorro.basedms.exceptions.AccessDeniedException;
import com.hitorro.basedms.session.DMSSession;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class FolderAclTest extends FolderTestBase {

    private String openFolder(String path, AclLevel level) {
        String g = mkdirs(path);
        setAcl(g, acl("folder", "world", level));
        return g;
    }

    @Test
    void listingNeverReturnsOrCountsObjectsBelowBrowse() {
        openFolder(p("/L"), AclLevel.BROWSE);
        Acl visible = acl("visible", "world", AclLevel.BROWSE);
        Acl hidden = acl("hidden", "owner", AclLevel.DELETE, "world", AclLevel.NONE);
        docIn(p("/L"), "v1", visible);
        docIn(p("/L"), "v2", visible);
        docIn(p("/L"), "h1", hidden);
        docIn(p("/L"), "h2", hidden);
        for (var who : List.of(BOB, CAROL)) {
            DMSSession s = as(who);
            Page<VersionableObject> page = FolderService.listChildren(s, FolderService.resolvePath(s, p("/L")), 0, 10);
            assertEquals(2, page.items().size(), who.userName());
            assertEquals(2L, page.total(), who.userName() + ": the total does not count what is hidden");
            assertTrue(titles(page).stream().allMatch(t -> t.startsWith("v")));
        }
        DMSSession sys = system();
        assertEquals(4L, FolderService.listChildren(sys, FolderService.resolvePath(sys, p("/L")), 0, 10).total());
    }

    @Test
    void foldersComeFirstAndPagingCrossesTheBoundary() {
        openFolder(p("/P"), AclLevel.BROWSE);
        Acl visible = acl("visible", "world", AclLevel.BROWSE);
        for (String n : List.of("sub-c", "sub-a", "sub-b")) {
            setAcl(mkdirs(p("/P/" + n)), visible);
        }
        for (int i = 0; i < 4; i++) {
            docIn(p("/P"), "doc" + i, visible);
        }
        DMSSession s = as(CAROL);
        Folder f = FolderService.resolvePath(s, p("/P"));
        List<String> all = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (int page = 0; page < 4; page++) {
            Page<VersionableObject> pg = FolderService.listChildren(s, f, page, 2);
            assertEquals(7L, pg.total());
            assertEquals(page < 3 ? 2 : 1, pg.items().size(), "page " + page);
            all.addAll(titles(pg));
        }
        assertEquals(List.of("[sub-a]", "[sub-b]", "[sub-c]"), all.subList(0, 3), "folders first, by name");
        seen.addAll(all);
        assertEquals(7, seen.size(), "no row twice across pages");
        assertTrue(all.subList(3, 7).stream().allMatch(t -> t.startsWith("doc")));
        assertEquals(List.of(), titles(FolderService.listChildren(s, f, 4, 2)));
    }

    @Test
    void movingNeedsChangeLocationOnTheObjectAndRelateOnTheTarget() {
        openFolder(p("/From"), AclLevel.RELATE);
        String target = openFolder(p("/To"), AclLevel.RELATE);
        String noRelate = openFolder(p("/ReadOnly"), AclLevel.READ);
        Acl plain = acl("plain", "user:alice", AclLevel.WRITE);
        Acl mover = aclWithPermits("mover", "user:alice", AclLevel.WRITE, ExtendedPermit.CHANGE_LOCATION);
        String d1 = docIn(p("/From"), "plain", plain);
        String d2 = docIn(p("/From"), "mover", mover);
        DMSSession s = as(ALICE);
        Folder from = FolderService.resolvePath(s, p("/From"));
        Folder to = FolderService.resolvePath(s, p("/To"));
        assertThrows(AccessDeniedException.class, () -> FolderService.move(s, (Document) s.getObjectFromGuid(d1), from, to));
        assertThrows(AccessDeniedException.class, () -> FolderService.move(s, (Document) s.getObjectFromGuid(d2), from,
                FolderService.resolvePath(s, p("/ReadOnly"))), "no RELATE on the target");
        FolderService.move(s, (Document) s.getObjectFromGuid(d2), from, to);
        s.commit();
        assertEquals(target, load(d2).getOwningContainer().getGuid());
        assertNotEquals(target, load(d1).getOwningContainer().getGuid());
        assertNotNull(noRelate);
    }

    @Test
    void linkAndUnlinkNeedRelateOnTheFolder() {
        openFolder(p("/Home"), AclLevel.RELATE);
        openFolder(p("/Rel"), AclLevel.RELATE);
        openFolder(p("/Rd"), AclLevel.READ);
        String d = docIn(p("/Home"), "d", acl("d", "world", AclLevel.READ));
        DMSSession s = as(ALICE);
        Document doc = (Document) s.getObjectFromGuid(d);
        assertThrows(AccessDeniedException.class, () -> FolderService.link(s, doc, FolderService.resolvePath(s, p("/Rd"))));
        FolderService.link(s, doc, FolderService.resolvePath(s, p("/Rel")));
        s.commit();
        DMSSession s2 = as(ALICE);
        Document again = (Document) s2.getObjectFromGuid(d);
        assertThrows(AccessDeniedException.class, () -> FolderService.unlink(s2, again, FolderService.resolvePath(s2, p("/Rd"))));
        FolderService.unlink(s2, again, FolderService.resolvePath(s2, p("/Rel")));
        s2.commit();
        assertEquals(1, FolderService.locations((Document) load(d)).size());
    }

    @Test
    void mkdirsOfAnInvisiblePathAnswersLikeANameClash() {
        openFolder(p("/Hidden"), AclLevel.BROWSE);
        setAcl(FolderService.resolvePath(system(), p("/Hidden")).getGuid(), acl("hid", "world", AclLevel.NONE));
        DMSSession alice = as(ALICE);
        assertThrows(FolderService.NameTakenException.class, () -> FolderService.mkdirs(alice, p("/Hidden/sub")));
    }

    @Test
    void onlyAdministratorsCreateCabinets() {
        DMSSession alice = as(ALICE);
        assertThrows(AccessDeniedException.class, () -> FolderService.createFolder(alice, null, root));
        assertThrows(AccessDeniedException.class, () -> FolderService.mkdirs(alice, p("/X")));
        DMSSession admin = as(ADMIN);
        Folder f = FolderService.createFolder(admin, null, root);
        assertTrue(f.isCabinet());
        admin.commit();
    }

    @Test
    void creatingASubfolderNeedsRelateOnTheParent() {
        openFolder(p("/Rel"), AclLevel.RELATE);
        openFolder(p("/Rd"), AclLevel.READ);
        DMSSession s = as(ALICE);
        assertDoesNotThrow(() -> FolderService.createFolder(s, FolderService.resolvePath(s, p("/Rel")), "kid"));
        assertThrows(AccessDeniedException.class, () -> FolderService.createFolder(s, FolderService.resolvePath(s, p("/Rd")), "kid"));
    }
}
