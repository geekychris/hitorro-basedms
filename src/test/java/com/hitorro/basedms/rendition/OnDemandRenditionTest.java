package com.hitorro.basedms.rendition;

import com.hitorro.base.objects.AclLevel;
import com.hitorro.base.objects.Content;
import com.hitorro.base.objects.Document;
import com.hitorro.base.objects.SecurityTestSupport;
import com.hitorro.basedms.exceptions.AccessDeniedException;
import com.hitorro.basedms.session.DMSSession;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class OnDemandRenditionTest extends RenditionTestBase {

    private String readableDocx() {
        // the object is readable by everyone; the default policy runs and is finished first
        String g = storeDocx("demand");
        drainAll();
        setAclOn(g);
        return g;
    }

    private void setAclOn(String g) {
        DMSSession s = system();
        s.setAcl((Document) s.getObjectFromGuid(g), com.hitorro.basedms.security.AclService.findById(s, acl("demand", "world", AclLevel.READ).getId()));
        s.commit();
    }

    @Test
    void anUnseenFormatIsPendingThenReadyAndTwoRequestsQueueOnce() {
        String g = readableDocx();
        queued.clear();
        RenditionService.Result first = RenditionService.requestRendition(as(CAROL), g, "txt", null);
        assertEquals(RenditionService.Status.PENDING, first.status(), "the HTTP layer answers 202");
        RenditionService.Result second = RenditionService.requestRendition(as(CAROL), g, "txt", null);
        assertEquals(RenditionService.Status.PENDING, second.status());
        assertEquals(1, queued.size(), "exactly one job although it was asked for twice (the pdf exists already)");
        drainAll();
        RenditionService.Result third = RenditionService.requestRendition(as(CAROL), g, "txt", null);
        assertEquals(RenditionService.Status.READY, third.status(), "the HTTP layer answers 200");
        Content c = RenditionService.openRendition(as(CAROL), g, "txt", null);
        assertNotNull(c);
        assertEquals("stored/" + c.getId(), c.getFileName());
        assertTrue(queued.isEmpty());
    }

    @Test
    void aFormatThatIsNotReadyYetOpensAsNull() {
        String g = readableDocx();
        RenditionService.requestRendition(as(CAROL), g, "txt", null);
        assertNull(RenditionService.openRendition(as(CAROL), g, "txt", null));
    }

    @Test
    void itNeedsReadOnTheObject() {
        String g = storeDocx("secret");
        drainAll();
        DMSSession s = system();
        s.setAcl((Document) s.getObjectFromGuid(g), com.hitorro.basedms.security.AclService.findById(s, acl("browse", "world", AclLevel.BROWSE).getId()));
        s.commit();
        queued.clear();
        assertThrows(AccessDeniedException.class, () -> RenditionService.requestRendition(as(CAROL), g, "txt", null));
        assertTrue(queued.isEmpty(), "nothing was queued for a principal that may not read");
    }

    @Test
    void anUnknownFormatIsRefused() {
        String g = readableDocx();
        assertThrows(IllegalArgumentException.class, () -> RenditionService.requestRendition(as(CAROL), g, "no-such-format", null));
    }

    @Test
    void aFailedRenditionIsQueuedAgainWhenAskedAgain() {
        String g = readableDocx();
        fake.get("fake-pdf2text").failWith = "ocr down";
        RenditionService.requestRendition(as(CAROL), g, "txt", null);
        RenditionService.Outcome o;
        var job = queued.get(0);
        do {
            o = RenditionService.execute(system(), job);
        } while (!o.done());
        queued.clear();
        fake.get("fake-pdf2text").failWith = null;
        RenditionService.Result again = RenditionService.requestRendition(as(CAROL), g, "txt", null);
        assertEquals(RenditionService.Status.PENDING, again.status());
        assertEquals(1, queued.size());
        drainAll();
        assertEquals(RenditionService.Status.READY, RenditionService.requestRendition(as(CAROL), g, "txt", null).status());
    }
}
