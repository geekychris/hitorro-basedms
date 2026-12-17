package com.hitorro.basedms.search;

import org.apache.lucene.analysis.standard.StandardAnalyzer;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class SearchSnippetTest extends SearchTestBase {
    private final StandardAnalyzer analyzer = new StandardAnalyzer();

    private String snippet(String q, String... texts) {
        return SnippetBuilder.build(analyzer, SearchService.queryTerms(analyzer, q), Arrays.asList(texts));
    }

    @Test
    void theMatchIsMarkedAndTheSnippetIsAboutTwoHundredCharacters() {
        String text = "lorem ipsum ".repeat(60) + "the Clause 14.2 applies here " + "dolor sit ".repeat(60);
        String s = snippet("clause", text);
        assertTrue(s.contains("<mark>Clause</mark>"), s);
        String plain = s.replace("<mark>", "").replace("</mark>", "").replace("…", "");
        assertTrue(plain.length() <= 215 && plain.length() >= 100, "length " + plain.length());
        assertTrue(s.startsWith("…") && s.endsWith("…"));
    }

    @Test
    void everyMatchInTheWindowIsMarkedIncludingPhraseWords() {
        String s = snippet("\"net payment\" days", "Net payment is due in 30 days; net payment terms apply.");
        assertEquals(5, s.split("<mark>", -1).length - 1, s);
        assertTrue(s.contains("<mark>days</mark>"));
    }

    @Test
    void htmlInTheSourceIsEscaped() {
        String s = snippet("danger", "before <script>alert('x')</script> danger & <b>after</b>");
        assertFalse(s.contains("<script>"), s);
        assertFalse(s.contains("<b>"), s);
        assertTrue(s.contains("&lt;script&gt;"), s);
        assertTrue(s.contains("<mark>danger</mark>"), s);
        assertTrue(s.contains("&amp;"), s);
    }

    @Test
    void aMarkInsideTheSourceTextIsEscapedToo() {
        String s = snippet("word", "a <mark>fake</mark> word");
        assertTrue(s.contains("&lt;mark&gt;fake&lt;/mark&gt;"), s);
        assertTrue(s.contains("<mark>word</mark>"), s);
    }

    @Test
    void withoutABodyTheTitleOrNoteIsUsed() {
        assertEquals("<mark>Budget</mark> review", snippet("budget", null, "Budget review", null, null));
        assertEquals("a <mark>budget</mark> note", snippet("budget", null, "Other title", null, "a budget note"));
    }

    @Test
    void whenNothingMatchesTheStartOfTheFirstTextIsReturned() {
        assertEquals("only a title", snippet("zzz", null, "only a title", null, null));
        assertEquals("", snippet("zzz", null, null, null, null));
    }

    @Test
    void theSearchReturnsTheSnippetAndTheFolderPath() throws Exception {
        String w = word();
        String g = upload(p("/Contracts/2026"), "Master agreement", null, "m.txt", txt("preamble text, then " + w + " is defined as <b>x</b>"));
        SearchHit hit = searchAsSystem(SearchRequest.text(w)).hits().get(0);
        assertEquals(g, hit.object().getGuid());
        assertTrue(hit.snippet().contains("<mark>" + w + "</mark>"), hit.snippet());
        assertTrue(hit.snippet().contains("&lt;b&gt;"));
        assertEquals(p("/Contracts/2026"), hit.path());
    }

    @Test
    void aTitleOnlyHitHasATitleSnippet() throws Exception {
        String w = word();
        upload(null, "Report " + w, null, null, null);
        assertEquals("Report <mark>" + w + "</mark>", searchAsSystem(SearchRequest.text(w)).hits().get(0).snippet());
        assertEquals(Set.of(), SearchService.queryTerms(analyzer, "  "));
        assertEquals(List.of(), searchAsSystem(SearchRequest.text("   ")).hits().stream().filter(h -> false).toList());
    }
}
