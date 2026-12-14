package com.hitorro.basedms.rendition;

import com.hitorro.base.objects.AclLevel;
import com.hitorro.base.objects.Content;
import com.hitorro.base.objects.Document;
import com.hitorro.base.objects.VersionableObject;
import com.hitorro.basedms.exceptions.AccessDeniedException;
import com.hitorro.basedms.session.DMSSession;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class RenditionAccessTest extends RenditionTestBase {

    private String docWith(String acl, String who, AclLevel level) {
        String g = storeDocx("acc");
        drainAll();
        DMSSession s = system();
        s.setAcl((Document) s.getObjectFromGuid(g), com.hitorro.basedms.security.AclService.findById(s, acl(acl, who, level).getId()));
        s.commit();
        return g;
    }

    private Content rendition(DMSSession s, String g) {
        VersionableObject vo = (VersionableObject) s.getObjectFromGuid(g);
        return RenditionService.primaryContent(vo).getRenditions().stream().filter(r -> "pdf".equals(r.getFormat().getName())).findFirst().orElseThrow();
    }

    @Test
    void aPrincipalBelowReadCannotReadAnyRenditionButOneWithReadCan() {
        String g = docWith("browse-only", "user:bob", AclLevel.BROWSE);
        DMSSession bob = as(BOB);
        VersionableObject vo = (VersionableObject) bob.getObjectFromGuid(g);
        assertFalse(bob.canReadContent(RenditionService.primaryContent(vo)));
        assertFalse(bob.canReadContent(rendition(bob, g)));
        assertThrows(AccessDeniedException.class, () -> RenditionService.openRendition(as(BOB), g, "pdf", null));
        String g2 = docWith("reader", "user:bob", AclLevel.READ);
        DMSSession bob2 = as(BOB);
        assertTrue(bob2.canReadContent(rendition(bob2, g2)));
        assertNotNull(RenditionService.openRendition(as(BOB), g2, "pdf", null));
    }

    @Test
    void theRenditionCheckEqualsThePrimaryContentCheckForEveryLevel() {
        for (AclLevel level : AclLevel.values()) {
            if (level == AclLevel.NONE) {
                continue;
            }
            String g = docWith("lvl-" + level, "user:bob", level);
            DMSSession bob = as(BOB);
            VersionableObject vo = (VersionableObject) bob.getObjectFromGuid(g);
            assertEquals(bob.canReadContent(RenditionService.primaryContent(vo)), bob.canReadContent(rendition(bob, g)), level.name());
            assertEquals(level.atLeast(AclLevel.READ), bob.canReadContent(rendition(bob, g)), level.name());
        }
    }

    @Test
    void anAdministratorAndAnObjectWithNoAccessBehaveLikeTheContent() {
        String g = docWith("nobody", "owner", AclLevel.DELETE);
        DMSSession admin = as(ADMIN);
        VersionableObject vo = (VersionableObject) admin.getObjectFromGuid(g);
        assertEquals(admin.canReadContent(RenditionService.primaryContent(vo)), admin.canReadContent(rendition(admin, g)));
        // carol cannot even see the object
        assertNull(as(CAROL).getObjectFromGuid(g));
    }
}
