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
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * HITORRO-106: finds (and on request deletes) the files of a file store that no Content row references. Administrators
 * only. Safe while the DMS is in use: files younger than the minimum age (by modification time; the store writes every
 * file itself, so a new file has a new time) are left alone, since an upload in flight has its file before its row.
 * Every candidate is checked against the database again just before it is removed, and nothing outside the store root
 * is ever touched. Only {@link StoreType#File} stores are scanned.
 *
 * <p>Fails closed. The reference set (every Content row's file, of every store) is loaded before anything is deleted;
 * a query error aborts the run. A file counts as referenced when a row of any store names it, by its path under that
 * store's root or, for rows whose store is unknown (a renamed store), by its relative name. Directories that are the
 * root of another store are not entered. A real run deletes nothing in a store none of whose files is referenced (a
 * DMS pointed at the wrong or an empty database would otherwise wipe the store); that store is reported as refused.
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
        References refs = References.load(admin, stores);   // throws on any error: nothing is deleted
        List<SweepReport.StoreReport> reports = new ArrayList<>();
        List<String> sample = new ArrayList<>();
        for (Store st : stores) {
            if (st.getStoreTypeType() != StoreType.File || st.getRootPathPath() == null
                    || (onlyStore != null && !onlyStore.equals(st.getName()))) {
                continue;
            }
            reports.add(sweepStore(admin, st, refs, delete, minAge, sample, sampleLimit));
        }
        return new SweepReport(!delete, minAge, reports, sample);
    }

    /** Every Content row's file: real paths under known store roots, and bare names of rows whose store is unknown. */
    private static final class References {
        final Set<Path> roots = new HashSet<>();
        final Set<Path> paths = new HashSet<>();
        final Set<String> unresolved = new HashSet<>();

        static References load(DMSSession s, List<Store> stores) {
            References r = new References();
            Map<String, List<Path>> rootsByKey = new HashMap<>();
            for (Store st : stores) {
                List<Path> forms = FileReaper.rootForms(st);
                if (forms.isEmpty()) {
                    continue;
                }
                r.roots.addAll(forms);
                rootsByKey.put(st.getSoftGuid(), forms);
                rootsByKey.put(st.getName(), forms);
            }
            for (Object[] row : s.createUnsecuredQuery("select c.storeName, c.fileName from Content c where c.fileName is not null", Object[].class).list()) {
                String name = FileReaper.bare((String) row[1]);
                List<Path> forms = row[0] == null ? null : rootsByKey.get((String) row[0]);
                if (forms == null) {
                    r.unresolved.add(name);
                    continue;
                }
                for (Path root : forms) {
                    r.paths.add(root.resolve(name).normalize());
                }
            }
            return r;
        }

        boolean referenced(Path file, String rel) {
            return paths.contains(file) || unresolved.contains(rel);
        }
    }

    private record Candidate(Path file, String rel, long size) {
    }

    private static SweepReport.StoreReport sweepStore(DMSSession s, Store store, References refs, boolean delete, Duration minAge,
                                                      List<String> sample, int sampleLimit) {
        Path root = FileReaper.rootOf(store);
        long[] n = new long[8];   // scanned, orphans, orphanBytes, tooNew, deleted, deletedBytes, failed, referenced
        Instant cutoff = Instant.now().minus(minAge);
        Path realRoot;
        try {
            if (!Files.isDirectory(root)) {
                return new SweepReport.StoreReport(store.getName(), 0, 0, 0, 0, 0, 0, 0, false);
            }
            realRoot = root.toRealPath();
        } catch (IOException e) {
            Log.util.error("orphan sweep: cannot read store %s: %s", store.getName(), e.getMessage());
            return new SweepReport.StoreReport(store.getName(), 0, 0, 0, 0, 0, 0, 1, false);
        }
        List<Candidate> candidates = new ArrayList<>();
        try {
            Files.walkFileTree(realRoot, new SimpleFileVisitor<>() {
                @Override
                public FileVisitResult preVisitDirectory(Path d, BasicFileAttributes attrs) {
                    // another store's root (nested, or reached another way) is that store's business
                    return !d.equals(realRoot) && refs.roots.contains(d) ? FileVisitResult.SKIP_SUBTREE : FileVisitResult.CONTINUE;
                }

                @Override
                public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) {
                    if (!attrs.isRegularFile() || attrs.isSymbolicLink()) {
                        return FileVisitResult.CONTINUE;   // never follow or remove links
                    }
                    n[0]++;
                    String rel = realRoot.relativize(file).toString().replace('\\', '/');
                    if (refs.referenced(file, rel) || refs.referenced(root.resolve(rel).normalize(), rel)) {
                        n[7]++;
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
                    candidates.add(new Candidate(file, rel, attrs.size()));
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
            if (delete) {
                // an incomplete walk is reported, nothing is deleted
                return report(store, n, true);
            }
        }
        boolean refused = delete && !candidates.isEmpty() && n[7] == 0;
        if (refused) {
            Log.util.error("orphan sweep: store %s has %s old files and the database references none of them; refusing to delete "
                    + "(wrong or empty database?). Remove them by hand if they really are orphans.", store.getName(), candidates.size());
        } else if (delete) {
            for (Candidate c : candidates) {
                deleteOrphan(s, realRoot, c, n);
            }
        }
        return report(store, n, refused);
    }

    private static SweepReport.StoreReport report(Store store, long[] n, boolean refused) {
        return new SweepReport.StoreReport(store.getName(), n[0], n[1], n[2], n[3], n[4], n[5], n[6], refused);
    }

    private static void deleteOrphan(DMSSession s, Path realRoot, Candidate c, long[] n) {
        try {
            // nothing outside the root and no links, whatever happened since the walk
            if (Files.isSymbolicLink(c.file()) || !c.file().getParent().toRealPath().startsWith(realRoot)) {
                n[6]++;
                return;
            }
            // a row may have been written since the scan (any store whose root holds the file)
            if (FileReaper.isReferencedNow(s, c.file())) {
                n[1]--;
                n[2] -= c.size();
                return;
            }
            Files.delete(c.file());
            n[4]++;
            n[5] += c.size();
        } catch (IOException | RuntimeException e) {
            n[6]++;
            Log.util.error("orphan sweep: %s not removed: %s", c.rel(), e.getMessage());
        }
    }
}
