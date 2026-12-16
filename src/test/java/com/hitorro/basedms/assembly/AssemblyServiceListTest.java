package com.hitorro.basedms.assembly;

import com.hitorro.base.objects.Acl;
import com.hitorro.base.objects.AclLevel;
import com.hitorro.base.objects.Assembly;
import com.hitorro.base.objects.Document;
import com.hitorro.base.objects.VersionableObject;
import com.hitorro.basedms.containment.ContainmentTestBase;
import com.hitorro.basedms.exceptions.AccessDeniedException;
import com.hitorro.basedms.security.AclService;
import com.hitorro.basedms.session.DMSSession;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class AssemblyServiceListTest extends ContainmentTestBase {
    private String snapshot(String rootGuid, String name) {
        DMSSession s = system();
        Assembly a = AssemblyService.snapshot(s, (VersionableObject) s.getObjectFromGuid(rootGuid), null, name, null);
        s.commit();
        return a.getGuid();
    }

    private List<String> names(DMSSession s, String rootGuid) {
        return AssemblyService.listForRoot(s, (VersionableObject) s.getObjectFromGuid(rootGuid)).stream().map(Assembly::getName).toList();
    }

    @Test
    void listsTheAssembliesOfTheRootNewestFirstAndNoOthers() {
        Book b = book();
        snapshot(b.book, "first");
        snapshot(b.book, "second");
        snapshot(b.ch1, "other tree");
        DMSSession s = system();
        assertEquals(List.of("second", "first"), names(s, b.book));
        assertEquals(List.of("other tree"), names(s, b.ch1));
        assertEquals(List.of(), names(s, b.ch2));
    }

    @Test
    void anAssemblyTheCallerCannotBrowseIsLeftOut() {
        Acl open = acl("open", "world", AclLevel.READ);
        Acl shut = acl("shut", "world", AclLevel.NONE);
        Document root = doc("Root", "r1", open, "carol");
        Document ok = doc("Fine", "r1", open, "carol");
        add(root.getGuid(), ok.getGuid());
        String visible = snapshot(root.getGuid(), "visible");
        String hidden = snapshot(root.getGuid(), "hidden");
        DMSSession sys = system();
        sys.setAcl((VersionableObject) sys.getObjectFromGuid(hidden), AclService.findById(sys, shut.getId()));
        sys.setAcl((VersionableObject) sys.getObjectFromGuid(visible), AclService.findById(sys, open.getId()));
        sys.commit();
        assertEquals(List.of("visible"), names(as(ALICE), root.getGuid()));
    }

    @Test
    void aRootTheCallerCannotBrowseIsRefused() {
        Acl shut = acl("shut", "world", AclLevel.NONE);
        Document root = doc("Root", "r1", shut, "carol");
        DMSSession s = as(ALICE);
        VersionableObject loaded = (VersionableObject) system().getObjectFromGuid(root.getGuid());
        assertThrows(AccessDeniedException.class, () -> AssemblyService.listForRoot(s, loaded));
    }
}
