package com.hitorro.basedms.search;

import com.hitorro.base.objects.Document;
import com.hitorro.base.objects.Folder;
import com.hitorro.basedms.security.CheckoutService;
import com.hitorro.basedms.security.LabelService;
import com.hitorro.basedms.session.DMSSession;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class SearchServiceQueryTest extends SearchTestBase {
    private SearchRequest.Sort sort(String s) {
        return SearchRequest.Sort.parse(s);
    }

    @Test
    void aWordInTitleNameNoteOrBodyEachHits() throws Exception {
        String t = word(), n = word(), b = word(), nm = word();
        String inTitle = upload(null, "title " + t, null, null, null);
        String inNote = upload(null, "other", "note " + n, null, null);
        String inBody = upload(null, "third", null, "b.txt", txt("body " + b));
        DMSSession s = system();
        Folder f = com.hitorro.basedms.folder.FolderService.mkdirs(s, p("/" + nm));
        s.commit();
        assertEquals(List.of(inTitle), guids(searchAsSystem(SearchRequest.text(t))));
        assertEquals(List.of(inNote), guids(searchAsSystem(SearchRequest.text(n))));
        assertEquals(List.of(inBody), guids(searchAsSystem(SearchRequest.text(b))));
        assertEquals(List.of(f.getGuid()), guids(searchAsSystem(SearchRequest.text(nm))));
    }

    @Test
    void wordsInDocxPdfAndTxtAreAllFound() throws Exception {
        String a = word(), b = word(), c = word();
        String d1 = upload(null, "docx doc", null, "x.docx", docx("contract " + a));
        String d2 = upload(null, "pdf doc", null, "x.pdf", pdf("contract " + b));
        String d3 = upload(null, "txt doc", null, "x.txt", txt("contract " + c));
        assertEquals(List.of(d1), guids(searchAsSystem(SearchRequest.text(a))));
        assertEquals(List.of(d2), guids(searchAsSystem(SearchRequest.text(b))));
        assertEquals(List.of(d3), guids(searchAsSystem(SearchRequest.text(c))));
    }

    @Test
    void aQuotedPhraseOnlyMatchesAdjacentWordsAndTermsAreAnded() throws Exception {
        String a = word(), b = word();
        String adjacent = upload(null, "adjacent", null, "a.txt", txt("see " + a + " " + b + " now"));
        String apart = upload(null, "apart", null, "b.txt", txt(a + " and much later " + b));
        String onlyA = upload(null, "only a", null, "c.txt", txt(a));
        assertEquals(List.of(adjacent), guids(searchAsSystem(SearchRequest.text("\"" + a + " " + b + "\""))));
        List<String> both = guids(searchAsSystem(SearchRequest.text(a + " " + b)));
        assertEquals(2, both.size());
        assertTrue(both.containsAll(List.of(adjacent, apart)));
        assertFalse(both.contains(onlyA));
    }

    @Test
    void aClauseNumberIsOneTerm() throws Exception {
        String w = word();
        String g = upload(null, "contract", null, "c.txt", txt("see clause 14.2 and " + w));
        String other = upload(null, "other contract", null, "d.txt", txt("see clause 14 and " + w));
        assertEquals(List.of(g), guids(searchAsSystem(SearchRequest.text(w + " \"clause 14.2\""))));
        assertTrue(guids(searchAsSystem(SearchRequest.text(w + " 14.2"))).contains(g));
        assertFalse(guids(searchAsSystem(SearchRequest.text(w + " 14.2"))).contains(other));
    }

    @Test
    void aFileNameTitleIsFoundByItsPartsAndWholeAndMarked() throws Exception {
        String w = word();
        String g = upload(null, "Q3_report-" + w + ".docx", null, null, null);
        assertEquals(List.of(g), guids(searchAsSystem(SearchRequest.text("report"))).stream().filter(g::equals).toList());
        assertEquals(List.of(g), guids(searchAsSystem(SearchRequest.text(w))));
        assertEquals(List.of(g), guids(searchAsSystem(SearchRequest.text("report-" + w))));
        assertEquals(List.of(g), guids(searchAsSystem(SearchRequest.text("Q3_report-" + w + ".docx"))));
        String snippet = searchAsSystem(SearchRequest.text(w)).hits().get(0).snippet();
        assertTrue(snippet.contains("<mark>" + w + "</mark>"), snippet);
    }

    @Test
    void aTitleMatchOutranksABodyMatch() throws Exception {
        String w = word();
        String body = upload(null, "plain", null, "b.txt", txt(w + " " + w));
        String title = upload(null, w, null, null, null);
        assertEquals(List.of(title, body), guids(searchAsSystem(SearchRequest.text(w))));
    }

    @Test
    void sortByModifiedAndTitleOrderCorrectly() throws Exception {
        String w = word();
        String b = upload(null, "bravo " + w, null, null, null);
        Thread.sleep(15);
        String a = upload(null, "alpha " + w, null, null, null);
        Thread.sleep(15);
        String c = upload(null, "charlie " + w, null, null, null);
        SearchRequest r = SearchRequest.text(w);
        assertEquals(List.of(c, a, b), guids(searchAsSystem(r.withSort(sort("modified")))));
        assertEquals(List.of(a, b, c), guids(searchAsSystem(r.withSort(sort("title")))));
    }

    @Test
    void typeFolderSubtreeOwnerCreatorMimeFormatAndCheckedOutByEachNarrow() throws Exception {
        String w = word();
        String inB = upload(p("/A/B"), "in b " + w, null, "b.pdf", pdf(w));
        String inGrandchild = upload(p("/A/B/C"), "in c " + w, null, "c.docx", docx(w));
        String sibling = upload(p("/A/Sibling"), "sibling " + w, null, "s.txt", txt(w));
        String elsewhere = upload(p("/Elsewhere"), "elsewhere " + w, null, null, null);
        SearchRequest all = SearchRequest.text(w);
        assertEquals(4, searchAsSystem(all).total());

        DMSSession s = system();
        String folderB = FolderServiceAccess.resolve(s, p("/A/B")).getGuid();
        SearchRequest sub = all.withFilters(null, folderB, null, null, null, null, null, null);
        assertEquals(java.util.Set.copyOf(List.of(inB, inGrandchild)), java.util.Set.copyOf(guids(searchAsSystem(sub))));
        assertFalse(guids(searchAsSystem(sub)).contains(sibling));

        assertEquals(4, searchAsSystem(all.withFilters("document", null, null, null, null, null, null, null)).total());
        assertEquals(0, searchAsSystem(all.withFilters("folder", null, null, null, null, null, null, null)).total());

        assertEquals(List.of(inB), guids(searchAsSystem(all.withFilters(null, null, null, null, null, "application/pdf", null, null))));
        assertEquals(List.of(inGrandchild), guids(searchAsSystem(all.withFilters(null, null, null, null, null, null, "docx", null))));

        // creator is the system user here; a name nobody has narrows to nothing
        assertEquals(4, searchAsSystem(all.withFilters(null, null, null, "system", null, null, null, null)).total());
        assertEquals(0, searchAsSystem(all.withFilters(null, null, "nobody", null, null, null, null, null)).total());
        assertEquals(0, searchAsSystem(all.withFilters(null, null, null, "nobody", null, null, null, null)).total());

        // checked out by
        DMSSession co = as(ALICE);
        co.setSecurityModel(com.hitorro.basedms.session.DMSOpenSecurityModel.m);
        DMSSession sys = system();
        Document d = (Document) sys.getObjectFromGuid(inB);
        CheckoutService.checkout(sys, d, "m1");
        sys.commit();
        String who = loadSys(inB).getLockOwner();
        assertEquals(List.of(inB), guids(searchAsSystem(all.withFilters(null, null, null, null, null, null, null, who))));
        assertEquals(0, searchAsSystem(all.withFilters(null, null, null, null, null, null, null, "someone-else")).total());
    }

    @Test
    void theOwnerFilterFollowsAnOwnerChange() throws Exception {
        String w = word();
        String g = upload(null, "owned " + w, null, null, null);
        String name = "owner" + word();
        com.hitorro.base.objects.User u = user(name, "r1");
        DMSSession s = system();
        s.setOwner((Document) s.getObjectFromGuid(g), (com.hitorro.base.objects.User) s.getObjectFromGuid(u.getGuid()));
        s.commit();
        SearchRequest all = SearchRequest.text(w);
        assertEquals(List.of(g), guids(searchAsSystem(all.withFilters(null, null, name.toUpperCase(), null, null, null, null, null))));
        assertEquals(0, searchAsSystem(all.withFilters(null, null, "nobody", null, null, null, null, null)).total());
    }

    @Test
    void creatorFilterByItsValue() throws Exception {
        String w = word();
        String mine = upload(null, "mine " + w, null, null, null);
        String theirs = upload(null, "theirs " + w, null, null, null);
        place(mine, "r1", "alice", worldRead);
        place(theirs, "r1", "bob", worldRead);
        SearchRequest all = SearchRequest.text(w);
        assertEquals(List.of(mine), guids(searchAsSystem(all.withFilters(null, null, null, "alice", null, null, null, null))));
        assertEquals(List.of(theirs), guids(searchAsSystem(all.withFilters(null, null, null, "BOB", null, null, null, null))));
    }

    @Test
    void createdAndModifiedRangesNarrow() throws Exception {
        String w = word();
        String g = upload(null, "dated " + w, null, null, null);
        SearchRequest all = SearchRequest.text(w);
        Instant now = Instant.now();
        assertEquals(1, searchAsSystem(all.withDates(now.minusSeconds(3600), now.plusSeconds(3600), null, null)).total());
        assertEquals(0, searchAsSystem(all.withDates(now.plusSeconds(3600), null, null, null)).total());
        assertEquals(0, searchAsSystem(all.withDates(null, now.minusSeconds(3600), null, null)).total());
        assertEquals(1, searchAsSystem(all.withDates(null, null, now.minusSeconds(3600), null)).total());
        assertEquals(0, searchAsSystem(all.withDates(null, null, null, now.minusSeconds(3600))).total());
        assertEquals(List.of(g), guids(searchAsSystem(all.withDates(null, null, now.minusSeconds(60), now.plusSeconds(60)))));
    }

    @Test
    void aLabelNarrows() throws Exception {
        String w = word();
        String approved = upload(null, "approved " + w, null, null, null);
        String draft = upload(null, "draft " + w, null, null, null);
        DMSSession s = system();
        LabelService.assignLabel(s, (Document) s.getObjectFromGuid(approved), "APPROVED");
        s.commit();
        SearchRequest all = SearchRequest.text(w);
        assertEquals(List.of(approved), guids(searchAsSystem(all.withFilters(null, null, null, null, "approved", null, null, null))));
        assertEquals(2, searchAsSystem(all.withFilters(null, null, null, null, "CURRENT", null, null, null)).total());
        assertFalse(guids(searchAsSystem(all.withFilters(null, null, null, null, "APPROVED", null, null, null))).contains(draft));
    }

    @Test
    void filtersCombineWithAnd() throws Exception {
        String w = word();
        String pdfInB = upload(p("/A/B"), "one " + w, null, "x.pdf", pdf(w));
        upload(p("/A/B"), "two " + w, null, "y.docx", docx(w));
        upload(p("/Other"), "three " + w, null, "z.pdf", pdf(w));
        DMSSession s = system();
        String folderB = FolderServiceAccess.resolve(s, p("/A/B")).getGuid();
        SearchRequest r = SearchRequest.text(w).withFilters("document", folderB, null, null, null, "application/pdf", "pdf", null);
        assertEquals(List.of(pdfInB), guids(searchAsSystem(r)));
    }

    @Test
    void pagingSlicesTheOrderedHits() throws Exception {
        String w = word();
        for (int i = 0; i < 5; i++) {
            upload(null, "t" + i + " " + w, null, null, null);
        }
        SearchRequest all = SearchRequest.text(w).withSort(sort("title"));
        List<String> full = guids(searchAsSystem(all.withPage(0, 10)));
        assertEquals(5, full.size());
        SearchResult p1 = searchAsSystem(all.withPage(1, 2));
        assertEquals(5, p1.total());
        assertEquals(full.subList(2, 4), guids(p1));
        assertEquals(full.subList(4, 5), guids(searchAsSystem(all.withPage(2, 2))));
        assertEquals(0, searchAsSystem(all.withPage(3, 2)).hits().size());
    }

    @Test
    void filtersAloneListEverythingTheyMatch() throws Exception {
        String g = upload(p("/OnlyHere"), "no text search", null, null, null);
        DMSSession s = system();
        String folder = FolderServiceAccess.resolve(s, p("/OnlyHere")).getGuid();
        assertEquals(List.of(g), guids(searchAsSystem(SearchRequest.text(null).withFilters(null, folder, null, null, null, null, null, null))));
    }

    @Test
    void textWithNothingToLookForMatchesNothing() throws Exception {
        upload(null, "something", null, null, null);
        assertEquals(0, searchAsSystem(SearchRequest.text("!!! ???")).total());
    }

    @Test
    void theCandidateCapMarksTheResultTruncated() throws Exception {
        String w = word();
        for (int i = 0; i < 3; i++) {
            upload(null, "cap " + i + " " + w, null, null, null);
        }
        SearchService.setMaxCandidates(2);
        SearchResult r = searchAsSystem(SearchRequest.text(w));
        assertTrue(r.truncated());
        assertEquals(2, r.total());
    }

    @Test
    void badRequestValuesAreRefused() {
        assertThrows(IllegalArgumentException.class, () -> SearchRequest.Sort.parse("newest"));
        assertThrows(IllegalArgumentException.class, () -> SearchRequest.text("a").withPage(-1, 10));
        assertThrows(IllegalArgumentException.class, () -> SearchRequest.text("a").withPage(0, 0));
        assertEquals(SearchRequest.MaxSize, SearchRequest.text("a").withPage(0, 5000).size());
    }
}
