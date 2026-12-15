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
package com.hitorro.basedms.transformer.methods;

import com.hitorro.basedms.transformer.TransformMethod;
import com.hitorro.util.basefile.fs.BaseFile;
import com.hitorro.util.basefile.fs.BaseFileSystem;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.multipdf.PDFMergerUtility;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.destination.PDPageFitDestination;
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.outline.PDDocumentOutline;
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem;
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineNode;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.List;

/**
 * Stitches the PDFs of the nodes of an assembly into one, in tree order, with a bookmark for every node (nested by
 * depth). The list of parts is fixed when the render is requested ({@code transformerMethodArgs}, see {@link #encode}),
 * so the job needs no access of its own: what it may read was decided then. It is not a one-file-in transformer, the
 * rendition service calls {@link #merge} with the parts instead of {@link #convert}.
 */
public class AssemblyPdfTransformer implements TransformMethod {
    public static final String METHOD_NAME = "assemblyPdf";

    /**
     * One node of the assembly.
     *
     * @param contentId the PDF content of the node, or null for a node without content of its own (its bookmark points at
     *                  the first descendant that has some)
     * @param depth     0 for the root of the assembly
     * @param pdf       the PDF itself, filled in when the job runs
     */
    public record Part(Long contentId, int depth, String title, BaseFile pdf) {
        public Part withPdf(BaseFile f) {
            return new Part(contentId, depth, title, f);
        }
    }

    @Override
    public String getMethodName() {
        return METHOD_NAME;
    }

    @Override
    public BaseFile convert(BaseFile f, String id, String parameters, String notifyGuid, int maxWaitTimeMinutes) throws IOException {
        throw new IOException(METHOD_NAME + " merges the parts of an assembly, it has no single input");
    }

    @Override
    public boolean ensureServiceAvailable() {
        return true;
    }

    // ---- the parts as the job argument: one line per node, tab separated: content id (or -), depth, title

    public static String encode(List<Part> parts) {
        return encode(parts, true);
    }

    public static String encode(List<Part> parts, boolean bookmarks) {
        StringBuilder sb = new StringBuilder(bookmarks ? "" : "#nobookmarks\n");
        for (Part p : parts) {
            sb.append(p.contentId() == null ? "-" : p.contentId().toString()).append('\t').append(p.depth()).append('\t')
                    .append(p.title() == null ? "" : p.title().replaceAll("[\\t\\r\\n]+", " ")).append('\n');
        }
        return sb.toString();
    }

    /** Does the argument ask for bookmarks (the default)? */
    public static boolean wantsBookmarks(String args) {
        return args == null || !args.startsWith("#nobookmarks");
    }

    public static List<Part> decode(String args) {
        List<Part> out = new ArrayList<>();
        if (args == null) {
            return out;
        }
        for (String line : args.split("\n")) {
            if (line.isBlank() || line.startsWith("#")) {
                continue;
            }
            String[] f = line.split("\t", 3);
            out.add(new Part("-".equals(f[0]) ? null : Long.valueOf(f[0]), Integer.parseInt(f[1]), f.length > 2 ? f[2] : "", null));
        }
        return out;
    }

    /**
     * Merge the parts that have a PDF, in order, and bookmark every part.
     *
     * @return a temporary file with the result
     */
    public static BaseFile merge(List<Part> parts) throws IOException {
        return merge(parts, true);
    }

    public static BaseFile merge(List<Part> parts, boolean bookmarks) throws IOException {
        List<PDDocument> open = new ArrayList<>();
        try (PDDocument out = new PDDocument()) {
            PDFMergerUtility merger = new PDFMergerUtility();
            int[] start = new int[parts.size()];
            for (int i = 0; i < parts.size(); i++) {
                Part p = parts.get(i);
                start[i] = -1;
                if (p.pdf() == null) {
                    continue;
                }
                PDDocument src = Loader.loadPDF(p.pdf().getBytes());
                open.add(src);   // pages share resources with their source until the result is saved
                start[i] = out.getNumberOfPages();
                merger.appendDocument(out, src);
            }
            if (bookmarks) {
                bookmark(out, parts, start);
            }
            File tmp = Files.createTempFile("assembly-", ".pdf").toFile();
            tmp.deleteOnExit();
            out.save(tmp);
            return BaseFileSystem.getBaseFileFromPath("file:" + tmp.getAbsolutePath());
        } finally {
            for (PDDocument d : open) {
                try {
                    d.close();
                } catch (IOException ignored) {
                    // best effort
                }
            }
        }
    }

    private static void bookmark(PDDocument out, List<Part> parts, int[] start) {
        PDDocumentOutline outline = new PDDocumentOutline();
        out.getDocumentCatalog().setDocumentOutline(outline);
        List<PDOutlineNode> byDepth = new ArrayList<>();
        for (int i = 0; i < parts.size(); i++) {
            Part p = parts.get(i);
            int page = start[i];
            for (int j = i + 1; page < 0 && j < parts.size() && parts.get(j).depth() > p.depth(); j++) {
                page = start[j];
            }
            PDOutlineItem item = new PDOutlineItem();
            item.setTitle(p.title() == null || p.title().isBlank() ? "(untitled)" : p.title());
            if (page >= 0 && page < out.getNumberOfPages()) {
                PDPageFitDestination dest = new PDPageFitDestination();
                dest.setPage(out.getPage(page));
                item.setDestination(dest);
            }
            while (byDepth.size() > p.depth()) {
                byDepth.remove(byDepth.size() - 1);
            }
            PDOutlineNode parent = byDepth.isEmpty() ? outline : byDepth.get(byDepth.size() - 1);
            parent.addLast(item);
            byDepth.add(item);
        }
        outline.openNode();
    }
}
