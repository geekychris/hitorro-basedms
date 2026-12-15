package com.hitorro.basedms.rendition;

import com.hitorro.base.objects.Content;
import com.hitorro.base.objects.PersistedSerializedObject;
import com.hitorro.basedms.job.JobService;
import com.hitorro.basedms.queue.QueueUtil;
import com.hitorro.basedms.session.DMSSession;
import com.hitorro.basedms.transformer.TransformJobParameters;
import com.hitorro.util.job.JobExecutionResult;
import org.junit.jupiter.api.Test;

import java.util.Date;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * HITORRO-88: a rendition job as the queue worker runs it: the queue row is loaded in a session that is then closed, the
 * job runs, and {@code QueueUtil.actionComplete} completes the detached row. The rendition must end ready or failed,
 * never stay pending, and the queue row must be gone. (The conversion itself is faked, so LibreOffice is not needed; the
 * queue-row handling under test is the same whatever the transformer is.)
 */
class RenditionQueueCompletionTest extends RenditionTestBase {

    private PersistedSerializedObject enqueue(TransformJobParameters job) throws Exception {
        DMSSession s = system();
        PersistedSerializedObject pso = new PersistedSerializedObject();
        pso.setGuid("pso:" + UUID.randomUUID());
        pso.setEffectiveFrom(new Date());
        pso.setName(JobService.PSO_JOB_NAME);
        pso.setPriority(1);
        pso.setSerializableObject(job, s);
        pso.setCollectionId(PersistedSerializedObject.CollectionID_Queue);
        s.persist(pso);
        s.commit();
        return pso;
    }

    private long rows(long id) {
        return system().createUnsecuredQuery("select count(p) from PersistedSerializedObject p where p.id = :i", Long.class)
                .setParameter("i", id).uniqueResult();
    }

    /** What the worker does for one run: load the row, close the session, run the job, complete the detached row. */
    private JobExecutionResult workerRun(long id, TransformJobParameters job, boolean[] completed) {
        DMSSession load = system();
        PersistedSerializedObject detached = load.createUnsecuredQuery("from PersistedSerializedObject p where p.id = :i",
                PersistedSerializedObject.class).setParameter("i", id).uniqueResult();
        load.rollbackAndClose();
        JobExecutionResult jer = RenditionService.runJob(job, system());
        if (!jer.shouldRetry()) {
            completed[0] = QueueUtil.actionComplete(jer, detached, "g");
        }
        return jer;
    }

    @Test
    void aConvertedRenditionIsReadyAndItsQueueRowIsCompleted() throws Exception {
        String g = storeDocx("worker-ok");
        TransformJobParameters job = queued.get(0);
        long id = enqueue(job).getId();
        boolean[] done = new boolean[1];

        workerRun(id, job, done);

        assertTrue(done[0], "the worker completed the row");
        assertEquals(0, rows(id), "the queue row is gone");
        assertEquals(Content.RenditionReady, renditionsOf(g).get("pdf").getRenditionStatus());
    }

    @Test
    void aFailedConversionEndsFailedNeverPending() throws Exception {
        fake.get("fake-lo").failWith = "soffice crashed";
        String g = storeDocx("worker-fail");
        TransformJobParameters job = queued.get(0);
        long id = enqueue(job).getId();
        boolean[] done = new boolean[1];

        JobExecutionResult jer;
        int runs = 0;
        do {
            jer = workerRun(id, job, done);   // a retry is re-run at once: only the final result completes the row
            assertNotEquals(Content.RenditionPending, renditionsOf(g).get("pdf").getRenditionStatus());
        } while (jer.shouldRetry() && ++runs < 20);

        assertTrue(done[0], "the worker completed the row once the job was out of retries");
        assertEquals(0, rows(id), "the queue row is gone");
        Content r = renditionsOf(g).get("pdf");
        assertEquals(Content.RenditionFailed, r.getRenditionStatus());
        assertEquals("soffice crashed", r.getRenditionError());
    }
}
