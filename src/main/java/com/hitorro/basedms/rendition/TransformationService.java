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

import com.hitorro.base.objects.Content;
import com.hitorro.base.objects.Format;
import com.hitorro.basedms.session.DMSSession;
import com.hitorro.basedms.transformer.ConvertionEdge;
import com.hitorro.basedms.transformer.TransformMethod;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * What the server can make of a format: the formats reachable from its MIME type through the conversion edges whose
 * converter is installed right now (not cached: availability changes). Nothing is listed by source format here; the
 * edges come from {@link RenditionService#edges}, availability from {@link RenditionService#methods}, the formats from
 * the registry ({@link FormatService}).
 */
public final class TransformationService {
    /** A modifier for image targets: a square of the first page. */
    public static final String ThumbModifier = "thumb_{size}";
    /** A modifier for image targets of a PDF: one page. */
    public static final String PageModifier = "page_{number}";

    /** One target. {@code viaChain}: more than one converter run is needed. {@code modifiers}: patterns that may be asked with it. */
    public record Transformation(String targetFormat, String mimeType, boolean viaChain, List<String> modifiers) {
    }

    private TransformationService() {
    }

    /** The targets for a format, or null when the registry has no such format. */
    public static List<Transformation> forFormat(DMSSession s, String formatName) {
        Format source = FormatService.findAsSystem(formatName);
        return source == null ? null : from(s, source.getMimeType());
    }

    /** The targets for the format of a content the principal may read (the content's real format, resolved from its type when unset). */
    public static List<Transformation> forContent(DMSSession user, long contentId) {
        RenditionService.ownerGuid(user, contentId);   // read access, or AccessDeniedException
        Content c = (Content) user.getSingleObjectById(Content.class, contentId);
        Format f = FormatService.resolve(user, c);
        String mime = f != null ? f.getMimeType() : FormatService.mimeOf(c);
        return from(user, mime);
    }

    static List<Transformation> from(DMSSession s, String sourceMime) {
        List<Transformation> out = new ArrayList<>();
        if (sourceMime == null) {
            return out;
        }
        String from = sourceMime.toLowerCase(Locale.ROOT).strip();
        Map<String, List<String>> next = new HashMap<>();
        Map<String, Boolean> usable = new HashMap<>();
        for (ConvertionEdge e : RenditionService.edges.get()) {
            if (e.getSourceMimeType() == null || e.getTargetMimeType() == null || !available(e, usable)) {
                continue;
            }
            next.computeIfAbsent(lower(e.getSourceMimeType()), k -> new ArrayList<>()).add(lower(e.getTargetMimeType()));
        }
        Map<String, Integer> depth = new HashMap<>();
        ArrayDeque<String> queue = new ArrayDeque<>();
        depth.put(from, 0);
        queue.add(from);
        List<String> order = new ArrayList<>();
        while (!queue.isEmpty()) {
            String at = queue.poll();
            for (String t : next.getOrDefault(at, List.of())) {
                if (!depth.containsKey(t)) {
                    depth.put(t, depth.get(at) + 1);
                    queue.add(t);
                    order.add(t);
                }
            }
        }
        Set<String> seen = new HashSet<>();
        for (String mime : order) {
            Format target = FormatService.forMimeAsSystem(mime);
            if (target == null || !seen.add(target.getName())) {
                continue;
            }
            List<String> modifiers = new ArrayList<>();
            if (mime.startsWith("image/")) {
                modifiers.add(ThumbModifier);
                if (from.equals("application/pdf")) {
                    modifiers.add(PageModifier);
                }
            }
            out.add(new Transformation(target.getName(), target.getMimeType(), depth.get(mime) > 1, modifiers));
        }
        out.sort(java.util.Comparator.comparing(Transformation::targetFormat));
        return out;
    }

    private static boolean available(ConvertionEdge e, Map<String, Boolean> memo) {
        String name = e.getTransformerMethod();
        return memo.computeIfAbsent(name == null ? "" : name, n -> {
            TransformMethod m = n.isEmpty() ? null : RenditionService.methods.apply(n);
            try {
                return m != null && m.ensureServiceAvailable();
            } catch (RuntimeException ex) {
                return false;
            }
        });
    }

    private static String lower(String s) {
        return s.toLowerCase(Locale.ROOT).strip();
    }
}
