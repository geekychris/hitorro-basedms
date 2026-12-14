package com.hitorro.basedms.folder;

import com.hitorro.base.objects.Folder;
import com.hitorro.basedms.session.DMSSession;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class FolderUniqueNameTest extends FolderTestBase {

    @Test
    void twoSiblingsWithTheSameNameAreRejectedAlsoByCase() {
        mkdirs(p("/A/B"));
        DMSSession s = system();
        Folder a = FolderService.resolvePath(s, p("/A"));
        assertThrows(IllegalArgumentException.class, () -> FolderService.createFolder(s, a, "B"));
        assertThrows(IllegalArgumentException.class, () -> FolderService.createFolder(s, a, "b"));
    }

    @Test
    void twoCabinetsWithTheSameNameAreRejected() {
        mkdirs("/" + root);
        DMSSession s = system();
        assertThrows(IllegalArgumentException.class, () -> FolderService.createFolder(s, null, root));
        assertThrows(IllegalArgumentException.class, () -> FolderService.createFolder(s, null, root.toLowerCase()));
    }

    @Test
    void theDatabaseRefusesADuplicateEvenWhenTheServiceIsBypassed() {
        mkdirs(p("/A"));
        DMSSession s = system();
        Folder dup = new Folder();
        dup.initIdentityIfMissing();
        dup.setName("A");
        dup.setPath(p("/A"));
        dup.setPathHash(FolderService.hash(p("/A")));
        assertThrows(RuntimeException.class, () -> {
            s.persist(dup);
            s.commit();
        });
    }

    @Test
    void theSameNameUnderDifferentParentsIsFine() {
        mkdirs(p("/A/X"));
        mkdirs(p("/B/X"));
        assertNotEquals(mkdirs(p("/A/X")), mkdirs(p("/B/X")));
    }

    @Test
    void badNamesAreRejected() {
        mkdirs(p("/A"));
        DMSSession s = system();
        Folder a = FolderService.resolvePath(s, p("/A"));
        for (String bad : new String[]{"", " ", "a/b", "..", ".", " lead", "x".repeat(256), "tab\there"}) {
            assertThrows(IllegalArgumentException.class, () -> FolderService.createFolder(s, a, bad), "[" + bad + "]");
        }
        assertDoesNotThrow(() -> FolderService.createFolder(s, a, "x".repeat(255)));
    }

    @Test
    void aSupersededVersionRowDoesNotClashWithTheLiveRow() throws Exception {
        String g = mkdirs(p("/A"));
        DMSSession s = system();
        Folder old = (Folder) s.getObjectFromGuid(g);
        Folder next = (Folder) old.createMinorVersion();
        next.setGuid(com.hitorro.base.objects.SecurityTestSupport.typeCode(Folder.class) + ":" + java.util.UUID.randomUUID());
        assertNull(next.getPathHash(), "a copy does not carry the hash");
        FolderService.supersede(s, old, next);
        s.commit();
        DMSSession r = system();
        assertEquals(next.getGuid(), FolderService.resolvePath(r, p("/A")).getGuid(), "only the live version resolves");
    }
}
