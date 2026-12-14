package com.hitorro.basedms.rendition;

import com.hitorro.base.objects.Content;
import com.hitorro.base.objects.ContentType;
import com.hitorro.base.objects.Format;
import com.hitorro.base.objects.RenditionDescriptor;
import com.hitorro.base.objects.SecurityTestSupport;
import com.hitorro.basedms.acl.AclTestBase;
import com.hitorro.basedms.cache.ContentTypeCache;
import com.hitorro.basedms.session.DMSSession;
import com.hitorro.basedms.transformer.ConvertionEdge;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

public class FormatSeederTest extends AclTestBase {
    static final String DOCX = "application/vnd.openxmlformats-officedocument.wordprocessingml.document";

    public static ConvertionEdge edge(String from, String to, String method) {
        ConvertionEdge e = new ConvertionEdge();
        e.setSourceMimeType(from);
        e.setTargetMimeType(to);
        e.setTransformerName(method);
        e.setTransformerMethod(method);
        return e;
    }

    private final List<ConvertionEdge> edges = List.of(edge(DOCX, "application/pdf", "libreoffice"),
            edge("application/pdf", "image/png", "pdftoimage"), edge("text/markdown", "text/html", "md2html"),
            edge("application/x-foo-bar", "application/pdf", "foo"));

    @Test
    void everyMimeTypeOfTheGraphHasAFormatAndThumbExists() {
        DMSSession s = system();
        FormatSeeder.seed(s, edges);
        s.commit();
        DMSSession r = system();
        for (String mime : FormatSeeder.mimeTypesOfGraph(edges)) {
            assertNotNull(FormatService.forMime(r, mime), mime);
        }
        assertEquals("docx", FormatService.forMime(r, DOCX).getName());
        assertEquals("foo_bar", FormatService.forMime(r, "application/x-foo-bar").getName());
        Format thumb = FormatService.find(r, "png_thumb");
        assertNotNull(thumb);
        assertEquals("image/png", thumb.getMimeType());
        assertEquals("png", FormatService.forMime(r, "image/png").getName(), "the plain format wins over the variant");
    }

    @Test
    void seedingTwiceCreatesNoDuplicates() {
        DMSSession s = system();
        FormatSeeder.seed(s, edges);
        s.commit();
        long before = system().createQuery("select count(f) from Format f", Long.class).uniqueResult();
        DMSSession again = system();
        assertEquals(0, FormatSeeder.seed(again, edges));
        again.commit();
        assertEquals(before, system().createQuery("select count(f) from Format f", Long.class).uniqueResult());
    }

    @Test
    void setFormatFillsTheContentTypeLiteralAndAContentTypeAloneResolvesItsFormat() {
        DMSSession s = system();
        FormatSeeder.seed(s, edges);
        s.commit();
        ContentType pdfType = new ContentType();
        pdfType.setMimeType("application/pdf");
        ContentTypeCache.getCache().register(pdfType);

        DMSSession r = system();
        Format pdf = FormatService.find(r, "pdf");
        Content withFormat = SecurityTestSupport.content("a.pdf");
        withFormat.setFormat(pdf);
        assertEquals(pdf.getName(), withFormat.getFormat().getName());
        assertEquals("application/pdf", withFormat.getContentType().getMimeType(), "contentTypeLiteral follows the format");

        Content onlyType = SecurityTestSupport.content("b.pdf");
        onlyType.setContentType(pdfType);
        assertNull(onlyType.getFormat());
        assertEquals("pdf", FormatService.resolve(r, onlyType).getName());
        assertEquals("pdf", onlyType.getFormat().getName());
    }

    @Test
    void aDescriptorWithTargetFormatModifierAndOptionsPersistsAndReloads() {
        DMSSession s = system();
        FormatSeeder.seed(s, edges);
        s.commit();
        DMSSession w = system();
        RenditionDescriptor d = new RenditionDescriptor("thumb", FormatService.find(w, "png_thumb"), "thumb_256");
        d.setOptions("{\"dpi\":72}");
        w.persist(d);
        w.commit();
        DMSSession r = system();
        RenditionDescriptor back = r.createQuery("from RenditionDescriptor x where x.name = 'thumb' order by x.id desc", RenditionDescriptor.class).setMaxResults(1).uniqueResult();
        assertEquals("png_thumb", back.getTargetFormat().getName());
        assertEquals("thumb_256", back.getModifier());
        assertEquals("{\"dpi\":72}", back.getOptions());
        assertEquals("png_thumb", back.getFormat(), "the legacy format string follows the target format");
    }

    @Test
    void aLegacyDescriptorWithWidthHeightAndFormatStringStillReads() {
        DMSSession w = system();
        RenditionDescriptor d = new RenditionDescriptor();
        d.setName("legacy-" + java.util.UUID.randomUUID());
        d.setWidth(128);
        d.setHeight(96);
        d.setFormat("jpg");
        w.persist(d);
        w.commit();
        DMSSession r = system();
        RenditionDescriptor back = r.createQuery("from RenditionDescriptor x where x.name = :n", RenditionDescriptor.class)
                .setParameter("n", d.getName()).uniqueResult();
        assertEquals(128, back.getWidth());
        assertEquals(96, back.getHeight());
        assertEquals("jpg", back.getFormat());
        assertNull(back.getTargetFormat());
        assertNull(back.getModifier());
    }
}
