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

import com.hitorro.base.objects.Content;
import com.hitorro.base.objects.PendingFileDelete;
import com.hitorro.base.objects.Store;
import com.hitorro.base.objects.StoreType;
import com.hitorro.basedms.Log;
import com.hitorro.basedms.StoreUtil;
import com.hitorro.basedms.session.DMSSession;
import com.hitorro.basedms.session.DMSSessionFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * HITORRO-106: removes the content files of deleted rows from a file store.
 *
 * <p>A delete {@link #enqueue queues} the files of the rows it removes as {@link PendingFileDelete} rows in its own
 * transaction. After the commit {@link #reapAfterCommit()} works through the queue in a session of its own: a file that
 * some Content row still references (same store and file name: a shared blob) is kept and its queue row dropped; any
 * other is deleted. A failed delete is recorded on the queue row (attempts, last error) and never reaches the caller;
 * every later reap and sweep, and {@link #retryPending()}, tries it again. The reference check is always made against
 * the Content table, never the advisory reference count column.
 */
public final class FileReaper {
    private FileReaper() {
    }

    /** Queues the files of these (about to be removed) rows in the session's transaction. Only File stores are touched. */
    public static void enqueue(DMSSession session, Collection<Content> doomed) {
        Set<String> seen = new LinkedHashSet<>();
        for (Content c : doomed) {
            String name = c.getFileName();
            String storeGuid = c.getStoreName();
            if (name == null || name.isBlank() || storeGuid == null || !isFileStore(storeGuid)) {
                continue;
            }
            if (seen.add(storeGuid + "\u0000" + name)) {
                session.persistSupport(new PendingFileDelete(storeGuid, name));
            }
        }
    }

    /** Registers {@link #retryPending()} to run once the session's transaction has committed. */
    public static void reapAfterCommit(DMSSession session) {
        session.afterCommit(FileReaper::retryPending);
    }

    /**
     * Works through every queued file: keeps it if still referenced, else deletes it. Returns the number of files
     * deleted. Never throws: a failure is recorded on the queue row.
     */
    public static int retryPending() {
        int deleted = 0;
        DMSSession s = null;
        try {
            s = ((DMSSessionFactory) DMSSessionFactory.getFactory()).getSystemSession();
            List<PendingFileDelete> todo = s.createUnsecuredQuery("from PendingFileDelete p order by p.id", PendingFileDelete.class).list();
            for (PendingFileDelete p : todo) {
                try {
                    if (reap(s, p)) {
                        deleted++;
                    }
                } catch (RuntimeException e) {
                    Log.util.error("pending file delete %s failed: %s", p.getFileName(), e.getMessage());
                }
            }
            s.commit();
        } catch (RuntimeException e) {
            Log.util.error("file reaper failed: %s", e.getMessage());
        } finally {
            if (s != null) {
                try {
                    DMSSessionFactory.getFactory().rollbackClose(s);
                } catch (RuntimeException ignored) {
                    // best effort
                }
            }
        }
        return deleted;
    }

    /** True when the file was deleted; the queue row is removed when the file is gone or still referenced. */
    private static boolean reap(DMSSession s, PendingFileDelete p) {
        if (isReferenced(s, p.getStoreGuid(), p.getFileName())) {
            s.removeSupport(p);
            return false;
        }
        try {
            Store store = StoreUtil.getStoreByGuid(p.getStoreGuid());
            if (store == null || store.getStoreTypeType() != StoreType.File) {
                s.removeSupport(p);   // nothing we may delete
                return false;
            }
            deleteFile(store, p.getFileName());
            s.removeSupport(p);
            return true;
        } catch (IOException | RuntimeException e) {
            p.recordFailure(e.getClass().getSimpleName() + ": " + e.getMessage());
            return false;
        }
    }

    /** True when a Content row of this store names this file (with or without a leading slash). */
    public static boolean isReferenced(DMSSession s, String storeGuid, String fileName) {
        String bare = bare(fileName);
        Long n = s.createUnsecuredQuery("select count(c) from Content c where c.storeName = :s and (c.fileName = :a or c.fileName = :b)", Long.class)
                .setParameter("s", storeGuid).setParameter("a", bare).setParameter("b", "/" + bare).uniqueResult();
        return n != null && n > 0;
    }

    /** Deletes the file under the store root; a file that is already missing is success. Refuses names that leave the root. */
    static void deleteFile(Store store, String fileName) throws IOException {
        Path root = rootOf(store);
        Path file = root.resolve(bare(fileName)).normalize();
        if (!file.startsWith(root) || file.equals(root)) {
            throw new IOException("file name escapes the store root: " + fileName);
        }
        try {
            Files.delete(file);   // a non-empty directory is an error, never removed recursively
        } catch (NoSuchFileException e) {
            // already gone
        }
    }

    /** The store's root directory as an absolute, normalised path. */
    public static Path rootPathOf(Store store) {
        return rootOf(store);
    }

    static Path rootOf(Store store) {
        String p = store.getRootPathPath().getAbsolutePath();
        if (p.startsWith("file:")) {
            p = p.substring(5);
            while (p.startsWith("//")) {
                p = p.substring(1);
            }
        }
        return Path.of(p).toAbsolutePath().normalize();
    }

    static String bare(String fileName) {
        String f = fileName.replace('\\', '/');
        while (f.startsWith("/")) {
            f = f.substring(1);
        }
        return f;
    }

    private static boolean isFileStore(String storeGuid) {
        Store st = StoreUtil.getStoreByGuid(storeGuid);
        return st != null && st.getStoreTypeType() == StoreType.File && st.getRootPathPath() != null;
    }
}
