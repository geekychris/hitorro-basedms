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
package com.hitorro.basedms.files;

import java.time.Duration;
import java.util.List;

/** HITORRO-106: what an {@link OrphanSweep} found (and, unless it was a dry run, removed). */
public record SweepReport(boolean dryRun, Duration minAge, List<StoreReport> stores, List<String> sample) {
    /**
     * Per file store: scanned files, orphans (unreferenced and old enough), too-new files skipped, and what was deleted.
     * {@code refused}: a real run deleted nothing here because the database references none of the store's files.
     */
    public record StoreReport(String store, long scanned, long orphanCount, long orphanBytes, long skippedTooNew,
                              long deletedCount, long deletedBytes, long failedCount, boolean refused) {
    }

    public long scanned() { return stores.stream().mapToLong(StoreReport::scanned).sum(); }
    public long orphanCount() { return stores.stream().mapToLong(StoreReport::orphanCount).sum(); }
    public long orphanBytes() { return stores.stream().mapToLong(StoreReport::orphanBytes).sum(); }
    public long skippedTooNew() { return stores.stream().mapToLong(StoreReport::skippedTooNew).sum(); }
    public long deletedCount() { return stores.stream().mapToLong(StoreReport::deletedCount).sum(); }
    public long deletedBytes() { return stores.stream().mapToLong(StoreReport::deletedBytes).sum(); }
    public long failedCount() { return stores.stream().mapToLong(StoreReport::failedCount).sum(); }
    /** The stores a real run refused to touch (see {@link StoreReport#refused()}). */
    public List<String> refusedStores() { return stores.stream().filter(StoreReport::refused).map(StoreReport::store).toList(); }
}
