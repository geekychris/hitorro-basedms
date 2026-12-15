package com.hitorro.basedms.assembly;

import com.hitorro.base.objects.Acl;
import com.hitorro.base.objects.AclLevel;
import com.hitorro.base.objects.Assembly;
import com.hitorro.base.objects.Content;
import com.hitorro.base.objects.Document;
import com.hitorro.base.objects.SecurityTestSupport;
import com.hitorro.base.objects.VersionableObject;
import com.hitorro.basedms.containment.Binding;
import com.hitorro.basedms.containment.ContainmentService;
import com.hitorro.basedms.containment.Position;
import com.hitorro.basedms.rendition.FormatService;
import com.hitorro.basedms.rendition.RenditionService;
import com.hitorro.basedms.rendition.RenditionTestBase;
import com.hitorro.basedms.security.AclService;
import com.hitorro.basedms.session.DMSSession;
import com.hitorro.basedms.transformer.TransformJobParameters;
import com.hitorro.basedms.transformer.methods.AssemblyPdfTransformer;
import com.hitorro.util.basefile.fs.BaseFile;
import com.hitorro.util.basefile.fs.BaseFileSystem;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineItem;
import org.apache.pdfbox.pdmodel.interactive.documentnavigation.outline.PDOutlineNode;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class AssemblyRenderTest extends RenditionTestBase {
    /** content id -> the PDF bytes it holds. */
    private final Map<Long, byte[]> files = new HashMap<>();
    /** rendition content id -> what was written to it. */
    private final Map<Long, byte[]> written = new HashMap<>();
    private RenditionService.ManifestWriter oldWriter;

    static byte[] pdf(int pages) throws IOException {
        try (PDDocument d = new PDDocument(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            for (int i = 0; i < pages; i++) {
                d.addPage(new PDPage());
            }
            d.save(out);
            return out.toByteArray();
        }
    }

    private static BaseFile file(byte[] b) throws IOException {
        Path p = Files.createTempFile("render-test-", ".pdf");
        Files.write(p, b);
        p.toFile().deleteOnExit();
        return BaseFileSystem.getBaseFileFromPath("file:" + p);
    }

    @BeforeEach
    void install() {
        RenditionService.uninstall();   // no policy renditions: the test asks for the ones it needs
        oldWriter = RenditionService.manifestWriter;
        RenditionService.manifestWriter = (s, owner, json) -> {
            Content c = SecurityTestSupport.content("manifest.json");
            owner.getContents().add(c);
            return c;
        };
        RenditionService.io = new RenditionService.Io() {
            @Override
            public BaseFile read(Content c) throws IOException {
                byte[] b = files.get(c.getId());
                if (b == null && c.getParentRendition() != null) {
                    b = pdf(5);   // the PDF a conversion step made
                }
                return b == null ? null : file(b);
            }

            @Override
            public void write(Content target, BaseFile output, String mimeType) throws IOException {
                written.put(target.getId(), output.getBytes());
                target.setFileName("stored/" + target.getId());
            }
        };
    }

    @AfterEach
    void restore() {
        RenditionService.manifestWriter = oldWriter;
    }

    /** A document whose content is a PDF of that many pages (or a docx when pages is 0). */
    private String docWithContent(String title, int pages) throws IOException {
        DMSSession s = system();
        Content c = SecurityTestSupport.content(title + (pages > 0 ? ".pdf" : ".docx"));
        c.setFormat(FormatService.find(s, pages > 0 ? "pdf" : "docx"));
        s.persist(c);
        Document d = SecurityTestSupport.document(title);
        d.getContents().add(c);
        s.persist(d);
        s.commit();
        if (pages > 0) {
            files.put(c.getId(), pdf(pages));
        }
        return d.getGuid();
    }

    private String plainDoc(String title) {
        return newRoot(title);
    }

    private void addNamed(String parent, String child, String name) {
        DMSSession s = system();
        ContainmentService.addChild(s, (VersionableObject) s.getObjectFromGuid(parent), (VersionableObject) s.getObjectFromGuid(child),
                Position.last(), name == null ? Binding.late() : Binding.late().named(name));
        s.commit();
    }

    private String snapshot(String root) {
        DMSSession s = system();
        Assembly a = AssemblyService.snapshot(s, (VersionableObject) s.getObjectFromGuid(root), null, "Release", null);
        s.commit();
        return a.getGuid();
    }

    private TransformJobParameters assemblyJob() {
        return queued.stream().filter(j -> AssemblyPdfTransformer.METHOD_NAME.equals(j.getTransformerMethod())).findFirst().orElseThrow();
    }

    private RenditionService.Outcome run(TransformJobParameters j) {
        queued.remove(j);
        return RenditionService.execute(system(), j);
    }

    private void runConversions() {
        for (TransformJobParameters j : new ArrayList<>(queued)) {
            if (!AssemblyPdfTransformer.METHOD_NAME.equals(j.getTransformerMethod())) {
                run(j);
            }
        }
    }

    private static void outline(PDDocument d, PDOutlineNode n, int depth, List<String> out) throws IOException {
        for (PDOutlineItem i : n.children()) {
            int page = i.getDestination() == null ? -1 : d.getPages().indexOf(i.findDestinationPage(d));
            out.add("  ".repeat(depth) + i.getTitle() + "@" + page);
            outline(d, i, depth + 1, out);
        }
    }

    private String documentTree() throws IOException {
        String root = docWithContent("Root", 2);
        String a = plainDoc("Chapter Doc A");
        String a1 = docWithContent("A1", 3);
        String a2 = docWithContent("A2", 0);   // a docx: its PDF is a rendition
        String b = docWithContent("B", 1);
        addNamed(root, a, "Chapter A");
        addNamed(a, a1, null);
        addNamed(a, a2, null);
        addNamed(root, b, null);
        return root;
    }

    @Test
    void rendersOnePdfWithABookmarkPerNodeInTreeOrder() throws Exception {
        String root = documentTree();
        String asm = snapshot(root);
        DMSSession u = system();
        RenditionService.Result r = AssemblyRenderService.requestRender(u, (Assembly) u.getObjectFromGuid(asm), "pdf", true);
        assertEquals(RenditionService.Status.PENDING, r.status());
        TransformJobParameters job = assemblyJob();
        // the PDF of A2 is not made yet: the job waits and counts no attempt
        RenditionService.Outcome wait = run(job);
        assertFalse(wait.done());
        assertTrue(wait.message().contains("A2"), wait.message());
        runConversions();
        queued.add(job);
        RenditionService.Outcome done = run(job);
        assertTrue(done.done());
        assertNull(done.message());
        byte[] out = written.get(r.contentId());
        assertNotNull(out);
        try (PDDocument d = Loader.loadPDF(out)) {
            assertEquals(2 + 3 + 5 + 1, d.getNumberOfPages());
            List<String> items = new ArrayList<>();
            outline(d, d.getDocumentCatalog().getDocumentOutline(), 0, items);
            assertEquals(List.of("Root@0", "  Chapter A@2", "    A1@2", "    A2@5", "  B@10"), items);
        }
        // the result is the pdf rendition of the assembly, ready, and a second request returns it
        DMSSession again = system();
        RenditionService.Result second = AssemblyRenderService.requestRender(again, (Assembly) again.getObjectFromGuid(asm), "pdf", true);
        assertEquals(RenditionService.Status.READY, second.status());
        assertEquals(r.contentId(), second.contentId());
        assertTrue(queued.isEmpty(), "no new job");
        // readable with READ on the assembly
        Acl read = acl("read", "world", AclLevel.READ);
        DMSSession sys = system();
        sys.setAcl((VersionableObject) sys.getObjectFromGuid(asm), AclService.findById(sys, read.getId()));
        sys.commit();
        DMSSession alice = as(ALICE);
        Content c = RenditionService.openRendition(alice, asm, "pdf", null);
        assertNotNull(c);
        assertEquals(Content.RenditionReady, c.getRenditionStatus());
    }

    @Test
    void aFailedPartFailsTheJobAndNamesTheNode() throws Exception {
        String root = plainDoc("Plain Root");
        String a2 = docWithContent("Broken Chapter", 0);
        addNamed(root, a2, null);
        String asm = snapshot(root);
        DMSSession u = system();
        AssemblyRenderService.requestRender(u, (Assembly) u.getObjectFromGuid(asm), "pdf", true);
        TransformJobParameters job = assemblyJob();
        assertFalse(run(job).done());
        Map<String, Content> r = renditionsOf(a2);
        DMSSession s = system();
        Content row = (Content) s.getSingleObjectById(Content.class, r.get("pdf").getId());
        row.setRenditionStatus(Content.RenditionFailed);
        row.setRenditionAttempts(RenditionService.MaxRetries + 1);
        row.setRenditionError("boom");
        s.commit();
        RenditionService.Outcome o = run(job);
        assertTrue(o.done());
        assertTrue(o.message().contains("Broken Chapter"), o.message());
        assertTrue(o.message().contains("boom"));
    }

    @Test
    void aRequesterWithoutReadOnOneNodeIsRefusedAndNothingIsQueued() {
        Acl read = acl("read", "world", AclLevel.READ);
        Acl browse = acl("browse", "world", AclLevel.BROWSE);
        Document root = doc("Root", "r1", read, "carol");
        Document ok = doc("Fine", "r1", read, "carol");
        Document peek = doc("Peek Only", "r1", browse, "carol");
        addNamed(root.getGuid(), ok.getGuid(), null);
        addNamed(root.getGuid(), peek.getGuid(), null);
        String asm = snapshot(root.getGuid());
        DMSSession sys = system();
        sys.setAcl((VersionableObject) sys.getObjectFromGuid(asm), AclService.findById(sys, read.getId()));
        sys.commit();
        DMSSession alice = as(ALICE);
        AssemblyIncompleteException e = assertThrows(AssemblyIncompleteException.class,
                () -> AssemblyRenderService.requestRender(alice, (Assembly) alice.getObjectFromGuid(asm), "pdf", true));
        assertEquals(1, e.getNodes());
        assertTrue(queued.isEmpty());
        assertFalse(e.getMessage().contains("Peek Only"));
    }

    @Test
    void onlyPdfIsSupported() {
        String root = plainDoc("Root");
        String asm = snapshot(root);
        DMSSession u = system();
        assertThrows(IllegalArgumentException.class, () -> AssemblyRenderService.requestRender(u, (Assembly) u.getObjectFromGuid(asm), "docx", true));
    }

    @Test
    void renderingFromARootVersionSnapshotsFirst() throws Exception {
        String root = docWithContent("Root", 2);
        String child = docWithContent("Child", 1);
        addNamed(root, child, null);
        DMSSession before = system();
        long n = before.createUnsecuredQuery("select count(a) from Assembly a", Long.class).uniqueResult();
        DMSSession u = system();
        RenditionService.Result r = AssemblyRenderService.requestRender(u, (VersionableObject) u.getObjectFromGuid(root), null, "pdf", false);
        assertEquals(RenditionService.Status.PENDING, r.status());
        DMSSession after = system();
        assertEquals(n + 1, (long) after.createUnsecuredQuery("select count(a) from Assembly a", Long.class).uniqueResult());
        TransformJobParameters job = assemblyJob();
        assertTrue(run(job).done());
        try (PDDocument d = Loader.loadPDF(written.get(r.contentId()))) {
            assertEquals(3, d.getNumberOfPages());
            assertNull(d.getDocumentCatalog().getDocumentOutline(), "bookmarks were not asked for");
        }
    }
}
