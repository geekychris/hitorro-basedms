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
package com.hitorro.basedms.assembly;

import com.hitorro.base.objects.AclLevel;
import com.hitorro.base.objects.Assembly;
import com.hitorro.base.objects.AuditEvent;
import com.hitorro.base.objects.Content;
import com.hitorro.base.objects.Document;
import com.hitorro.base.objects.Format;
import com.hitorro.base.objects.VersionableObject;
import com.hitorro.basedms.containment.Node;
import com.hitorro.basedms.rendition.FormatService;
import com.hitorro.basedms.rendition.RenditionService;
import com.hitorro.basedms.security.AuditService;
import com.hitorro.basedms.session.DMSSession;
import com.hitorro.basedms.transformer.methods.AssemblyPdfTransformer;
import org.hibernate.Hibernate;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Renders an assembly to one PDF: the PDF of every node in tree order, with a bookmark per node. The requester needs READ
 * on the assembly and on every node (a node below that fails the request with a count: nothing is dropped silently, nothing
 * leaks). What the job stitches is fixed here, so it runs without privileges of its own. The result is the {@code pdf}
 * rendition of the assembly, read with the access to the assembly; <b>anyone with READ on the assembly can read it, also
 * without READ on a chapter</b>: the assembly's ACL is the grant.
 */
public final class AssemblyRenderService {
    private AssemblyRenderService() {
    }

    /** Render an assembly. Only {@code pdf} is supported. */
    public static RenditionService.Result requestRender(DMSSession user, Assembly assembly, String format, boolean bookmarks) {
        if (format == null || !"pdf".equals(format.toLowerCase(Locale.ROOT))) {
            throw new IllegalArgumentException("only pdf can be rendered");
        }
        user.requireLevel(assembly, AclLevel.READ);
        AssemblyService.View view = AssemblyService.get(user, assembly);
        List<Node> nodes = view.root().flatten();
        int denied = 0;
        for (Node n : nodes) {
            if (n.state() == Node.State.HIDDEN || (n.state() == Node.State.RESOLVED && !n.contentAvailable())) {
                denied++;
            } else if (n.state() == Node.State.UNRESOLVED) {
                throw new IllegalStateException("the assembly has a node that was not resolved (" + n.path() + "): " + n.reason());
            }
        }
        if (denied > 0) {
            throw new AssemblyIncompleteException("cannot render the assembly", denied);
        }
        List<AssemblyPdfTransformer.Part> parts = new ArrayList<>();
        List<Map<String, Object>> manifest = new ArrayList<>();
        for (Node n : nodes) {
            VersionableObject v = (VersionableObject) Hibernate.unproxy(n.version());
            String title = titleOf(n, v);
            int depth = n.path().isEmpty() ? 0 : n.path().split("/").length - 1;
            Long contentId = pdfOf(user, v, title, n.path());
            parts.add(new AssemblyPdfTransformer.Part(contentId, depth, title, null));
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("path", n.path().isEmpty() ? "/" : n.path());
            m.put("version", v.getGuid());
            m.put("title", title);
            manifest.add(m);
        }
        AuditService.record(user, AuditEvent.AssemblyRender, assembly, Map.of("format", "pdf", "nodes", nodes.size()));
        return RenditionService.requestAssemblyPdf(assembly.getGuid(), parts, bookmarks, manifestJson(assembly, manifest));
    }

    /**
     * Render the structure below a version: it is snapshotted first (frozen, under the label, CURRENT when none) so that
     * what was rendered can be reproduced. The snapshot is committed before the job is queued.
     */
    public static RenditionService.Result requestRender(DMSSession user, VersionableObject root, String label, String format, boolean bookmarks) {
        if (format == null || !"pdf".equals(format.toLowerCase(Locale.ROOT))) {
            throw new IllegalArgumentException("only pdf can be rendered");
        }
        Assembly a = AssemblyService.snapshot(user, root, label, "Render of " + root.getGuid(), null);
        user.commit();
        return requestRender(user, a, format, bookmarks);
    }

    /** The finished PDF, or null when it is not ready. Needs what reading the assembly's content needs. */
    public static Content open(DMSSession user, Assembly assembly) {
        return RenditionService.openRendition(user, assembly.getGuid(), "pdf", null);
    }

    private static Long pdfOf(DMSSession user, VersionableObject v, String title, String path) {
        Content primary = RenditionService.primaryContent(v);
        if (primary == null) {
            return null;
        }
        Format f = FormatService.resolve(user, primary);
        String mime = f != null ? f.getMimeType() : FormatService.mimeOf(primary);
        if ("application/pdf".equalsIgnoreCase(mime)) {
            return primary.getId();
        }
        RenditionService.Result r = RenditionService.requestRendition(user, v.getGuid(), "pdf", null);
        if (r.status() == RenditionService.Status.FAILED) {
            throw new IllegalStateException("the PDF of \"" + title + "\" (" + (path.isEmpty() ? "/" : path) + ") cannot be made: " + r.error());
        }
        return r.contentId() != null ? r.contentId() : primary.getId();
    }

    private static String titleOf(Node n, VersionableObject v) {
        if (n.nodeName() != null && !n.nodeName().isBlank()) {
            return n.nodeName();
        }
        if (v instanceof Document d && d.getTitle() != null) {
            return d.getTitle();
        }
        return v.getGuid();
    }

    private static String manifestJson(Assembly a, List<Map<String, Object>> nodes) {
        StringBuilder sb = new StringBuilder("{\"assembly\":\"").append(a.getGuid()).append("\",\"nodes\":[");
        for (int i = 0; i < nodes.size(); i++) {
            sb.append(i == 0 ? "" : ",").append(AuditService.json(nodes.get(i)));
        }
        return sb.append("]}").toString();
    }
}
