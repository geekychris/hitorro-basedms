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

import com.hitorro.base.objects.VersionableObject;
import com.hitorro.basedms.session.DMSSession;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/**
 * Reads of the version tree that need the database: the branch children of a version, the head of the main line.
 * Branch children are the versions whose {@code parentVersion} is the version and that are not its {@code
 * nextVersion}. Internal integrity work: it sees every version whatever the principal may read.
 */
public final class VersionTree {
    private VersionTree() {
    }

    public static boolean same(VersionableObject a, VersionableObject b) {
        if (a == null || b == null) {
            return false;
        }
        return a == b || (a.getId() != null && a.getId().equals(b.getId()));
    }

    /** The branch children of v, ordered by numeric label (numerically by segment), then id. */
    public static List<VersionableObject> branchChildren(DMSSession session, VersionableObject v) {
        List<VersionableObject> out = new ArrayList<>();
        if (v.getId() == null) {
            return out;
        }
        for (VersionableObject c : session.withoutAccessFilter(() -> session.createUnsecuredQuery(
                "select c from VersionableObject c where c.parentVersion = :p", VersionableObject.class)
                .setParameter("p", v).list())) {
            if (!same(c, v.getNextVersion()) && !same(c, v)) {
                out.add(c);
            }
        }
        out.sort(Comparator.comparing((VersionableObject c) -> c.getVersionLabel(), VersionTree::compareLabels)
                .thenComparing(VersionableObject::getId, Comparator.nullsLast(Comparator.naturalOrder())));
        return out;
    }

    /** Compare "1.0.2.0" and "1.0.10.0" segment by segment as numbers. */
    public static int compareLabels(String a, String b) {
        String[] x = Objects.toString(a, "").split("\\.");
        String[] y = Objects.toString(b, "").split("\\.");
        for (int i = 0; i < Math.max(x.length, y.length); i++) {
            long p = i < x.length ? num(x[i]) : -1;
            long q = i < y.length ? num(y[i]) : -1;
            if (p != q) {
                return Long.compare(p, q);
            }
        }
        return 0;
    }

    private static long num(String s) {
        try {
            return Long.parseLong(s);
        } catch (NumberFormatException e) {
            return Long.MAX_VALUE;
        }
    }

    /** The head of the main line of v's tree: from the root, follow nextVersion. */
    public static VersionableObject mainLineHead(VersionableObject v) {
        VersionableObject root = v.getCanonical() != null ? v.getCanonical() : v;
        VersionableObject h = root;
        int guard = 0;
        while (h.getNextVersion() != null && guard++ < 100000) {
            h = h.getNextVersion();
        }
        return h;
    }

    /** Is v on the main line (the chain of nextVersion from the root)? */
    public static boolean isMainLine(VersionableObject v) {
        VersionableObject cur = v;
        int guard = 0;
        while (cur.getParentVersion() != null && guard++ < 100000) {
            VersionableObject p = cur.getParentVersion();
            if (!same(p.getNextVersion(), cur)) {
                return false;
            }
            cur = p;
        }
        return true;
    }
}
