package com.hitorro.basedms.folder;

import com.hitorro.base.objects.Acl;
import com.hitorro.base.objects.Document;
import com.hitorro.base.objects.Folder;
import com.hitorro.base.objects.SecurityTestSupport;
import com.hitorro.base.objects.VersionableObject;
import com.hitorro.basedms.acl.AclTestBase;
import com.hitorro.basedms.session.DMSSession;

import java.util.List;
import java.util.UUID;

/** Helpers for the folder tests: the tree is built by a system session, then read and changed as principals. */
public abstract class FolderTestBase extends AclTestBase {
    /** Fresh top-level name per test method, so tests do not see each other's folders in the shared database. */
    protected String root;

    @org.junit.jupiter.api.BeforeEach
    void newRoot_() {
        root = "T" + UUID.randomUUID().toString().substring(0, 8);
    }

    protected String p(String rest) {
        return "/" + root + rest;
    }

    protected String mkdirs(String path) {
        DMSSession s = system();
        Folder f = FolderService.mkdirs(s, path);
        s.commit();
        return f.getGuid();
    }

    protected Folder folderAt(DMSSession s, String path) {
        return FolderService.resolvePath(s, path);
    }

    /** {path, pathHash} of a folder as stored, read in a session that is closed again. */
    protected String[] stored(String guid) {
        DMSSession s = system();
        try {
            Folder f = (Folder) s.getObjectFromGuid(guid);
            return new String[]{f.getPath(), f.getPathHash()};
        } finally {
            s.rollbackAndClose();
        }
    }

    protected void setAcl(String guid, Acl acl) {
        DMSSession s = system();
        s.setAcl((VersionableObject) s.getObjectFromGuid(guid), com.hitorro.basedms.security.AclService.findById(s, acl.getId()));
        s.commit();
    }

    /** A document filed (primary) in a folder, made by the system. */
    protected String docIn(String folderPath, String title) {
        DMSSession s = system();
        Folder f = FolderService.resolvePath(s, folderPath);
        Document d = SecurityTestSupport.document(title);
        d.setOwningContainer(f);
        d.addContainer(f);
        s.persist(d);
        s.commit();
        return d.getGuid();
    }

    protected static List<String> titles(Page<VersionableObject> page) {
        return page.items().stream().map(v -> v instanceof Folder f ? "[" + f.getName() + "]" : ((Document) v).getTitle()).toList();
    }

    /** An ACL whose single entry carries extended permits. */
    protected Acl aclWithPermits(String name, String who, com.hitorro.base.objects.AclLevel level,
                                 com.hitorro.base.objects.ExtendedPermit... permits) {
        DMSSession s = system();
        String[] w = who.split(":", 2);
        Acl a = com.hitorro.basedms.security.AclService.create(s, name + "-" + UUID.randomUUID(), null, false,
                List.of(new com.hitorro.basedms.security.AclService.EntrySpec(com.hitorro.base.objects.AclEntry.AccessorType.of(w[0]),
                        w.length > 1 ? w[1] : null, level, permits.length == 0 ? java.util.EnumSet.noneOf(com.hitorro.base.objects.ExtendedPermit.class)
                        : java.util.EnumSet.copyOf(List.of(permits)))));
        s.commit();
        return a;
    }

    /** A document in a folder with an ACL. */
    protected String docIn(String folderPath, String title, Acl acl) {
        String g = docIn(folderPath, title);
        setAcl(g, acl);
        return g;
    }
}
