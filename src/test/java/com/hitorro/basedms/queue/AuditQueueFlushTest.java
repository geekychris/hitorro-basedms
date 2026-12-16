package com.hitorro.basedms.queue;

import com.hitorro.base.objects.AuditEvent;
import com.hitorro.basedms.acl.AclTestBase;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.concurrent.CountDownLatch;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** flush() must not return while an event the writer has already taken off the queue is still unwritten. */
class AuditQueueFlushTest extends AclTestBase {

    private com.hitorro.basedms.session.DMSSession sys;

    private long count(String guid) {
        if (sys == null) {
            sys = system();
        }
        sys.rollback();
        return sys.createUnsecuredQuery("from AuditEvent e where e.objectGuid = :g and e.action = :a", AuditEvent.class)
                .setParameter("g", guid).setParameter("a", AuditEvent.ReadContent).list().size();
    }

    @Test
    void flushWaitsForEventsTheWriterAlreadyTookOffTheQueue() throws Exception {
        String g = newRoot("flush race");
        AuditQueue q = AuditQueue.ofCapacity(10_000);
        int threads = 8, perThread = 2, rounds = 400;
        // CPU load, so the writer is descheduled between taking an event off the queue and counting it in flight
        java.util.concurrent.atomic.AtomicBoolean stop = new java.util.concurrent.atomic.AtomicBoolean();
        List<Thread> hogs = new ArrayList<>();
        for (int i = 0; i < Runtime.getRuntime().availableProcessors() * 2; i++) {
            Thread h = new Thread(() -> {
                long x = 0;
                while (!stop.get()) {
                    x += System.nanoTime();
                }
            });
            h.setDaemon(true);
            h.start();
            hogs.add(h);
        }
        try {
        for (int round = 0; round < rounds; round++) {
            CountDownLatch go = new CountDownLatch(1);
            List<Thread> ts = new ArrayList<>();
            for (int t = 0; t < threads; t++) {
                final int tn = t;
                Thread th = new Thread(() -> {
                    try {
                        go.await();
                    } catch (InterruptedException ie) {
                        return;
                    }
                    for (int i = 0; i < perThread; i++) {
                        q.submit(new AuditEvent(new Date(), "p" + tn + "-" + i, AuditEvent.ReadContent, g, g, null, null, null));
                    }
                });
                th.start();
                ts.add(th);
            }
            go.countDown();
            for (Thread th : ts) {
                th.join();
            }
            q.flush();
            long expected = (long) (round + 1) * threads * perThread;
            assertEquals(expected, count(g), "events persisted when flush returned, round " + round);
        }
        } finally {
            stop.set(true);
        }
    }

    /** Same contract, sampled tightly: once pending() says 0, everything submitted must already be written. */
    @Test
    void pendingNeverReportsZeroWhileASubmittedEventIsUnwritten() throws Exception {
        String g = newRoot("pending race");
        AuditQueue q = AuditQueue.ofCapacity(10_000);
        int violations = 0;
        int rounds = 300;
        for (int round = 1; round <= rounds; round++) {
            q.submit(new AuditEvent(new Date(), "p" + round, AuditEvent.ReadContent, g, g, null, null, null));
            long deadline = System.nanoTime() + 10_000_000_000L;
            while (System.nanoTime() < deadline) {
                if (q.pending() == 0) {
                    if (q.written() < round) {
                        violations++;
                    }
                    break;
                }
            }
        }
        assertEquals(0, violations, "pending() was 0 while a submitted event was not yet written");
    }
}
