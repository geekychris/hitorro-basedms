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
import com.hitorro.base.objects.Containment;
import com.hitorro.base.objects.VersionLabel;
import com.hitorro.base.objects.VersionableObject;
import com.hitorro.basedms.exceptions.AccessDeniedException;
import com.hitorro.basedms.security.LabelService;
import com.hitorro.basedms.session.DMSSession;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Resolves the structure of a virtual document to a tree of versions.
 *
 * <p>The version of a node is, in this order: the row's {@code boundVersion} (early binding); its {@code bindingLabel};
 * the label in force for it (the assembly label, or the label a parent passed down with {@code useNodeLabel}); CURRENT.
 * The walk reads with the access filter off (a node's place in the order has to be clear) and then applies the caller's
 * level to every node: below BROWSE the node comes back {@link Node.State#HIDDEN} with its position only, at BROWSE it has
 * metadata but no content, at READ the content is available. An unresolvable label marks that node
 * {@link Node.State#UNRESOLVED} and the walk goes on with its siblings.
 *
 * <p>It reads one level at a time (one query for the rows of a level, one for the labels), not one per node.
 */
public final class StructureResolver {
    public static final int DefaultDepth = 10;
    /** The most levels it walks: the path of a node ({@code /1000/2000/...}) has to fit 255 characters. */
    public static final int MaxDepth = 20;

    private static final int Chunk = 500;
    private static final String RowsOfLevel = "select c from Containment c left join fetch c.boundVersion where c.parent.id in :ids order by c.parent.id, c.orderNo";
    private static final String LabelRows = "select l from VersionLabel l join fetch l.version where l.canonicalGuid in :g and l.label in :l";

    private StructureResolver() {
    }

    /**
     * Resolve the structure below a version.
     *
     * @param assemblyLabel a label to prefer for rows that name none (null: CURRENT)
     * @param maxDepth      levels to walk, 1 to {@link #MaxDepth} (values outside are brought into range)
     * @return the root node (path empty, resolved to {@code rootVersion})
     * @throws AccessDeniedException if the caller cannot browse the root
     */
    public static Node resolve(DMSSession session, VersionableObject rootVersion, String assemblyLabel, int maxDepth) {
        session.requireLevel(rootVersion, AclLevel.BROWSE);
        int limit = Math.max(1, Math.min(maxDepth <= 0 ? DefaultDepth : maxDepth, MaxDepth));
        if (assemblyLabel != null && !LabelService.isValidName(assemblyLabel)) {
            throw new IllegalArgumentException("not a label: " + assemblyLabel);
        }
        return session.withoutAccessFilter(() -> new Walk(session, limit).run(rootVersion, assemblyLabel));
    }

    private record Item(Node node, VersionableObject version, Set<String> ancestors, String label) {
    }

    private static final class Walk {
        private final DMSSession session;
        private final int limit;
        private final Map<String, AclLevel> headLevels = new HashMap<>();

        Walk(DMSSession session, int limit) {
            this.session = session;
            this.limit = limit;
        }

        Node run(VersionableObject rootVersion, String assemblyLabel) {
            Node root = new Node("", null, 0, Node.State.RESOLVED, null, rootVersion, rootVersion.getCanonicalGuid(), null, null,
                    session.hasLevel(rootVersion, AclLevel.READ));
            Set<String> anc = new LinkedHashSet<>();
            anc.add(rootVersion.getCanonicalGuid());
            List<Item> frontier = new ArrayList<>();
            frontier.add(new Item(root, rootVersion, anc, assemblyLabel));
            for (int depth = 1; depth <= limit && !frontier.isEmpty(); depth++) {
                frontier = level(frontier);
            }
            // what is left was not expanded: mark those that have children
            if (!frontier.isEmpty()) {
                Map<Long, List<Containment>> rows = rowsOf(frontier);
                for (Item i : frontier) {
                    if (!rows.getOrDefault(i.version().getId(), List.of()).isEmpty()) {
                        i.node().markTruncated();
                    }
                }
            }
            return root;
        }

        /** Expand one level; returns the nodes of it that can have children. */
        private List<Item> level(List<Item> frontier) {
            Map<Long, List<Containment>> rows = rowsOf(frontier);
            Map<String, VersionableObject> found = lookups(frontier, rows);
            List<Item> next = new ArrayList<>();
            for (Item parent : frontier) {
                for (Containment c : rows.getOrDefault(parent.version().getId(), List.of())) {
                    Item child = node(parent, c, found);
                    parent.node().children().add(child.node());
                    if (child.version() != null) {
                        next.add(child);
                    }
                }
            }
            return next;
        }

        private Item node(Item parent, Containment c, Map<String, VersionableObject> found) {
            String path = parent.node().path() + "/" + c.getOrderNo();
            String guid = c.getChildCanonicalGuid();
            VersionableObject v;
            String reason = null;
            if (c.getBoundVersion() != null) {
                v = c.getBoundVersion();
            } else {
                String label = c.getBindingLabel() != null ? c.getBindingLabel() : parent.label();
                String want = label == null ? VersionLabel.Current : label;
                v = found.get(key(guid, want));
                if (v == null) {
                    reason = "no version of " + guid + " carries label " + want;
                }
            }
            if (reason == null && parent.ancestors().contains(guid)) {
                v = null;
                reason = "cycle";
            }
            if (v == null) {
                // an unresolved node tells nothing when the tree is not the caller's to browse
                if (!canBrowseTree(guid)) {
                    return new Item(Node.hidden(path, c.getId(), c.getOrderNo(), c.getNodeKey()), null, null, null);
                }
                return new Item(new Node(path, c.getId(), c.getOrderNo(), Node.State.UNRESOLVED, c.getNodeKey(), null, guid,
                        c.getNodeName(), reason, false, bindingOf(c)), null, null, null);
            }
            AclLevel level = session.effectiveLevel(v);
            if (!level.atLeast(AclLevel.BROWSE)) {
                return new Item(Node.hidden(path, c.getId(), c.getOrderNo(), c.getNodeKey()), null, null, null);
            }
            Node n = new Node(path, c.getId(), c.getOrderNo(), Node.State.RESOLVED, c.getNodeKey(), v, guid, c.getNodeName(), null,
                    level.atLeast(AclLevel.READ), bindingOf(c));
            Set<String> anc = new LinkedHashSet<>(parent.ancestors());
            anc.add(guid);
            String passDown = c.isUseNodeLabel() && c.getBindingLabel() != null ? c.getBindingLabel() : parent.label();
            return new Item(n, v, anc, passDown);
        }

        private static Binding bindingOf(Containment c) {
            if (c.getBoundVersion() != null) {
                return Binding.version(c.getBoundVersion());
            }
            return c.getBindingLabel() != null ? Binding.label(c.getBindingLabel()) : Binding.late();
        }

        private boolean canBrowseTree(String canonicalGuid) {
            AclLevel l = headLevels.computeIfAbsent(canonicalGuid, g -> {
                VersionableObject head = LabelService.headInternal(session, g);
                return head == null ? AclLevel.NONE : session.effectiveLevel(head);
            });
            return l.atLeast(AclLevel.BROWSE);
        }

        private Map<Long, List<Containment>> rowsOf(List<Item> items) {
            Map<Long, List<Containment>> out = new HashMap<>();
            List<Long> ids = new ArrayList<>();
            for (Item i : items) {
                if (i.version().getId() != null && !out.containsKey(i.version().getId())) {
                    out.put(i.version().getId(), new ArrayList<>());
                    ids.add(i.version().getId());
                }
            }
            for (int from = 0; from < ids.size(); from += Chunk) {
                List<Long> part = ids.subList(from, Math.min(ids.size(), from + Chunk));
                for (Containment c : session.createUnsecuredQuery(RowsOfLevel, Containment.class).setParameter("ids", part).list()) {
                    out.get(c.getParent().getId()).add(c);
                }
            }
            return out;
        }

        /** The versions the rows of a level need by label: one query for the labels, a lookup for CURRENT of a tree with no row. */
        private Map<String, VersionableObject> lookups(List<Item> frontier, Map<Long, List<Containment>> rows) {
            Set<String> guids = new LinkedHashSet<>();
            Set<String> labels = new LinkedHashSet<>();
            Set<String> wanted = new LinkedHashSet<>();
            for (Item p : frontier) {
                for (Containment c : rows.getOrDefault(p.version().getId(), List.of())) {
                    if (c.getBoundVersion() == null) {
                        String l = c.getBindingLabel() != null ? c.getBindingLabel() : p.label();
                        String want = l == null ? VersionLabel.Current : l;
                        guids.add(c.getChildCanonicalGuid());
                        labels.add(VersionLabel.Latest.equalsIgnoreCase(want) ? VersionLabel.Current : normalize(want));
                        wanted.add(key(c.getChildCanonicalGuid(), want));
                    }
                }
            }
            Map<String, VersionableObject> found = new HashMap<>();
            List<String> g = new ArrayList<>(guids);
            for (int from = 0; from < g.size() && !labels.isEmpty(); from += Chunk) {
                for (VersionLabel l : session.createUnsecuredQuery(LabelRows, VersionLabel.class)
                        .setParameter("g", g.subList(from, Math.min(g.size(), from + Chunk))).setParameter("l", labels).list()) {
                    found.put(key(l.getCanonicalGuid(), l.getLabel()), l.getVersion());
                }
            }
            // CURRENT with no row (a tree from before 4.3.0) and LATEST: the head of the main line
            Map<String, VersionableObject> out = new HashMap<>();
            for (String w : wanted) {
                String guid = w.substring(0, w.lastIndexOf('\u0000'));
                String label = w.substring(w.lastIndexOf('\u0000') + 1);
                VersionableObject v;
                if (VersionLabel.Latest.equalsIgnoreCase(label)) {
                    v = LabelService.headInternal(session, guid);
                } else {
                    v = found.get(key(guid, normalize(label)));
                    if (v == null && VersionLabel.Current.equalsIgnoreCase(label)) {
                        v = LabelService.headInternal(session, guid);
                    }
                }
                if (v != null) {
                    out.put(w, v);
                }
            }
            return out;
        }

        private static String normalize(String l) {
            return VersionLabel.Current.equalsIgnoreCase(l) ? VersionLabel.Current : l;
        }

        private static String key(String guid, String label) {
            return guid + '\u0000' + (VersionLabel.Current.equalsIgnoreCase(label) ? VersionLabel.Current : label);
        }
    }
}
