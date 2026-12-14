package com.hitorro.basedms.rendition;

import com.hitorro.base.objects.Content;
import com.hitorro.base.objects.Store;
import com.hitorro.basedms.session.DMSSession;
import com.hitorro.basedms.transformer.TransformJob;
import com.hitorro.util.basefile.fs.BaseFile;
import com.hitorro.util.job.JobExecutionResult;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * The path the job queue takes in production: {@code TransformJob.doAction} to {@code RenditionService.runJob} and the
 * real {@code Io.write} into a real file store. Only the converters (LibreOffice and the like) are fakes.
 */
class RenditionProductionPathTest extends RenditionTestBase {
    @TempDir
    Path storeDir;
    @BeforeEach
    void realStore() throws Exception {
        // the library's own Io.write, into a real file store that is the default store of the (reloaded) store cache
        final RenditionService.Io real = oldIo;
        Store store = new Store();
        store.setName("rendition-test-" + System.nanoTime());
        store.setStoreType("File");
        store.setRootPath("file:" + storeDir);
        store.setDefaultStore(true);
        store.init();
        installStoreCache(store);
        for (String mime : java.util.List.of("application/pdf", "image/png", "text/plain")) {
            com.hitorro.base.objects.ContentType ct = new com.hitorro.base.objects.ContentType();
            ct.setMimeType(mime);
            com.hitorro.basedms.cache.ContentTypeCache.getCache().register(ct);
        }
        RenditionService.io = new RenditionService.Io() {
            @Override
            public BaseFile read(Content c) {
                return null;   // the fake converters ignore their input
            }

            @Override
            public void write(Content target, BaseFile output, String mimeType) throws java.io.IOException {
                real.write(target, output, mimeType);
            }
        };
    }

    @org.junit.jupiter.api.AfterEach
    void forgetStore() throws Exception {
        java.lang.reflect.Field f = com.hitorro.basedms.StoreUtil.class.getDeclaredField("s_storeCache");
        f.setAccessible(true);
        f.set(null, null);
    }

    /** A store cache that holds just this store (under the store name the test contents carry), without a database load. */
    private static void installStoreCache(Store store) throws Exception {
        com.hitorro.basedms.cache.StoreCache cache = new com.hitorro.basedms.cache.StoreCache();
        for (var e : java.util.Map.of("stores", store.getName().toLowerCase(), "storesByGuid", "test-store").entrySet()) {
            java.lang.reflect.Field m = com.hitorro.basedms.cache.StoreCache.class.getDeclaredField(e.getKey());
            m.setAccessible(true);
            @SuppressWarnings("unchecked") java.util.Map<String, Store> map = (java.util.Map<String, Store>) m.get(cache);
            map.put(e.getValue(), store);
        }
        java.lang.reflect.Field d = com.hitorro.basedms.cache.StoreCache.class.getDeclaredField("defaultStore");
        d.setAccessible(true);
        d.set(cache, store);
        java.lang.reflect.Field f = com.hitorro.basedms.StoreUtil.class.getDeclaredField("s_storeCache");
        f.setAccessible(true);
        f.set(null, cache);
    }

    @Test
    void aJobRunByTheQueueWritesTheRenditionIntoTheStore() throws Exception {
        String g = storeDocx("prod");
        assertFalse(queued.isEmpty(), "the default policy queued its first step");
        for (int i = 0; i < 10 && !queued.isEmpty(); i++) {
            var todo = new java.util.ArrayList<>(queued);
            queued.clear();
            for (var p : todo) {
                TransformJob job = new TransformJob();
                job.setSession(system());
                JobExecutionResult r = job.doAction(p);
                assertNotNull(r);
            }
        }
        Map<String, Content> r = renditionsOf(g);
        assertEquals(Content.RenditionReady, r.get("pdf").getRenditionStatus(), String.valueOf(r.get("pdf").getRenditionError()));
        assertEquals(Content.RenditionReady, r.get("png_thumb/thumb_256").getRenditionStatus());
        assertNotNull(r.get("pdf").getFileName(), "bytes were written to the store");
        assertEquals(primaryIdOf(g), r.get("pdf").getSourceContentId());
    }
}
