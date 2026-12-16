package com.hitorro.basedms.rendition;

import com.hitorro.base.objects.AclLevel;
import com.hitorro.base.objects.Content;
import com.hitorro.base.objects.Document;
import com.hitorro.base.objects.Store;
import com.hitorro.basedms.exceptions.AccessDeniedException;
import com.hitorro.basedms.session.DMSSession;
import com.hitorro.util.basefile.fs.BaseFile;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** List, attach, delete and transform of renditions, with a real file store and fake converters. */
class RenditionServiceManagementTest extends RenditionTestBase {
    @TempDir
    Path storeDir;

    @BeforeEach
    void realStore() throws Exception {
        Store store = new Store();
        store.setName("rendition-mgmt-" + System.nanoTime());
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
    }

    @AfterEach
    void forgetStore() throws Exception {
        java.lang.reflect.Field f = com.hitorro.basedms.StoreUtil.class.getDeclaredField("s_storeCache");
        f.setAccessible(true);
        f.set(null, null);
    }

    private String docWithAcl(AclLevel level) {
        String g = storeDocx("mgmt");
        drainAll();
        DMSSession s = system();
        s.setAcl((Document) s.getObjectFromGuid(g), com.hitorro.basedms.security.AclService.findById(s, acl("mgmt-" + level, "world", level).getId()));
        s.commit();
        return g;
    }

    private static ByteArrayInputStream bytes(String s) {
        return new ByteArrayInputStream(s.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void listShowsThePrimaryFirstThenEveryRenditionWithItsStatus() {
        String g = docWithAcl(AclLevel.READ);
        long id = primaryIdOf(g);
        RenditionService.requestRenditionOfContent(as(CAROL), id, "txt", null);   // pending: queued, not run
        List<RenditionService.RenditionInfo> l = RenditionService.listRenditions(as(CAROL), id);
        RenditionService.RenditionInfo primary = l.get(0);
        assertTrue(primary.primary());
        assertEquals("uploaded", primary.origin());
        assertEquals("docx", primary.format());
        assertEquals(id, primary.contentId());
        RenditionService.RenditionInfo pdf = l.stream().filter(r -> "pdf".equals(r.format())).findFirst().orElseThrow();
        assertFalse(pdf.primary());
        assertEquals("transformed", pdf.origin());
        assertEquals("ready", pdf.status());
        RenditionService.RenditionInfo txt = l.stream().filter(r -> "txt".equals(r.format())).findFirst().orElseThrow();
        assertEquals("pending", txt.status());
    }

    @Test
    void aWantedFormatNoChainReachesIsListedAsFailed() {
        String g = docWithAcl(AclLevel.READ);
        long id = primaryIdOf(g);
        DMSSession s = system();
        FormatSeeder.ensureForMime(s, "text/csv");
        s.commit();
        RenditionService.requestRenditionOfContent(as(CAROL), id, "csv", null);
        RenditionService.RenditionInfo csv = RenditionService.listRenditions(as(CAROL), id).stream()
                .filter(r -> "csv".equals(r.format())).findFirst().orElseThrow();
        assertEquals("failed", csv.status());
    }

    @Test
    void listNeedsReadAndAnUnknownContentIsRefusedTheSameWay() {
        String g = docWithAcl(AclLevel.BROWSE);
        long id = primaryIdOf(g);
        assertThrows(AccessDeniedException.class, () -> RenditionService.listRenditions(as(CAROL), id));
        assertThrows(AccessDeniedException.class, () -> RenditionService.listRenditions(as(CAROL), 987654321L));
    }

    @Test
    void attachStoresTheFileAndOpensItAsReady() throws Exception {
        String g = docWithAcl(AclLevel.WRITE);
        long id = primaryIdOf(g);
        RenditionService.RenditionInfo info = RenditionService.attachRendition(as(CAROL), id, "txt", null, "notes.txt", "text/plain", bytes("hello"));
        assertEquals("uploaded", info.origin());
        assertFalse(info.primary());
        assertEquals("ready", info.status());
        assertEquals(5, info.size());
        Content c = RenditionService.openRenditionOfContent(as(CAROL), id, "txt", null);
        assertNotNull(c, "an attached rendition has no status and opens as it is");
        assertEquals(RenditionService.Status.READY, RenditionService.requestRenditionOfContent(as(CAROL), id, "txt", null).status());
        assertEquals("hello", new String(c.getContent().readAllBytes(), StandardCharsets.UTF_8));
        assertTrue(RenditionService.listRenditions(as(CAROL), id).stream().anyMatch(r -> "txt".equals(r.format()) && "uploaded".equals(r.origin())));
    }

    @Test
    void attachIsRefusedForUnknownFormatDuplicatePrimaryFormatAndReadOnly() throws Exception {
        String g = docWithAcl(AclLevel.WRITE);
        long id = primaryIdOf(g);
        assertThrows(IllegalArgumentException.class, () -> RenditionService.attachRendition(as(CAROL), id, "nope", null, "x", null, bytes("x")));
        RenditionService.attachRendition(as(CAROL), id, "txt", null, "a.txt", "text/plain", bytes("a"));
        assertThrows(RenditionConflictException.class, () -> RenditionService.attachRendition(as(CAROL), id, "txt", null, "b.txt", "text/plain", bytes("b")));
        assertThrows(RenditionConflictException.class, () -> RenditionService.attachRendition(as(CAROL), id, "pdf", null, "b.pdf", null, bytes("b")), "a generated one exists");
        assertThrows(RenditionConflictException.class, () -> RenditionService.attachRendition(as(CAROL), id, "docx", null, "b.docx", null, bytes("b")), "the primary's own format");
        String ro = docWithAcl(AclLevel.READ);
        assertThrows(RenditionService.ForbiddenToWriteException.class,
                () -> RenditionService.attachRendition(as(CAROL), primaryIdOf(ro), "txt", null, "a.txt", null, bytes("a")));
        String hidden = docWithAcl(AclLevel.BROWSE);
        assertThrows(AccessDeniedException.class, () -> RenditionService.attachRendition(as(CAROL), primaryIdOf(hidden), "txt", null, "a.txt", null, bytes("a")));
    }

    @Test
    void deleteRemovesAnAttachedAndAGeneratedRendition() throws Exception {
        String g = docWithAcl(AclLevel.WRITE);
        long id = primaryIdOf(g);
        RenditionService.attachRendition(as(CAROL), id, "txt", null, "a.txt", "text/plain", bytes("a"));
        RenditionService.deleteRendition(as(CAROL), id, "txt", null);
        RenditionService.deleteRendition(as(CAROL), id, "pdf", null);
        List<RenditionService.RenditionInfo> l = RenditionService.listRenditions(as(CAROL), id);
        assertTrue(l.get(0).primary());
        assertTrue(l.stream().noneMatch(r -> "txt".equals(r.format()) || ("pdf".equals(r.format()) && r.modifier() == null)), "both are gone");
        assertThrows(NoSuchRenditionException.class, () -> RenditionService.deleteRendition(as(CAROL), id, "pdf", null));
        assertNull(RenditionService.openRenditionOfContent(as(CAROL), id, "txt", null));
    }

    @Test
    void thePrimaryCannotBeDeleted() {
        String g = docWithAcl(AclLevel.DELETE);
        long id = primaryIdOf(g);
        assertThrows(PrimaryRenditionException.class, () -> RenditionService.deleteRendition(as(CAROL), id, "docx", null));
        assertThrows(PrimaryRenditionException.class, () -> RenditionService.deleteRendition(as(ADMIN), id, "docx", null));
        assertEquals(id, primaryIdOf(g));
        assertTrue(RenditionService.listRenditions(as(CAROL), id).get(0).primary());
    }

    @Test
    void deleteNeedsWrite() {
        String g = docWithAcl(AclLevel.READ);
        long id = primaryIdOf(g);
        int before = RenditionService.listRenditions(as(CAROL), id).size();
        assertThrows(RenditionService.ForbiddenToWriteException.class, () -> RenditionService.deleteRendition(as(CAROL), id, "pdf", null));
        assertEquals(before, RenditionService.listRenditions(as(CAROL), id).size());
    }

    @Test
    void aPendingRenditionDeletedBeforeItsJobRunsMakesTheJobEndQuietly() {
        String g = docWithAcl(AclLevel.WRITE);
        long id = primaryIdOf(g);
        queued.clear();
        RenditionService.transform(as(CAROL), id, "txt", null);
        assertFalse(queued.isEmpty());
        RenditionService.deleteRendition(as(CAROL), id, "txt", null);
        List<RenditionService.Outcome> outcomes = drain();
        assertTrue(outcomes.stream().allMatch(RenditionService.Outcome::done));
        assertTrue(RenditionService.listRenditions(as(CAROL), id).stream().noneMatch(r -> "txt".equals(r.format())));
    }

    @Test
    void transformQueuesOnceAndTheResultShowsAsTransformed() {
        String g = docWithAcl(AclLevel.READ);
        long id = primaryIdOf(g);
        queued.clear();
        assertEquals(RenditionService.Status.PENDING, RenditionService.transform(as(CAROL), id, "txt", null).status());
        int first = queued.size();
        assertEquals(RenditionService.Status.PENDING, RenditionService.transform(as(CAROL), id, "txt", null).status());
        assertEquals(first, queued.size(), "asking again queues nothing more");
        drainAll();
        RenditionService.RenditionInfo txt = RenditionService.listRenditions(as(CAROL), id).stream()
                .filter(r -> "txt".equals(r.format())).findFirst().orElseThrow();
        assertEquals("ready", txt.status());
        assertEquals("transformed", txt.origin());
    }
}
