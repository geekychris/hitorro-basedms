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
import org.apache.lucene.analysis.util.CharTokenizer;
import org.apache.lucene.analysis.LowerCaseFilter;
import org.apache.lucene.analysis.Tokenizer;
import org.apache.lucene.analysis.miscellaneous.PerFieldAnalyzerWrapper;
import org.apache.lucene.analysis.standard.StandardAnalyzer;
import org.apache.lucene.document.Document;
import org.apache.lucene.index.IndexWriter;
import org.apache.lucene.index.IndexWriterConfig;
import org.apache.lucene.index.Term;
import org.apache.lucene.search.IndexSearcher;
import org.apache.lucene.search.SearcherManager;
import org.apache.lucene.search.TermQuery;
import org.apache.lucene.store.ByteBuffersDirectory;
import org.apache.lucene.store.Directory;
import org.apache.lucene.store.FSDirectory;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;

/**
 * The Lucene index behind the search: one document per head version of a document, folder or container. It is a
 * candidate generator only: {@link SearchService} re-checks every hit against the database, so what is stored here
 * (including text of objects a caller may not browse) is never returned as such. The index can always be rebuilt
 * from the database ({@link SearchIndexer#reindexAll}).
 *
 * <p>One index per JVM: in memory until {@link #configure(Path)} gives it a directory.
 */
public final class SearchIndex implements AutoCloseable {
    // field names
    public static final String Guid = "guid", CanonicalGuid = "canonicalGuid", Type = "type", Title = "title", Name = "name",
            Note = "note", Body = "body", Owner = "owner", Creator = "creator", CheckedOutBy = "checkedOutBy", Label = "label",
            Mime = "mime", Format = "format", Created = "created", Modified = "modified", FolderId = "folderId", Path = "path",
            ModifiedSort = "modifiedSort", TitleSort = "titleSort";

    /** Words of the text of a file: Unicode word rules, so 14.2 and name@example.com stay whole. */
    private static final Analyzer TextAnalyzer = new StandardAnalyzer();
    /**
     * Words of a title, name or note: split at every character that is not a letter or digit, so a file name such as
     * {@code Q3_report-final.docx} is found by {@code report} or {@code final} (a title is often a file name).
     */
    private static final Analyzer NameAnalyzer = new Analyzer() {
        @Override
        protected TokenStreamComponents createComponents(String field) {
            Tokenizer t = CharTokenizer.fromTokenCharPredicate(Character::isLetterOrDigit);
            return new TokenStreamComponents(t, new LowerCaseFilter(t));
        }
    };
    private static volatile SearchIndex current = new SearchIndex(null);

    private final Directory directory;
    private final Path location;
    private final Analyzer analyzer = new PerFieldAnalyzerWrapper(TextAnalyzer, java.util.Map.of(Title, NameAnalyzer, Name, NameAnalyzer, Note, NameAnalyzer));
    private final IndexWriter writer;
    private final SearcherManager searchers;
    private volatile int bulk = 0;

    private SearchIndex(Path dir) {
        try {
            location = dir;
            if (dir == null) {
                directory = new ByteBuffersDirectory();
            } else {
                java.nio.file.Files.createDirectories(dir);
                directory = FSDirectory.open(dir);
            }
            IndexWriterConfig cfg = new IndexWriterConfig(analyzer);
            cfg.setOpenMode(IndexWriterConfig.OpenMode.CREATE_OR_APPEND);
            writer = new IndexWriter(directory, cfg);
            writer.commit();
            searchers = new SearcherManager(writer, true, false, null);
        } catch (IOException e) {
            throw new UncheckedIOException("the search index could not be opened: " + e.getMessage(), e);
        }
    }

    /** The index of this JVM. */
    public static SearchIndex get() {
        return current;
    }

    /**
     * Use an index in a directory (kept across restarts), or, with null, a fresh one in memory. The previous index is
     * closed. Call once at startup, before searching.
     */
    public static synchronized SearchIndex configure(Path dir) {
        SearchIndex old = current;
        old.close();   // first: an index on disk allows one writer
        SearchIndex next = new SearchIndex(dir);
        current = next;
        return next;
    }

    public Analyzer analyzer() {
        return analyzer;
    }

    /** Where the index is kept, null when it is in memory. */
    public Path location() {
        return location;
    }

    /** Adds or replaces the entry of a head version. */
    public void upsert(String guid, Document doc) {
        try {
            writer.updateDocument(new Term(Guid, guid), doc);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public void remove(String guid) {
        try {
            writer.deleteDocuments(new Term(Guid, guid));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Makes the writes so far visible to searches (and durable for an index on disk). */
    public void refresh() {
        if (bulk > 0) {
            return;   // a rebuild shows its result in one step
        }
        publish();
    }

    private void publish() {
        try {
            if (location != null) {
                writer.commit();
            }
            searchers.maybeRefreshBlocking();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Starts a rebuild: the index is emptied, but searches keep answering from what they saw until {@link #endBulk()}. */
    public synchronized void beginBulk() {
        bulk++;
        if (bulk == 1) {
            try {
                writer.deleteAll();
            } catch (IOException e) {
                bulk--;
                throw new UncheckedIOException(e);
            }
        }
    }

    public synchronized void endBulk() {
        if (bulk > 0) {
            bulk--;
        }
        if (bulk == 0) {
            publish();
        }
    }

    /** Runs a search on a snapshot of the index. */
    public <T> T withSearcher(SearcherFunction<T> f) {
        IndexSearcher s = null;
        try {
            s = searchers.acquire();
            return f.apply(s);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } finally {
            if (s != null) {
                try {
                    searchers.release(s);
                } catch (IOException ignored) {
                    // nothing to do
                }
            }
        }
    }

    @FunctionalInterface
    public interface SearcherFunction<T> {
        T apply(IndexSearcher s) throws IOException;
    }

    /** How many entries are visible to searches. */
    public int size() {
        return withSearcher(s -> s.getIndexReader().numDocs());
    }

    /** Guids of the entries filed anywhere below a folder. */
    public java.util.List<String> guidsBelow(String folderGuid) {
        return withSearcher(s -> {
            var top = s.search(new TermQuery(new Term(FolderId, folderGuid)), Integer.MAX_VALUE / 4);
            java.util.List<String> out = new java.util.ArrayList<>();
            var stored = s.storedFields();
            for (var sd : top.scoreDocs) {
                out.add(stored.document(sd.doc, java.util.Set.of(Guid)).get(Guid));
            }
            return out;
        });
    }

    /** The stored entry of a guid, or null. */
    public Document find(String guid) {
        return withSearcher(s -> {
            var top = s.search(new TermQuery(new Term(Guid, guid)), 1);
            return top.scoreDocs.length == 0 ? null : s.storedFields().document(top.scoreDocs[0].doc);
        });
    }

    @Override
    public void close() {
        try {
            searchers.close();
            writer.close();   // commits
            directory.close();
        } catch (IOException | RuntimeException e) {
            com.hitorro.basedms.Log.basedms.error("search index did not close cleanly: %s", e.getMessage());
        }
    }
}
