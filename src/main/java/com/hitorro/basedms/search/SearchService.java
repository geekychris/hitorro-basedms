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

import com.hitorro.base.objects.AclLevel;
import com.hitorro.base.objects.VersionableObject;
import com.hitorro.basedms.session.DMSSession;
import org.apache.lucene.analysis.Analyzer;
import org.apache.lucene.analysis.TokenStream;
import org.apache.lucene.analysis.tokenattributes.CharTermAttribute;
import org.apache.lucene.document.Document;
import org.apache.lucene.document.LongPoint;
import org.apache.lucene.index.Term;
import org.apache.lucene.search.BooleanClause.Occur;
import org.apache.lucene.search.BooleanQuery;
import org.apache.lucene.search.BoostQuery;
import org.apache.lucene.search.MatchAllDocsQuery;
import org.apache.lucene.search.MatchNoDocsQuery;
import org.apache.lucene.search.Query;
import org.apache.lucene.search.ScoreDoc;
import org.apache.lucene.search.Sort;
import org.apache.lucene.search.SortField;
import org.apache.lucene.search.TermQuery;
import org.apache.lucene.util.QueryBuilder;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Full-text and attribute search over {@link SearchIndex}.
 *
 * <p>The index only proposes candidates (best first, at most {@link #maxCandidates}). Each candidate is then checked
 * against the database with the caller's session, with the same secured HQL a listing uses, so a caller gets exactly
 * what they may browse: hidden hits are neither returned nor counted, paging is over the visible hits, and an entry
 * for an object that was deleted meanwhile is dropped.
 *
 * <p>The text of a file is guarded like the file itself: an object the caller may only BROWSE (not READ) is found by its
 * title, name, note and attributes, never by words that occur only in its content, and its snippet is never taken
 * from the content.
 */
public final class SearchService {
    /** Most candidates taken from the index for one search. */
    private static volatile int maxCandidates = 5000;
    private static final int CheckChunk = 500;
    private static final Pattern Phrase = Pattern.compile("\"([^\"]+)\"|(\\S+)");
    private static final String[] TextFields = {SearchIndex.Title, SearchIndex.Name, SearchIndex.Note, SearchIndex.Body};
    /** The text fields a caller with only BROWSE on an object may match: everything but the content. */
    private static final String[] MetaFields = {SearchIndex.Title, SearchIndex.Name, SearchIndex.Note};
    private static final float[] Boosts = {3f, 3f, 1.5f, 1f};

    private SearchService() {
    }

    public static int getMaxCandidates() {
        return maxCandidates;
    }

    public static void setMaxCandidates(int max) {
        maxCandidates = Math.max(1, max);
    }

    public static SearchResult search(DMSSession session, SearchRequest r) {
        SearchIndex index = SearchIndex.get();
        Analyzer analyzer = index.analyzer();
        Query query = buildQuery(analyzer, r);
        boolean hasText = r.q() != null && !r.q().isBlank();
        Set<String> terms = queryTerms(analyzer, r.q());
        int cap = maxCandidates;
        Sort sort = switch (r.sort()) {
            case RELEVANCE -> new Sort(SortField.FIELD_SCORE, new SortField(SearchIndex.ModifiedSort, SortField.Type.LONG, true));
            case MODIFIED -> new Sort(new SortField(SearchIndex.ModifiedSort, SortField.Type.LONG, true));
            case TITLE -> new Sort(new SortField(SearchIndex.TitleSort, SortField.Type.STRING),
                    new SortField(SearchIndex.ModifiedSort, SortField.Type.LONG, true));
        };
        return index.withSearcher(searcher -> {
            var top = searcher.search(query, cap, sort, true);
            boolean truncated = top.totalHits.value > cap;
            ScoreDoc[] docs = top.scoreDocs;
            List<String> guids = new ArrayList<>(docs.length);
            var stored = searcher.storedFields();
            Map<String, ScoreDoc> byGuid = new HashMap<>();
            for (ScoreDoc sd : docs) {
                String guid = stored.document(sd.doc, Set.of(SearchIndex.Guid)).get(SearchIndex.Guid);
                guids.add(guid);
                byGuid.put(guid, sd);
            }
            Map<String, VersionableObject> visible = visible(session, guids);
            // content is READ-guarded: a BROWSE-only hit must match without the file text
            Set<String> contentReadable = new java.util.HashSet<>();
            Set<String> metaMatches = null;
            List<String> ordered = new ArrayList<>();
            for (String g : guids) {
                VersionableObject o = visible.get(g);
                if (o == null) {
                    continue;
                }
                if (session.hasLevel(o, AclLevel.READ)) {
                    contentReadable.add(g);
                } else if (hasText) {
                    if (metaMatches == null) {
                        metaMatches = guidsMatching(searcher, buildQuery(analyzer, r, MetaFields), cap);
                    }
                    if (!metaMatches.contains(g)) {
                        continue;
                    }
                }
                ordered.add(g);
            }
            long total = ordered.size();
            long from = Math.min(total, (long) r.page() * r.size());
            long to = Math.min(total, from + r.size());
            List<SearchHit> hits = new ArrayList<>();
            for (String g : ordered.subList((int) from, (int) to)) {
                Document d = stored.document(byGuid.get(g).doc);
                String snippet = contentReadable.contains(g)
                        ? SnippetBuilder.build(analyzer, terms,
                                java.util.Arrays.asList(d.get(SearchIndex.Body), d.get(SearchIndex.Title), d.get(SearchIndex.Name), d.get(SearchIndex.Note)),
                                List.of(SearchIndex.Body, SearchIndex.Title, SearchIndex.Name, SearchIndex.Note))
                        : SnippetBuilder.build(analyzer, terms,
                                java.util.Arrays.asList(d.get(SearchIndex.Title), d.get(SearchIndex.Name), d.get(SearchIndex.Note)),
                                List.of(SearchIndex.Title, SearchIndex.Name, SearchIndex.Note));
                float score = r.sort() == SearchRequest.Sort.RELEVANCE ? byGuid.get(g).score : 0f;
                hits.add(new SearchHit(visible.get(g), snippet, d.get(SearchIndex.Path), Float.isNaN(score) ? 0f : score));
            }
            return new SearchResult(hits, total, truncated);
        });
    }

    /** The guids of the entries the query matches (at most {@code cap}). */
    private static Set<String> guidsMatching(org.apache.lucene.search.IndexSearcher searcher, Query q, int cap) throws IOException {
        Set<String> out = new java.util.HashSet<>();
        var stored = searcher.storedFields();
        for (ScoreDoc sd : searcher.search(q, cap).scoreDocs) {
            out.add(stored.document(sd.doc, Set.of(SearchIndex.Guid)).get(SearchIndex.Guid));
        }
        return out;
    }

    /** Which of the guids the session's principal may browse, as head versions. */
    private static Map<String, VersionableObject> visible(DMSSession session, List<String> guids) {
        Map<String, VersionableObject> out = new LinkedHashMap<>();
        for (int i = 0; i < guids.size(); i += CheckChunk) {
            List<String> chunk = guids.subList(i, Math.min(guids.size(), i + CheckChunk));
            List<VersionableObject> found = session.createQuery(
                    "from VersionableObject s where s.nextVersion is null and s.guid in :g", VersionableObject.class)
                    .setParameter("g", chunk).list();
            for (VersionableObject o : found) {
                out.put(o.getGuid(), o);
            }
        }
        return out;
    }

    // ---------------------------------------------------------------- the query

    static Query buildQuery(Analyzer analyzer, SearchRequest r) {
        return buildQuery(analyzer, r, TextFields);
    }

    /** The query over the given text fields (a subset of {@link #TextFields}, in that order) and every filter. */
    static Query buildQuery(Analyzer analyzer, SearchRequest r, String[] fields) {
        BooleanQuery.Builder b = new BooleanQuery.Builder();
        boolean any = false;
        if (r.q() != null && !r.q().isBlank()) {
            QueryBuilder qb = new QueryBuilder(analyzer);
            Matcher m = Phrase.matcher(r.q());
            int words = 0;
            while (m.find()) {
                boolean phrase = m.group(1) != null;
                String text = phrase ? m.group(1) : m.group(2);
                BooleanQuery.Builder anyField = new BooleanQuery.Builder();
                int clauses = 0;
                for (int i = 0; i < fields.length; i++) {
                    Query q = phrase ? qb.createPhraseQuery(fields[i], text) : qb.createBooleanQuery(fields[i], text, Occur.MUST);
                    if (q != null) {
                        anyField.add(new BoostQuery(q, Boosts[i]), Occur.SHOULD);
                        clauses++;
                    }
                }
                if (clauses > 0) {
                    b.add(anyField.build(), Occur.MUST);
                    words++;
                }
            }
            if (words == 0) {
                return new MatchNoDocsQuery("nothing to look for in: " + r.q());
            }
            any = true;
        }
        any |= filter(b, SearchIndex.Type, r.type());
        any |= filter(b, SearchIndex.FolderId, r.folder(), false);
        any |= filter(b, SearchIndex.Owner, r.owner());
        any |= filter(b, SearchIndex.Creator, r.creator());
        any |= filter(b, SearchIndex.CheckedOutBy, r.checkedOutBy());
        any |= filter(b, SearchIndex.Label, r.label());
        any |= filter(b, SearchIndex.Mime, r.mime());
        any |= filter(b, SearchIndex.Format, r.format());
        any |= range(b, SearchIndex.Created, r.createdFrom(), r.createdTo());
        any |= range(b, SearchIndex.Modified, r.modifiedFrom(), r.modifiedTo());
        if (!any) {
            return new MatchAllDocsQuery();
        }
        // a query with only FILTER clauses matches and scores 0: fine, the order then comes from the tie break
        return b.build();
    }

    private static boolean filter(BooleanQuery.Builder b, String field, String value) {
        return filter(b, field, value, true);
    }

    private static boolean filter(BooleanQuery.Builder b, String field, String value, boolean lower) {
        if (value == null || value.isBlank()) {
            return false;
        }
        String v = value.strip();
        b.add(new TermQuery(new Term(field, lower ? v.toLowerCase(Locale.ROOT) : v)), Occur.FILTER);
        return true;
    }

    private static boolean range(BooleanQuery.Builder b, String field, java.time.Instant from, java.time.Instant to) {
        if (from == null && to == null) {
            return false;
        }
        long lo = from == null ? Long.MIN_VALUE : from.toEpochMilli();
        long hi = to == null ? Long.MAX_VALUE : to.toEpochMilli();
        b.add(LongPoint.newRangeQuery(field, lo, hi), Occur.FILTER);
        return true;
    }

    /**
     * The analysed words of the request text: what to mark in a snippet. The words as the file text is analysed and as
     * titles are analysed (split at punctuation) both count; the snippet marks a token that is one of them.
     */
    static Set<String> queryTerms(Analyzer analyzer, String q) {
        Set<String> out = new LinkedHashSet<>();
        if (q == null || q.isBlank()) {
            return out;
        }
        for (String field : new String[]{SearchIndex.Body, SearchIndex.Title}) {
            try (TokenStream ts = analyzer.tokenStream(field, q.replace('"', ' '))) {
                CharTermAttribute term = ts.addAttribute(CharTermAttribute.class);
                ts.reset();
                while (ts.incrementToken()) {
                    out.add(term.toString());
                }
                ts.end();
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
        return out;
    }
}
