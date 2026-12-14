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

import com.hitorro.base.objects.Folder;
import com.hitorro.base.objects.Format;
import com.hitorro.base.objects.RenditionDescriptor;
import com.hitorro.base.objects.RenditionPolicy;
import com.hitorro.base.objects.VersionableObject;
import com.hitorro.basedms.session.DMSSession;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Which policies apply to an object, and the default policy. */
public final class PolicyService {
    public static final String DefaultPrefix = "default.office.";
    /** The office formats the default policy makes a PDF and a thumbnail of. */
    static final List<String> OfficeFormats = List.of("docx", "doc", "xlsx", "xls", "pptx", "ppt", "odt", "ods", "odp", "rtf");

    private PolicyService() {
    }

    /**
     * Whether a policy applies.
     *
     * @param type             the class of the object (a policy for {@code Document} applies to its subclasses too)
     * @param folderPath       path of the object's primary folder, or null
     * @param sourceFormatName format of the object's primary content, or null when unknown
     * @param firstVersion     true when this is the first version of the object, false for a check-in
     */
    public static boolean matches(RenditionPolicy p, Class<?> type, String folderPath, String sourceFormatName, boolean firstVersion) {
        if (!p.isEnabled() || p.getTrigger() == RenditionPolicy.Trigger.ON_DEMAND) {
            return false;
        }
        if (p.getTrigger() == RenditionPolicy.Trigger.ON_CREATE && !firstVersion) {
            return false;
        }
        String t = p.getAppliesToType();
        if (t != null && !t.isBlank()) {
            boolean found = false;
            for (Class<?> c = type; c != null && !found; c = c.getSuperclass()) {
                found = c.getSimpleName().equals(t.strip());
            }
            if (!found) {
                return false;
            }
        }
        String prefix = p.getAppliesToFolderPath();
        if (prefix != null && !prefix.isBlank()) {
            if (folderPath == null) {
                return false;
            }
            String pre = ("/" + prefix.strip().replaceAll("^/+|/+$", "")).toLowerCase(Locale.ROOT);
            String path = folderPath.toLowerCase(Locale.ROOT);
            if (!(path.equals(pre) || path.startsWith(pre + "/"))) {
                return false;   // /Projects must not match /ProjectsOld
            }
        }
        Format sf = p.getSourceFormat();
        if (sf != null && (sourceFormatName == null || !sf.getName().equalsIgnoreCase(sourceFormatName))) {
            return false;
        }
        return true;
    }

    /** The matching policies in priority order (lowest number first, then by id). */
    public static List<RenditionPolicy> select(List<RenditionPolicy> all, Class<?> type, String folderPath, String sourceFormatName, boolean firstVersion) {
        List<RenditionPolicy> l = new ArrayList<>();
        for (RenditionPolicy p : all) {
            if (matches(p, type, folderPath, sourceFormatName, firstVersion)) {
                l.add(p);
            }
        }
        l.sort(Comparator.comparingInt(RenditionPolicy::getPriority).thenComparing(p -> p.getId() == null ? 0L : p.getId()));
        return l;
    }

    /** The descriptors of these policies in order, a target (format and modifier) asked for twice only once. */
    public static List<RenditionDescriptor> descriptors(List<RenditionPolicy> policies) {
        Map<String, RenditionDescriptor> byTarget = new LinkedHashMap<>();
        for (RenditionPolicy p : policies) {
            for (RenditionDescriptor d : p.getDescriptors()) {
                if (d.getTargetFormat() != null) {
                    byTarget.putIfAbsent(targetKey(d), d);
                }
            }
        }
        return new ArrayList<>(byTarget.values());
    }

    static String targetKey(RenditionDescriptor d) {
        return d.getTargetFormat().getName().toLowerCase(Locale.ROOT) + "/" + (d.getModifier() == null ? "" : d.getModifier());
    }

    public static List<RenditionPolicy> all(DMSSession s) {
        return s.createQuery("from RenditionPolicy p order by p.priority, p.id", RenditionPolicy.class).list();
    }

    /** The path of the primary folder of an object, or null. */
    public static String folderPathOf(VersionableObject vo) {
        return vo.getOwningContainer() instanceof Folder f ? f.getPath() : null;
    }

    /**
     * The default policy: a PDF and a 256 px PNG thumbnail of page 1 for every office document, on create and on
     * check-in, one policy per office source format (so a plain text document is not given renditions that cannot be
     * made). Needs the formats ({@link FormatSeeder}). Idempotent.
     */
    public static int ensureDefaultPolicies(DMSSession s) {
        Format pdf = FormatService.find(s, "pdf");
        Format thumb = FormatService.find(s, FormatSeeder.ThumbName);
        if (pdf == null || thumb == null) {
            return 0;
        }
        RenditionDescriptor toPdf = descriptor(s, "pdf", pdf, null);
        RenditionDescriptor toThumb = descriptor(s, "thumb_256", thumb, "thumb_256");
        int made = 0;
        for (String src : OfficeFormats) {
            Format source = FormatService.find(s, src);
            String name = DefaultPrefix + src;
            if (source == null || !s.createQuery("from RenditionPolicy p where p.name = :n", RenditionPolicy.class).setParameter("n", name).list().isEmpty()) {
                continue;
            }
            RenditionPolicy p = new RenditionPolicy();
            p.setName(name);
            p.setAppliesToType("Document");
            p.setSourceFormat(source);
            p.setTrigger(RenditionPolicy.Trigger.ON_CHECKIN);
            p.setPriority(100);
            p.getDescriptors().add(toPdf);
            p.getDescriptors().add(toThumb);
            s.persistSupport(p);
            made++;
        }
        return made;
    }

    private static RenditionDescriptor descriptor(DMSSession s, String name, Format format, String modifier) {
        List<RenditionDescriptor> l = s.createQuery("from RenditionDescriptor d where d.name = :n and d.targetFormat.id = :f", RenditionDescriptor.class)
                .setParameter("n", "default." + name).setParameter("f", format.getId()).list();
        if (!l.isEmpty()) {
            return l.get(0);
        }
        RenditionDescriptor d = new RenditionDescriptor("default." + name, format, modifier);
        d.setDescription("made by the default rendition policy");
        s.persist(d);
        return d;
    }
}
