package com.hitorro.basedms.search;

import com.hitorro.base.objects.Acl;
import com.hitorro.base.objects.AclLevel;
import com.hitorro.base.objects.Content;
import com.hitorro.base.objects.Document;
import com.hitorro.base.objects.Folder;
import com.hitorro.base.objects.SecurityTestSupport;
import com.hitorro.base.objects.Store;
import com.hitorro.base.objects.VersionableObject;
import com.hitorro.basedms.folder.FolderService;
import com.hitorro.basedms.rendition.FormatService;
import com.hitorro.basedms.rendition.RenditionTestBase;
import com.hitorro.basedms.security.DMSPrincipal;
import com.hitorro.basedms.session.DMSSession;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** A real file store, a fresh in-memory search index with the indexer installed, and helpers to upload files. */
abstract class SearchTestBase extends RenditionTestBase {
    @TempDir
    Path storeDir;

    /** A top-level folder name that is new for every test. */
    protected String root;
    protected Acl worldRead;

    @BeforeEach
    void searchSetUp() throws Exception {
        Store store = new Store();
        store.setName("search-" + System.nanoTime());
        store.setStoreType("File");
        store.setRootPath("file:" + storeDir);
        store.setDefaultStore(true);
        store.init();
        com.hitorro.basedms.cache.StoreCache cache = new com.hitorro.basedms.cache.StoreCache();
        for (var e : Map.of("stores", store.getName().toLowerCase(), "storesByGuid", "test-store").entrySet()) {
            java.lang.reflect.Field m = com.hitorro.basedms.cache.StoreCache.class.getDeclaredField(e.getKey());
            m.setAccessible(true);
            @SuppressWarnings("unchecked") Map<String, Store> map = (Map<String, Store>) m.get(cache);
            map.put(e.getValue(), store);
        }
        java.lang.reflect.Field d = com.hitorro.basedms.cache.StoreCache.class.getDeclaredField("defaultStore");
        d.setAccessible(true);
        d.set(cache, store);
        java.lang.reflect.Field f = com.hitorro.basedms.StoreUtil.class.getDeclaredField("s_storeCache");
        f.setAccessible(true);
        f.set(null, cache);
        for (String mime : List.of("application/pdf", "image/png", "text/plain", DOCX)) {
            com.hitorro.base.objects.ContentType ct = new com.hitorro.base.objects.ContentType();
            ct.setMimeType(mime);
            com.hitorro.basedms.cache.ContentTypeCache.getCache().register(ct);
        }
        SearchIndex.configure(null);
        SearchIndexer.install();
        root = "S" + UUID.randomUUID().toString().substring(0, 8);
        if (worldRead == null) {
            worldRead = acl("search-wr", "world", AclLevel.READ);
        }
    }

    @AfterEach
    void searchTearDown() throws Exception {
        SearchIndexer.uninstall();
        SearchIndex.configure(null);   // releases an index on disk before its directory is deleted
        SearchService.setMaxCandidates(5000);
        java.lang.reflect.Field f = com.hitorro.basedms.StoreUtil.class.getDeclaredField("s_storeCache");
        f.setAccessible(true);
        f.set(null, null);
    }

    /** A word no other test uses. */
    protected static String word() {
        return "zq" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
    }

    protected String p(String rest) {
        return "/" + root + rest;
    }

    protected String mkdirs(String path) {
        DMSSession s = system();
        Folder folder = FolderService.mkdirs(s, path);
        s.commit();
        return folder.getGuid();
    }

    // ---- file bytes

    protected static byte[] txt(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    protected static byte[] docx(String text) throws IOException {
        try (XWPFDocument d = new XWPFDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            d.createParagraph().createRun().setText(text);
            d.write(out);
            return out.toByteArray();
        }
    }

    protected static byte[] pdf(String text) throws IOException {
        try (PDDocument d = new PDDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            PDPage page = new PDPage();
            d.addPage(page);
            try (PDPageContentStream cs = new PDPageContentStream(d, page)) {
                cs.beginText();
                cs.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12);
                cs.newLineAtOffset(50, 700);
                cs.showText(text);
                cs.endText();
            }
            d.save(out);
            return out.toByteArray();
        }
    }

    private static String mimeOf(String fileName) {
        String f = fileName.toLowerCase();
        return f.endsWith(".pdf") ? "application/pdf" : f.endsWith(".docx") ? DOCX : "text/plain";
    }

    /** Stores a file in the content store, as a content row of the document it returns (not yet persisted). */
    protected Content content(DMSSession s, String fileName, byte[] data) throws Exception {
        Content c = SecurityTestSupport.content(fileName);
        com.hitorro.base.objects.ContentType ct = com.hitorro.basedms.cache.ContentTypeCache.getCache().getContentTypeByMimeType(mimeOf(fileName));
        if (!c.setContent(fileName, new ByteArrayInputStream(data), ct)) {
            throw new IllegalStateException("not stored");
        }
        c.setContentType(ct);
        String ext = fileName.substring(fileName.lastIndexOf('.') + 1);
        c.setFormat(FormatService.find(s, ext.equals("txt") ? "txt" : ext));
        return c;
    }

    /** A document with title and note, optionally filed in a folder and with a file; committed by the system. */
    protected String upload(String folderPath, String title, String note, String fileName, byte[] data) throws Exception {
        DMSSession s = system();
        Document d = SecurityTestSupport.document(title);
        d.setNote(note);
        if (folderPath != null) {
            Folder f = FolderService.mkdirs(s, folderPath);
            d.setOwningContainer(f);
            d.addContainer(f);
        }
        if (fileName != null) {
            Content c = content(s, fileName, data);
            s.persist(c);
            d.getContents().add(c);
        }
        s.persist(d);
        s.commit();
        return d.getGuid();
    }

    /** Sets realm, creator and ACL of a document the way an application would have them, then indexes it again. */
    protected void place(String guid, String realm, String creator, Acl acl) {
        DMSSession u = system();
        u.createUnsecuredQuery("update VersionableObject v set v.realm = :r, v.creator = :c, v.acl = :a where v.guid = :g")
                .setParameter("r", realm).setParameter("c", creator).setParameter("a",
                        u.createUnsecuredQuery("from Acl a where a.id = :i", Acl.class).setParameter("i", acl.getId()).uniqueResult())
                .setParameter("g", guid).executeUpdate();
        u.commit();
        SearchIndexer.reindex(guid);
    }

    protected SearchResult search(DMSPrincipal who, SearchRequest r) {
        DMSSession s = as(who);
        return SearchService.search(s, r);
    }

    protected SearchResult searchAsSystem(SearchRequest r) {
        return SearchService.search(system(), r);
    }

    protected static List<String> guids(SearchResult r) {
        return r.hits().stream().map(h -> h.object().getGuid()).toList();
    }

    protected VersionableObject loadSys(String guid) {
        return (VersionableObject) system().getObjectFromGuid(guid);
    }
}
