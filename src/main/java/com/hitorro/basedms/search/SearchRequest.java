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

import java.time.Instant;

/**
 * What to search for. Every field is optional; the filters are ANDed with each other and with the text.
 *
 * @param q            words to find in the title, name, note and the extracted text of the content; {@code "a phrase"}
 *                     in quotes must match as adjacent words, every other word must occur (AND)
 * @param type         document, folder or container
 * @param folder       guid of a folder: only what is filed anywhere below it (its subtree)
 * @param owner        user name of the owner
 * @param creator      user name of the creator
 * @param createdFrom  created at or after
 * @param createdTo    created at or before
 * @param modifiedFrom modified at or after
 * @param modifiedTo   modified at or before
 * @param label        a version label on the hit, e.g. APPROVED or CURRENT
 * @param mime         mime type of the primary content, e.g. application/pdf
 * @param format       format name of the primary content, e.g. pdf or docx
 * @param checkedOutBy user who has it checked out
 * @param sort         order of the hits
 * @param page         0 based
 * @param size         page size (1 to {@link #MaxSize})
 */
public record SearchRequest(String q, String type, String folder, String owner, String creator, Instant createdFrom,
                            Instant createdTo, Instant modifiedFrom, Instant modifiedTo, String label, String mime,
                            String format, String checkedOutBy, Sort sort, int page, int size) {
    public static final int MaxSize = 200;
    public static final int DefaultSize = 20;

    public enum Sort {
        /** best match first (default) */
        RELEVANCE,
        /** newest modification first */
        MODIFIED,
        /** title or name, A to Z */
        TITLE;

        public static Sort parse(String s) {
            if (s == null || s.isBlank()) {
                return RELEVANCE;
            }
            return switch (s.strip().toLowerCase(java.util.Locale.ROOT)) {
                case "relevance" -> RELEVANCE;
                case "modified" -> MODIFIED;
                case "title" -> TITLE;
                default -> throw new IllegalArgumentException("sort must be relevance, modified or title");
            };
        }
    }

    public SearchRequest {
        if (page < 0) {
            throw new IllegalArgumentException("page must be 0 or more");
        }
        if (size < 1) {
            throw new IllegalArgumentException("size must be 1 or more");
        }
        size = Math.min(size, MaxSize);
        sort = sort == null ? Sort.RELEVANCE : sort;
    }

    /** A request for text only, first page. */
    public static SearchRequest text(String q) {
        return new SearchRequest(q, null, null, null, null, null, null, null, null, null, null, null, null, Sort.RELEVANCE, 0, DefaultSize);
    }

    public SearchRequest withPage(int newPage, int newSize) {
        return new SearchRequest(q, type, folder, owner, creator, createdFrom, createdTo, modifiedFrom, modifiedTo, label, mime,
                format, checkedOutBy, sort, newPage, newSize);
    }

    public SearchRequest withSort(Sort newSort) {
        return new SearchRequest(q, type, folder, owner, creator, createdFrom, createdTo, modifiedFrom, modifiedTo, label, mime,
                format, checkedOutBy, newSort, page, size);
    }

    public SearchRequest withFilters(String newType, String newFolder, String newOwner, String newCreator, String newLabel,
                                     String newMime, String newFormat, String newCheckedOutBy) {
        return new SearchRequest(q, newType, newFolder, newOwner, newCreator, createdFrom, createdTo, modifiedFrom, modifiedTo,
                newLabel, newMime, newFormat, newCheckedOutBy, sort, page, size);
    }

    public SearchRequest withDates(Instant cFrom, Instant cTo, Instant mFrom, Instant mTo) {
        return new SearchRequest(q, type, folder, owner, creator, cFrom, cTo, mFrom, mTo, label, mime, format, checkedOutBy,
                sort, page, size);
    }
}
