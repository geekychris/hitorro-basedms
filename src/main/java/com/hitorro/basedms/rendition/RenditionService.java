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
package com.hitorro.basedms.rendition;

import com.hitorro.base.objects.AclLevel;
import com.hitorro.base.objects.AuditEvent;
import com.hitorro.base.objects.Content;
import com.hitorro.base.objects.Folder;
import com.hitorro.base.objects.Format;
import com.hitorro.base.objects.RenditionDescriptor;
import com.hitorro.base.objects.RenditionPolicy;
import com.hitorro.base.objects.VersionableObject;
import com.hitorro.basedms.exceptions.AccessDeniedException;
import com.hitorro.basedms.security.AuditService;
import com.hitorro.basedms.session.DMSSession;
import com.hitorro.basedms.session.DMSSessionFactory;
import com.hitorro.basedms.transformer.ConvertionEdge;
import com.hitorro.basedms.transformer.TransformJobParameters;
import com.hitorro.basedms.transformer.TransformMethod;
import com.hitorro.basedms.transformer.TransformerService;
import com.hitorro.basedms.transformer.TransformerUtil;
import com.hitorro.basedms.transformer.methods.AssemblyPdfTransformer;
import com.hitorro.util.basefile.fs.BaseFile;
import com.hitorro.util.core.Log;
import com.hitorro.util.job.JobExecutionResult;
import org.apache.log4j.Level;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Renditions made by policy.
 *
 * <p>After an object or a new version is committed, the policies that match it say which renditions it gets. For each
 * wanted rendition the shortest chain of conversions is planned ({@link RenditionPlanner}); every step is a
 * {@code Content} row that is a child of the version's primary content, with a status ({@code pending}, {@code ready},
 * {@code failed} with the error), the content it was made from, and the page or size modifier. Each step is queued as a
 * {@link TransformJob} on the existing transcoder queue. A step that fails keeps its error on the row and is retried
 * with backoff (1, 2, 4, 8 and 16 minutes) by the same queue; nothing here ever fails or delays the commit that
 * triggered it. Renditions are not copied to new versions: the new version's own content gets its own, and the old
 * version keeps what it had.
 *
 * <p>Reading a rendition is judged like reading its primary content ({@link DMSSession#canReadContent}).
 */
public final class RenditionService {
    /** A failed rendition is retried after 1, 2, 4, 8 and 16 minutes, then left failed. */
    public static final int MaxRetries = 5;

    /** Puts a rendition job on the queue to run after {@code delayMinutes}. */
    public interface Queue {
        void enqueue(TransformJobParameters job, int delayMinutes);
    }

    /** Reads the source of a step and stores its output: replaceable so that tests need no store. */
    public interface Io {
        BaseFile read(Content c) throws IOException;

        void write(Content target, BaseFile output, String mimeType) throws IOException;
    }

    /** Stores the small primary content (the manifest) an assembly needs so that its PDF can be a rendition of something. */
    public interface ManifestWriter {
        Content write(DMSSession system, VersionableObject owner, String json) throws IOException;
    }

    public enum Status {READY, PENDING, FAILED}

    /** What a request for a rendition found; {@code contentId} is the rendition row when there is one. */
    public record Result(Status status, Long contentId, String error) {
    }

    /** What running one step did. */
    public record Outcome(boolean done, int retryInMinutes, String message) {
    }

    // ---- seams (production defaults)

    public static volatile Supplier<List<ConvertionEdge>> edges = () -> {
        TransformerService ts = TransformerService.getService();
        return ts == null ? List.of() : ts.getConvertionContext().getEdges();
    };
    public static volatile Function<String, TransformMethod> methods = name -> {
        TransformerService ts = TransformerService.getService();
        return ts == null || name == null ? null : ts.getMethod(name);
    };
    public static volatile Queue queue = (job, delayMinutes) -> {
        DMSSession s = ((DMSSessionFactory) DMSSessionFactory.getFactory()).getSystemSession();
        try {
            TransformerUtil.queueTransformJob(job, s, true);
        } finally {
            DMSSessionFactory.getFactory().rollbackClose(s);
        }
    };
    public static volatile Io io = new Io() {
        @Override
        public BaseFile read(Content c) throws IOException {
            return c.getContentFile();
        }

        @Override
        public void write(Content target, BaseFile output, String mimeType) throws IOException {
            com.hitorro.base.objects.ContentType ct = com.hitorro.basedms.cache.ContentTypeCache.getCache().getContentTypeByMimeType(mimeType);
            if (ct == null) {
                ct = com.hitorro.basedms.cache.ContentTypeCache.getCache().getDefault();
            }
            try {
                target.setContent(target.getOriginalFileName(), output, ct);
            } catch (com.hitorro.util.io.StoreException e) {
                throw new IOException(e.getMessage(), e);
            }
        }
    };

    public static volatile ManifestWriter manifestWriter = (s, owner, json) -> {
        com.hitorro.base.objects.ContentType ct = com.hitorro.basedms.cache.ContentTypeCache.getCache().getContentTypeByMimeType("application/json");
        try {
            return owner.setContent("manifest.json", ct, new java.io.ByteArrayInputStream(json.getBytes(java.nio.charset.StandardCharsets.UTF_8)), null);
        } catch (com.hitorro.util.io.StoreException e) {
            throw new IOException(e.getMessage(), e);
        }
    };

    private static final DMSSession.VersionListener listener = RenditionService::onVersionPersisted;

    private RenditionService() {
    }

    /** Starts reacting to committed objects and versions (idempotent). */
    public static void install() {
        DMSSession.removeVersionListener(listener);
        DMSSession.addVersionListener(listener);
    }

    public static void uninstall() {
        DMSSession.removeVersionListener(listener);
    }

    /** Formats, the default policy and the listener; called when the transformer service starts. */
    public static void bootstrap() {
        DMSSession s = ((DMSSessionFactory) DMSSessionFactory.getFactory()).getSystemSession();
        try {
            FormatSeeder.seed(s);
            s.commit();
            try {
                com.hitorro.basedms.lifecycle.LifecycleSeeder.seed(s);
                s.commit();
            } catch (RuntimeException e) {
                s.rollback();
                Log.util.error("the document lifecycle was not installed: %s", e.getMessage());
            }
            PolicyService.ensureDefaultPolicies(s);
            s.commit();
        } finally {
            DMSSessionFactory.getFactory().rollbackClose(s);
        }
        install();
    }

    // ---- creating renditions

    /** One wanted rendition. */
    public record Want(Format target, String modifier, Long descriptorId, String options) {
    }

    /** The content of an object that is not itself a rendition (the lowest id when there are several). */
    public static Content primaryContent(VersionableObject vo) {
        Content best = null;
        for (Content c : vo.getContents()) {
            if (c.getParentRendition() == null && (best == null || (c.getId() != null && best.getId() != null && c.getId() < best.getId()))) {
                best = c;
            }
        }
        return best;
    }

    /** Runs after the commit of a persisted object or version. Never throws. */
    static void onVersionPersisted(DMSSession caller, String guid, boolean newVersion) {
        DMSSession s = null;
        List<TransformJobParameters> jobs;
        try {
            s = ((DMSSessionFactory) DMSSessionFactory.getFactory()).getSystemSession();
            VersionableObject vo = (VersionableObject) s.getObjectFromGuid(guid);
            Content primary = vo == null ? null : primaryContent(vo);
            if (primary == null) {
                return;   // nothing to render (content attached later: ask on demand)
            }
            Format source = FormatService.resolve(s, primary);
            List<RenditionPolicy> chosen = PolicyService.select(PolicyService.all(s), vo.getClass(),
                    PolicyService.folderPathOf(vo), source == null ? null : source.getName(), !newVersion);
            List<Want> wants = new ArrayList<>();
            for (RenditionDescriptor d : PolicyService.descriptors(chosen)) {
                wants.add(new Want(d.getTargetFormat(), d.getModifier(), d.getId(), d.getOptions()));
            }
            if (wants.isEmpty()) {
                return;
            }
            jobs = createRenditions(s, vo, primary, wants);
            s.commit();
        } catch (RuntimeException e) {
            Log.util.error("rendition policy for %s did not run: %s", guid, e.getMessage());
            return;
        } finally {
            if (s != null) {
                DMSSessionFactory.getFactory().rollbackClose(s);
            }
        }
        enqueueAll(jobs);
    }

    private static void enqueueAll(List<TransformJobParameters> jobs) {
        for (TransformJobParameters j : jobs) {
            try {
                queue.enqueue(j, 0);
            } catch (RuntimeException e) {
                Log.util.error("could not queue rendition %s: %s", j.getRenditionContentId(), e.getMessage());
            }
        }
    }

    /**
     * Makes the rows (and the jobs, not yet queued) for what is wanted. A rendition that exists already for the same
     * source content, format and modifier is reused; a conversion step shared by several wanted renditions (docx to
     * pdf for both the pdf and its thumbnail) is made once. A wanted rendition that no chain of conversions reaches
     * becomes a failed row that says so.
     */
    static List<TransformJobParameters> createRenditions(DMSSession s, VersionableObject vo, Content primary, List<Want> wants) {
        return createRenditions(s, vo, primary, wants, false);
    }

    static List<TransformJobParameters> createRenditions(DMSSession s, VersionableObject vo, Content primary, List<Want> wants, boolean retryFailed) {
        List<TransformJobParameters> jobs = new ArrayList<>();
        Format sourceFormat = FormatService.resolve(s, primary);
        String sourceMime = sourceFormat != null ? sourceFormat.getMimeType() : FormatService.mimeOf(primary);
        List<ConvertionEdge> graph = edges.get();
        for (Want w : wants) {
            if (w.target() == null) {
                continue;
            }
            boolean needsStep = w.modifier() != null && !w.modifier().isBlank();
            List<ConvertionEdge> path = RenditionPlanner.shortestPath(graph, sourceMime, w.target().getMimeType(), needsStep);
            if (path != null && path.isEmpty()) {
                continue;   // the content is that format already
            }
            if (path == null) {
                if (find(primary, w.target(), w.modifier()) == null) {
                    Content failed = placeholder(s, primary, primary, w);
                    failed.setRenditionStatus(Content.RenditionFailed);
                    failed.setRenditionError("no conversion from " + sourceMime + " to " + w.target().getMimeType() + " is configured");
                    s.flushSupport();
                }
                continue;
            }
            Content previous = primary;
            for (int i = 0; i < path.size(); i++) {
                boolean last = i == path.size() - 1;
                ConvertionEdge e = path.get(i);
                Want step = last ? w : new Want(FormatSeeder.ensureForMime(s, e.getTargetMimeType()), null, null, null);
                Content row = find(primary, step.target(), step.modifier());
                if (row == null) {
                    row = placeholder(s, primary, previous, step);
                    jobs.add(job(vo, row, e, last ? w : null));
                } else if (retryFailed && Content.RenditionFailed.equals(row.getRenditionStatus())) {
                    row.setRenditionStatus(Content.RenditionPending);
                    row.setRenditionError(null);
                    row.setRenditionAttempts(0);
                    jobs.add(job(vo, row, e, last ? w : null));
                }
                previous = row;
            }
        }
        return jobs;
    }

    static Content find(Content primary, Format format, String modifier) {
        for (Content c : primary.getRenditions()) {
            if (c.getFormat() != null && c.getFormat().getName().equalsIgnoreCase(format.getName())
                    && java.util.Objects.equals(blankToNull(c.getPageModifier()), blankToNull(modifier))) {
                return c;
            }
        }
        return null;
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s;
    }

    private static Content placeholder(DMSSession s, Content primary, Content source, Want w) {
        Content c = new Content();
        if (c.getGuid() == null) {
            c.setGuid(com.hitorro.util.typesystem.TypeManager.getTypeManager().getTypeForClass(Content.class).getName() + ":" + UUID.randomUUID());
        }
        c.setStoreName(primary.getStoreName());
        String base = primary.getOriginalFileName() == null ? "rendition" : primary.getOriginalFileName().replaceAll("\\.[^./]*$", "");
        String ext = w.target().getExtension() != null ? w.target().getExtension() : w.target().getName();
        c.setOriginalFileName(base + (blankToNull(w.modifier()) == null ? "" : "_" + w.modifier()) + "." + ext);
        c.setParentRendition(primary);
        primary.getRenditions().add(c);
        c.setFormat(w.target());
        c.setPageModifier(blankToNull(w.modifier()));
        c.setRenditionStatus(Content.RenditionPending);
        c.setRenditionAttempts(0);
        c.setSourceContentId(source.getId());
        c.setRenditionDescriptorId(w.descriptorId());
        s.persist(c);
        s.flushSupport();   // the job needs the id
        return c;
    }

    private static TransformJobParameters job(VersionableObject vo, Content row, ConvertionEdge e, Want finalWant) {
        TransformJobParameters p = new TransformJobParameters();
        p.provisionId();
        p.setRenditionContentId(row.getId());
        p.setJobGuid(vo.getGuid());
        p.setTransformerMethod(e.getTransformerMethod());
        List<String> args = new ArrayList<>();
        if (e.getMethodArgs() != null && !e.getMethodArgs().isBlank()) {
            args.add(e.getMethodArgs());
        }
        if (finalWant != null) {
            args.addAll(modifierArgs(finalWant.modifier()));
            args.addAll(optionArgs(finalWant.options()));
        }
        p.setTransformerMethodArgs(args.isEmpty() ? null : String.join(",", args));
        return p;
    }

    /** {@code thumb_256}: a 256 px square of page 1; {@code page_3}: page 3. */
    static List<String> modifierArgs(String modifier) {
        List<String> a = new ArrayList<>();
        if (modifier == null || modifier.isBlank()) {
            return a;
        }
        String m = modifier.toLowerCase(Locale.ROOT).strip();
        if (m.matches("thumb_\\d{1,5}")) {
            String n = m.substring("thumb_".length());
            a.add("width=" + n);
            a.add("height=" + n);
            a.add("page=1");
        } else if (m.matches("page_\\d{1,6}")) {
            a.add("page=" + m.substring("page_".length()));
        }
        return a;
    }

    /** Options are a flat JSON object; the transformers take {@code key=value} pairs. */
    static List<String> optionArgs(String options) {
        List<String> a = new ArrayList<>();
        if (options == null || options.isBlank()) {
            return a;
        }
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("\"([A-Za-z0-9_]+)\"\\s*:\\s*(\"([^\"]*)\"|[-A-Za-z0-9_.]+)").matcher(options);
        while (m.find()) {
            String v = m.group(3) != null ? m.group(3) : m.group(2);
            if (!v.contains(",") && !v.contains("=")) {
                a.add(m.group(1) + "=" + v);
            }
        }
        return a;
    }

    // ---- on demand

    /**
     * Asks for a rendition of an object's primary content. The principal needs what reading the content needs. READY
     * when it exists, PENDING when it is queued (the HTTP layer answers 202), FAILED when it failed for good or cannot
     * be made. Asking again while it is pending queues nothing more; asking again after a failure queues it again.
     */
    public static Result requestRendition(DMSSession user, String objectGuid, String formatName, String modifier) {
        VersionableObject vo = (VersionableObject) user.getObjectFromGuid(objectGuid);
        Content primary = vo == null ? null : primaryContent(vo);
        if (primary == null) {
            throw new IllegalArgumentException("the object has no content");
        }
        if (!user.canReadContent(primary)) {
            throw new AccessDeniedException("read access is required");
        }
        // what happens next is bookkeeping of the system: the principal only had to be allowed to read
        DMSSession s = ((DMSSessionFactory) DMSSessionFactory.getFactory()).getSystemSession();
        List<TransformJobParameters> jobs;
        try {
            Format target = FormatService.find(s, formatName);
            if (target == null) {
                throw new IllegalArgumentException("unknown format " + formatName);
            }
            VersionableObject svo = (VersionableObject) s.getObjectFromGuid(objectGuid);
            Content sprimary = primaryContent(svo);
            Content row = find(sprimary, target, modifier);
            if (row != null && !Content.RenditionFailed.equals(row.getRenditionStatus())) {
                return resultOf(row);
            }
            jobs = createRenditions(s, svo, sprimary, List.of(new Want(target, modifier, null, null)), true);
            s.commit();
            row = find(sprimary, target, modifier);
            Result r = row == null ? new Result(Status.READY, null, null) : resultOf(row);
            enqueueAll(jobs);
            return r;
        } finally {
            DMSSessionFactory.getFactory().rollbackClose(s);
        }
    }

    /**
     * {@link #requestRendition} for the content a client knows by id (the original file, not a rendition). The principal
     * needs what reading that content needs; an unknown content, one that cannot be read and one that is itself a
     * rendition are all answered with {@link AccessDeniedException} or {@link IllegalArgumentException} the HTTP layer
     * turns into 404 and 400.
     */
    public static Result requestRenditionOfContent(DMSSession user, long contentId, String formatName, String modifier) {
        return requestRendition(user, ownerGuid(user, contentId), formatName, modifier);
    }


    // ---- rendition management (list, attach, delete, transform)

    /**
     * One rendition of a content as a client sees it. The primary (the uploaded file) comes first. {@code origin} is
     * {@code uploaded} for the primary and for an attached file, {@code transformed} for what a converter made; it is
     * derived (an attached row has no rendition status), nothing is stored for it. {@code status} is ready, pending or
     * failed; {@code error} is the stored converter message, which callers must not show to clients.
     */
    public record RenditionInfo(Long contentId, String format, String mimeType, String modifier, long size, java.util.Date created,
                                boolean primary, String origin, String status, String error) {
    }

    public static final String OriginUploaded = "uploaded", OriginTransformed = "transformed";

    private static RenditionInfo info(Content c, boolean primary) {
        String status = resultOf(c).status().name().toLowerCase(Locale.ROOT);
        // a primary stored without a format (older uploads) shows the one its MIME type / extension stands for; read only, nothing is written
        Format shown = c.getFormat() != null || !primary ? c.getFormat() : FormatService.inferAsSystem(c);
        String format = shown == null ? null : shown.getName();
        String mime = shown != null && shown.getMimeType() != null ? shown.getMimeType() : FormatService.mimeOf(c);
        return new RenditionInfo(c.getId(), format, mime, blankToNull(c.getPageModifier()), c.getContentSize(), c.getCreationDate(), primary,
                primary || c.getRenditionStatus() == null ? OriginUploaded : OriginTransformed, status, c.getRenditionError());
    }

    /** The owner object (newest version) of a content, for a principal who may read it; its primary content is the row asked for. */
    private static VersionableObject ownerOf(DMSSession user, long contentId) {
        String guid = ownerGuid(user, contentId);
        VersionableObject vo = (VersionableObject) user.getObjectFromGuid(guid);
        if (vo == null) {
            throw new AccessDeniedException("read access is required");
        }
        return vo;
    }

    /**
     * The renditions of a content: the primary first, then every attached or generated one (pending and failed ones with
     * their status). The principal needs read on the content.
     */
    public static List<RenditionInfo> listRenditions(DMSSession user, long contentId) {
        VersionableObject vo = ownerOf(user, contentId);
        Content primary = primaryContent(vo);
        if (primary == null || !java.util.Objects.equals(primary.getId(), contentId)) {
            primary = (Content) user.getSingleObjectById(Content.class, contentId);
        }
        List<RenditionInfo> out = new ArrayList<>();
        out.add(info(primary, true));
        List<Content> rows = new ArrayList<>(primary.getRenditions());
        rows.sort(java.util.Comparator.comparing((Content c) -> c.getId() == null ? Long.MAX_VALUE : c.getId()));
        for (Content c : rows) {
            if (c.getFormat() != null) {
                out.add(info(c, false));
            }
        }
        return out;
    }

    /** The primary content the principal may write: unknown or unreadable is {@link AccessDeniedException} (404 upstream), read only is {@link ForbiddenToWriteException}. */
    public static final class ForbiddenToWriteException extends AccessDeniedException {
        public ForbiddenToWriteException() {
            super("write access is required");
        }
    }

    private static Content writablePrimary(DMSSession user, long contentId) {
        VersionableObject vo = ownerOf(user, contentId);
        if (!user.canWrite(vo)) {
            throw new ForbiddenToWriteException();
        }
        Content primary = (Content) user.getSingleObjectById(Content.class, contentId);
        return primary;
    }

    /**
     * Attaches a file the user made (a PDF, a translation) as a rendition of the content. The format has to be in the
     * registry; the same format and modifier cannot be attached twice (delete first), and the primary's own format
     * (without a modifier) is the primary already. The principal needs write on the object.
     */
    public static RenditionInfo attachRendition(DMSSession user, long contentId, String formatName, String modifier, String fileName,
                                                String mimeType, java.io.InputStream in) throws IOException {
        Content primary = writablePrimary(user, contentId);
        Format format = FormatService.findAsSystem(formatName);
        if (format == null) {
            throw new IllegalArgumentException("unknown format " + formatName);
        }
        String mod = blankToNull(modifier);
        if (mod != null && !mod.matches("[A-Za-z0-9_]{1,40}")) {
            throw new IllegalArgumentException("not a modifier: " + modifier);
        }
        Format own = FormatService.resolve(user, primary);
        if (mod == null && own != null && own.getName().equalsIgnoreCase(format.getName())) {
            throw new RenditionConflictException("that is the format of the primary rendition");
        }
        if (find(primary, format, mod) != null) {
            throw new RenditionConflictException();
        }
        com.hitorro.base.objects.ContentType ct = com.hitorro.basedms.cache.ContentTypeCache.getCache()
                .getContentTypeByMimeType(mimeType == null || mimeType.isBlank() ? format.getMimeType() : mimeType);
        if (ct == null) {
            ct = com.hitorro.basedms.cache.ContentTypeCache.getCache().getDefault();
        }
        Content c = new Content();
        if (c.getGuid() == null) {
            c.setGuid(com.hitorro.util.typesystem.TypeManager.getTypeManager().getTypeForClass(Content.class).getName() + ":" + UUID.randomUUID());
        }
        c.setStoreName(primary.getStoreName());
        c.setParentRendition(primary);
        c.setFormat(format);
        c.setPageModifier(mod);
        String name = fileName == null || fileName.isBlank() ? "rendition." + (format.getExtension() != null ? format.getExtension() : format.getName()) : fileName;
        try {
            if (!c.setContent(name, in, ct)) {
                throw new IOException("the content store could not take the file");
            }
        } catch (com.hitorro.util.io.StoreException e) {
            throw new IOException(e.getMessage(), e);
        }
        primary.getRenditions().add(c);
        user.persist(c);
        user.flushSupport();
        VersionableObject owner = (VersionableObject) user.getObjectFromGuid(ownerGuid(user, contentId));
        user.searchDirty(owner.getGuid());
        AuditService.record(user, AuditEvent.RenditionAttach, owner, Map.of("format", format.getName(), "modifier", String.valueOf(mod)));
        user.commit();
        return info(c, false);
    }

    /** Thrown by {@link #replacePrimary} when another user holds the lock (the checkout) on the object. */
    public static final class LockedByAnotherUserException extends RenditionConflictException {
        public LockedByAnotherUserException(String owner) {
            super("the document is checked out by " + owner);
        }
    }

    /**
     * Replaces the bytes of the primary content in place: same content row, same object and version (no new version).
     * The format is resolved again from the new file's type. Generated (transformed) renditions described the old bytes,
     * so they are deleted (rows and bytes) and the policy renditions are queued again; renditions the user attached stay.
     * The principal needs write on the object, and the object must not be locked by somebody else. The new bytes are
     * written before the row is touched, so a store failure ({@link IOException}) leaves the old content intact.
     */
    public static RenditionInfo replacePrimary(DMSSession user, long contentId, String fileName, String mimeType,
                                               java.io.InputStream in) throws IOException {
        Content primary = writablePrimary(user, contentId);
        String guid = ownerGuid(user, contentId);
        VersionableObject owner = (VersionableObject) user.getObjectFromGuid(guid);
        if (owner.isLocked() && !java.util.Objects.equals(owner.getLockOwner(), user.getUser())) {
            throw new LockedByAnotherUserException(owner.getLockOwner());
        }
        Format oldFormat = FormatService.resolve(user, primary);
        String name = fileName == null || fileName.isBlank() ? "content" : fileName;
        com.hitorro.base.objects.ContentType ct = mimeType == null || mimeType.isBlank() ? null
                : com.hitorro.basedms.cache.ContentTypeCache.getCache().getContentTypeByMimeType(mimeType);
        if (ct == null || "application/octet-stream".equalsIgnoreCase(ct.getMimeType())) {
            // an unknown or generic declared type (a desktop client sends none): the file name says what it is
            com.hitorro.base.objects.ContentType byName = com.hitorro.basedms.cache.ContentTypeCache.getCache().getTypeFromFileWithDefault(name);
            ct = byName != null ? byName : (ct != null ? ct : com.hitorro.basedms.cache.ContentTypeCache.getCache().getDefault());
        }
        // write into a scratch content first; the primary row is only changed once the bytes are safe in the store
        Content fresh = new Content();
        fresh.setStoreName(primary.getStoreName());
        try {
            if (!fresh.setContent(name, in, ct)) {
                throw new IOException("the content store could not take the file");
            }
        } catch (com.hitorro.util.io.StoreException e) {
            dropBytes(fresh);
            throw new IOException(e.getMessage(), e);
        } catch (IOException | RuntimeException e) {
            dropBytes(fresh);
            throw e;
        }
        Content old = new Content();   // only to reach the old bytes after the commit
        old.setStoreName(primary.getStoreName());
        old.setFileName(primary.getFileName());
        List<Content> doomed = new ArrayList<>();
        for (Content r : new ArrayList<>(primary.getRenditions())) {
            if (r.getRenditionStatus() != null) {
                doomed.add(r);
            }
        }
        List<Content> doomedBytes = new ArrayList<>();
        for (Content r : doomed) {
            Content b = new Content();
            b.setStoreName(r.getStoreName());
            b.setFileName(r.getFileName());
            doomedBytes.add(b);
            primary.getRenditions().remove(r);
            user.delete(r);
        }
        primary.setFileName(fresh.getFileName());
        primary.setOriginalFileName(name);
        primary.setContentSize(fresh.getContentSize());
        primary.setContentType(ct);
        primary.setFormat(null);
        Format format = FormatService.resolve(user, primary);
        user.searchDirty(guid);
        AuditService.record(user, AuditEvent.PrimaryReplace, owner, Map.of("oldFormat", String.valueOf(oldFormat == null ? null : oldFormat.getName()),
                "newFormat", String.valueOf(format == null ? null : format.getName()), "file", name));
        user.commit();
        for (Content b : doomedBytes) {
            dropBytes(b);
        }
        dropBytes(old);
        onVersionPersisted(user, guid, false);   // queues the policy renditions again; never throws
        return info(primary, true);
    }

    private static void dropBytes(Content c) {
        try {
            if (c.getFileName() != null) {
                c.delete();
            }
        } catch (IOException | RuntimeException e) {
            Log.util.error("the old file %s was not removed: %s", c.getFileName(), e.getMessage());
        }
    }

    /**
     * Deletes an attached or generated rendition (bytes and row). The primary is never deleted: its format, or no format
     * match other than the primary, is {@link PrimaryRenditionException}. The principal needs write on the object. A
     * pending rendition whose job runs later finds the row gone and ends.
     */
    public static void deleteRendition(DMSSession user, long contentId, String formatName, String modifier) {
        Content primary = writablePrimary(user, contentId);
        Format format = FormatService.findAsSystem(formatName);
        if (format == null) {
            throw new NoSuchRenditionException();
        }
        String mod = blankToNull(modifier);
        Content row = find(primary, format, mod);
        if (row == null) {
            Format own = FormatService.resolve(user, primary);
            if (mod == null && own != null && own.getName().equalsIgnoreCase(format.getName())) {
                throw new PrimaryRenditionException();
            }
            throw new NoSuchRenditionException();
        }
        if (row == primary || row.getParentRendition() == null || java.util.Objects.equals(row.getId(), primary.getId())) {
            throw new PrimaryRenditionException();
        }
        VersionableObject owner = (VersionableObject) user.getObjectFromGuid(ownerGuid(user, contentId));
        try {
            row.delete();   // the bytes (a file store); a row that was never written has none
        } catch (IOException | RuntimeException e) {
            Log.util.error("the file of rendition %s was not removed: %s", row.getId(), e.getMessage());
        }
        primary.getRenditions().remove(row);
        user.delete(row);
        user.searchDirty(owner.getGuid());
        AuditService.record(user, AuditEvent.RenditionDelete, owner, Map.of("format", format.getName(), "modifier", String.valueOf(mod)));
        user.commit();
    }

    /**
     * Asks for a transformation of the content: the explicit form of {@link #requestRenditionOfContent} (same access, the
     * same queueing and the same dedup: asking again while it is pending queues nothing more).
     */
    public static Result transform(DMSSession user, long contentId, String formatName, String modifier) {
        return requestRenditionOfContent(user, contentId, formatName, modifier);
    }

    /** {@link #openRendition} for the content a client knows by id; null when the rendition is not ready. */
    public static Content openRenditionOfContent(DMSSession user, long contentId, String formatName, String modifier) {
        return openRendition(user, ownerGuid(user, contentId), formatName, modifier);
    }

    /** The guid of the newest object that owns an original content the principal may read. */
    static String ownerGuid(DMSSession user, long contentId) {
        Content c = (Content) user.getSingleObjectById(Content.class, contentId);
        if (c == null || !user.canReadContent(c)) {
            throw new AccessDeniedException("read access is required");
        }
        if (c.getParentRendition() != null) {
            throw new IllegalArgumentException("renditions are asked of the original content, not of a rendition");
        }
        DMSSession s = ((DMSSessionFactory) DMSSessionFactory.getFactory()).getSystemSession();
        try {
            List<String> guids = s.createQuery("select vo.guid from VersionableObject vo join vo.contents c where c.id = :id order by vo.id desc",
                    String.class).setParameter("id", contentId).setMaxResults(1).list();
            if (guids.isEmpty()) {
                throw new AccessDeniedException("read access is required");
            }
            return guids.get(0);
        } finally {
            DMSSessionFactory.getFactory().rollbackClose(s);
        }
    }

    private static Result resultOf(Content row) {
        String st = row.getRenditionStatus();
        int attempts = row.getRenditionAttempts();
        Status status;
        if (st == null || Content.RenditionReady.equals(st)) {
            status = Status.READY;   // no status: an attached file, nothing generated it
        } else if (Content.RenditionFailed.equals(st) && (attempts == 0 || attempts > MaxRetries)) {
            status = Status.FAILED;   // cannot be made at all, or out of retries
        } else {
            status = Status.PENDING;  // queued, running, or failed and waiting for its next retry
        }
        return new Result(status, row.getId(), row.getRenditionError());
    }

    /**
     * The ready rendition of an object's content, to read, or null when it is not ready. The principal needs what
     * reading the primary content needs. Call it with a session that has not loaded the renditions of the content yet.
     */
    public static Content openRendition(DMSSession user, String objectGuid, String formatName, String modifier) {
        VersionableObject vo = (VersionableObject) user.getObjectFromGuid(objectGuid);
        Content primary = vo == null ? null : primaryContent(vo);
        if (primary == null) {
            return null;
        }
        if (!user.canReadContent(primary)) {
            throw new AccessDeniedException("read access is required");
        }
        Format f = FormatService.find(user, formatName);
        Content row = f == null ? null : find(primary, f, modifier);
        // an attached rendition has no status (nothing generated it): it is ready as it is
        if (row == null || (row.getRenditionStatus() != null && !Content.RenditionReady.equals(row.getRenditionStatus()))) {
            return null;
        }
        if (!user.canReadContent(row)) {
            throw new AccessDeniedException("read access is required");
        }
        return row;
    }

    // ---- running a step

    /** The job entry point (see TransformJob): result for the queue, with the retry delay when the step failed. */
    public static JobExecutionResult runJob(TransformJobParameters p, DMSSession s) {
        Outcome o = execute(s, p);
        if (o.done()) {
            return o.message() == null ? new JobExecutionResult(Level.INFO, "%s", "Done") : new JobExecutionResult(Level.WARN, "%s", o.message());
        }
        return new JobExecutionResult(o.retryInMinutes(), p);
    }

    /**
     * Runs one conversion step and records the result on the rendition: ready, or failed with the error. A failure is
     * answered with the delay of the next retry (1, 2, 4, 8, 16 minutes), then it is done. A step whose source is a
     * rendition that is not ready yet waits a minute, without counting an attempt.
     */
    public static Outcome execute(DMSSession s, TransformJobParameters p) {
        Content r = loadContent(s, p.getRenditionContentId());
        if (r == null) {
            return new Outcome(true, 0, "rendition " + p.getRenditionContentId() + " no longer exists");
        }
        if (Content.RenditionReady.equals(r.getRenditionStatus())) {
            return new Outcome(true, 0, null);
        }
        if (AssemblyPdfTransformer.METHOD_NAME.equals(p.getTransformerMethod())) {
            return executeAssemblyPdf(s, r, p);
        }
        Content src = r.getSourceContentId() == null ? r.getParentRendition() : loadContent(s, r.getSourceContentId());
        if (src == null) {
            return fail(s, r, p, "the content this rendition is made from is gone");
        }
        if (src.getParentRendition() != null && !Content.RenditionReady.equals(src.getRenditionStatus())) {
            if (Content.RenditionFailed.equals(src.getRenditionStatus()) && src.getRenditionAttempts() > MaxRetries) {
                return fail(s, r, p, "the step before it failed: " + src.getRenditionError(), true);
            }
            return new Outcome(false, 1, "waiting for the previous step");
        }
        try {
            String method = p.getTransformerMethod();
            TransformMethod m = method == null ? null : methods.apply(method);
            if (m == null) {
                throw new IOException("no transformer " + method);
            }
            if (!m.ensureServiceAvailable()) {
                throw new IOException("transformer " + method + " is not available (is the program installed and running?)");
            }
            BaseFile out = m.convert(io.read(src), p.getJobId(), p.getTransformerMethodArgs(), null, 0);
            if (!BaseFile.notNullAndExists(out)) {
                throw new IOException("transformer " + method + " made no output");
            }
            io.write(r, out, r.getFormat() == null ? null : r.getFormat().getMimeType());
        } catch (Exception e) {
            return fail(s, r, p, e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
        }
        return ready(s, r);
    }

    private static Outcome ready(DMSSession s, Content r) {
        r.setRenditionAttempts(r.getRenditionAttempts() + 1);
        r.setRenditionStatus(Content.RenditionReady);
        r.setRenditionError(null);
        audit(s, r, AuditEvent.RenditionReady, Map.of("format", String.valueOf(r.getFormat() == null ? null : r.getFormat().getName()),
                "modifier", String.valueOf(r.getPageModifier())));
        s.commit();
        return new Outcome(true, 0, null);
    }

    /**
     * The step that stitches an assembly: its parts were fixed (and the requester's access checked) when the render was
     * requested. A part whose own rendition is not ready makes the job wait; one that failed for good fails this one,
     * naming the node.
     */
    private static Outcome executeAssemblyPdf(DMSSession s, Content r, TransformJobParameters p) {
        try {
            List<AssemblyPdfTransformer.Part> loaded = new ArrayList<>();
            for (AssemblyPdfTransformer.Part part : AssemblyPdfTransformer.decode(p.getTransformerMethodArgs())) {
                if (part.contentId() == null) {
                    loaded.add(part);
                    continue;
                }
                Content c = loadContent(s, part.contentId());
                if (c == null) {
                    return fail(s, r, p, "the content of \"" + part.title() + "\" is gone", true);
                }
                if (c.getParentRendition() != null && !Content.RenditionReady.equals(c.getRenditionStatus())) {
                    if (Content.RenditionFailed.equals(c.getRenditionStatus()) && c.getRenditionAttempts() > MaxRetries) {
                        return fail(s, r, p, "the PDF of \"" + part.title() + "\" could not be made: " + c.getRenditionError(), true);
                    }
                    return new Outcome(false, 1, "waiting for the PDF of \"" + part.title() + "\"");
                }
                loaded.add(part.withPdf(io.read(c)));
            }
            BaseFile out = AssemblyPdfTransformer.merge(loaded, AssemblyPdfTransformer.wantsBookmarks(p.getTransformerMethodArgs()));
            if (!BaseFile.notNullAndExists(out)) {
                throw new IOException("the assembly PDF could not be made");
            }
            io.write(r, out, "application/pdf");
        } catch (Exception e) {
            return fail(s, r, p, e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
        }
        return ready(s, r);
    }

    /**
     * Queues the stitched PDF of an assembly as a rendition of the assembly's manifest content (made here when the
     * assembly has none). The caller has checked access and fixed the parts. Asking again returns the rendition that
     * exists (ready or pending); a failed one is queued again.
     */
    public static Result requestAssemblyPdf(String assemblyGuid, List<AssemblyPdfTransformer.Part> parts, boolean bookmarks, String manifestJson) {
        DMSSession s = ((DMSSessionFactory) DMSSessionFactory.getFactory()).getSystemSession();
        List<TransformJobParameters> jobs = new ArrayList<>();
        try {
            VersionableObject vo = (VersionableObject) s.getObjectFromGuid(assemblyGuid);
            if (vo == null) {
                throw new IllegalArgumentException("no such assembly");
            }
            Format pdf = FormatService.find(s, "pdf");
            if (pdf == null) {
                throw new IllegalStateException("the pdf format is not defined");
            }
            Content primary = primaryContent(vo);
            if (primary == null) {
                try {
                    primary = manifestWriter.write(s, vo, manifestJson);
                } catch (IOException e) {
                    throw new IllegalStateException("the manifest could not be stored: " + e.getMessage(), e);
                }
                s.persist(primary);
                s.flushSupport();
            }
            Content row = find(primary, pdf, null);
            if (row != null && !Content.RenditionFailed.equals(row.getRenditionStatus())) {
                return resultOf(row);
            }
            if (row == null) {
                row = placeholder(s, primary, primary, new Want(pdf, null, null, null));
            } else {
                row.setRenditionStatus(Content.RenditionPending);
                row.setRenditionError(null);
                row.setRenditionAttempts(0);
            }
            TransformJobParameters j = new TransformJobParameters();
            j.provisionId();
            j.setRenditionContentId(row.getId());
            j.setJobGuid(vo.getGuid());
            j.setTransformerMethod(AssemblyPdfTransformer.METHOD_NAME);
            j.setTransformerMethodArgs(AssemblyPdfTransformer.encode(parts, bookmarks));
            jobs.add(j);
            s.commit();
            Result res = resultOf(row);
            enqueueAll(jobs);
            return res;
        } finally {
            DMSSessionFactory.getFactory().rollbackClose(s);
        }
    }

    private static Outcome fail(DMSSession s, Content r, TransformJobParameters p, String error) {
        return fail(s, r, p, error, false);
    }

    private static Outcome fail(DMSSession s, Content r, TransformJobParameters p, String error, boolean terminal) {
        int attempts = terminal ? MaxRetries + 1 : r.getRenditionAttempts() + 1;
        r.setRenditionAttempts(attempts);
        r.setRenditionStatus(Content.RenditionFailed);
        r.setRenditionError(error);
        audit(s, r, AuditEvent.RenditionFailed, Map.of("format", String.valueOf(r.getFormat() == null ? null : r.getFormat().getName()),
                "modifier", String.valueOf(r.getPageModifier()), "attempt", attempts, "error", String.valueOf(error)));
        s.commit();
        if (attempts <= MaxRetries) {
            return new Outcome(false, 1 << (attempts - 1), error);
        }
        return new Outcome(true, 0, error);
    }

    private static Content loadContent(DMSSession s, Long id) {
        if (id == null) {
            return null;
        }
        List<Content> l = s.createQuery("from Content c where c.id = :id", Content.class).setParameter("id", id).list();
        return l.isEmpty() ? null : l.get(0);
    }

    /** The audit event goes on the newest object that holds the primary content of the rendition. */
    private static void audit(DMSSession s, Content rendition, String action, Map<String, ?> details) {
        Content root = rendition;
        for (int guard = 0; root.getParentRendition() != null && guard < 16; guard++) {
            root = root.getParentRendition();
        }
        List<VersionableObject> owners = s.createQuery("select vo from VersionableObject vo join vo.contents c where c.id = :id order by vo.id desc",
                VersionableObject.class).setParameter("id", root.getId()).setMaxResults(1).list();
        if (!owners.isEmpty()) {
            if (AuditEvent.RenditionReady.equals(action)) {
                s.searchDirty(owners.get(0).getGuid());   // a pdf rendition may now give the document its text
            }
            AuditService.record(s, action, owners.get(0), details);
        }
    }
}
