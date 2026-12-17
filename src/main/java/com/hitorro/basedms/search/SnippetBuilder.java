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

import org.apache.lucene.analysis.Analyzer;
import org.apache.lucene.analysis.TokenStream;
import org.apache.lucene.analysis.tokenattributes.CharTermAttribute;
import org.apache.lucene.analysis.tokenattributes.OffsetAttribute;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * A short piece of text around the first match with the matching words wrapped in {@code <mark>}. All text is HTML
 * escaped first, so the result can be rendered where {@code <mark>} is the only markup allowed.
 */
final class SnippetBuilder {
    static final int Width = 200;
    private static final int Lead = 60;

    private SnippetBuilder() {
    }

    /** The first of the texts that contains one of the terms, else the start of the first text that is not empty. */
    static String build(Analyzer analyzer, Set<String> terms, List<String> texts) {
        List<String> fields = new ArrayList<>();
        for (int i = 0; i < texts.size(); i++) {
            fields.add(SearchIndex.Body);
        }
        return build(analyzer, terms, texts, fields);
    }

    /** {@code fields} names the index field each text came from: it picks the analyzer that tokenised it when it was indexed. */
    static String build(Analyzer analyzer, Set<String> terms, List<String> texts, List<String> fields) {
        if (!terms.isEmpty()) {
            for (int i = 0; i < texts.size(); i++) {
                String text = texts.get(i);
                if (text == null || text.isBlank()) {
                    continue;
                }
                List<int[]> matches = matches(analyzer, fields.get(i), terms, text);
                if (!matches.isEmpty()) {
                    return window(text, matches);
                }
            }
        }
        for (String text : texts) {
            if (text != null && !text.isBlank()) {
                return window(text, List.of());
            }
        }
        return "";
    }

    private static List<int[]> matches(Analyzer analyzer, String field, Set<String> terms, String text) {
        List<int[]> out = new ArrayList<>();
        try (TokenStream ts = analyzer.tokenStream(field, text)) {
            CharTermAttribute term = ts.addAttribute(CharTermAttribute.class);
            OffsetAttribute off = ts.addAttribute(OffsetAttribute.class);
            ts.reset();
            while (ts.incrementToken()) {
                if (terms.contains(term.toString())) {
                    out.add(new int[]{off.startOffset(), off.endOffset()});
                }
            }
            ts.end();
        } catch (IOException e) {
            return List.of();
        }
        return out;
    }

    private static String window(String text, List<int[]> matches) {
        int first = matches.isEmpty() ? 0 : matches.get(0)[0];
        int start = Math.max(0, first - Lead);
        if (start > 0) {
            // begin at a word
            int space = text.indexOf(' ', start);
            if (space >= 0 && space < first) {
                start = space + 1;
            }
        }
        int end = Math.min(text.length(), start + Width);
        if (end < text.length()) {
            int space = text.lastIndexOf(' ', end);
            if (space > start && space > first) {
                end = space;
            }
        }
        StringBuilder sb = new StringBuilder();
        if (start > 0) {
            sb.append('…');
        }
        int at = start;
        for (int[] m : matches) {
            if (m[0] < start || m[1] > end) {
                continue;
            }
            sb.append(escape(collapse(text.substring(at, m[0]))));
            sb.append("<mark>").append(escape(text.substring(m[0], m[1]))).append("</mark>");
            at = m[1];
        }
        sb.append(escape(collapse(text.substring(at, end))));
        if (end < text.length()) {
            sb.append('…');
        }
        return sb.toString();
    }

    private static String collapse(String s) {
        return s.replaceAll("\\s+", " ");
    }

    static String escape(String s) {
        StringBuilder sb = new StringBuilder(s.length() + 16);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '&' -> sb.append("&amp;");
                case '<' -> sb.append("&lt;");
                case '>' -> sb.append("&gt;");
                case '"' -> sb.append("&quot;");
                case '\'' -> sb.append("&#39;");
                default -> sb.append(c);
            }
        }
        return sb.toString();
    }
}
