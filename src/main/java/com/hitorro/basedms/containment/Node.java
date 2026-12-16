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

import com.hitorro.base.objects.VersionableObject;

import java.util.ArrayList;
import java.util.List;

/**
 * One node of a resolved structure. A {@link State#HIDDEN} node tells nothing but where it is: its position (path, order
 * number, containment id). No guid, no name, no version, no children.
 */
public final class Node {
    public enum State {
        /** Resolved to a version the caller may browse. */
        RESOLVED,
        /** The caller may not browse it (or the tree it belongs to). */
        HIDDEN,
        /** The binding names something that does not exist, or the node closes a cycle; {@link #reason} says what. */
        UNRESOLVED
    }

    private final String path;
    private final Long containmentId;
    private final int orderNo;
    private final State state;
    private final String nodeKey;
    private final VersionableObject version;
    private final String childCanonicalGuid;
    private final String nodeName;
    private final String reason;
    private final boolean contentAvailable;
    private final Binding binding;
    private boolean truncated;
    private final List<Node> children = new ArrayList<>();

    public Node(String path, Long containmentId, int orderNo, State state, String nodeKey, VersionableObject version,
         String childCanonicalGuid, String nodeName, String reason, boolean contentAvailable) {
        this(path, containmentId, orderNo, state, nodeKey, version, childCanonicalGuid, nodeName, reason, contentAvailable, null);
    }

    public Node(String path, Long containmentId, int orderNo, State state, String nodeKey, VersionableObject version,
         String childCanonicalGuid, String nodeName, String reason, boolean contentAvailable, Binding binding) {
        this.binding = binding;
        this.path = path;
        this.containmentId = containmentId;
        this.orderNo = orderNo;
        this.state = state;
        this.nodeKey = nodeKey;
        this.version = version;
        this.childCanonicalGuid = childCanonicalGuid;
        this.nodeName = nodeName;
        this.reason = reason;
        this.contentAvailable = contentAvailable;
    }

    public static Node hidden(String path, Long containmentId, int orderNo, String nodeKey) {
        return new Node(path, containmentId, orderNo, State.HIDDEN, nodeKey, null, null, null, null, false);
    }

    /** {@code /1000/2000}; empty for the root. */
    public String path() {
        return path;
    }

    /** Null for the root. */
    public Long containmentId() {
        return containmentId;
    }

    public int orderNo() {
        return orderNo;
    }

    public State state() {
        return state;
    }

    /** The lineage id of the node (kept when the structure is copied to a new version); not set on a hidden node's behalf of content, only position. */
    public String nodeKey() {
        return nodeKey;
    }

    /** The resolved version; null unless {@link State#RESOLVED}. */
    public VersionableObject version() {
        return version;
    }

    /** The canonical guid of the child's tree; null for a hidden node. */
    public String childCanonicalGuid() {
        return childCanonicalGuid;
    }

    public String nodeName() {
        return nodeName;
    }

    /** Why it is unresolved; never says anything about a tree the caller cannot browse. */
    public String reason() {
        return reason;
    }

    /** True when the caller may read the content of the version (READ or more), false at BROWSE only. */
    public boolean contentAvailable() {
        return contentAvailable;
    }

    /**
     * How the row picks its child's version (late = CURRENT or the assembly label, a label, or a fixed version); null for
     * the root, for a hidden node (it tells nothing but its position) and for a node of a snapshot.
     */
    public Binding binding() {
        return binding;
    }

    /** True when the structure below this node was not walked because of the depth limit. */
    public boolean truncated() {
        return truncated;
    }

    public void markTruncated() {
        truncated = true;
    }

    public List<Node> children() {
        return children;
    }

    /** This node and everything below it, in tree order. */
    public List<Node> flatten() {
        List<Node> out = new ArrayList<>();
        collect(out);
        return out;
    }

    private void collect(List<Node> out) {
        out.add(this);
        for (Node c : children) {
            c.collect(out);
        }
    }
}
