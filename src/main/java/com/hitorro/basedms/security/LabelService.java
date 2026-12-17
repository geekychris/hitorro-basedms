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
package com.hitorro.basedms.security;

import com.hitorro.base.objects.AclLevel;
import com.hitorro.base.objects.AuditEvent;
import com.hitorro.base.objects.VersionLabel;
import com.hitorro.base.objects.VersionableObject;
import com.hitorro.basedms.VersionTree;
import com.hitorro.basedms.session.DMSSession;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Symbolic version labels. A label names at most one version of a tree (unique on tree and label, enforced by the
 * database as well). {@code CURRENT} is a stored label that the system maintains: set when a tree is created, moved
 * when a new version continues the line, on check-in and when the version that carried it is deleted. {@code LATEST} is
 * never stored: it is the head of the main line. Both names are reserved, callers cannot assign or remove them.
 */
public final class LabelService {
    private static final Pattern Valid = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,79}");

    private LabelService() {
    }

    // ---------------------------------------------------------------- public API (checks access, audits)

    /**
     * Put a label on a version, moving it from the version that has it now. Idempotent: assigning a label to the
     * version that already has it changes nothing. Needs VERSION on the version.
     *
     * @throws IllegalArgumentException for a reserved or malformed label
     */
    public static void assignLabel(DMSSession session, VersionableObject version, String label) {
        checkName(label);
        session.requireLevel(version, AclLevel.VERSION);
        VersionLabel existing = row(session, version.getCanonicalGuid(), label);
        if (existing != null && VersionTree.same(existing.getVersion(), version)) {
            return;
        }
        Map<String, Object> details = new LinkedHashMap<>();
        details.put("label", label);
        if (existing != null) {
            details.put("movedFrom", existing.getVersion().getVersionLabel());
        }
        assign(session, version, label);
        AuditService.record(session, AuditEvent.LabelAssign, version, details);
    }

    /** Remove a label (from whichever version has it). Needs VERSION on that version. */
    public static boolean removeLabel(DMSSession session, VersionableObject version, String label) {
        checkName(label);
        session.requireLevel(version, AclLevel.VERSION);
        VersionLabel l = row(session, version.getCanonicalGuid(), label);
        if (l == null || !VersionTree.same(l.getVersion(), version)) {
            return false;
        }
        session.removeSupport(l);
        session.searchDirty(version.getGuid());
        AuditService.record(session, AuditEvent.LabelRemove, version, Map.of("label", label));
        return true;
    }

    /**
     * The version of a tree that has a label, as the session's principal may see it: null if there is none or it is
     * not visible. CURRENT falls back to the head of the main line when the tree has no CURRENT row (a tree from before
     * 4.3.0); LATEST is that head.
     */
    public static VersionableObject findByLabel(DMSSession session, String canonicalGuid, String label) {
        if (VersionLabel.Latest.equalsIgnoreCase(label)) {
            return head(session, canonicalGuid);
        }
        List<VersionableObject> l = session.createQuery(
                "select l.version from VersionLabel l where l.canonicalGuid = :g and l.label = :l", VersionableObject.class)
                .setParameter("g", canonicalGuid).setParameter("l", normalize(label)).list();
        if (!l.isEmpty()) {
            return l.get(0);
        }
        return VersionLabel.Current.equalsIgnoreCase(label) ? head(session, canonicalGuid) : null;
    }

    /** The symbolic labels on a version (CURRENT included, LATEST when it is the head of the main line). */
    public static List<String> labelsOf(DMSSession session, VersionableObject version) {
        List<String> out = new ArrayList<>(session.createUnsecuredQuery(
                "select l.label from VersionLabel l where l.version = :v order by l.label", String.class)
                .setParameter("v", version).list());
        if (!out.contains(VersionLabel.Current) && isComputedCurrent(session, version)) {
            out.add(VersionLabel.Current);
        }
        if (VersionTree.same(VersionTree.mainLineHead(version), version)) {
            out.add(VersionLabel.Latest);
        }
        return out;
    }

    // ---------------------------------------------------------------- system API

    /** Is this a well formed label name (CURRENT and LATEST included)? */
    public static boolean isValidName(String label) {
        return label != null && Valid.matcher(label).matches();
    }

    /**
     * The version of a tree that has a label, whoever may see it: for structure resolution, which decides access
     * itself afterwards. Null when the tree or the label does not exist. CURRENT and LATEST fall back to the head of the
     * main line.
     */
    public static VersionableObject findByLabelInternal(DMSSession session, String canonicalGuid, String label) {
        if (!VersionLabel.Latest.equalsIgnoreCase(label)) {
            List<VersionableObject> l = session.createUnsecuredQuery(
                    "select l.version from VersionLabel l where l.canonicalGuid = :g and l.label = :l", VersionableObject.class)
                    .setParameter("g", canonicalGuid).setParameter("l", normalize(label)).list();
            if (!l.isEmpty()) {
                return l.get(0);
            }
            if (!VersionLabel.Current.equalsIgnoreCase(label)) {
                return null;
            }
        }
        return headInternal(session, canonicalGuid);
    }

    /** The head of the main line of a tree, whoever may see it; null when the tree does not exist. */
    public static VersionableObject headInternal(DMSSession session, String canonicalGuid) {
        List<VersionableObject> roots = session.createUnsecuredQuery("from VersionableObject v where v.guid = :g", VersionableObject.class)
                .setParameter("g", canonicalGuid).list();
        return roots.isEmpty() ? null : VersionTree.mainLineHead(roots.get(0));
    }

    /**
     * Put a label on a version, moving it from the version that has it now, without the VERSION check of
     * {@link #assignLabel}: for a lifecycle state that sets a label (the permit to run the lifecycle is the grant).
     * Does not audit; the caller does.
     */
    public static void assignInternal(DMSSession session, VersionableObject version, String label) {
        if (!isValidName(label) || VersionLabel.isReserved(label)) {
            throw new IllegalArgumentException("not a label a lifecycle may set: " + label);
        }
        assign(session, version, label);
    }

    /** Remove a label from a version when it holds it, without the VERSION check; true when a row was removed. */
    public static boolean removeInternal(DMSSession session, VersionableObject version, String label) {
        if (VersionLabel.isReserved(label)) {
            return false;
        }
        VersionLabel l = row(session, version.getCanonicalGuid(), label);
        if (l == null || !VersionTree.same(l.getVersion(), version)) {
            return false;
        }
        session.removeSupport(l);
        session.searchDirty(version.getGuid());
        return true;
    }

    /** Move CURRENT to a version (no access check: internal, part of creating or deleting versions). */
    public static void setCurrentInternal(DMSSession session, VersionableObject version) {
        assign(session, version, VersionLabel.Current);
    }

    /** True when CURRENT is on this version, by row or, for a tree without a CURRENT row, by being the head. */
    public static boolean hasCurrent(DMSSession session, VersionableObject version) {
        if (version.getId() == null) {
            return false;
        }
        Long n = session.createUnsecuredQuery("select count(l) from VersionLabel l where l.version = :v and l.label = :c", Long.class)
                .setParameter("v", version).setParameter("c", VersionLabel.Current).uniqueResult();
        return (n != null && n > 0) || isComputedCurrent(session, version);
    }

    /**
     * Was {@code parent} CURRENT just before a new version was appended to it (it already points at the new one)? By
     * its CURRENT row; for a tree without a CURRENT row (from before 4.3.0) by being on the main line, where the head
     * is the only candidate.
     */
    public static boolean wasCurrentBeforeContinuation(DMSSession session, VersionableObject parent) {
        VersionLabel row = row(session, parent.getCanonicalGuid(), VersionLabel.Current);
        if (row != null) {
            return VersionTree.same(row.getVersion(), parent);
        }
        return VersionTree.isMainLine(parent);
    }

    private static boolean isComputedCurrent(DMSSession session, VersionableObject version) {
        if (row(session, version.getCanonicalGuid(), VersionLabel.Current) != null) {
            return false;
        }
        return VersionTree.same(VersionTree.mainLineHead(version), version);
    }

    /** Remove every label row of a version before it is deleted; the names, CURRENT excluded, are returned. */
    public static List<String> dropLabelsOf(DMSSession session, VersionableObject version) {
        List<String> dropped = new ArrayList<>();
        if (version.getId() == null) {
            return dropped;
        }
        List<VersionLabel> rows = session.createUnsecuredQuery("select l from VersionLabel l where l.version = :v", VersionLabel.class)
                .setParameter("v", version).list();
        for (VersionLabel l : rows) {
            if (!VersionLabel.Current.equals(l.getLabel())) {
                dropped.add(l.getLabel());
                AuditService.record(session, AuditEvent.LabelRemove, version,
                        Map.of("label", l.getLabel(), "reason", "version deleted"));
            }
            session.removeSupport(l);
        }
        return dropped;
    }

    // ---------------------------------------------------------------- internals

    private static void checkName(String label) {
        if (label == null || VersionLabel.isReserved(label)) {
            throw new IllegalArgumentException("the label names CURRENT and LATEST are reserved");
        }
        if (!Valid.matcher(label).matches()) {
            throw new IllegalArgumentException("a label is 1 to 80 letters, digits, '.', '_' or '-': " + label);
        }
    }

    private static String normalize(String label) {
        return VersionLabel.Current.equalsIgnoreCase(label) ? VersionLabel.Current : label;
    }

    private static VersionLabel row(DMSSession session, String canonicalGuid, String label) {
        return session.createUnsecuredQuery("select l from VersionLabel l where l.canonicalGuid = :g and l.label = :l", VersionLabel.class)
                .setParameter("g", canonicalGuid).setParameter("l", label).uniqueResult();
    }

    private static VersionableObject head(DMSSession session, String canonicalGuid) {
        List<VersionableObject> roots = session.createQuery("from VersionableObject v where v.guid = :g", VersionableObject.class)
                .setParameter("g", canonicalGuid).list();
        return roots.isEmpty() ? null : session.readable(VersionTree.mainLineHead(roots.get(0)));
    }

    /**
     * Insert or move the label row. The tree is serialised on its root row (a write lock), so two callers assigning
     * the same label cannot both insert; the unique constraint is the backstop.
     */
    private static void assign(DMSSession session, VersionableObject version, String label) {
        VersionableObject root = version.getCanonical() != null ? version.getCanonical() : version;
        if (root.getId() != null) {
            session.lockForUpdate(root);
        }
        VersionLabel l = row(session, version.getCanonicalGuid(), label);
        session.searchDirty(version.getGuid());
        if (l == null) {
            session.persistSupport(new VersionLabel(version.getCanonicalGuid(), label, version));
        } else if (!VersionTree.same(l.getVersion(), version)) {
            session.searchDirty(l.getVersion().getGuid());   // the version that had it loses it
            l.setVersion(version);
        }
    }
}
