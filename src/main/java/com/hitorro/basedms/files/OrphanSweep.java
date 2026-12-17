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

import com.hitorro.base.objects.Store;
import com.hitorro.base.objects.StoreType;
import com.hitorro.basedms.Log;
import com.hitorro.basedms.exceptions.AccessDeniedException;
import com.hitorro.basedms.session.DMSSession;

import java.io.IOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * HITORRO-106: finds (and on request deletes) the files of a file store that no Content row references. Administrators
 * only. Safe while the DMS is in use: files younger than the minimum age are left alone (an upload in flight has its
 * file before its row), every candidate is checked against the database again just before it is removed, and nothing
 * outside the store root is ever touched. Only {@link StoreType#File} stores are scanned.
 */
public final class OrphanSweep {
    /** The default, and the API's lower limit, for the age a file must have to be a candidate. */
    public static final Duration DEFAULT_MIN_AGE = Duration.ofHours(1);
    static final int SAMPLE_LIMIT = 1000;

    private OrphanSweep() {
    }

    /** A dry run or a delete with the default minimum age of one hour. */
    public static SweepReport run(DMSSession admin, boolean delete) {
        return run(admin, delete, DEFAULT_MIN_AGE);
    }

    public static SweepReport run(DMSSession admin, boolean delete, Duration minAge) {
        return run(admin, delete, minAge, null, SAMPLE_LIMIT);
    }

    /** As above, limited to one store (null: all) and listing up to {@code sampleLimit} orphan paths ("store:relative/name"). */
    public static SweepReport run(DMSSession admin, boolean delete, Duration minAge, String onlyStore, int sampleLimit) {
        var p = admin.getPrincipal();
        if (p == null || p.isAnonymous() || !(p.isAdmin() || p.isSystem())) {
            throw new AccessDeniedException("only administrators may sweep orphaned files");
        }
        if (minAge == null || minAge.isNegative()) {
            throw new IllegalArgumentException("minAge must not be negative");
        }
        if (delete) {
            FileReaper.retryPending();
        }
        List<Store> stores = admin.createUnsecuredQuery("from Store s order by s.name", Store.class).list();
        List<SweepReport.StoreReport> reports = new ArrayList<>();
        List<String> sample = new ArrayList<>();
        for (Store st : stores) {
            if (st.getStoreTypeType() != StoreType.File || st.getRootPathPath() == null
                    || (onlyStore != null && !onlyStore.equals(st.getName()))) {
                continue;
            }
            reports.add(sweepStore(admin, st, delete, minAge, sample, sampleLimit));
        }
        return new SweepReport(!delete, minAge, reports, sample);
    }

    private static SweepReport.StoreReport sweepStore(DMSSession s, Store store, boolean delete, Duration minAge, List<String> sample, int sampleLimit) {
        Path root = FileReaper.rootOf(store);
        String guid = store.getSoftGuid();
        Set<String> referenced = new HashSet<>();
        for (String n : s.createUnsecuredQuery("select c.fileName from Content c where c.storeName = :s and c.fileName is not null", String.class)
                .setParameter("s", guid).list()) {
            referenced.add(FileReaper.bare(n));
        }
        long[] n = new long[7];   // scanned, orphans, orphanBytes, tooNew, deleted, deletedBytes, failed
        Instant cutoff = Instant.now().minus(minAge);
        Path realRoot;
        try {
            if (!Files.isDirectory(root)) {
                return new SweepReport.StoreReport(store.getName(), 0, 0, 0, 0, 0, 0, 0);
            }
            realRoot = root.toRealPath();
        } catch (IOException e) {
            Log.util.error("orphan sweep: cannot read store %s: %s", store.getName(), e.getMessage());
            return new SweepReport.StoreReport(store.getName(), 0, 0, 0, 0, 0, 0, 1);
        }
        try {
            Files.walkFileTree(realRoot, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                    if (!attrs.isRegularFile() || attrs.isSymbolicLink()) {
                        return FileVisitResult.CONTINUE;   // never follow or remove links
                    }
                    n[0]++;
                    String rel = realRoot.relativize(file).toString().replace('\\', '/');
                    if (referenced.contains(rel)) {
                        return FileVisitResult.CONTINUE;
                    }
                    if (attrs.lastModifiedTime().toInstant().isAfter(cutoff)) {
                        n[3]++;
                        return FileVisitResult.CONTINUE;
                    }
                    n[1]++;
                    n[2] += attrs.size();
                    if (sample.size() < sampleLimit) {
                        sample.add(store.getName() + ":" + rel);
                    }
                    if (delete) {
                        deleteOrphan(s, guid, realRoot, file, rel, attrs.size(), n);
                    }
                    return FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFileFailed(Path file, IOException e) {
                    return FileVisitResult.CONTINUE;
                }
            });
        } catch (IOException e) {
            Log.util.error("orphan sweep: walking store %s failed: %s", store.getName(), e.getMessage());
            n[6]++;
        }
        return new SweepReport.StoreReport(store.getName(), n[0], n[1], n[2], n[3], n[4], n[5], n[6]);
    }

    private static void deleteOrphan(DMSSession s, String guid, Path realRoot, Path file, String rel, long size, long[] n) {
        try {
            // nothing outside the root, whatever the walk produced
            if (!file.toRealPath(LinkOption.NOFOLLOW_LINKS).startsWith(realRoot)) {
                return;
            }
            // a row may have been written since the scan
            if (FileReaper.isReferenced(s, guid, rel)) {
                n[1]--;
                n[2] -= size;
                return;
            }
            Files.delete(file);
            n[4]++;
            n[5] += size;
        } catch (IOException | RuntimeException e) {
            n[6]++;
            Log.util.error("orphan sweep: %s not removed: %s", rel, e.getMessage());
        }
    }
}
