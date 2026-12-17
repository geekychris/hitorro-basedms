package com.hitorro.basedms.search;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

class SearchIndexerReindexAllTest extends SearchTestBase {
    @Test
    void afterWipingTheIndexReindexAllRestoresEveryHeadVersion() throws Exception {
        String w = word();
        String a = upload(p("/R"), "alpha " + w, null, "a.txt", txt(w));
        String b = upload(p("/R"), "bravo", null, "b.docx", docx(w));
        String v1 = upload(null, "versioned", null, null, null);
        String v2 = newMinor(v1);
        int before = SearchIndex.get().size();
        assertTrue(before >= 4);

        SearchIndex.configure(null);
        assertEquals(0, SearchIndex.get().size());
        int n = SearchIndexer.reindexAll();
        // the database of this class also holds what its other tests stored, so there can be more than this test made
        assertTrue(n >= before, "every head version, and the folder, is indexed again: " + n + " vs " + before);
        assertEquals(n, SearchIndex.get().size());
        assertEquals(java.util.Set.of(a, b), java.util.Set.copyOf(guids(searchAsSystem(SearchRequest.text(w)))));
        assertNull(SearchIndex.get().find(v1));
        assertNotNull(SearchIndex.get().find(v2));
    }

    @Test
    void reindexAllIsIdempotent() throws Exception {
        String w = word();
        upload(null, "once " + w, null, "o.txt", txt(w));
        int first = SearchIndexer.reindexAll();
        int second = SearchIndexer.reindexAll();
        assertEquals(first, second);
        assertEquals(1, searchAsSystem(SearchRequest.text(w)).total());
    }

    @Test
    void aSearchDuringReindexStillAnswers() throws Exception {
        String w = word();
        upload(null, "busy " + w, null, "o.txt", txt(w));
        for (int i = 0; i < 30; i++) {
            upload(null, "filler " + i, null, null, null);
        }
        AtomicBoolean done = new AtomicBoolean();
        AtomicBoolean wrong = new AtomicBoolean();
        Thread searcher = new Thread(() -> {
            try {
                while (!done.get()) {
                    if (searchAsSystemQuietly(w) != 1) {
                        wrong.set(true);
                    }
                }
            } catch (RuntimeException e) {
                wrong.set(true);
            }
        });
        searcher.start();
        try {
            for (int i = 0; i < 3; i++) {
                SearchIndexer.reindexAll();
            }
        } finally {
            done.set(true);
            searcher.join();
        }
        assertFalse(wrong.get(), "a search during the rebuild saw an empty or partial index");
    }

    private long searchAsSystemQuietly(String w) {
        com.hitorro.basedms.session.DMSSession s = system();
        try {
            return SearchService.search(s, SearchRequest.text(w)).total();
        } finally {
            s.rollbackAndClose();
        }
    }
}
