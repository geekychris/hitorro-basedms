package com.hitorro.basedms.commands;

import com.hitorro.base.objects.Content;
import com.hitorro.base.objects.ContentType;
import com.hitorro.base.objects.SecurityTestSupport;
import com.hitorro.basedms.acl.AclTestBase;
import com.hitorro.basedms.cache.ContentTypeCache;
import com.hitorro.basedms.session.DMSSession;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class FormatBackfillCommandTest extends AclTestBase {
    @Test
    void aContentWithOnlyAContentTypeGetsItsFormatAndASecondRunChangesNothing() {
        ContentType pdf = new ContentType();
        pdf.setMimeType("application/pdf");
        pdf.setGuid(SecurityTestSupport.typeCode(ContentType.class) + ":" + java.util.UUID.randomUUID());
        ContentTypeCache.getCache().register(pdf);
        ContentType odd = new ContentType();
        odd.setMimeType("application/x-no-format-" + System.nanoTime());
        odd.setGuid(SecurityTestSupport.typeCode(ContentType.class) + ":" + java.util.UUID.randomUUID());
        ContentTypeCache.getCache().register(odd);

        DMSSession s = system();
        com.hitorro.basedms.rendition.FormatSeeder.seed(s, java.util.List.of(
                com.hitorro.basedms.rendition.FormatSeederTest.edge("application/pdf", "image/png", "x")));
        s.commit();
        DMSSession w = system();
        w.persist(pdf);   // the backfill reads the ContentType table
        w.persist(odd);
        Content withFormat = SecurityTestSupport.content("a.pdf");
        withFormat.setContentType(pdf);
        Content without = SecurityTestSupport.content("b.bin");
        without.setContentType(odd);
        w.persist(withFormat);
        w.persist(without);
        w.commit();
        Long a = withFormat.getId();
        Long b = without.getId();

        int[] first = FormatBackfillCommand.backfill();
        assertTrue(first[0] >= 1, "the pdf content got a format");
        DMSSession r = system();
        assertEquals("pdf", ((Content) r.getSingleObjectById(Content.class, a)).getFormat().getName());
        assertNull(((Content) r.getSingleObjectById(Content.class, b)).getFormat(), "a MIME type without a format is left alone");
        assertTrue(first[1] >= 1);
        int[] second = FormatBackfillCommand.backfill();
        assertEquals(0, second[0], "nothing left to do");
    }
}
