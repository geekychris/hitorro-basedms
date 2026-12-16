/*
 * Copyright (c) 2006-2025 Chris Collins
 *
 * Permission is hereby granted, free of charge, to any person obtaining a copy
 * of this software and associated documentation files (the "Software"), to deal
 * in the Software without restriction, including without limitation the rights
 * to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
 * copies of the Software, and to permit persons to whom the Software is
 * furnished to do so, subject to the following conditions:
 *
 * The above copyright notice and this permission notice shall be included in all
 * copies or substantial portions of the Software.
 *
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
 * IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
 * FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
 * AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
 * LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
 * OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
 * SOFTWARE.
 */
package com.hitorro.basedms.queue;

import com.hitorro.base.objects.AuditEvent;
import com.hitorro.basedms.session.DMSSession;
import com.hitorro.basedms.session.DMSSessionFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * Carries read-content audit events from request threads to one daemon writer that inserts them in batches in its own
 * system session. The queue is bounded: when it is full the caller writes its event itself, synchronously, so an
 * event is never dropped for lack of room. What can be lost is the content of the queue if the JVM dies; that is the
 * price of not slowing downloads and is limited to read events (every other action is written in the transaction of
 * its change). {@link #flush()} waits until everything queued so far is written (tests, shutdown).
 */
public final class AuditQueue {
    private static final AuditQueue INSTANCE = new AuditQueue(10_000);
    private static final int Batch = 200;

    private final BlockingQueue<AuditEvent> queue;
    private final Object lock = new Object();
    private Thread writer;
    /** Events submitted and not yet written (queued, taken by the writer, or being written synchronously). */
    private final java.util.concurrent.atomic.AtomicInteger outstanding = new java.util.concurrent.atomic.AtomicInteger();
    private volatile long written = 0;
    private volatile long synchronousFallbacks = 0;
    private volatile boolean paused = false;

    AuditQueue(int capacity) {
        queue = new ArrayBlockingQueue<>(capacity);
    }

    public static AuditQueue get() {
        return INSTANCE;
    }

    /** A queue of its own, for tests of the full-queue path. */
    public static AuditQueue ofCapacity(int capacity) {
        return new AuditQueue(capacity);
    }

    public void submit(AuditEvent e) {
        ensureWriter();
        // counted before it is queued, so there is no instant at which an unwritten event is invisible to pending()
        outstanding.incrementAndGet();
        boolean queued = false;
        try {
            queued = queue.offer(e);
            if (!queued) {
                synchronousFallbacks++;
                writeBatch(List.of(e));
            }
        } finally {
            if (!queued) {
                outstanding.decrementAndGet();
            }
        }
    }

    /** Hold the writer (tests: makes the queue fill up). */
    public void pause(boolean p) {
        paused = p;
    }

    public long synchronousFallbacks() {
        return synchronousFallbacks;
    }

    public long written() {
        return written;
    }

    public int pending() {
        return outstanding.get();
    }

    /** Wait until everything submitted so far is written. */
    public void flush() {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        paused = false;
        while (pending() > 0 && System.nanoTime() < deadline) {
            try {
                Thread.sleep(5);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
                return;
            }
        }
    }

    private void ensureWriter() {
        synchronized (lock) {
            if (writer == null || !writer.isAlive()) {
                writer = new Thread(this::run, "dms-audit-writer");
                writer.setDaemon(true);
                writer.start();
            }
        }
    }

    private void run() {
        List<AuditEvent> batch = new ArrayList<>();
        while (true) {
            try {
                if (paused) {
                    Thread.sleep(10);
                    continue;
                }
                AuditEvent first = queue.poll(1, TimeUnit.SECONDS);
                if (first == null) {
                    continue;
                }
                batch.add(first);
                queue.drainTo(batch, Batch - 1);
                writeBatch(batch);
            } catch (InterruptedException ie) {
                return;
            } catch (RuntimeException e) {
                com.hitorro.util.core.Log.dmssession.error("audit queue could not write %s event(s): %s", batch.size(), e.getMessage());
            } finally {
                outstanding.addAndGet(-batch.size());
                batch.clear();
            }
        }
    }

    private void writeBatch(List<AuditEvent> events) {
        DMSSession s = ((DMSSessionFactory) DMSSessionFactory.getFactory()).getSystemSession();
        try {
            for (AuditEvent e : events) {
                s.persistSupport(e);
            }
            s.commit();
            written += events.size();
        } catch (RuntimeException ex) {
            s.rollbackAndClose();
            throw ex;
        } finally {
            s.close();
        }
    }
}
