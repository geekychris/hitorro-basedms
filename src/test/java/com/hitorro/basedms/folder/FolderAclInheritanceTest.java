package com.hitorro.basedms.folder;

import com.hitorro.base.objects.Acl;
import com.hitorro.base.objects.AclLevel;
import com.hitorro.base.objects.Document;
import com.hitorro.base.objects.Folder;
import com.hitorro.base.objects.SecurityTestSupport;
import com.hitorro.basedms.session.DMSSession;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class FolderAclInheritanceTest extends FolderTestBase {

    private Long aclId(String guid) {
        Acl a = load(guid).getAcl();
        return a == null ? null : a.getId();
    }

    private Document create(DMSSession s, String folderPath) {
        Document d = SecurityTestSupport.document("inherit");
        Folder f = FolderService.resolvePath(s, folderPath);
        d.setOwningContainer(f);
        d.addContainer(f);
        s.persist(d);
        s.commit();
        return d;
    }

    @Test
    void aNewObjectTakesTheAclOfItsFolder() {
        Acl a = acl("folder-acl", "world", AclLevel.RELATE);
        setAcl(mkdirs(p("/F")), a);
        Document d = create(as(ALICE), p("/F"));
        assertEquals(a.getId(), aclId(d.getGuid()));
    }

    @Test
    void aFolderWithoutAnAclTakesTheNearestAncestorsAndPassesItOn() {
        Acl a = acl("ancestor", "world", AclLevel.RELATE);
        mkdirs(p("/A/B/C"));   // created by the system with security off: no ACL of its own
        setAcl(FolderService.resolvePath(system(), p("/A")).getGuid(), a);
        // the folders B and C have no ACL; a new object in C gets A's
        assertNull(aclId(FolderService.resolvePath(system(), p("/A/B/C")).getGuid()));
        Document d = create(as(ALICE), p("/A/B/C"));
        assertEquals(a.getId(), aclId(d.getGuid()));
        // and a folder made by a principal in C gets it too
        DMSSession s = as(ALICE);
        Folder kid = FolderService.createFolder(s, FolderService.resolvePath(s, p("/A/B/C")), "kid");
        s.commit();
        assertEquals(a.getId(), aclId(kid.getGuid()));
    }

    @Test
    void movingDoesNotChangeTheObjectsAcl() {
        Acl a = acl("from", "world", AclLevel.RELATE);
        Acl b = acl("to", "world", AclLevel.RELATE);
        setAcl(mkdirs(p("/From")), a);
        setAcl(mkdirs(p("/To")), b);
        Document d = create(as(ALICE), p("/From"));
        DMSSession sys = system();
        FolderService.move(sys, (Document) sys.getObjectFromGuid(d.getGuid()), FolderService.resolvePath(sys, p("/From")), FolderService.resolvePath(sys, p("/To")));
        sys.commit();
        assertEquals(a.getId(), aclId(d.getGuid()));
    }
}
