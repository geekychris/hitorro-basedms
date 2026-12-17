package com.hitorro.basedms.search;

import com.hitorro.base.objects.Content;
import com.hitorro.base.objects.Document;
import com.hitorro.base.objects.Folder;
import com.hitorro.base.objects.VersionableObject;
import com.hitorro.basedms.folder.FolderService;
import com.hitorro.basedms.rendition.RenditionService;
import com.hitorro.basedms.security.CheckoutService;
import com.hitorro.basedms.security.LabelService;
import com.hitorro.basedms.session.DMSSession;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class SearchIndexingHooksTest extends SearchTestBase {
    private List<String> find(String w) {
        return guids(searchAsSystem(SearchRequest.text(w)));
    }

    private SearchRequest in(String folderGuid) {
        return SearchRequest.text(null).withFilters(null, folderGuid, null, null, null, null, null, null);
    }

    private String folderGuid(String path) {
        return FolderService.resolvePath(system(), path).getGuid();
    }

    @Test
    void aNewUploadIsFound() throws Exception {
        String w = word();
        String g = upload(null, "new", null, "n.txt", txt(w));
        assertEquals(List.of(g), find(w));
    }

    @Test
    void contentAddedToAnExistingObjectIsFound() throws Exception {
        String w = word();
        String g = upload(null, "empty at first", null, null, null);
        assertEquals(List.of(), find(w));
        DMSSession s = system();
        Document d = (Document) s.getObjectFromGuid(g);
        Content c = content(s, "later.txt", txt(w));
        s.persist(c);
        d.getContents().add(c);
        s.saveOrUpdate(d);
        s.commit();
        assertEquals(List.of(g), find(w));
    }

    @Test
    void checkinReplacesTheHeadAndItsText() throws Exception {
        String oldWord = word(), newWord = word();
        String v1 = upload(null, "contract", null, "c.txt", txt(oldWord));
        DMSSession s = system();
        CheckoutService.checkout(s, (VersionableObject) s.getObjectFromGuid(v1), "m");
        s.commit();
        DMSSession ci = system();
        Content c = content(ci, "c.txt", txt(newWord));
        ci.persist(c);
        VersionableObject v2 = CheckoutService.checkin(ci, (VersionableObject) ci.getObjectFromGuid(v1), c, CheckoutService.Kind.MINOR, false);
        ci.commit();
        assertEquals(List.of(v2.getGuid()), find(newWord));
        assertEquals(List.of(), find(oldWord), "the old head is gone");
        assertNull(SearchIndex.get().find(v1));
    }

    @Test
    void replacePrimaryAttachAndDeleteRenditionFollow() throws Exception {
        String first = word(), second = word(), rend = word();
        String g = upload(null, "files", null, "f.txt", txt(first));
        long id = primaryIdOf(g);
        assertEquals(List.of(g), find(first));

        RenditionService.replacePrimary(system(), id, "f.txt", "text/plain", new ByteArrayInputStream(txt(second)));
        assertEquals(List.of(), find(first));
        assertEquals(List.of(g), find(second));

        // an attached rendition's text is searched only when the primary has none: this one has text of its own
        RenditionService.attachRendition(system(), id, "pdf", null, "f.pdf", "application/pdf", new ByteArrayInputStream(pdf(rend)));
        assertEquals(List.of(), find(rend), "the primary has text, so the rendition is not used");
        RenditionService.deleteRendition(system(), id, "pdf", null);
        assertEquals(List.of(g), find(second));
    }

    @Test
    void aPdfRenditionGivesTheTextWhenThePrimaryHasNone() throws Exception {
        String w = word();
        String g = upload(null, "scan", null, "scan.png", new byte[]{1, 2, 3, 4});
        long id = primaryIdOf(g);
        assertEquals(List.of(), find(w));
        RenditionService.attachRendition(system(), id, "pdf", null, "scan.pdf", "application/pdf", new ByteArrayInputStream(pdf(w)));
        assertEquals(List.of(g), find(w));
        RenditionService.deleteRendition(system(), id, "pdf", null);
        assertEquals(List.of(), find(w));
    }

    @Test
    void titleAndNotePatchesAreIndexed() throws Exception {
        String t = word(), n = word();
        String g = upload(null, "before", null, null, null);
        DMSSession s = system();
        Document d = (Document) s.getObjectFromGuid(g);
        d.setTitle("after " + t);
        d.setNote("note " + n);
        s.update(d);
        s.commit();
        assertEquals(List.of(g), find(t));
        assertEquals(List.of(g), find(n));
        assertEquals(List.of(), find("before"));
    }

    @Test
    void moveFolderMoveLinkAndUnlinkFollow() throws Exception {
        String w = word();
        String g = upload(p("/A/Sub"), "mover " + w, null, null, null);
        mkdirs(p("/B"));
        mkdirs(p("/L"));
        String a = folderGuid(p("/A")), b = folderGuid(p("/B")), l = folderGuid(p("/L"));
        assertEquals(List.of(g), guids(searchAsSystem(in(a).withFilters(null, a, null, null, null, null, null, null))).stream().filter(x -> x.equals(g)).toList());

        // move the document from /A/Sub to /B
        DMSSession s = system();
        FolderService.move(s, s.getObjectFromGuid(g) instanceof Document d ? d : null, folderOf(s, p("/A/Sub")), (Folder) s.getObjectFromGuid(b));
        s.commit();
        assertEquals(p("/B"), searchAsSystem(SearchRequest.text(w)).hits().get(0).path());
        assertTrue(guids(searchAsSystem(in(b))).contains(g));
        assertFalse(guids(searchAsSystem(in(a))).contains(g));

        // link into /L, then unlink
        DMSSession s2 = system();
        FolderService.link(s2, (Document) s2.getObjectFromGuid(g), (Folder) s2.getObjectFromGuid(l));
        s2.commit();
        assertTrue(guids(searchAsSystem(in(l))).contains(g));
        DMSSession s3 = system();
        FolderService.unlink(s3, (Document) s3.getObjectFromGuid(g), (Folder) s3.getObjectFromGuid(l));
        s3.commit();
        assertFalse(guids(searchAsSystem(in(l))).contains(g));
        assertTrue(guids(searchAsSystem(in(b))).contains(g));
    }

    private Folder folderOf(DMSSession s, String path) {
        return FolderService.resolvePath(s, path);
    }

    @Test
    void movingAFolderRewritesThePathOfEverythingBelow() throws Exception {
        String w = word();
        String deep = upload(p("/Src/Inner/Deep"), "deep " + w, null, null, null);
        mkdirs(p("/Dst"));
        String src = folderGuid(p("/Src")), dst = folderGuid(p("/Dst"));
        assertTrue(guids(searchAsSystem(in(src))).contains(deep));

        DMSSession s = system();
        FolderService.moveFolder(s, (Folder) s.getObjectFromGuid(src), (Folder) s.getObjectFromGuid(dst));
        s.commit();
        SearchHit hit = searchAsSystem(SearchRequest.text(w)).hits().get(0);
        assertEquals(p("/Dst/Src/Inner/Deep"), hit.path());
        assertTrue(guids(searchAsSystem(in(dst))).contains(deep), "the new ancestor finds it");
        assertTrue(guids(searchAsSystem(in(src))).contains(deep), "the moved folder still contains it");
        // the moved folders themselves are found by their new place
        assertTrue(guids(searchAsSystem(in(dst))).contains(src));

        DMSSession r = system();
        FolderService.rename(r, (Folder) r.getObjectFromGuid(src), "Renamed");
        r.commit();
        assertEquals(p("/Dst/Renamed/Inner/Deep"), searchAsSystem(SearchRequest.text(w)).hits().get(0).path());
    }

    @Test
    void labelChangesAreIndexed() throws Exception {
        String w = word();
        String g = upload(null, "labelled " + w, null, null, null);
        SearchRequest approved = SearchRequest.text(w).withFilters(null, null, null, null, "APPROVED", null, null, null);
        assertEquals(0, searchAsSystem(approved).total());
        DMSSession s = system();
        LabelService.assignLabel(s, (Document) s.getObjectFromGuid(g), "APPROVED");
        s.commit();
        assertEquals(List.of(g), guids(searchAsSystem(approved)));
        DMSSession r = system();
        LabelService.removeLabel(r, (Document) r.getObjectFromGuid(g), "APPROVED");
        r.commit();
        assertEquals(0, searchAsSystem(approved).total());
    }

    @Test
    void lockAndUnlockAreIndexed() throws Exception {
        String w = word();
        String g = upload(null, "locked " + w, null, null, null);
        DMSSession s = system();
        CheckoutService.checkout(s, (VersionableObject) s.getObjectFromGuid(g), "m");
        s.commit();
        String who = loadSys(g).getLockOwner();
        SearchRequest by = SearchRequest.text(w).withFilters(null, null, null, null, null, null, null, who);
        assertEquals(List.of(g), guids(searchAsSystem(by)));
        DMSSession r = system();
        CheckoutService.cancelCheckout(r, (VersionableObject) r.getObjectFromGuid(g));
        r.commit();
        assertEquals(0, searchAsSystem(by).total());
    }

    @Test
    void deleteRemovesTheEntry() throws Exception {
        String w = word();
        String g = upload(null, "deleted " + w, null, "d.txt", txt(w));
        assertEquals(List.of(g), find(w));
        DMSSession s = system();
        s.delete(s.getObjectFromGuid(g));
        s.commit();
        assertEquals(List.of(), find(w));
        assertNull(SearchIndex.get().find(g));
    }

    @Test
    void deletingTheHeadBringsBackTheVersionBeforeIt() throws Exception {
        String w = word();
        String v1 = upload(null, "versions " + w, null, null, null);
        String v2 = newMinor(v1);
        assertEquals(List.of(v2), find(w));
        DMSSession s = system();
        s.delete(s.getObjectFromGuid(v2));
        s.commit();
        assertEquals(List.of(v1), find(w));
    }

    @Test
    void aFailingIndexDoesNotFailOrRollBackTheMutation() throws Exception {
        String w = word();
        SearchIndex.get().close();   // every write to it now throws
        String g = upload(null, "survives " + w, null, null, null);
        assertNotNull(loadSys(g), "the document was stored");
        SearchIndex.configure(null);
        SearchIndexer.reindex(g);
        assertEquals(List.of(g), find(w));
    }

    @Test
    void nothingIsIndexedOnRollback() throws Exception {
        String w = word();
        DMSSession s = system();
        Document d = com.hitorro.base.objects.SecurityTestSupport.document("rolled back " + w);
        s.persist(d);
        s.rollback();
        assertEquals(List.of(), find(w));
        assertNull(SearchIndex.get().find(d.getGuid()));
    }
}
