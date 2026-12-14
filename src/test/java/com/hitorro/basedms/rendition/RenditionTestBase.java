package com.hitorro.basedms.rendition;

import com.hitorro.base.objects.Content;
import com.hitorro.base.objects.Document;
import com.hitorro.base.objects.Format;
import com.hitorro.base.objects.SecurityTestSupport;
import com.hitorro.base.objects.VersionableObject;
import com.hitorro.basedms.acl.AclTestBase;
import com.hitorro.basedms.session.DMSSession;
import com.hitorro.basedms.transformer.ConvertionEdge;
import com.hitorro.basedms.transformer.TransformJobParameters;
import com.hitorro.basedms.transformer.TransformMethod;
import com.hitorro.util.basefile.fs.BaseFile;
import com.hitorro.util.basefile.fs.BaseFileSystem;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Renditions without a store or a LibreOffice: a synthetic conversion graph (docx to pdf, pdf to png, pdf to text), fake
 * transformers that write a temp file, a queue that only remembers, and an Io that records instead of storing.
 */
public abstract class RenditionTestBase extends AclTestBase {
    public static final String DOCX = "application/vnd.openxmlformats-officedocument.wordprocessingml.document";

    /** A transformer that makes a small file, or fails. */
    public static class FakeMethod implements TransformMethod {
        final String name;
        volatile boolean available = true;
        volatile String failWith = null;
        final List<String> argsSeen = new ArrayList<>();

        FakeMethod(String name) {
            this.name = name;
        }

        @Override
        public String getMethodName() {
            return name;
        }

        @Override
        public BaseFile convert(BaseFile f, String id, String parameters, String notifyGuid, int maxWaitTimeMinutes) throws IOException {
            argsSeen.add(parameters);
            if (failWith != null) {
                throw new IOException(failWith);
            }
            Path tmp = Files.createTempFile("rendition-", ".out");
            Files.writeString(tmp, name);
            tmp.toFile().deleteOnExit();
            return BaseFileSystem.getBaseFileFromPath("file:" + tmp);
        }

        @Override
        public boolean ensureServiceAvailable() {
            return available;
        }
    }

    protected final Map<String, FakeMethod> fake = new HashMap<>();
    protected final List<TransformJobParameters> queued = new ArrayList<>();
    protected final List<Integer> queuedDelays = new ArrayList<>();
    private Supplier<List<ConvertionEdge>> oldEdges;
    private Function<String, TransformMethod> oldMethods;
    private RenditionService.Queue oldQueue;
    /** The io of the library as it was before the recording one was installed. */
    protected RenditionService.Io oldIo;

    protected List<ConvertionEdge> graph() {
        return List.of(FormatSeederTest.edge(DOCX, "application/pdf", "fake-lo"),
                FormatSeederTest.edge("application/pdf", "image/png", "fake-pdf2img"),
                FormatSeederTest.edge("application/pdf", "text/plain", "fake-pdf2text"));
    }

    @BeforeEach
    void installFakes() {
        oldEdges = RenditionService.edges;
        oldMethods = RenditionService.methods;
        oldQueue = RenditionService.queue;
        oldIo = RenditionService.io;
        for (String n : List.of("fake-lo", "fake-pdf2img", "fake-pdf2text")) {
            fake.put(n, new FakeMethod(n));
        }
        queued.clear();
        queuedDelays.clear();
        List<ConvertionEdge> g = graph();
        RenditionService.edges = () -> g;
        RenditionService.methods = fake::get;
        RenditionService.queue = (job, delay) -> {
            queued.add(job);
            queuedDelays.add(delay);
        };
        RenditionService.io = new RenditionService.Io() {
            @Override
            public BaseFile read(Content c) {
                return null;   // the fakes ignore their input
            }

            @Override
            public void write(Content target, BaseFile output, String mimeType) {
                target.setFileName("stored/" + target.getId());
            }
        };
        DMSSession s = system();
        FormatSeeder.seed(s, g);
        s.commit();
        DMSSession p = system();
        PolicyService.ensureDefaultPolicies(p);
        p.commit();
        RenditionService.install();
    }

    @AfterEach
    void removeFakes() {
        RenditionService.uninstall();
        RenditionService.edges = oldEdges;
        RenditionService.methods = oldMethods;
        RenditionService.queue = oldQueue;
        RenditionService.io = oldIo;
    }

    /** A document with a docx content, stored by a system session (so the policy listener ran after the commit). */
    protected String storeDocx(String title) {
        DMSSession s = system();
        Content c = SecurityTestSupport.content(title + ".docx");
        c.setFormat(FormatService.find(s, "docx"));
        s.persist(c);
        Document d = SecurityTestSupport.document(title);
        d.getContents().add(c);
        s.persist(d);
        s.commit();
        return d.getGuid();
    }

    /** A new version of the document with its own, new docx content (what a check-in with a new file does). */
    protected String checkinNewDocx(String guid, String title) throws Exception {
        DMSSession s = system();
        Format docx = FormatService.find(s, "docx");   // before the version exists: a query would flush a half-linked tree
        VersionableObject src = (VersionableObject) s.getObjectFromGuid(guid);
        VersionableObject v = src.createMinorVersion();
        v.setGuid(SecurityTestSupport.typeCode(v.getClass()) + ":" + UUID.randomUUID());
        Content c = SecurityTestSupport.content(title + "-v2.docx");
        c.setFormat(docx);
        v.getContents().clear();
        s.persist(v);
        s.persist(c);
        v.getContents().add(c);
        s.commit();
        return v.getGuid();
    }

    /** Runs every queued job once (a retry the step asks for is left queued); returns the outcomes. */
    protected List<RenditionService.Outcome> drain() {
        List<RenditionService.Outcome> outcomes = new ArrayList<>();
        List<TransformJobParameters> todo = new ArrayList<>(queued);
        queued.clear();
        queuedDelays.clear();
        for (TransformJobParameters j : todo) {
            DMSSession s = system();
            outcomes.add(RenditionService.execute(s, j));
        }
        return outcomes;
    }

    /** All jobs, including those that wait for a previous step, until nothing is left to run. */
    protected void drainAll() {
        for (int i = 0; i < 10 && !queued.isEmpty(); i++) {
            drain();
        }
    }

    /** The renditions of the primary content of a document: {format/modifier -> row}, read in a fresh system session. */
    protected Map<String, Content> renditionsOf(String guid) {
        DMSSession s = system();
        VersionableObject vo = (VersionableObject) s.getObjectFromGuid(guid);
        Content primary = RenditionService.primaryContent(vo);
        Map<String, Content> m = new HashMap<>();
        for (Content r : primary.getRenditions()) {
            m.put(r.getFormat().getName() + (r.getPageModifier() == null ? "" : "/" + r.getPageModifier()), r);
        }
        return m;
    }

    protected Long primaryIdOf(String guid) {
        return RenditionService.primaryContent((VersionableObject) system().getObjectFromGuid(guid)).getId();
    }

    protected Format format(String name) {
        return FormatService.find(system(), name);
    }
}
