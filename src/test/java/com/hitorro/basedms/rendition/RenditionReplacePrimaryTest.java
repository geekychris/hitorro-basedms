package com.hitorro.basedms.rendition;

import com.hitorro.base.objects.AclLevel;
import com.hitorro.base.objects.AuditEvent;
import com.hitorro.base.objects.Content;
import com.hitorro.base.objects.Document;
import com.hitorro.base.objects.Store;
import com.hitorro.base.objects.VersionableObject;
import com.hitorro.basedms.security.AuditService;
import com.hitorro.basedms.exceptions.AccessDeniedException;
import com.hitorro.basedms.session.DMSSession;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Date;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** HITORRO-98: replacing the bytes of the primary content in place (no new version). */
class RenditionReplacePrimaryTest extends RenditionTestBase {
    @TempDir
    Path storeDir;

    @BeforeEach
    void realStore() throws Exception {
        Store store = new Store();
        store.setName("rendition-replace-" + System.nanoTime());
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
        String g = storeDocx("replace");
        drainAll();
        DMSSession s = system();
        s.setAcl((Document) s.getObjectFromGuid(g), com.hitorro.basedms.security.AclService.findById(s, acl("replace-" + level, "world", level).getId()));
        s.commit();
        return g;
    }

    private static InputStream bytes(String s) {
        return new ByteArrayInputStream(s.getBytes(StandardCharsets.UTF_8));
    }

    private void lock(String guid, String owner) {
        DMSSession s = system();
        ((VersionableObject) s.getObjectFromGuid(guid)).applyLock(owner, new Date(), "test");
        s.commit();
    }

    @Test
    void replacesBytesKeepsVersion() throws Exception {
        String g = docWithAcl(AclLevel.WRITE);
        long id = primaryIdOf(g);
        VersionableObject before = (VersionableObject) system().getObjectFromGuid(g);
        String versionBefore = before.getVersionLabel();
        RenditionService.RenditionInfo info = RenditionService.replacePrimary(as(CAROL), id, "new.txt", "text/plain", bytes("brand new"));
        assertTrue(info.primary());
        assertEquals(id, info.contentId());
        assertEquals("txt", info.format());
        assertEquals(9, info.size());
        assertEquals(id, primaryIdOf(g), "same content row");
        VersionableObject after = (VersionableObject) system().getObjectFromGuid(g);
        assertEquals(g, after.getGuid());
        assertEquals(versionBefore, after.getVersionLabel(), "no new version");
        Content c = RenditionService.primaryContent(after);
        assertEquals("brand new", new String(c.getContent().readAllBytes(), StandardCharsets.UTF_8));
        assertEquals("txt", RenditionService.listRenditions(as(CAROL), id).get(0).format());
    }

    @Test
    void dropsGeneratedKeepsAttached() throws Exception {
        String g = docWithAcl(AclLevel.WRITE);
        long id = primaryIdOf(g);
        RenditionService.attachRendition(as(CAROL), id, "png", null, "t.png", "image/png", bytes("png"));
        assertTrue(renditionsOf(g).containsKey("pdf"), "the policy made a pdf");
        queued.clear();
        RenditionService.replacePrimary(as(CAROL), id, "n.docx", DOCX, bytes("v2"));
        Map<String, Content> after = renditionsOf(g);
        assertTrue(after.containsKey("png"), "attached survives");
        Content pdf = after.get("pdf");
        assertTrue(pdf == null || pdf.getRenditionStatus() != null, "any pdf now is a new generated one");
        assertFalse(queued.isEmpty(), "the policy renditions are queued again");
        drainAll();
        assertEquals("ready", RenditionService.listRenditions(as(CAROL), id).stream()
                .filter(r -> "pdf".equals(r.format())).findFirst().orElseThrow().status());
    }

    @Test
    void requiresWriteAndNotLockedByOther() throws Exception {
        String ro = docWithAcl(AclLevel.READ);
        long roId = primaryIdOf(ro);
        assertThrows(RenditionService.ForbiddenToWriteException.class, () -> RenditionService.replacePrimary(as(CAROL), roId, "a.txt", "text/plain", bytes("x")));
        String hidden = docWithAcl(AclLevel.BROWSE);
        long hid = primaryIdOf(hidden);
        assertThrows(AccessDeniedException.class, () -> RenditionService.replacePrimary(as(CAROL), hid, "a.txt", "text/plain", bytes("x")));
        assertThrows(AccessDeniedException.class, () -> RenditionService.replacePrimary(as(CAROL), 987654321L, "a.txt", "text/plain", bytes("x")));

        String g = docWithAcl(AclLevel.WRITE);
        long id = primaryIdOf(g);
        lock(g, "somebody-else");
        assertThrows(RenditionService.LockedByAnotherUserException.class, () -> RenditionService.replacePrimary(as(CAROL), id, "a.txt", "text/plain", bytes("x")));
        assertEquals("docx", RenditionService.listRenditions(as(CAROL), id).get(0).format(), "nothing changed");
        lock(g, as(CAROL).getUser());
        assertEquals("txt", RenditionService.replacePrimary(as(CAROL), id, "a.txt", "text/plain", bytes("x")).format());
    }

    @Test
    void storeFailureLeavesOldContent() {
        String g = docWithAcl(AclLevel.WRITE);
        long id = primaryIdOf(g);
        long auditBefore = AuditService.list(system(), g).stream().filter(e -> e.getAction().equals(AuditEvent.PrimaryReplace)).count();
        InputStream failing = new InputStream() {
            @Override
            public int read() throws IOException {
                throw new IOException("disk full");
            }
        };
        assertThrows(IOException.class, () -> RenditionService.replacePrimary(as(CAROL), id, "a.txt", "text/plain", failing));
        RenditionService.RenditionInfo p = RenditionService.listRenditions(as(CAROL), id).get(0);
        assertEquals("docx", p.format());
        assertTrue(renditionsOf(g).containsKey("pdf"), "generated renditions are intact");
        assertEquals(auditBefore, AuditService.list(system(), g).stream().filter(e -> e.getAction().equals(AuditEvent.PrimaryReplace)).count());
    }

    @Test
    void auditsPrimaryReplace() throws Exception {
        String g = docWithAcl(AclLevel.WRITE);
        long id = primaryIdOf(g);
        RenditionService.replacePrimary(as(CAROL), id, "a.txt", "text/plain", bytes("x"));
        var events = AuditService.list(system(), g).stream().filter(e -> e.getAction().equals(AuditEvent.PrimaryReplace)).toList();
        assertEquals(1, events.size());
        String detail = String.valueOf(events.get(0).getDetails());
        assertTrue(detail.contains("docx") && detail.contains("txt"), detail);
    }

    private void pointPrimaryAt(long id, String rel) {
        DMSSession s = system();
        s.createUnsecuredQuery("update Content c set c.fileName = :f where c.id = :i").setParameter("f", rel).setParameter("i", id).executeUpdate();
        s.commit();
    }

    /** HITORRO-106: the old bytes are removed after the commit. */
    @Test
    void oldBytesAreRemovedAfterCommit() throws Exception {
        String g = docWithAcl(AclLevel.WRITE);
        long id = primaryIdOf(g);
        Path old = storeDir.resolve("old/p.bin");
        Files.createDirectories(old.getParent());
        Files.writeString(old, "old");
        pointPrimaryAt(id, "old/p.bin");
        RenditionService.replacePrimary(as(CAROL), id, "new.txt", "text/plain", bytes("brand new"));
        assertFalse(Files.exists(old));
    }

    /** HITORRO-106: a file that cannot be removed does not fail the call; it is kept for a retry. */
    @Test
    void failingByteDeleteDoesNotFailTheCall() throws Exception {
        String g = docWithAcl(AclLevel.WRITE);
        long id = primaryIdOf(g);
        Path old = storeDir.resolve("old/stuck.bin");
        Files.createDirectories(old);
        Files.writeString(old.resolve("child"), "x");
        pointPrimaryAt(id, "old/stuck.bin");
        RenditionService.RenditionInfo info = RenditionService.replacePrimary(as(CAROL), id, "new.txt", "text/plain", bytes("brand new"));
        assertEquals(9, info.size());
        assertTrue(Files.exists(old), "still there");
        Long pending = system().createUnsecuredQuery("select count(p) from PendingFileDelete p where p.fileName = 'old/stuck.bin'", Long.class).uniqueResult();
        assertEquals(1L, pending);
        Files.delete(old.resolve("child"));
        com.hitorro.basedms.files.FileReaper.retryPending();
        assertFalse(Files.exists(old));
    }
}
