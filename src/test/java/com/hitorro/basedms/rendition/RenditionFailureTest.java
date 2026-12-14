package com.hitorro.basedms.rendition;

import com.hitorro.base.objects.AuditEvent;
import com.hitorro.base.objects.Content;
import com.hitorro.basedms.security.AuditService;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class RenditionFailureTest extends RenditionTestBase {

    private Content pdf(String g) {
        return renditionsOf(g).get("pdf");
    }

    @Test
    void aMissingTransformerMarksTheRenditionFailedAndTheStoreStillSucceeds() {
        fake.get("fake-lo").available = false;   // LibreOffice is not installed
        String g = assertDoesNotThrow(() -> storeDocx("fails"));
        drain();
        Content r = pdf(g);
        assertEquals(Content.RenditionFailed, r.getRenditionStatus());
        assertTrue(r.getRenditionError().contains("fake-lo") && r.getRenditionError().contains("not available"), r.getRenditionError());
        assertEquals(1, r.getRenditionAttempts());
        // the thumbnail waits on the pdf and says so only when the pdf is out of retries
        assertEquals(Content.RenditionPending, renditionsOf(g).get("png_thumb/thumb_256").getRenditionStatus());
        assertNotNull(system().getObjectFromGuid(g), "the object is stored");
    }

    @Test
    void aThrowingTransformerFollowsTheBackoffThenStops() {
        fake.get("fake-lo").failWith = "soffice crashed";
        String g = storeDocx("backoff");
        var job = queued.get(0);
        List<Integer> delays = new ArrayList<>();
        RenditionService.Outcome o;
        int runs = 0;
        do {
            o = RenditionService.execute(system(), job);
            runs++;
            delays.add(o.retryInMinutes());
        } while (!o.done() && runs < 20);
        assertEquals(List.of(1, 2, 4, 8, 16, 0), delays, "retry after 1, 2, 4, 8 and 16 minutes, then no more");
        Content r = pdf(g);
        assertEquals(6, r.getRenditionAttempts());
        assertEquals(Content.RenditionFailed, r.getRenditionStatus());
        assertEquals("soffice crashed", r.getRenditionError());
        // the failed jobs are on the object: one audit event per failure
        long failures = AuditService.list(system(), g).stream().filter(e -> e.getAction().equals(AuditEvent.RenditionFailed)).count();
        assertEquals(6, failures);
    }

    @Test
    void aLaterSuccessfulRetryFlipsItToReady() {
        fake.get("fake-lo").failWith = "soffice crashed";
        String g = storeDocx("recovers");
        var job = queued.get(0);
        assertFalse(RenditionService.execute(system(), job).done());
        assertFalse(RenditionService.execute(system(), job).done());
        fake.get("fake-lo").failWith = null;
        RenditionService.Outcome ok = RenditionService.execute(system(), job);
        assertTrue(ok.done());
        assertNull(ok.message());
        Content r = pdf(g);
        assertEquals(Content.RenditionReady, r.getRenditionStatus());
        assertNull(r.getRenditionError());
        assertEquals(3, r.getRenditionAttempts());
        assertTrue(AuditService.list(system(), g).stream().anyMatch(e -> e.getAction().equals(AuditEvent.RenditionReady)));
    }

    @Test
    void aStepWhoseSourceRenditionFailedForGoodFailsToo() {
        fake.get("fake-lo").failWith = "boom";
        String g = storeDocx("chain");
        var pdfJob = queued.get(0);
        var thumbJob = queued.get(1);
        RenditionService.Outcome waiting = RenditionService.execute(system(), thumbJob);
        assertFalse(waiting.done());
        assertEquals(1, waiting.retryInMinutes(), "waits for the pdf without using an attempt");
        assertEquals(0, renditionsOf(g).get("png_thumb/thumb_256").getRenditionAttempts());
        RenditionService.Outcome o;
        do {
            o = RenditionService.execute(system(), pdfJob);
        } while (!o.done());
        RenditionService.Outcome after = RenditionService.execute(system(), thumbJob);
        assertTrue(after.done());
        Content thumb = renditionsOf(g).get("png_thumb/thumb_256");
        assertEquals(Content.RenditionFailed, thumb.getRenditionStatus());
        assertTrue(thumb.getRenditionError().contains("the step before it failed"), thumb.getRenditionError());
    }

    @Test
    void noPathToTheTargetIsAFailedRenditionWithAClearError() {
        // a docx that this graph cannot turn into text? it can; ask for a format nothing produces
        String g = storeDocx("nopath");
        drainAll();
        com.hitorro.basedms.session.DMSSession seed = system();
        FormatSeeder.ensureForMime(seed, "video/mp4");
        seed.commit();
        var result = RenditionService.requestRendition(as(ADMIN), g, "mp4", null);
        assertEquals(RenditionService.Status.FAILED, result.status());
        assertTrue(result.error().contains("no conversion"), result.error());
    }
}
