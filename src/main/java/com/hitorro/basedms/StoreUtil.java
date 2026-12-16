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
package com.hitorro.basedms;

import com.hitorro.base.objects.Store;
import com.hitorro.base.objects.StoreType;
import com.hitorro.basedms.cache.StoreCache;

import java.util.function.Function;

/**
 * Set of utilities for File Store objects.
 *
 * @author chris
 */
public class StoreUtil {
    private static StoreCache s_storeCache = null;

    /**
     * Drops the cached store registry; the next lookup reloads it from the database. For tests and reconfiguration;
     * safe to call at any time, also before the first use. DMSSession calls it when a Store is persisted, updated or
     * deleted.
     */
    public static synchronized void reset() {
        s_storeCache = null;
    }

    public synchronized static Store getDefaultStore() {
        return lookup(StoreCache::getDefaultStore);
    }

    public synchronized static Store getStore(String name) {
        return lookup(c -> c.getStore(name));
    }

    public synchronized static Store getStoreByGuid(String name) {
        return lookup(c -> c.getStoreByGuid(name));
    }

    public synchronized static Store getBlobStore() {
        return lookup(c -> c.getStore(StoreType.Blob.name()));
    }

    public synchronized static Store getLinkStore() {
        return lookup(c -> c.getStore(StoreType.Link.name()));
    }

    /**
     * HITORRO-89: a registry read on an empty database (before the bootstrap creates the default store) must not stay
     * stale for the JVM's life. A miss on the cached registry reloads it once from the database and asks again.
     */
    private static Store lookup(Function<StoreCache, Store> finder) {
        ensureStoreCache();
        Store found = finder.apply(s_storeCache);
        if (found == null) {
            StoreCache fresh = new StoreCache();
            fresh.load();
            s_storeCache = fresh;
            found = finder.apply(fresh);
        }
        return found;
    }

    private static void ensureStoreCache() {
        if (s_storeCache == null) {
            s_storeCache = new StoreCache();
            s_storeCache.load();
        }
    }
}

