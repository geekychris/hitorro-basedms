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

import java.util.Collection;

/**
 * Numbers the branches of a version. A branch child of version {@code 1.0} is labelled {@code 1.0.N.0}; N counts up
 * per parent, from 1. N is the highest existing branch number plus one, so deleting a branch never frees its number
 * for another branch of the same version. The first branch agrees with {@code VersioningUtil.getBranch}.
 */
public final class BranchLabels {
    private BranchLabels() {
    }

    /**
     * @param parentLabel   the numeric label of the version that gets a branch, e.g. "1.0"
     * @param siblingLabels the numeric labels of its existing branch children (may be empty)
     */
    public static String next(String parentLabel, Collection<String> siblingLabels) {
        String prefix = parentLabel + ".";
        int max = 0;
        if (siblingLabels != null) {
            for (String l : siblingLabels) {
                int n = branchNumber(prefix, l);
                if (n > max) {
                    max = n;
                }
            }
        }
        return prefix + (max + 1) + ".0";
    }

    /** The branch number N of a label like {@code <prefix>N.M...}, or 0 when the label is not under that prefix. */
    static int branchNumber(String prefix, String label) {
        if (label == null || !label.startsWith(prefix)) {
            return 0;
        }
        String rest = label.substring(prefix.length());
        int dot = rest.indexOf('.');
        String n = dot < 0 ? rest : rest.substring(0, dot);
        try {
            return Integer.parseInt(n);
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    /** Is this label the label of a version on a branch (an even number of segments, four or more)? */
    public static boolean isBranchLabel(String label) {
        return label != null && label.split("\\.").length >= 4;
    }

    /** The next label on a branch: the last segment counts up ("1.0.1.0" gives "1.0.1.1"). */
    public static String nextOnBranch(String label) {
        int dot = label.lastIndexOf('.');
        try {
            return label.substring(0, dot + 1) + (Integer.parseInt(label.substring(dot + 1)) + 1);
        } catch (RuntimeException e) {
            return label + ".1";
        }
    }
}
