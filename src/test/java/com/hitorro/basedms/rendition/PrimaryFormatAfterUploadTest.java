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
import static org.junit.jupiter.api.Assertions.assertNull;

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

    @Test
    void forFileNameHandlesUnknownMissingAndUpperCaseExtensions() {
        DMSSession s = system();
        assertEquals("txt", FormatService.forFileName(s, "NOTES.TXT").getName());
        assertEquals("txt", FormatService.forFileName(s, "a.b.txt").getName());
        assertNull(FormatService.forFileName(s, "noextension"));
        assertNull(FormatService.forFileName(s, "trailingdot."));
        assertNull(FormatService.forFileName(s, "file.zzunknown"));
        assertNull(FormatService.forFileName(s, null));
    }

    @Test
    void anExistingFormatIsNotReplacedByTheExtension() {
        DMSSession s = system();
        Content c = SecurityTestSupport.content("slides.txt");
        c.setFormat(format("docx"));
        assertEquals("docx", FormatService.resolve(s, c).getName());
    }

    @Test
    void aReadOnlyPrincipalSeesTheFormatAndNothingIsWrittenOnRead() {
        DMSSession s = system();
        Content c = SecurityTestSupport.content("readonly.txt");
        s.persist(c);
        Document d = SecurityTestSupport.document("readonly-format");
        d.getContents().add(c);
        s.persist(d);
        s.commit();
        s.setAcl((Document) s.getObjectFromGuid(d.getGuid()), com.hitorro.basedms.security.AclService.findById(s, acl("ro-fmt", "user:bob", com.hitorro.base.objects.AclLevel.READ).getId()));
        s.commit();
        long id = c.getId();

        assertEquals("txt", RenditionService.listRenditions(as(BOB), id).get(0).format());
        // read path persisted nothing: the stored row still has no format
        assertNull(((Content) system().getSingleObjectById(Content.class, id)).getFormat());
    }

    @Test
    void recordFormatSetsItFromTheFileNameAtUpload() {
        Content c = SecurityTestSupport.content("upload-" + java.util.UUID.randomUUID() + ".txt");
        assertNull(c.getFormat());
        assertEquals(true, c.recordFormat());
        assertEquals("txt", c.getFormat().getName());
        assertEquals(false, SecurityTestSupport.content("x.zzunknown").recordFormat());
    }
}
