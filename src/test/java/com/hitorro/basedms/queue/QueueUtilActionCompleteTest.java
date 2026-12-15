package com.hitorro.basedms.queue;

import com.hitorro.base.objects.PersistedSerializedObject;
import com.hitorro.basedms.acl.AclTestBase;
import com.hitorro.basedms.session.DMSSession;
import com.hitorro.util.job.DecisionJobParameters;
import com.hitorro.util.job.JobExecutionResult;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * HITORRO-88: the queue worker loads the queue row in one session, runs the job, and completes the row in a new
 * session. {@code actionComplete} used to refresh the detached row and fail, leaving the job pending for ever.
 */
class QueueUtilActionCompleteTest extends AclTestBase {
    private long rows(long id) {
        DMSSession s = system();
        return s.createUnsecuredQuery("select count(p) from PersistedSerializedObject p where p.id = :i", Long.class)
                .setParameter("i", id).uniqueResult();
    }

    private PersistedSerializedObject enqueueAndDetach() throws Exception {
        DMSSession enq = system();
        PersistedSerializedObject enqueued = new PersistedSerializedObject();
        enqueued.setGuid("pso:" + java.util.UUID.randomUUID());
        enqueued.setEffectiveFrom(new java.util.Date());
        enqueued.setName(com.hitorro.basedms.job.JobService.PSO_JOB_NAME);
        enqueued.setPriority(1);
        enqueued.setSerializableObject(new DecisionJobParameters(), enq);
        enqueued.setCollectionId(PersistedSerializedObject.CollectionID_Queue);
        enq.persist(enqueued);
        enq.commit();
        DMSSession worker = system();
        PersistedSerializedObject detached = worker.createUnsecuredQuery(
                "from PersistedSerializedObject p where p.id = :i", PersistedSerializedObject.class)
                .setParameter("i", enqueued.getId()).uniqueResult();
        worker.rollbackAndClose();
        return detached;
    }

    @Test
    void actionCompleteRewritesTheRowOfAJobLoadedInAnotherSession() throws Exception {
        PersistedSerializedObject detached = enqueueAndDetach();
        long id = detached.getId();
        JobExecutionResult jer = new JobExecutionResult(0, new DecisionJobParameters());
        jer.setNewEventName("Rewritten", PersistedSerializedObject.CollectionID_QueueItemDone);

        assertTrue(QueueUtil.actionComplete(jer, detached, "g"));

        DMSSession s = system();
        PersistedSerializedObject row = s.createUnsecuredQuery("from PersistedSerializedObject p where p.id = :i",
                PersistedSerializedObject.class).setParameter("i", id).uniqueResult();
        assertEquals("Rewritten", row.getName());
        assertEquals(PersistedSerializedObject.CollectionID_QueueItemDone, row.getCollectionId());
        s.rollbackAndClose();
    }

    @Test
    void actionCompleteDeletesTheRowOfAJobLoadedInAnotherSession() throws Exception {
        DMSSession enq = system();
        PersistedSerializedObject enqueued = new PersistedSerializedObject();
        enqueued.setGuid("pso:" + java.util.UUID.randomUUID()); // the BeforePersist trigger is not running in tests
        enqueued.setEffectiveFrom(new java.util.Date());
        enqueued.setName(com.hitorro.basedms.job.JobService.PSO_JOB_NAME);
        enqueued.setPriority(1);
        enqueued.setSerializableObject(new DecisionJobParameters(), enq);
        enqueued.setCollectionId(PersistedSerializedObject.CollectionID_Queue);
        enq.persist(enqueued);
        enq.commit();
        long id = enqueued.getId();
        assertEquals(1, rows(id));

        // the worker's own session loaded the row and was closed: the row is detached when the job finishes
        DMSSession worker = system();
        PersistedSerializedObject detached = worker.createUnsecuredQuery(
                "from PersistedSerializedObject p where p.id = :i", PersistedSerializedObject.class)
                .setParameter("i", id).uniqueResult();
        worker.rollbackAndClose();

        boolean done = QueueUtil.actionComplete(new JobExecutionResult(0, new DecisionJobParameters()), detached, "g");

        assertTrue(done, "actionComplete reports success");
        assertEquals(0, rows(id), "the completed job's queue row is gone, not left pending");
    }
}
