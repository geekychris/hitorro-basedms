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
package com.hitorro.basedms.search;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.poi.xwpf.extractor.XWPFWordExtractor;
import org.apache.poi.xwpf.usermodel.XWPFDocument;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * The words inside a file: plain text, HTML (markup stripped), .docx (POI) and .pdf (PDFBox). Anything else, and any
 * file that cannot be read, gives an empty string; this never throws, so a bad file cannot fail an upload.
 */
public final class TextExtractor {
    /** The text of one file is cut at this many characters. */
    public static final int MaxChars = 1 << 20;
    /** Files bigger than this are not read (documents are loaded into memory to be parsed). */
    public static final long MaxBytes = 64L << 20;

    private static final Set<String> TextExtensions = Set.of("txt", "text", "md", "markdown", "csv", "tsv", "json", "xml",
            "log", "yaml", "yml", "rtf", "properties", "ini", "sql", "java", "js", "ts", "py");
    private static final Set<String> HtmlExtensions = Set.of("html", "htm", "xhtml");
    private static final Pattern Blocks = Pattern.compile("(?is)<(script|style)[^>]*>.*?</\\1\\s*>|<!--.*?-->");
    private static final Pattern Tags = Pattern.compile("(?s)<[^>]*>");
    private static final Pattern Spaces = Pattern.compile("\\s+");

    private TextExtractor() {
    }

    public enum Kind { TEXT, HTML, DOCX, PDF, NONE }

    /** What kind of file this is, by mime type first and file extension second. */
    public static Kind kindOf(String fileName, String mime) {
        String m = mime == null ? "" : mime.toLowerCase(Locale.ROOT).split(";")[0].strip();
        String ext = "";
        if (fileName != null) {
            int dot = fileName.lastIndexOf('.');
            ext = dot < 0 ? "" : fileName.substring(dot + 1).toLowerCase(Locale.ROOT);
        }
        if (m.equals("application/pdf") || ext.equals("pdf")) {
            return Kind.PDF;
        }
        if (m.equals("application/vnd.openxmlformats-officedocument.wordprocessingml.document") || ext.equals("docx")) {
            return Kind.DOCX;
        }
        if (m.equals("text/html") || m.equals("application/xhtml+xml") || HtmlExtensions.contains(ext)) {
            return Kind.HTML;
        }
        if (m.startsWith("text/") || m.equals("application/json") || m.equals("application/xml") || TextExtensions.contains(ext)) {
            return Kind.TEXT;
        }
        return Kind.NONE;
    }

    public static boolean canExtract(String fileName, String mime) {
        return kindOf(fileName, mime) != Kind.NONE;
    }

    /** The text of the stream (closed by this call); never null, never longer than {@link #MaxChars}. */
    public static String extract(InputStream in, String fileName, String mime) {
        if (in == null) {
            return "";
        }
        try (in) {
            Kind kind = kindOf(fileName, mime);
            if (kind == Kind.NONE) {
                return "";
            }
            byte[] bytes = in.readNBytes((int) Math.min(MaxBytes, Integer.MAX_VALUE - 8));
            if (bytes.length >= MaxBytes) {
                return "";
            }
            String text = switch (kind) {
                case TEXT -> new String(bytes, StandardCharsets.UTF_8);
                case HTML -> stripMarkup(new String(bytes, StandardCharsets.UTF_8));
                case DOCX -> docx(bytes);
                case PDF -> pdf(bytes);
                default -> "";
            };
            return cap(text);
        } catch (IOException | RuntimeException | LinkageError e) {
            return "";
        }
    }

    static String cap(String text) {
        if (text == null) {
            return "";
        }
        return text.length() <= MaxChars ? text : text.substring(0, MaxChars);
    }

    /** Text of an HTML page: scripts, styles, comments and tags removed, the common entities decoded. */
    public static String stripMarkup(String html) {
        String s = Blocks.matcher(html).replaceAll(" ");
        s = Tags.matcher(s).replaceAll(" ");
        s = s.replace("&nbsp;", " ").replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"")
                .replace("&#39;", "'").replace("&apos;", "'").replace("&amp;", "&");
        return Spaces.matcher(s).replaceAll(" ").strip();
    }

    private static String docx(byte[] bytes) throws IOException {
        try (XWPFDocument d = new XWPFDocument(new ByteArrayInputStream(bytes)); XWPFWordExtractor x = new XWPFWordExtractor(d)) {
            return x.getText();
        }
    }

    private static String pdf(byte[] bytes) throws IOException {
        try (PDDocument d = Loader.loadPDF(bytes)) {
            if (d.isEncrypted()) {
                return "";
            }
            return new PDFTextStripper().getText(d);
        }
    }
}
