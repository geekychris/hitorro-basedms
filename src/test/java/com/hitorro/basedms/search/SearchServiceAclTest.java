package com.hitorro.basedms.search;

import com.hitorro.base.objects.Acl;
import com.hitorro.base.objects.AclLevel;
import com.hitorro.basedms.session.DMSSession;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class SearchServiceAclTest extends SearchTestBase {
    private String hiddenFromBob(String title, String word) throws Exception {
        Acl alice = acl("only-alice", "user:alice", AclLevel.READ);
        String g = upload(null, title, null, "h.txt", txt(word));
        place(g, "r1", "alice", alice);
        return g;
    }

    private String visibleToAll(String title, String word) throws Exception {
        String g = upload(null, title, null, "v.txt", txt(word));
        place(g, "r1", "alice", worldRead);
        return g;
    }

    @Test
    void aWordOnlyInADocumentTheCallerCannotBrowseFindsNothingAndIsNotCounted() throws Exception {
        String w = word();
        String g = hiddenFromBob("secret plan", w);
        SearchResult bob = search(BOB, SearchRequest.text(w));
        assertEquals(0, bob.total());
        assertTrue(bob.hits().isEmpty());
        SearchResult alice = search(ALICE, SearchRequest.text(w));
        assertEquals(List.of(g), guids(alice));
        assertEquals(1, alice.total());
        assertEquals(0, search(CAROL, SearchRequest.text(w)).total());
        assertEquals(1, searchAsSystem(SearchRequest.text(w)).total());
    }

    @Test
    void aBrowseOnlyGrantFindsTheTitleButNotTheTextOfTheFile() throws Exception {
        String inTitle = word();
        String inFile = word();
        Acl browse = acl("browse-only", "role:reader", AclLevel.BROWSE);
        String g = upload(null, "browsable " + inTitle, null, "b.txt", txt("the secret is " + inFile));
        place(g, "r1", "alice", browse);
        // the title is what a listing shows: BROWSE is enough
        SearchResult byTitle = search(ALICE, SearchRequest.text(inTitle));
        assertEquals(List.of(g), guids(byTitle));
        assertFalse(byTitle.hits().get(0).snippet().contains("secret"), "a BROWSE-only snippet must not quote the file");
        // the content is READ-guarded: no hit, no count
        SearchResult byFile = search(ALICE, SearchRequest.text(inFile));
        assertEquals(0, byFile.total());
        assertTrue(byFile.hits().isEmpty());
        // a filter-only search finds it, and its snippet still does not come from the file
        SearchResult byType = search(ALICE, SearchRequest.text(null).withFilters("document", null, null, "alice", null, null, null, null));
        assertTrue(guids(byType).contains(g));
        for (SearchHit h : byType.hits()) {
            if (h.object().getGuid().equals(g)) {
                assertFalse(h.snippet().contains("secret"), "a BROWSE-only snippet must not quote the file: " + h.snippet());
            }
        }
        assertEquals(0, search(BOB, SearchRequest.text(inTitle)).total());
    }

    @Test
    void aReadGrantFindsTheTextOfTheFileWithASnippet() throws Exception {
        String inFile = word();
        Acl read = acl("read-reader", "role:reader", AclLevel.READ);
        String g = upload(null, "readable", null, "r.txt", txt("the secret is " + inFile));
        place(g, "r1", "alice", read);
        SearchResult r = search(ALICE, SearchRequest.text(inFile));
        assertEquals(List.of(g), guids(r));
        assertTrue(r.hits().get(0).snippet().contains("<mark>" + inFile + "</mark>"), r.hits().get(0).snippet());
    }

    @Test
    void anotherRealmSeesNothing() throws Exception {
        String w = word();
        visibleToAll("realm one", w);
        assertEquals(0, search(OTHER_REALM, SearchRequest.text(w)).total());
    }

    @Test
    void pagingAndTotalAreExactWhenHiddenHitsAreInterleaved() throws Exception {
        String w = word();
        String a0 = visibleToAll("a0 " + w, w);
        hiddenFromBob("a1 " + w, w);
        String a2 = visibleToAll("a2 " + w, w);
        hiddenFromBob("a3 " + w, w);
        String a4 = visibleToAll("a4 " + w, w);
        SearchRequest r = SearchRequest.text(w).withSort(SearchRequest.Sort.TITLE);
        SearchResult page0 = search(BOB, r.withPage(0, 2));
        SearchResult page1 = search(BOB, r.withPage(1, 2));
        assertEquals(3, page0.total());
        assertEquals(3, page1.total());
        assertEquals(List.of(a0, a2), guids(page0));
        assertEquals(List.of(a4), guids(page1));
        assertEquals(5, search(ALICE, r.withPage(0, 10)).total());
    }

    @Test
    void aStaleEntryForADeletedObjectIsDropped() throws Exception {
        String w = word();
        String g = visibleToAll("doomed", w);
        assertEquals(1, search(BOB, SearchRequest.text(w)).total());
        SearchIndexer.uninstall();   // the index misses the delete
        DMSSession s = system();
        s.delete(s.getObjectFromGuid(g));
        s.commit();
        assertNotNull(SearchIndex.get().find(g), "the entry is stale");
        SearchResult r = search(BOB, SearchRequest.text(w));
        assertEquals(0, r.total());
        assertTrue(r.hits().isEmpty());
    }
}
