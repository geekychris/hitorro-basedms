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
import com.hitorro.base.objects.AssemblyNode;
import com.hitorro.base.objects.AuditEvent;
import com.hitorro.base.objects.Folder;
import com.hitorro.base.objects.VersionableObject;
import com.hitorro.basedms.containment.Node;
import com.hitorro.basedms.containment.StructureResolver;
import com.hitorro.basedms.folder.FolderService;
import com.hitorro.basedms.security.AuditService;
import com.hitorro.basedms.security.LabelService;
import com.hitorro.basedms.session.DMSSession;

import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/**
 * Assemblies: snapshots of a resolved virtual document, so that a release can be reproduced after every child has
 * moved on. A frozen assembly keeps the versions it names from being deleted ({@link #requireNotReferenced}).
 */
public final class AssemblyService {
    private static final String NodesOf = "select n from AssemblyNode n left join fetch n.resolvedVersion left join fetch n.parentNode where n.assembly = :a";
    private static final String AssembliesByRoot = "select a from Assembly a where a.rootVersion = :v";
    private static final String AssembliesOfTree = "select a from Assembly a join a.rootVersion r where r.canonicalGuid = :g order by a.createdAt desc, a.id desc";
    private static final String AssembliesByNode = "select a from Assembly a where a.id in (select n.assembly.id from AssemblyNode n where n.resolvedVersion = :v)";
    private static final String ParentsByBinding = "select p from VersionableObject p where p.id in (select c.parent.id from Containment c where c.boundVersion = :v and c.parent <> :v)";

    /** For tests: called before each node is stored, to inject a failure. */
    public static volatile Consumer<AssemblyNode> beforeNodePersist = null;

    private AssemblyService() {
    }

    /** An assembly and its tree as the reader may see it. */
    public record View(Assembly assembly, Node root) {
    }

    // ---------------------------------------------------------------- snapshot

    public static Assembly snapshot(DMSSession session, VersionableObject rootVersion, String label, String name, Folder folder) {
        return snapshot(session, rootVersion, label, name, folder, false);
    }

    /**
     * Resolve the structure below a version and keep the result, in the transaction of the session. Needs READ on the
     * root and BROWSE on every node; otherwise it fails with {@link AssemblyIncompleteException} (a count, no names).
     *
     * @param label           the assembly label for rows that name none (null: CURRENT)
     * @param allowUnresolved keep nodes that could not be resolved (with their reason); otherwise they refuse the snapshot
     */
    public static Assembly snapshot(DMSSession session, VersionableObject rootVersion, String label, String name, Folder folder,
                                    boolean allowUnresolved) {
        session.requireLevel(rootVersion, AclLevel.READ);
        Node tree = StructureResolver.resolve(session, rootVersion, label, StructureResolver.MaxDepth);
        int hidden = 0;
        List<String> unresolved = new ArrayList<>();
        for (Node n : tree.flatten()) {
            if (n.state() == Node.State.HIDDEN) {
                hidden++;
            } else if (n.state() == Node.State.UNRESOLVED) {
                unresolved.add(n.path() + ": " + n.reason());
            }
            if (n.truncated()) {
                throw new IllegalStateException("the structure is deeper than " + StructureResolver.MaxDepth + " levels");
            }
        }
        if (hidden > 0) {
            throw new AssemblyIncompleteException("cannot take the snapshot", hidden);
        }
        if (!unresolved.isEmpty() && !allowUnresolved) {
            throw new IllegalStateException(unresolved.size() + " nodes cannot be resolved: " + String.join("; ", unresolved));
        }
        if (folder != null) {
            session.requireLevel(folder, AclLevel.RELATE);
        }
        Assembly a = new Assembly();
        String guid = com.hitorro.base.typesystem.GuidBaseType.computeGuid(
                com.hitorro.util.typesystem.TypeManager.getTypeManager().getTypeForClass(Assembly.class));
        a.initAsRoot(guid);
        a.setName(name == null || name.isBlank() ? "Assembly of " + rootVersion.getGuid() : name);
        a.setRootVersion(rootVersion);
        a.setLabelUsed(label);
        a.setCreatedBy(session.getUser());
        a.setCreatedAt(new Date());
        a.setFrozen(true);
        if (folder != null) {
            a.setOwningContainer(folder);
            a.addContainer(folder);
        }
        session.persist(a);
        Map<Node, AssemblyNode> made = new IdentityHashMap<>();
        for (Node n : tree.flatten()) {
            if (n == tree) {
                continue;
            }
            AssemblyNode an = new AssemblyNode();
            an.setAssembly(a);
            Node parent = parentOf(tree, n);
            an.setParentNode(parent == tree ? null : made.get(parent));
            an.setOrderNo(n.orderNo());
            an.setContainmentId(n.containmentId());
            an.setNodeKey(n.nodeKey());
            an.setChildCanonicalGuid(n.childCanonicalGuid());
            an.setNodeName(n.nodeName());
            an.setResolvedVersion(n.version());
            an.setUnresolvedReason(n.reason());
            an.setPath(n.path());
            Consumer<AssemblyNode> hook = beforeNodePersist;
            if (hook != null) {
                hook.accept(an);
            }
            session.persistSupport(an);
            made.put(n, an);
        }
        session.flushSupport();
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("root", rootVersion.getGuid());
        d.put("label", label == null ? "CURRENT" : label);
        d.put("nodes", made.size());
        AuditService.record(session, AuditEvent.AssemblySnapshot, a, d);
        return a;
    }

    private static Node parentOf(Node root, Node target) {
        List<Node> stack = new ArrayList<>();
        stack.add(root);
        while (!stack.isEmpty()) {
            Node n = stack.remove(stack.size() - 1);
            for (Node c : n.children()) {
                if (c == target) {
                    return n;
                }
                stack.add(c);
            }
        }
        return null;
    }

    // ---------------------------------------------------------------- reading

    /** An assembly by its guid, or null. The caller needs BROWSE on it to see it. */
    public static Assembly find(DMSSession session, String guid) {
        Object o = session.getObjectFromGuid(guid);
        return o instanceof Assembly a && session.hasLevel(a, AclLevel.BROWSE) ? a : null;
    }

    /**
     * The assemblies taken of a virtual document (of any of its versions), newest first. Only those the reader may
     * browse are returned; the rest are left out without a trace.
     */
    public static List<Assembly> listForRoot(DMSSession session, VersionableObject root) {
        session.requireLevel(root, AclLevel.BROWSE);
        List<Assembly> all = session.withoutAccessFilter(() -> session.createUnsecuredQuery(AssembliesOfTree, Assembly.class)
                .setParameter("g", root.getCanonicalGuid()).list());
        List<Assembly> out = new ArrayList<>();
        for (Assembly a : all) {
            if (session.hasLevel(a, AclLevel.BROWSE)) {
                out.add(a);
            }
        }
        return out;
    }

    /** The assembly and its tree; every node is judged by the reader's access at the moment of reading. */
    public static View get(DMSSession session, Assembly assembly) {
        session.requireLevel(assembly, AclLevel.BROWSE);
        List<AssemblyNode> rows = nodesOf(session, assembly);
        Map<Long, List<AssemblyNode>> byParent = new HashMap<>();
        for (AssemblyNode n : rows) {
            byParent.computeIfAbsent(n.getParentNode() == null ? null : n.getParentNode().getId(), k -> new ArrayList<>()).add(n);
        }
        for (List<AssemblyNode> l : byParent.values()) {
            l.sort((x, y) -> Integer.compare(x.getOrderNo(), y.getOrderNo()));
        }
        VersionableObject rootV = assembly.getRootVersion();
        Node root;
        if (rootV != null && session.hasLevel(rootV, AclLevel.BROWSE)) {
            root = new Node("", null, 0, Node.State.RESOLVED, null, rootV, rootV.getCanonicalGuid(), null, null, session.hasLevel(rootV, AclLevel.READ));
        } else {
            root = Node.hidden("", null, 0, null);
        }
        attach(session, root, null, byParent);
        return new View(assembly, root);
    }

    private static void attach(DMSSession session, Node into, Long parentId, Map<Long, List<AssemblyNode>> byParent) {
        for (AssemblyNode an : byParent.getOrDefault(parentId, List.of())) {
            Node n = toNode(session, an);
            into.children().add(n);
            if (n.state() != Node.State.HIDDEN) {
                attach(session, n, an.getId(), byParent);
            }
        }
    }

    private static Node toNode(DMSSession session, AssemblyNode an) {
        VersionableObject v = an.getResolvedVersion();
        if (v == null) {
            VersionableObject head = session.withoutAccessFilter(() -> LabelService.headInternal(session, an.getChildCanonicalGuid()));
            if (head == null || !session.hasLevel(head, AclLevel.BROWSE)) {
                return Node.hidden(an.getPath(), an.getContainmentId(), an.getOrderNo(), an.getNodeKey());
            }
            return new Node(an.getPath(), an.getContainmentId(), an.getOrderNo(), Node.State.UNRESOLVED, an.getNodeKey(), null,
                    an.getChildCanonicalGuid(), an.getNodeName(), an.getUnresolvedReason(), false);
        }
        AclLevel level = session.effectiveLevel(v);
        if (!level.atLeast(AclLevel.BROWSE)) {
            return Node.hidden(an.getPath(), an.getContainmentId(), an.getOrderNo(), an.getNodeKey());
        }
        return new Node(an.getPath(), an.getContainmentId(), an.getOrderNo(), Node.State.RESOLVED, an.getNodeKey(), v,
                an.getChildCanonicalGuid(), an.getNodeName(), null, level.atLeast(AclLevel.READ));
    }

    /** The stored nodes of an assembly, with versions and parent nodes loaded, no access applied. */
    public static List<AssemblyNode> nodesOf(DMSSession session, Assembly assembly) {
        return session.withoutAccessFilter(() -> session.createUnsecuredQuery(NodesOf, AssemblyNode.class)
                .setParameter("a", assembly).list());
    }

    // ---------------------------------------------------------------- diff

    /** What changed from assembly {@code a} to assembly {@code b}. Needs BROWSE on both. */
    public static DiffResult diff(DMSSession session, Assembly a, Assembly b) {
        session.requireLevel(a, AclLevel.BROWSE);
        session.requireLevel(b, AclLevel.BROWSE);
        Map<String, AssemblyNode> ma = byKey(nodesOf(session, a));
        Map<String, AssemblyNode> mb = byKey(nodesOf(session, b));
        List<DiffResult.Entry> added = new ArrayList<>(), removed = new ArrayList<>(), moved = new ArrayList<>(), changed = new ArrayList<>();
        Set<String> keys = new LinkedHashSet<>(ma.keySet());
        keys.addAll(mb.keySet());
        for (String k : keys) {
            AssemblyNode x = ma.get(k);
            AssemblyNode y = mb.get(k);
            if (x == null) {
                added.add(entry(session, k, null, y));
            } else if (y == null) {
                removed.add(entry(session, k, x, null));
            } else {
                if (!java.util.Objects.equals(parentKey(x), parentKey(y)) || x.getOrderNo() != y.getOrderNo()) {
                    moved.add(entry(session, k, x, y));
                }
                if (!java.util.Objects.equals(versionId(x), versionId(y)) || !x.getChildCanonicalGuid().equals(y.getChildCanonicalGuid())
                        || !java.util.Objects.equals(x.getUnresolvedReason(), y.getUnresolvedReason())) {
                    changed.add(entry(session, k, x, y));
                }
            }
        }
        return new DiffResult(added, removed, moved, changed);
    }

    private static Map<String, AssemblyNode> byKey(List<AssemblyNode> nodes) {
        Map<String, AssemblyNode> m = new LinkedHashMap<>();
        nodes.sort((p, q) -> p.getPath().compareTo(q.getPath()));
        for (AssemblyNode n : nodes) {
            m.put(n.getNodeKey(), n);
        }
        return m;
    }

    private static String parentKey(AssemblyNode n) {
        return n.getParentNode() == null ? null : n.getParentNode().getNodeKey();
    }

    private static Long versionId(AssemblyNode n) {
        return n.getResolvedVersion() == null ? null : n.getResolvedVersion().getId();
    }

    private static DiffResult.Entry entry(DMSSession session, String key, AssemblyNode x, AssemblyNode y) {
        boolean hidden = !visible(session, x) || !visible(session, y);
        if (hidden) {
            return new DiffResult.Entry(key, true, null, x == null ? null : x.getContainmentId(), y == null ? null : y.getContainmentId(),
                    x == null ? null : x.getPath(), y == null ? null : y.getPath(), null, null, null, null);
        }
        AssemblyNode any = x != null ? x : y;
        return new DiffResult.Entry(key, false, any.getChildCanonicalGuid(), x == null ? null : x.getContainmentId(),
                y == null ? null : y.getContainmentId(), x == null ? null : x.getPath(), y == null ? null : y.getPath(),
                x == null || x.getResolvedVersion() == null ? null : x.getResolvedVersion().getGuid(),
                y == null || y.getResolvedVersion() == null ? null : y.getResolvedVersion().getGuid(),
                x == null || x.getResolvedVersion() == null ? null : x.getResolvedVersion().getVersionLabel(),
                y == null || y.getResolvedVersion() == null ? null : y.getResolvedVersion().getVersionLabel());
    }

    /** May the caller browse what this node resolved to (an unresolved node: the tree)? A missing node is visible. */
    private static boolean visible(DMSSession session, AssemblyNode n) {
        if (n == null) {
            return true;
        }
        if (n.getResolvedVersion() != null) {
            return session.hasLevel(n.getResolvedVersion(), AclLevel.BROWSE);
        }
        VersionableObject head = session.withoutAccessFilter(() -> LabelService.headInternal(session, n.getChildCanonicalGuid()));
        return head != null && session.hasLevel(head, AclLevel.BROWSE);
    }

    // ---------------------------------------------------------------- deleting

    /**
     * Refuses to delete a version that an assembly (frozen or not) or an early-bound containment row names, and a frozen
     * assembly itself. Runs before anything is unlinked. A version that is a non-frozen assembly takes its nodes with it.
     */
    public static void requireNotReferenced(DMSSession session, VersionableObject version) {
        if (version.getId() == null) {
            return;
        }
        if (version instanceof Assembly self) {
            if (self.isFrozen()) {
                throw new IllegalStateException("a frozen assembly cannot be deleted: unfreeze it first");
            }
            session.flushSupport();
            session.createUnsecuredQuery("update AssemblyNode n set n.parentNode = null where n.assembly = :a")
                    .setParameter("a", self).executeUpdate();
            session.createUnsecuredQuery("delete from AssemblyNode n where n.assembly = :a").setParameter("a", self).executeUpdate();
        }
        session.flushSupport();
        Set<Assembly> assemblies = new LinkedHashSet<>();
        assemblies.addAll(session.createUnsecuredQuery(AssembliesByRoot, Assembly.class).setParameter("v", version).list());
        assemblies.addAll(session.createUnsecuredQuery(AssembliesByNode, Assembly.class).setParameter("v", version).list());
        List<VersionableObject> parents = session.createUnsecuredQuery(ParentsByBinding, VersionableObject.class)
                .setParameter("v", version).list();
        assemblies.removeIf(a -> a.getId() != null && a.getId().equals(version.getId()));
        if (assemblies.isEmpty() && parents.isEmpty()) {
            return;
        }
        List<String> names = new ArrayList<>();
        int hiddenAssemblies = 0;
        for (Assembly a : assemblies) {
            if (session.hasLevel(a, AclLevel.BROWSE)) {
                names.add(a.getName() + (a.isFrozen() ? "" : " (not frozen)"));
            } else {
                hiddenAssemblies++;
            }
        }
        List<String> guids = new ArrayList<>();
        int hiddenParents = 0;
        for (VersionableObject p : parents) {
            if (session.hasLevel(p, AclLevel.BROWSE)) {
                guids.add(p.getGuid());
            } else {
                hiddenParents++;
            }
        }
        AuditService.record(session, AuditEvent.DeleteRefused, version,
                Map.of("assemblies", assemblies.size(), "parents", parents.size()));
        throw new VersionReferencedException(version.getGuid(), names, hiddenAssemblies, guids, hiddenParents);
    }

    /** Make an assembly deletable (and no longer a guarantee). Needs DELETE on it. Audited. */
    public static void unfreeze(DMSSession session, Assembly assembly) {
        session.requireLevel(assembly, AclLevel.DELETE);
        if (assembly.isFrozen()) {
            assembly.setFrozen(false);
            AuditService.record(session, AuditEvent.AssemblyUnfreeze, assembly, null);
        }
    }
}
