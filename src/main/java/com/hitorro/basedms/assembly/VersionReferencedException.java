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
 * A version cannot be deleted because an assembly or an early-bound containment row names it. It lists the assemblies
 * and the parents the caller may browse, and counts the rest, so it never confirms what the caller may not see.
 */
public class VersionReferencedException extends RuntimeException {
    private final List<String> assemblies;
    private final int hiddenAssemblies;
    private final List<String> parents;
    private final int hiddenParents;

    public VersionReferencedException(String guid, List<String> assemblies, int hiddenAssemblies, List<String> parents, int hiddenParents) {
        super(message(guid, assemblies, hiddenAssemblies, parents, hiddenParents));
        this.assemblies = List.copyOf(assemblies);
        this.hiddenAssemblies = hiddenAssemblies;
        this.parents = List.copyOf(parents);
        this.hiddenParents = hiddenParents;
    }

    private static String message(String guid, List<String> assemblies, int hiddenAssemblies, List<String> parents, int hiddenParents) {
        StringBuilder sb = new StringBuilder("cannot delete ").append(guid).append(": ");
        if (!assemblies.isEmpty() || hiddenAssemblies > 0) {
            sb.append("it is part of the assembly ").append(String.join(", ", assemblies));
            if (hiddenAssemblies > 0) {
                sb.append(assemblies.isEmpty() ? "" : " and ").append(hiddenAssemblies).append(" more you cannot see");
            }
        }
        if (!parents.isEmpty() || hiddenParents > 0) {
            if (sb.charAt(sb.length() - 1) != ' ') {
                sb.append("; ");
            }
            sb.append("it is the fixed version of a child of ").append(String.join(", ", parents));
            if (hiddenParents > 0) {
                sb.append(parents.isEmpty() ? "" : " and ").append(hiddenParents).append(" more you cannot see");
            }
        }
        return sb.toString();
    }

    /** The names of the assemblies the caller may browse. */
    public List<String> getAssemblies() {
        return assemblies;
    }

    public int getHiddenAssemblies() {
        return hiddenAssemblies;
    }

    /** The guids of the parent versions the caller may browse. */
    public List<String> getParents() {
        return parents;
    }

    public int getHiddenParents() {
        return hiddenParents;
    }
}
