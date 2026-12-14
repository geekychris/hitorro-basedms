package com.hitorro.basedms.rendition;

import com.hitorro.base.objects.Content;
import com.hitorro.base.objects.Document;
import com.hitorro.base.objects.VersionableObject;
import com.hitorro.basedms.session.DMSSession;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class RenditionPolicyEndToEndTest extends RenditionTestBase {

    @Test
    void storingADocxWithTheDefaultPolicyMakesAPdfAndAThumbnailWithoutAnyClientCall() {
        String g = storeDocx("spec");
        // rows exist as soon as the commit is done, pending
        Map<String, Content> pending = renditionsOf(g);
        assertEquals(Set.of("pdf", "png_thumb/thumb_256"), pending.keySet());
        assertEquals(2, queued.size(), "docx to pdf once (shared), pdf to png once");
        drainAll();
        Map<String, Content> done = renditionsOf(g);
        Long primary = primaryIdOf(g);
        Content pdf = done.get("pdf");
        Content thumb = done.get("png_thumb/thumb_256");
        assertEquals(Content.RenditionReady, pdf.getRenditionStatus());
        assertEquals(Content.RenditionReady, thumb.getRenditionStatus());
        assertEquals(primary, pdf.getSourceContentId());
        assertEquals(pdf.getId(), thumb.getSourceContentId(), "the thumbnail is made from the pdf rendition");
        assertEquals("thumb_256", thumb.getPageModifier());
        assertNull(pdf.getRenditionError());
        assertTrue(fake.get("fake-pdf2img").argsSeen.get(0).contains("width=256"));
        assertTrue(fake.get("fake-pdf2img").argsSeen.get(0).contains("page=1"));
        assertEquals(1, fake.get("fake-lo").argsSeen.size(), "the shared conversion ran once");
    }

    @Test
    void aCheckInRegeneratesForTheNewVersionAndLeavesTheOldOnesAlone() throws Exception {
        String v1 = storeDocx("spec");
        drainAll();
        Map<String, Content> before = renditionsOf(v1);
        String v2 = checkinNewDocx(v1, "spec");
        assertEquals(2, queued.size(), "the new version's content gets its own renditions");
        drainAll();
        Map<String, Content> afterV1 = renditionsOf(v1);
        Map<String, Content> forV2 = renditionsOf(v2);
        assertEquals(Set.of("pdf", "png_thumb/thumb_256"), forV2.keySet());
        for (Content c : forV2.values()) {
            assertEquals(Content.RenditionReady, c.getRenditionStatus());
            assertFalse(before.values().stream().anyMatch(o -> o.getId().equals(c.getId())), "not copied forward");
        }
        assertEquals(before.keySet(), afterV1.keySet());
        for (String k : before.keySet()) {
            assertEquals(before.get(k).getId(), afterV1.get(k).getId());
            assertEquals(Content.RenditionReady, afterV1.get(k).getRenditionStatus());
        }
        assertNotEquals(primaryIdOf(v1), primaryIdOf(v2));
    }

    @Test
    void aRenditionInTheContentsOfAVersionIsNotCopiedToTheNextVersion() throws Exception {
        String g = storeDocx("copy");
        drainAll();
        DMSSession s = system();
        VersionableObject vo = (VersionableObject) s.getObjectFromGuid(g);
        Content primary = RenditionService.primaryContent(vo);
        Content rendition = primary.getRenditions().iterator().next();
        vo.getContents().add(rendition);   // as an older version of the code could have left it
        VersionableObject next = vo.createMinorVersion();
        assertTrue(next.getContents().contains(primary));
        assertFalse(next.getContents().contains(rendition));
        s.rollback();
    }

    @Test
    void aDocumentThatNoPolicyMatchesGetsNoRenditions() {
        DMSSession s = system();
        Content c = com.hitorro.base.objects.SecurityTestSupport.content("notes.pdf");
        c.setFormat(format("pdf"));
        s.persist(c);
        Document d = com.hitorro.base.objects.SecurityTestSupport.document("plain");
        d.getContents().add(c);
        s.persist(d);
        s.commit();
        assertTrue(renditionsOf(d.getGuid()).isEmpty());
        assertTrue(queued.isEmpty());
    }
}
