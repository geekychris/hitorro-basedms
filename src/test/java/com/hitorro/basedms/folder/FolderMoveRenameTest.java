package com.hitorro.basedms.folder;

import com.hitorro.base.objects.Document;
import com.hitorro.base.objects.Folder;
import com.hitorro.basedms.session.DMSSession;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class FolderMoveRenameTest extends FolderTestBase {

    @AfterEach
    void noObserver() {
        FolderService.rewriteObserver = null;
    }

    private void assertTree(String path, String guid) {
        String[] st = stored(guid);
        assertEquals(path, st[0]);
        assertEquals(FolderService.hash(path), st[1]);
    }

    @Test
    void movingBWithItsChildrenRewritesEveryDescendant() {
        String b = mkdirs(p("/A/B"));
        String c = mkdirs(p("/A/B/C"));
        String d = mkdirs(p("/A/B/C/D"));
        String other = mkdirs(p("/Other"));
        DMSSession s = system();
        FolderService.move(s, s.getObjectFromGuid(b) instanceof Folder f ? f : null, (Folder) s.getObjectFromGuid(mkdirs(p("/A"))),
                (Folder) s.getObjectFromGuid(other));
        s.commit();
        assertTree(p("/Other/B"), b);
        assertTree(p("/Other/B/C"), c);
        assertTree(p("/Other/B/C/D"), d);
        Folder moved = (Folder) load(b);
        assertEquals(other, moved.getParentFolder().getGuid());
        assertEquals(other, moved.getOwningContainer().getGuid());
        assertNull(FolderService.resolvePath(system(), p("/A/B")));
        assertEquals(d, FolderService.resolvePath(system(), p("/Other/B/C/D")).getGuid());
    }

    @Test
    void movingIntoItselfOrBelowItselfIsRefused() {
        String a = mkdirs(p("/A"));
        mkdirs(p("/A/B/C"));
        DMSSession s = system();
        Folder fa = (Folder) s.getObjectFromGuid(a);
        assertThrows(IllegalArgumentException.class, () -> FolderService.move(s, fa, null, FolderService.resolvePath(s, p("/A/B/C"))));
        assertThrows(IllegalArgumentException.class, () -> FolderService.move(s, fa, null, fa));
    }

    @Test
    void aNameClashAtTheTargetIsRefusedAndNothingChanges() {
        String b1 = mkdirs(p("/A/B"));
        mkdirs(p("/T/B"));
        DMSSession s = system();
        assertThrows(IllegalArgumentException.class, () -> FolderService.move(s, (Folder) s.getObjectFromGuid(b1), null, FolderService.resolvePath(s, p("/T"))));
        s.rollback();
        assertTree(p("/A/B"), b1);
    }

    @Test
    void renameRewritesAllDescendantsInOneTransaction() {
        String a = mkdirs(p("/A"));
        String c = mkdirs(p("/A/B/C"));
        DMSSession s = system();
        FolderService.rename(s, (Folder) s.getObjectFromGuid(a), "Renamed");
        s.commit();
        assertTree(p("/Renamed"), a);
        assertTree(p("/Renamed/B/C"), c);
        assertEquals("Renamed", ((Folder) load(a)).getName());
        assertNull(FolderService.resolvePath(system(), p("/A/B")));
    }

    @Test
    void renameToACaseVariantOfItselfWorks() {
        String a = mkdirs(p("/Docs"));
        DMSSession s = system();
        FolderService.rename(s, (Folder) s.getObjectFromGuid(a), "DOCS");
        s.commit();
        assertTree(p("/DOCS"), a);
    }

    @Test
    void aFailureHalfWayLeavesEveryPathUnchanged() {
        String a = mkdirs(p("/A"));
        List<String> guids = new java.util.ArrayList<>();
        for (int i = 0; i < 5; i++) {
            guids.add(mkdirs(p("/A/B" + i + "/C")));
        }
        DMSSession s = system();
        FolderService.rewriteObserver = n -> {
            throw new IllegalStateException("boom after " + n);
        };
        assertThrows(IllegalStateException.class, () -> FolderService.rename(s, (Folder) s.getObjectFromGuid(a), "Other"));
        s.rollback();
        FolderService.rewriteObserver = null;
        assertTree(p("/A"), a);
        for (String g : guids) {
            String[] st = stored(g);
            assertTrue(st[0].startsWith(p("/A/")), st[0]);
            assertEquals(FolderService.hash(st[0]), st[1]);
        }
    }

    @Test
    void aTreeLargerThanOneBatchIsRewrittenCompletely() {
        String top = mkdirs(p("/Big"));
        // 2500 folders: 50 children with 49 grandchildren each, built in a few transactions
        DMSSession s = system();
        Folder big = (Folder) s.getObjectFromGuid(top);
        int n = 0;
        for (int i = 0; i < 50; i++) {
            Folder child = FolderService.createFolder(s, big, "c" + i);
            for (int j = 0; j < 49; j++) {
                FolderService.createFolder(s, child, "g" + j);
                n++;
            }
            n++;
            if (i % 10 == 9) {
                s.commit();
                s = system();
                big = (Folder) s.getObjectFromGuid(top);
            }
        }
        s.commit();
        assertEquals(2500, n);
        int[] batches = {0};
        FolderService.rewriteObserver = done -> batches[0]++;
        DMSSession r = system();
        FolderService.rename(r, (Folder) r.getObjectFromGuid(top), "Huge");
        r.commit();
        assertTrue(batches[0] >= 2, "the rewrite went on in chunks");
        DMSSession c = system();
        assertEquals(2501L, c.createUnsecuredQuery("select count(f) from Folder f where f.path like :p", Long.class)
                .setParameter("p", p("/Huge") + "%").uniqueResult());
        assertEquals(0L, c.createUnsecuredQuery("select count(f) from Folder f where f.path like :p", Long.class)
                .setParameter("p", p("/Big") + "%").uniqueResult());
        assertEquals(2501L, c.createUnsecuredQuery("select count(f) from Folder f where f.pathHash is not null and f.path like :p", Long.class)
                .setParameter("p", p("/Huge") + "%").uniqueResult());
        assertNotNull(FolderService.resolvePath(c, p("/Huge/c49/g48")));
    }

    @Test
    void anObjectMovesBetweenFolders() {
        mkdirs(p("/F1"));
        mkdirs(p("/F2"));
        String d = docIn(p("/F1"), "doc");
        DMSSession s = system();
        Document doc = (Document) s.getObjectFromGuid(d);
        FolderService.move(s, doc, FolderService.resolvePath(s, p("/F1")), FolderService.resolvePath(s, p("/F2")));
        s.commit();
        DMSSession r = system();
        Page<com.hitorro.base.objects.VersionableObject> f1 = FolderService.listChildren(r, FolderService.resolvePath(r, p("/F1")), 0, 10);
        Page<com.hitorro.base.objects.VersionableObject> f2 = FolderService.listChildren(r, FolderService.resolvePath(r, p("/F2")), 0, 10);
        assertEquals(List.of(), titles(f1));
        assertEquals(List.of("doc"), titles(f2));
    }
}
