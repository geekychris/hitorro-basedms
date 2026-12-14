package com.hitorro.basedms.folder;

import com.hitorro.base.objects.Container;
import com.hitorro.base.objects.Document;
import com.hitorro.base.objects.Folder;
import com.hitorro.base.objects.VersionableObject;
import com.hitorro.basedms.session.DMSSession;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class FolderMultiFilingTest extends FolderTestBase {

    private List<String> listing(String path) {
        DMSSession s = system();
        return titles(FolderService.listChildren(s, FolderService.resolvePath(s, path), 0, 50));
    }

    private String guidOfFolder(String path) {
        return FolderService.resolvePath(system(), path).getGuid();
    }

    @Test
    void anObjectLinkedIntoTwoFoldersShowsUpInBoth() {
        mkdirs(p("/F1"));
        mkdirs(p("/F2"));
        String d = docIn(p("/F1"), "both");
        DMSSession s = system();
        FolderService.link(s, (Document) s.getObjectFromGuid(d), FolderService.resolvePath(s, p("/F2")));
        s.commit();
        assertEquals(List.of("both"), listing(p("/F1")));
        assertEquals(List.of("both"), listing(p("/F2")));
        List<Container> where = FolderService.locations((Document) load(d));
        assertEquals(2, where.size());
        assertEquals(guidOfFolder(p("/F1")), where.get(0).getGuid(), "the primary folder comes first");
    }

    @Test
    void movingThePrimaryFolderKeepsTheOtherLink() {
        mkdirs(p("/F1"));
        mkdirs(p("/F2"));
        mkdirs(p("/F3"));
        String d = docIn(p("/F1"), "x");
        DMSSession s = system();
        Document doc = (Document) s.getObjectFromGuid(d);
        FolderService.link(s, doc, FolderService.resolvePath(s, p("/F2")));
        FolderService.move(s, doc, FolderService.resolvePath(s, p("/F1")), FolderService.resolvePath(s, p("/F3")));
        s.commit();
        VersionableObject v = load(d);
        assertEquals(guidOfFolder(p("/F3")), v.getOwningContainer().getGuid());
        assertEquals(List.of(), listing(p("/F1")));
        assertEquals(List.of("x"), listing(p("/F2")));
        assertEquals(List.of("x"), listing(p("/F3")));
    }

    @Test
    void unlinkRemovesOnlyThatLinkAndNotThePrimaryFolder() {
        mkdirs(p("/F1"));
        mkdirs(p("/F2"));
        String d = docIn(p("/F1"), "x");
        DMSSession s = system();
        Document doc = (Document) s.getObjectFromGuid(d);
        Folder f1 = FolderService.resolvePath(s, p("/F1"));
        Folder f2 = FolderService.resolvePath(s, p("/F2"));
        FolderService.link(s, doc, f2);
        s.commit();
        DMSSession s2 = system();
        Document again = (Document) s2.getObjectFromGuid(d);
        FolderService.unlink(s2, again, FolderService.resolvePath(s2, p("/F2")));
        s2.commit();
        assertEquals(List.of(), listing(p("/F2")));
        assertEquals(List.of("x"), listing(p("/F1")));
        DMSSession s3 = system();
        assertThrows(IllegalArgumentException.class, () -> FolderService.unlink(s3, (Document) s3.getObjectFromGuid(d), FolderService.resolvePath(s3, p("/F1"))));
    }

    @Test
    void aNewVersionKeepsBothLinks() throws Exception {
        mkdirs(p("/F1"));
        mkdirs(p("/F2"));
        String d = docIn(p("/F1"), "x");
        DMSSession s = system();
        FolderService.link(s, (Document) s.getObjectFromGuid(d), FolderService.resolvePath(s, p("/F2")));
        s.commit();
        String v2 = newMinor(d);
        VersionableObject v = load(v2);
        assertEquals(guidOfFolder(p("/F1")), v.getOwningContainer().getGuid());
        assertEquals(2, FolderService.locations(v).size());
        // the old version is no longer a head: the folders list the new one
        assertEquals(List.of("x"), listing(p("/F1")));
        assertEquals(List.of("x"), listing(p("/F2")));
    }

    @Test
    void aFolderCannotBeLinked() {
        mkdirs(p("/F1/Sub"));
        mkdirs(p("/F2"));
        DMSSession s = system();
        assertThrows(IllegalArgumentException.class, () -> FolderService.link(s, FolderService.resolvePath(s, p("/F1/Sub")), FolderService.resolvePath(s, p("/F2"))));
    }
}
