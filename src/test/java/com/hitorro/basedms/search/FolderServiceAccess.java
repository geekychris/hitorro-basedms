package com.hitorro.basedms.search;

import com.hitorro.base.objects.Folder;
import com.hitorro.basedms.folder.FolderService;
import com.hitorro.basedms.session.DMSSession;

final class FolderServiceAccess {
    private FolderServiceAccess() {
    }

    static Folder resolve(DMSSession s, String path) {
        return FolderService.resolvePath(s, path);
    }
}
