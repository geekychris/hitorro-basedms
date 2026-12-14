package com.hitorro.basedms.folder;

import com.hitorro.base.objects.Folder;
import com.hitorro.basedms.BaseUtil;
import com.hitorro.basedms.exceptions.AccessDeniedException;
import com.hitorro.basedms.session.DMSSession;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Import and post code (PostUtil, Post, PostFromUrlFetcherAppJob) creates its target path through
 * BaseUtil.getLeafFolder, and has always been allowed to make the first segment. That stays; the strict service and
 * the REST API need an administrator for a cabinet.
 */
class FolderLegacyCabinetTest extends FolderTestBase {
    @Test
    void getLeafFolderStillMakesTheTopLevelFolderForAnyone() {
        DMSSession s = as(BOB);
        Folder leaf = BaseUtil.getLeafFolder(p("/legacy/in/here"), true, s);
        assertNotNull(leaf);
        assertEquals(p("/legacy/in/here"), leaf.getPath());
        assertTrue(leaf.getParentFolder() != null);
    }

    @Test
    void theServiceItselfStillRefusesANonAdministratorACabinet() {
        DMSSession s = as(BOB);
        assertThrows(AccessDeniedException.class, () -> FolderService.mkdirs(s, p("/strict")));
        assertThrows(AccessDeniedException.class, () -> FolderService.createFolder(s, null, "strict-" + root));
    }
}
