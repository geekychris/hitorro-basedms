package com.hitorro.basedms.search;

import com.hitorro.base.objects.Folder;
import com.hitorro.basedms.session.DMSSession;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class SearchIndexTest extends SearchTestBase {
    @Test
    void aHeadVersionIsFoundByAWordOnlyInItsBody() throws Exception {
        String w = word();
        String g = upload(p("/Docs"), "Plain title", null, "body.txt", txt("nothing but " + w + " here"));
        assertEquals(java.util.List.of(g), guids(searchAsSystem(SearchRequest.text(w))));
    }

    @Test
    void aNonHeadVersionIsNotReturned() throws Exception {
        String w = word();
        String v1 = upload(null, "Versioned", null, "v1.txt", txt("first " + w));
        String v2 = newMinor(v1);
        SearchIndexer.reindex(java.util.List.of(v1, v2));
        assertNull(SearchIndex.get().find(v1));
        assertNotNull(SearchIndex.get().find(v2));
        // the title is the same on both versions, so a title search must find the head only
        var r = searchAsSystem(SearchRequest.text("Versioned"));
        assertTrue(guids(r).contains(v2));
        assertFalse(guids(r).contains(v1));
    }

    @Test
    void removeDeletesTheEntry() throws Exception {
        String w = word();
        String g = upload(null, "Gone soon", null, "g.txt", txt(w));
        assertEquals(1, searchAsSystem(SearchRequest.text(w)).total());
        SearchIndex.get().remove(g);
        SearchIndex.get().refresh();
        assertEquals(0, searchAsSystem(SearchRequest.text(w)).total());
    }

    @Test
    void anIndexOnDiskSurvivesReopening(@org.junit.jupiter.api.io.TempDir Path dir) throws Exception {
        SearchIndex.configure(dir.resolve("idx"));
        String w = word();
        String g = upload(null, "Persisted", null, "p.txt", txt(w));
        assertEquals(1, searchAsSystem(SearchRequest.text(w)).total());
        SearchIndex.configure(dir.resolve("idx"));   // closes the first, opens the same directory
        assertEquals(java.util.List.of(g), guids(searchAsSystem(SearchRequest.text(w))));
    }

    @Test
    void theEntryCarriesThePathAndEveryAncestorFolder() throws Exception {
        String leaf = mkdirs(p("/A/B/C"));
        String g = upload(p("/A/B/C"), "Deep", null, null, null);
        DMSSession s = system();
        Folder b = FolderServiceAccess.resolve(s, p("/A/B"));
        Folder a = FolderServiceAccess.resolve(s, p("/A"));
        var doc = SearchIndex.get().find(g);
        assertEquals(p("/A/B/C"), doc.get(SearchIndex.Path));
        var below = SearchIndex.get().guidsBelow(a.getGuid());
        assertTrue(below.contains(g));
        assertTrue(below.contains(leaf));
        assertTrue(SearchIndex.get().guidsBelow(b.getGuid()).contains(g));
        assertFalse(SearchIndex.get().guidsBelow(leaf).contains(leaf));
    }
}
