package com.hitorro.basedms.rendition;

import com.hitorro.base.objects.AclLevel;
import com.hitorro.base.objects.Content;
import com.hitorro.base.objects.Document;
import com.hitorro.basedms.exceptions.AccessDeniedException;
import com.hitorro.basedms.session.DMSSession;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** The content-id entry points behind GET /api/v1/contents/{id}/renditions/{format}. */
class RenditionByContentIdTest extends RenditionTestBase {
    private String docWithAcl(AclLevel level) {
        String g = storeDocx("byid");
        drainAll();
        DMSSession s = system();
        s.setAcl((Document) s.getObjectFromGuid(g), com.hitorro.basedms.security.AclService.findById(s, acl("byid", "world", level).getId()));
        s.commit();
        return g;
    }

    @Test
    void unseenFormatIsPendingThenReadyByContentId() {
        String g = docWithAcl(AclLevel.READ);
        long id = primaryIdOf(g);
        queued.clear();
        assertEquals(RenditionService.Status.PENDING, RenditionService.requestRenditionOfContent(as(CAROL), id, "txt", null).status());
        assertNull(RenditionService.openRenditionOfContent(as(CAROL), id, "txt", null), "not ready: the API answers 202");
        assertEquals(1, queued.size());
        drainAll();
        assertEquals(RenditionService.Status.READY, RenditionService.requestRenditionOfContent(as(CAROL), id, "txt", null).status());
        Content c = RenditionService.openRenditionOfContent(as(CAROL), id, "txt", null);
        assertNotNull(c, "ready: the API answers 200");
        assertEquals(id, c.getParentRendition().getId());
    }

    @Test
    void belowReadAndUnknownIdsAreRefusedTheSameWay() {
        String g = docWithAcl(AclLevel.BROWSE);
        long id = primaryIdOf(g);
        queued.clear();
        assertThrows(AccessDeniedException.class, () -> RenditionService.requestRenditionOfContent(as(CAROL), id, "txt", null));
        assertThrows(AccessDeniedException.class, () -> RenditionService.openRenditionOfContent(as(CAROL), id, "pdf", null));
        assertThrows(AccessDeniedException.class, () -> RenditionService.requestRenditionOfContent(as(CAROL), 987654321L, "txt", null));
        assertTrue(queued.isEmpty());
    }

    @Test
    void aRenditionIsNotAskedForRenditions() {
        String g = docWithAcl(AclLevel.READ);
        drainAll();
        Content pdf = renditionsOf(g).get("pdf");
        assertNotNull(pdf);
        long pdfId = pdf.getId();
        assertThrows(IllegalArgumentException.class, () -> RenditionService.requestRenditionOfContent(as(CAROL), pdfId, "txt", null));
    }
}
