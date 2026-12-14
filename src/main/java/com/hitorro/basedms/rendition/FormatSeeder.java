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

import com.hitorro.base.objects.Format;
import com.hitorro.basedms.session.DMSSession;
import com.hitorro.basedms.transformer.ConvertionEdge;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeSet;

/**
 * Creates the {@link Format} rows: one per MIME type the transformer graph ({@link ConvertionEdge}s) mentions, plus
 * the named variants ({@code png_thumb}). Safe to run again: a format that exists (by name) is left alone.
 */
public final class FormatSeeder {
    public static final String ThumbName = "png_thumb";

    private record Known(String name, String extension) {
    }

    private static final Map<String, Known> KNOWN = new LinkedHashMap<>();

    static {
        known("application/pdf", "pdf", "pdf");
        known("application/msword", "doc", "doc");
        known("application/vnd.openxmlformats-officedocument.wordprocessingml.document", "docx", "docx");
        known("application/vnd.ms-excel", "xls", "xls");
        known("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", "xlsx", "xlsx");
        known("application/vnd.ms-powerpoint", "ppt", "ppt");
        known("application/vnd.openxmlformats-officedocument.presentationml.presentation", "pptx", "pptx");
        known("application/vnd.oasis.opendocument.text", "odt", "odt");
        known("application/vnd.oasis.opendocument.spreadsheet", "ods", "ods");
        known("application/vnd.oasis.opendocument.presentation", "odp", "odp");
        known("application/rtf", "rtf", "rtf");
        known("text/plain", "txt", "txt");
        known("text/html", "html", "html");
        known("text/markdown", "md", "md");
        known("text/csv", "csv", "csv");
        known("application/json", "json", "json");
        known("application/xml", "xml", "xml");
        known("text/xml", "xml_text", "xml");
        known("application/postscript", "ps", "ps");
        known("image/png", "png", "png");
        known("image/jpeg", "jpg", "jpg");
        known("image/gif", "gif", "gif");
        known("image/tiff", "tiff", "tif");
        known("image/bmp", "bmp", "bmp");
        known("image/webp", "webp", "webp");
        known("image/svg+xml", "svg", "svg");
        known("video/mp4", "mp4", "mp4");
        known("video/quicktime", "mov", "mov");
        known("video/webm", "webm", "webm");
        known("audio/mpeg", "mp3", "mp3");
        known("audio/wav", "wav", "wav");
        known("application/zip", "zip", "zip");
    }

    private static void known(String mime, String name, String ext) {
        KNOWN.put(mime, new Known(name, ext));
    }

    private FormatSeeder() {
    }

    /** The name a MIME type gets as a format ({@code application/pdf} is {@code pdf}). */
    public static String nameFor(String mimeType) {
        String m = mimeType.toLowerCase(Locale.ROOT).strip();
        Known k = KNOWN.get(m);
        if (k != null) {
            return k.name();
        }
        String sub = m.contains("/") ? m.substring(m.indexOf('/') + 1) : m;
        sub = sub.replaceAll("^(x-|vnd\\.)", "").replaceAll("[^a-z0-9]+", "_").replaceAll("^_+|_+$", "");
        sub = sub.isEmpty() ? "unknown" : sub;
        return sub.length() > 60 ? sub.substring(0, 60) : sub;
    }

    private static String extensionFor(String mimeType) {
        Known k = KNOWN.get(mimeType.toLowerCase(Locale.ROOT));
        return k == null ? null : k.extension();
    }

    /** Every MIME type the loaded transformer graph reads or writes (empty without a TransformerService). */
    public static Collection<String> mimeTypesOfGraph(List<ConvertionEdge> edges) {
        TreeSet<String> mimes = new TreeSet<>();
        for (ConvertionEdge e : edges) {
            if (e.getSourceMimeType() != null && !e.getSourceMimeType().isBlank()) {
                mimes.add(e.getSourceMimeType().toLowerCase(Locale.ROOT).strip());
            }
            if (e.getTargetMimeType() != null && !e.getTargetMimeType().isBlank()) {
                mimes.add(e.getTargetMimeType().toLowerCase(Locale.ROOT).strip());
            }
        }
        return mimes;
    }

    /** Seeds from the graph of the running TransformerService, if there is one. @return the formats made */
    public static int seed(DMSSession s) {
        com.hitorro.basedms.transformer.TransformerService ts = com.hitorro.basedms.transformer.TransformerService.getService();
        return seed(s, ts == null ? List.of() : ts.getConvertionContext().getEdges());
    }

    /** @return the number of formats that were created */
    public static int seed(DMSSession s, List<ConvertionEdge> edges) {
        int made = 0;
        for (String mime : mimeTypesOfGraph(edges)) {
            made += ensure(s, nameFor(mime), mime, extensionFor(mime), true, null) ? 1 : 0;
        }
        made += ensure(s, ThumbName, "image/png", "png", true, "a PNG thumbnail (page selector and size come from the rendition modifier)") ? 1 : 0;
        s.flushSupport();
        return made;
    }

    /** The format of a MIME type, made when there is none yet. */
    public static Format ensureForMime(DMSSession s, String mime) {
        Format f = FormatService.forMime(s, mime);
        if (f == null) {
            String name = nameFor(mime);
            if (FormatService.find(s, name) != null) {
                name = name + "_" + Integer.toHexString(mime.toLowerCase(Locale.ROOT).hashCode());
            }
            ensure(s, name, mime.toLowerCase(Locale.ROOT).strip(), extensionFor(mime), true, null);
            f = FormatService.find(s, name);
        }
        return f;
    }

    private static boolean ensure(DMSSession s, String name, String mime, String ext, boolean renderable, String description) {
        if (FormatService.find(s, name) != null) {
            return false;
        }
        Format f = new Format(name, mime, ext, renderable, description == null ? "files of type " + mime : description);
        s.persistSupport(f);
        s.flushSupport();   // the next lookup in this run must find it
        return true;
    }
}
