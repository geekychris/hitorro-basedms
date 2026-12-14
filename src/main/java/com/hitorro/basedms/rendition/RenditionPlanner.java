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
package com.hitorro.basedms.rendition;

import com.hitorro.basedms.transformer.ConvertionEdge;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Finds the shortest chain of {@link ConvertionEdge}s from one MIME type to another (breadth first, one transformer
 * run per edge). Ties are broken the same way every time: the edges out of a type are tried in the order of their
 * target MIME type, transformer name, method and arguments. It does not ask whether a transformer is installed: a
 * missing one is a failure of the rendition (recorded on it), not a reason to plan another way or none.
 */
public final class RenditionPlanner {
    private RenditionPlanner() {
    }

    private static final Comparator<ConvertionEdge> Order = Comparator
            .comparing((ConvertionEdge e) -> lower(e.getTargetMimeType()))
            .thenComparing(e -> nz(e.getTransformerName()))
            .thenComparing(e -> nz(e.getTransformerMethod()))
            .thenComparing(e -> nz(e.getMethodArgs()));

    private static String lower(String s) {
        return s == null ? "" : s.toLowerCase(Locale.ROOT).strip();
    }

    private static String nz(String s) {
        return s == null ? "" : s;
    }

    /**
     * @param atLeastOne when the two MIME types are equal: still make a step (a thumbnail of a PNG is a PNG made by a
     *                   transformer), instead of the empty path
     * @return the edges in order; an empty list when there is nothing to do; null when there is no way
     */
    public static List<ConvertionEdge> shortestPath(List<ConvertionEdge> edges, String fromMime, String toMime, boolean atLeastOne) {
        String from = lower(fromMime);
        String to = lower(toMime);
        if (from.isEmpty() || to.isEmpty()) {
            return null;
        }
        if (from.equals(to) && !atLeastOne) {
            return List.of();
        }
        Map<String, List<ConvertionEdge>> out = new HashMap<>();
        for (ConvertionEdge e : edges) {
            out.computeIfAbsent(lower(e.getSourceMimeType()), k -> new ArrayList<>()).add(e);
        }
        out.values().forEach(l -> l.sort(Order));
        Map<String, ConvertionEdge> via = new HashMap<>();   // mime -> the edge that first reached it
        ArrayDeque<String> queue = new ArrayDeque<>();
        queue.add(from);
        boolean reachedTarget = false;
        while (!queue.isEmpty() && !reachedTarget) {
            String at = queue.poll();
            for (ConvertionEdge e : out.getOrDefault(at, List.of())) {
                String next = lower(e.getTargetMimeType());
                if (next.equals(to) && !via.containsKey(to)) {
                    via.put(to, e);
                    reachedTarget = true;
                    break;
                }
                if (!via.containsKey(next) && !next.equals(from)) {
                    via.put(next, e);
                    queue.add(next);
                }
            }
        }
        if (!via.containsKey(to)) {
            return null;
        }
        List<ConvertionEdge> path = new ArrayList<>();
        String at = to;
        int guard = 0;
        while (guard++ < 64) {
            ConvertionEdge e = via.get(at);
            path.add(e);
            at = lower(e.getSourceMimeType());
            if (at.equals(from)) {
                break;
            }
        }
        Collections.reverse(path);
        return path;
    }
}
