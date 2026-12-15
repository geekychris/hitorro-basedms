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
package com.hitorro.basedms.containment;

import com.hitorro.base.objects.AclLevel;
import com.hitorro.base.objects.AuditEvent;
import com.hitorro.base.objects.Containment;
import com.hitorro.base.objects.VersionLabel;
import com.hitorro.base.objects.VersionableObject;
import com.hitorro.basedms.security.AuditService;
import com.hitorro.basedms.security.CheckoutService;
import com.hitorro.basedms.security.LabelService;
import com.hitorro.basedms.security.LockGuard;
import com.hitorro.basedms.session.DMSSession;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Editing the structure of a virtual document. The rows hang off a parent <em>version</em>; a new version of the
 * parent gets copies of them (see {@link #copyRows}), so earlier versions keep their structure.
 *
 * <p>Who may edit: VERSION on the parent (WRITE when the caller has the parent checked out), RELATE on the head of the
 * child's tree. Someone else's check-out gives {@link com.hitorro.base.objects.ObjectLockedException}. Only the head of
 * a line can be edited (a version that has a successor is history).
 */
public final class ContainmentService {
    /** The gap between order numbers. */
    public static final int Gap = 1000;

    private static final String RowsOf = "select c from Containment c where c.parent = :p order by c.orderNo";
    private static final String RowById = "select c from Containment c where c.id = :id";

    private ContainmentService() {
    }

    // ---------------------------------------------------------------- editing

    /**
     * Add a child to a parent version.
     *
     * @param child    any version of the child's tree
     * @param position where it goes
     * @param binding  how its version is picked
     * @return the new row
     * @throws ContainmentCycleException if the child's structure reaches the parent
     */
    public static Containment addChild(DMSSession session, VersionableObject parent, VersionableObject child, Position position, Binding binding) {
        requireEditable(session, parent);
        Binding b = binding == null ? Binding.late() : binding;
        String childCanon = child.getCanonicalGuid();
        VersionableObject childHead = session.withoutAccessFilter(() -> LabelService.headInternal(session, childCanon));
        session.requireLevel(childHead == null ? child : childHead, AclLevel.RELATE);
        checkBinding(childCanon, b);
        rejectCycle(session, parent, childCanon, b);
        session.lockForUpdate(parent.getCanonical() != null ? parent.getCanonical() : parent);
        Containment c = new Containment();
        c.setParent(parent);
        c.setChildCanonicalGuid(childCanon);
        c.setNodeKey(UUID.randomUUID().toString());
        c.setCopyBehavior(Containment.CopyReference);
        apply(c, b, true);
        c.setOrderNo(orderFor(session, parent, null, position));
        session.persistSupport(c);
        session.flushSupport();
        AuditService.record(session, AuditEvent.ContainmentAdd, parent, details(c));
        return c;
    }

    /** Remove a child from its parent (the child itself is untouched). */
    public static void removeChild(DMSSession session, Containment row) {
        Containment c = managed(session, row);
        VersionableObject parent = c.getParent();
        requireEditable(session, parent);
        Map<String, Object> d = details(c);
        session.removeSupport(c);
        session.flushSupport();
        AuditService.record(session, AuditEvent.ContainmentRemove, parent, d);
    }

    /** Move a child to another place among its siblings. */
    public static void reorder(DMSSession session, Containment row, Position position) {
        Containment c = managed(session, row);
        VersionableObject parent = c.getParent();
        requireEditable(session, parent);
        session.lockForUpdate(parent.getCanonical() != null ? parent.getCanonical() : parent);
        int from = c.getOrderNo();
        int to = orderFor(session, parent, c, position);
        c.setOrderNo(to);
        session.flushSupport();
        AuditService.record(session, AuditEvent.ContainmentReorder, parent, Map.of("nodeKey", c.getNodeKey(), "from", from, "to", to));
    }

    /** Bind a child to another label or version, or back to late binding. */
    public static void rebind(DMSSession session, Containment row, Binding binding) {
        Containment c = managed(session, row);
        VersionableObject parent = c.getParent();
        requireEditable(session, parent);
        checkBinding(c.getChildCanonicalGuid(), binding);
        rejectCycle(session, parent, c.getChildCanonicalGuid(), binding);
        Map<String, Object> d = details(c);
        apply(c, binding, false);
        session.flushSupport();
        d.put("to", describe(c));
        AuditService.record(session, AuditEvent.ContainmentRebind, parent, d);
    }

    /** The rows of a parent version in order. Needs VERSION on the parent (an editor's view: readers use {@link StructureResolver}). */
    public static List<Containment> children(DMSSession session, VersionableObject parentVersion) {
        session.requireLevel(parentVersion, AclLevel.VERSION);
        return rows(session, parentVersion);
    }

    // ---------------------------------------------------------------- internal (versioning, deleting)

    /** The rows of a version in order, whoever may see the children. For internal use and for {@link StructureResolver}. */
    public static List<Containment> rows(DMSSession session, VersionableObject parent) {
        if (parent.getId() == null) {
            return new ArrayList<>();
        }
        return session.withoutAccessFilter(() -> session.createUnsecuredQuery(RowsOf, Containment.class)
                .setParameter("p", parent).list());
    }

    /** Copy the rows of the version a new version continues onto the new version (same child, order, binding, nodeKey). */
    public static void copyRows(DMSSession session, VersionableObject from, VersionableObject to) {
        if (from == null || from.getId() == null || to.getId() == null) {
            return;
        }
        List<Containment> rows = rows(session, from);
        for (Containment r : rows) {
            Containment c = new Containment();
            c.setParent(to);
            c.setChildCanonicalGuid(r.getChildCanonicalGuid());
            c.setOrderNo(r.getOrderNo());
            c.setBindingLabel(r.getBindingLabel());
            c.setBoundVersion(r.getBoundVersion());
            c.setUseNodeLabel(r.isUseNodeLabel());
            c.setCopyBehavior(r.getCopyBehavior());
            c.setNodeName(r.getNodeName());
            c.setNodeKey(r.getNodeKey());
            session.persistSupport(c);
        }
        if (!rows.isEmpty()) {
            session.flushSupport();
        }
    }

    /** Delete the rows of a version that is being deleted. */
    public static void deleteRowsOf(DMSSession session, VersionableObject parent) {
        if (parent.getId() == null) {
            return;
        }
        session.flushSupport();
        session.withoutAccessFilter(() -> session.createUnsecuredQuery("delete from Containment c where c.parent = :p")
                .setParameter("p", parent).executeUpdate());
    }

    /** A tree got a new root (its old root was deleted): rows and assembly nodes name it by the new guid. */
    public static void rekeyChild(DMSSession session, String oldGuid, String newGuid) {
        if (oldGuid == null || newGuid == null || oldGuid.equals(newGuid)) {
            return;
        }
        session.flushSupport();
        session.withoutAccessFilter(() -> {
            session.createUnsecuredQuery("update Containment c set c.childCanonicalGuid = :n where c.childCanonicalGuid = :o")
                    .setParameter("n", newGuid).setParameter("o", oldGuid).executeUpdate();
            session.createUnsecuredQuery("update AssemblyNode a set a.childCanonicalGuid = :n where a.childCanonicalGuid = :o")
                    .setParameter("n", newGuid).setParameter("o", oldGuid).executeUpdate();
        });
    }

    // ---------------------------------------------------------------- rules

    /** VERSION on the parent (WRITE if the caller holds the check-out), nobody else's lock, and the head of its line. */
    public static void requireEditable(DMSSession session, VersionableObject parent) {
        if (parent.getNextVersion() != null) {
            throw new IllegalStateException("only the latest version of a line can be given a structure: earlier versions keep theirs");
        }
        String owner = session.withoutAccessFilter(() -> session.createUnsecuredQuery(
                "select v.lockOwner from VersionableObject v where v.id = :id", String.class)
                .setParameter("id", parent.getId()).uniqueResult());
        LockGuard.check(session.getPrincipal(), parent.getGuid(), owner);
        boolean mine = owner != null && owner.equals(CheckoutService.lockName(session));
        session.requireLevel(parent, mine ? AclLevel.WRITE : AclLevel.VERSION);
    }

    private static void checkBinding(String childCanon, Binding b) {
        if (b.kind() == Binding.Kind.LABEL && !LabelService.isValidName(b.label())) {
            throw new IllegalArgumentException("a label is 1 to 80 letters, digits, '.', '_' or '-': " + b.label());
        }
        if (b.kind() == Binding.Kind.VERSION && !childCanon.equals(b.version().getCanonicalGuid())) {
            throw new IllegalArgumentException("the version is not a version of the child");
        }
    }

    private static void apply(Containment c, Binding b, boolean isNew) {
        switch (b.kind()) {
            case LATE -> {
                c.setBindingLabel(null);
                c.setBoundVersion(null);
            }
            case LABEL -> {
                c.setBindingLabel(b.label());
                c.setBoundVersion(null);
            }
            case VERSION -> {
                c.setBindingLabel(null);
                c.setBoundVersion(b.version());
            }
        }
        if (b.useNodeLabel() != null) {
            c.setUseNodeLabel(b.useNodeLabel());
        } else if (isNew) {
            c.setUseNodeLabel(false);
        }
        if (b.nodeName() != null) {
            c.setNodeName(b.nodeName().isBlank() ? null : b.nodeName());
        }
    }

    private static Containment managed(DMSSession session, Containment row) {
        if (row == null || row.getId() == null) {
            throw new IllegalArgumentException("no such containment row");
        }
        List<Containment> l = session.withoutAccessFilter(() -> session.createUnsecuredQuery(RowById, Containment.class)
                .setParameter("id", row.getId()).list());
        if (l.isEmpty()) {
            throw new IllegalArgumentException("no such containment row");
        }
        return l.get(0);
    }

    private static Map<String, Object> details(Containment c) {
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("nodeKey", c.getNodeKey());
        d.put("child", c.getChildCanonicalGuid());
        d.put("orderNo", c.getOrderNo());
        d.put("binding", describe(c));
        return d;
    }

    private static String describe(Containment c) {
        if (c.getBoundVersion() != null) {
            return "version " + c.getBoundVersion().getVersionLabel();
        }
        return c.getBindingLabel() != null ? "label " + c.getBindingLabel() : "late";
    }

    // ---------------------------------------------------------------- order numbers

    /**
     * The order number for a child at a position (the row being moved, if any, does not count as a sibling). When no
     * gap is left the siblings are renumbered in steps of {@link #Gap} first.
     */
    static int orderFor(DMSSession session, VersionableObject parent, Containment moving, Position position) {
        for (int attempt = 0; attempt < 2; attempt++) {
            List<Containment> sibs = new ArrayList<>(rows(session, parent));
            if (moving != null) {
                sibs.removeIf(s -> s.getId().equals(moving.getId()));
            }
            Integer n = tryOrder(sibs, position);
            if (n != null) {
                return n;
            }
            renumber(session, parent, moving);
        }
        throw new IllegalStateException("could not make room among the children");
    }

    /** The order number, or null when there is no room and the siblings need renumbering. */
    private static Integer tryOrder(List<Containment> sibs, Position position) {
        if (position instanceof Position.At at) {
            if (at.orderNo() <= 0) {
                throw new IllegalArgumentException("an order number is positive");
            }
            for (Containment s : sibs) {
                if (s.getOrderNo() == at.orderNo()) {
                    throw new IllegalArgumentException("order number " + at.orderNo() + " is taken");
                }
            }
            return at.orderNo();
        }
        if (position == null || position instanceof Position.Last) {
            return sibs.isEmpty() ? Gap : sibs.get(sibs.size() - 1).getOrderNo() + Gap;
        }
        if (position instanceof Position.First) {
            if (sibs.isEmpty()) {
                return Gap;
            }
            int first = sibs.get(0).getOrderNo();
            return first / 2 >= 1 && first / 2 < first ? first / 2 : null;
        }
        if (position instanceof Position.After a) {
            for (int i = 0; i < sibs.size(); i++) {
                if (sibs.get(i).getId() == a.containmentId()) {
                    int lo = sibs.get(i).getOrderNo();
                    if (i == sibs.size() - 1) {
                        return lo + Gap;
                    }
                    int mid = lo + (sibs.get(i + 1).getOrderNo() - lo) / 2;
                    return mid > lo ? mid : null;
                }
            }
            throw new IllegalArgumentException("there is no sibling " + a.containmentId() + " to put it after");
        }
        throw new IllegalArgumentException("unknown position");
    }

    /** Siblings (the moving row excluded) get 1000, 2000, ... in their present order. Two steps: the order is unique. */
    private static void renumber(DMSSession session, VersionableObject parent, Containment moving) {
        List<Containment> sibs = new ArrayList<>(rows(session, parent));
        if (moving != null) {
            sibs.removeIf(s -> s.getId().equals(moving.getId()));
            // park the moving row out of the way too
            moving.setOrderNo(-1);
        }
        for (int i = 0; i < sibs.size(); i++) {
            sibs.get(i).setOrderNo(-(i + 2));
        }
        session.flushSupport();
        for (int i = 0; i < sibs.size(); i++) {
            sibs.get(i).setOrderNo((i + 1) * Gap);
        }
        session.flushSupport();
    }

    // ---------------------------------------------------------------- cycles

    /**
     * Would a child bound this way make the parent contain itself? Depth first from the child's tree, following for
     * every row the CURRENT version of its child's tree and its own explicit (bound or labelled) version when that is
     * another one, so a cycle through any binding is found.
     */
    private static void rejectCycle(DMSSession session, VersionableObject parent, String childCanon, Binding binding) {
        String parentCanon = parent.getCanonicalGuid();
        List<String> trail = new ArrayList<>();
        trail.add(parentCanon);
        if (childCanon.equals(parentCanon)) {
            throw cycle(session, trail);
        }
        session.withoutAccessFilter(() -> {
            Set<VersionableObject> start = new LinkedHashSet<>();
            VersionableObject cur = LabelService.headInternal(session, childCanon);
            if (cur != null) {
                start.add(cur);
            }
            VersionableObject explicit = explicitVersion(session, childCanon, binding.kind() == Binding.Kind.VERSION ? binding.version() : null,
                    binding.kind() == Binding.Kind.LABEL ? binding.label() : null);
            if (explicit != null) {
                start.add(explicit);
            }
            Set<Long> seen = new HashSet<>();
            List<String> path = new ArrayList<>(trail);
            path.add(childCanon);
            if (reaches(session, start, parentCanon, seen, path, 0)) {
                throw cycle(session, path);
            }
        });
    }

    private static boolean reaches(DMSSession session, Set<VersionableObject> versions, String target, Set<Long> seen, List<String> path, int depth) {
        if (depth > 64) {
            return true;   // a structure this deep is a runaway: refuse
        }
        for (VersionableObject v : versions) {
            if (v.getId() == null || !seen.add(v.getId())) {
                continue;
            }
            for (Containment row : rows(session, v)) {
                String g = row.getChildCanonicalGuid();
                path.add(g);
                if (g.equals(target)) {
                    return true;
                }
                Set<VersionableObject> next = new LinkedHashSet<>();
                VersionableObject cur = LabelService.headInternal(session, g);
                if (cur != null) {
                    next.add(cur);
                }
                VersionableObject explicit = explicitVersion(session, g, row.getBoundVersion(), row.getBindingLabel());
                if (explicit != null) {
                    next.add(explicit);
                }
                if (reaches(session, next, target, seen, path, depth + 1)) {
                    return true;
                }
                path.remove(path.size() - 1);
            }
        }
        return false;
    }

    private static VersionableObject explicitVersion(DMSSession session, String canon, VersionableObject bound, String label) {
        if (bound != null) {
            return bound;
        }
        return label == null || VersionLabel.Current.equalsIgnoreCase(label) ? null : LabelService.findByLabelInternal(session, canon, label);
    }

    private static ContainmentCycleException cycle(DMSSession session, List<String> trail) {
        List<String> visible = new ArrayList<>();
        for (String g : trail) {
            VersionableObject head = session.withoutAccessFilter(() -> LabelService.headInternal(session, g));
            if (head != null && session.hasLevel(head, AclLevel.BROWSE)) {
                visible.add(g);
            }
        }
        return new ContainmentCycleException(visible);
    }
}
