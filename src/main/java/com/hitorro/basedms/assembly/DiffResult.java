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
package com.hitorro.basedms.assembly;

import java.util.List;

/**
 * What differs between two assemblies, keyed by the node's lineage id. A node that moved and changed version is in
 * both lists. A node the caller cannot browse is {@code hidden}: it has its key, ids and paths, nothing else.
 */
public record DiffResult(List<Entry> added, List<Entry> removed, List<Entry> moved, List<Entry> changed) {
    /**
     * @param canonicalGuid the child's tree (null when hidden)
     * @param versionA      guid of the resolved version in the first assembly (null when absent or hidden)
     * @param versionB      the same in the second
     */
    public record Entry(String nodeKey, boolean hidden, String canonicalGuid, Long containmentIdA, Long containmentIdB,
                        String pathA, String pathB, String versionA, String versionB, String versionLabelA, String versionLabelB) {
    }

    public boolean isEmpty() {
        return added.isEmpty() && removed.isEmpty() && moved.isEmpty() && changed.isEmpty();
    }
}
