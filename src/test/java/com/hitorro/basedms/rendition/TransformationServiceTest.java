package com.hitorro.basedms.rendition;

import com.hitorro.base.objects.AclLevel;
import com.hitorro.base.objects.Document;
import com.hitorro.basedms.exceptions.AccessDeniedException;
import com.hitorro.basedms.session.DMSSession;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** The targets come from the edges and from which converters are installed: nothing is listed by format. */
class TransformationServiceTest extends RenditionTestBase {
    private List<String> targets(String format) {
        List<TransformationService.Transformation> l = TransformationService.forFormat(system(), format);
        assertNotNull(l);
        return l.stream().map(TransformationService.Transformation::targetFormat).toList();
    }

    @Test
    void targetsAreDerivedFromTheEdgesIncludingChains() {
        assertEquals(List.of("pdf", "png", "txt"), targets("docx"));
        assertEquals(List.of("png", "txt"), targets("pdf"));
        assertEquals(List.of(), targets("png"));
        TransformationService.Transformation pdf = TransformationService.forFormat(system(), "docx").get(0);
        assertEquals("pdf", pdf.targetFormat());
        assertFalse(pdf.viaChain());
        TransformationService.Transformation png = TransformationService.forFormat(system(), "docx").stream().filter(t -> t.targetFormat().equals("png")).findFirst().orElseThrow();
        assertTrue(png.viaChain());
    }

    @Test
    void modifiersOnlyForImageTargets() {
        TransformationService.Transformation png = TransformationService.forFormat(system(), "pdf").stream().filter(t -> t.targetFormat().equals("png")).findFirst().orElseThrow();
        assertTrue(png.modifiers().contains(TransformationService.ThumbModifier));
        assertTrue(png.modifiers().contains(TransformationService.PageModifier));
        TransformationService.Transformation txt = TransformationService.forFormat(system(), "pdf").stream().filter(t -> t.targetFormat().equals("txt")).findFirst().orElseThrow();
        assertTrue(txt.modifiers().isEmpty());
    }

    @Test
    void anUnavailableConverterRemovesWhatOnlyItReaches() {
        fake.get("fake-pdf2img").available = false;
        assertEquals(List.of("pdf", "txt"), targets("docx"));
        fake.get("fake-lo").available = false;
        assertEquals(List.of(), targets("docx"));
    }

    @Test
    void aRemovedEdgeRemovesTheTarget() {
        var g = graph().subList(0, 2);
        RenditionService.edges = () -> g;
        assertEquals(List.of("pdf", "png"), targets("docx"));
    }

    @Test
    void anUnknownFormatIsNull() {
        assertNull(TransformationService.forFormat(system(), "nonesuch"));
    }

    @Test
    void forContentUsesTheContentsFormatAndNeedsRead() {
        String g = storeDocx("tf");
        DMSSession s = system();
        s.setAcl((Document) s.getObjectFromGuid(g), com.hitorro.basedms.security.AclService.findById(s, acl("tf", "world", AclLevel.READ).getId()));
        s.commit();
        long id = primaryIdOf(g);
        assertEquals(targets("docx"), TransformationService.forContent(as(CAROL), id).stream().map(TransformationService.Transformation::targetFormat).toList());
        String hidden = storeDocx("tf2");
        DMSSession s2 = system();
        s2.setAcl((Document) s2.getObjectFromGuid(hidden), com.hitorro.basedms.security.AclService.findById(s2, acl("tf2", "world", AclLevel.BROWSE).getId()));
        s2.commit();
        assertThrows(AccessDeniedException.class, () -> TransformationService.forContent(as(CAROL), primaryIdOf(hidden)));
    }
}
