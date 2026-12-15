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
package com.hitorro.base.objects;

import jakarta.persistence.*;

/**
 * One node of a frozen assembly: what the containment row resolved to when the snapshot was taken. The source row is
 * kept as a plain id (not a foreign key): the live structure may change or lose the row later, the assembly must not
 * depend on it.
 */
@Entity
@Table(name = "assembly_node",
        uniqueConstraints = @UniqueConstraint(name = "assembly_node_path_uq", columnNames = {"assembly_id", "path"}),
        indexes = {@Index(name = "assembly_node_version_idx", columnList = "resolved_version_id"),
                @Index(name = "assembly_node_assembly_idx", columnList = "assembly_id")})
public class AssemblyNode {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id")
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "assembly_id", nullable = false)
    private Assembly assembly;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "parent_node_id")
    private AssemblyNode parentNode;

    @Column(name = "orderNo", nullable = false)
    private int orderNo;

    /** The containment row this node was made from (informational, not a foreign key). */
    @Column(name = "containmentId")
    private Long containmentId;

    @Column(name = "nodeKey", length = 36, nullable = false)
    private String nodeKey;

    @Column(name = "childCanonicalGuid", length = 255, nullable = false)
    private String childCanonicalGuid;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "resolved_version_id")
    private VersionableObject resolvedVersion;

    @Column(name = "unresolvedReason", length = 255)
    private String unresolvedReason;

    @Column(name = "nodeName", length = 255)
    private String nodeName;

    /** Materialised, e.g. {@code /1000/2000}. */
    @Column(name = "path", length = 255, nullable = false)
    private String path;

    public AssemblyNode() {
    }

    public Long getId() {
        return id;
    }

    public Assembly getAssembly() {
        return assembly;
    }

    public void setAssembly(Assembly assembly) {
        this.assembly = assembly;
    }

    public AssemblyNode getParentNode() {
        return parentNode;
    }

    public void setParentNode(AssemblyNode parentNode) {
        this.parentNode = parentNode;
    }

    public int getOrderNo() {
        return orderNo;
    }

    public void setOrderNo(int orderNo) {
        this.orderNo = orderNo;
    }

    public Long getContainmentId() {
        return containmentId;
    }

    public void setContainmentId(Long containmentId) {
        this.containmentId = containmentId;
    }

    public String getNodeKey() {
        return nodeKey;
    }

    public void setNodeKey(String nodeKey) {
        this.nodeKey = nodeKey;
    }

    public String getChildCanonicalGuid() {
        return childCanonicalGuid;
    }

    public void setChildCanonicalGuid(String childCanonicalGuid) {
        this.childCanonicalGuid = childCanonicalGuid;
    }

    public VersionableObject getResolvedVersion() {
        return resolvedVersion;
    }

    public void setResolvedVersion(VersionableObject resolvedVersion) {
        this.resolvedVersion = resolvedVersion;
    }

    public String getUnresolvedReason() {
        return unresolvedReason;
    }

    public void setUnresolvedReason(String unresolvedReason) {
        this.unresolvedReason = unresolvedReason;
    }

    public String getNodeName() {
        return nodeName;
    }

    public void setNodeName(String nodeName) {
        this.nodeName = nodeName;
    }

    public String getPath() {
        return path;
    }

    public void setPath(String path) {
        this.path = path;
    }
}
