package com.hitorro.basedms.rendition;

import com.hitorro.base.objects.Content;
import com.hitorro.base.objects.Document;
import com.hitorro.base.objects.SecurityTestSupport;
import com.hitorro.basedms.session.DMSSession;
import org.junit.jupiter.api.Test;

import com.hitorro.base.objects.ContentType;
import com.hitorro.basedms.session.DMSSessionFactory;
import org.junit.jupiter.api.BeforeAll;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/** HITORRO-97: a freshly uploaded file's primary rendition must list its format without another rendition being attached first. */
class PrimaryFormatAfterUploadTest extends RenditionTestBase {
    /** Seed one content type so the content-type cache does not go looking for data/mimetype.txt. */
    @BeforeAll
    static void seedMimeTypes() {
        var session = DMSSessionFactory.getFactory().getSession();
        try {
            if (session.getTableRowCount(ContentType.class.getCanonicalName()) == 0) {
                ContentType ct = new ContentType();
                ct.setMimeType("text/plain");
                ct.setGuid(SecurityTestSupport.typeCode(ContentType.class) + ":" + java.util.UUID.randomUUID());
                session.persist(ct);
                session.commit();
            }
        } finally {
            DMSSessionFactory.closeSession(session);
        }
    }

    @Test
    void primaryRenditionListsItsFormatStraightAfterUpload() {
        DMSSession s = system();
        // an upload as the REST layer stores it: a content with a file name and no format set
        Content c = SecurityTestSupport.content("notes.txt");
        s.persist(c);
        Document d = SecurityTestSupport.document("upload-format");
        d.getContents().add(c);
        s.persist(d);
        s.commit();
        long id = c.getId();

        List<RenditionService.RenditionInfo> l = RenditionService.listRenditions(system(), id);
        RenditionService.RenditionInfo primary = l.get(0);
        assertEquals(true, primary.primary());
        assertNotNull(primary.format(), "the primary's format must be recorded at upload (from extension/MIME), not null");
        assertEquals("txt", primary.format());
    }
}
