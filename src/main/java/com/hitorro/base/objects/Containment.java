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
 * One child of a virtual document. The row hangs off a parent <em>version</em>; a new version of the parent gets copies
 * of its rows (same {@code nodeKey}), so older versions keep their structure.
 *
 * <p>Binding: {@code boundVersion} (early, a fixed version), or {@code bindingLabel} (late, a label resolved when the
 * tree is resolved), or neither (late: the assembly label, else CURRENT). At most one of the two is set (checked by
 * ContainmentService; no CHECK constraint, they are not portable to all three databases).
 *
 * <p>{@code orderNo} is gapped (1000, 2000, ...) and unique per parent. {@code nodeKey} is the lineage id of the node:
 * it is copied unchanged when the row is copied to a new parent version, which is what lets a diff tell "the same node"
 * from "a new node".
 */
@Entity
@Table(name = "containment",
        uniqueConstraints = @UniqueConstraint(name = "containment_parent_order_uq", columnNames = {"parent_id", "orderNo"}),
        indexes = {@Index(name = "containment_child_idx", columnList = "childCanonicalGuid"),
                @Index(name = "containment_bound_idx", columnList = "bound_version_id")})
public class Containment {
    public static final String CopyReference = "reference", CopyCopy = "copy";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id")
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "parent_id", nullable = false)
    private VersionableObject parent;

    @Column(name = "childCanonicalGuid", length = 255, nullable = false)
    private String childCanonicalGuid;

    @Column(name = "orderNo", nullable = false)
    private int orderNo;

    @Column(name = "bindingLabel", length = 80)
    private String bindingLabel;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "bound_version_id")
    private VersionableObject boundVersion;

    @Column(name = "useNodeLabel", nullable = false)
    private boolean useNodeLabel;

    @Column(name = "copyBehavior", length = 16)
    private String copyBehavior = CopyReference;

    @Column(name = "nodeName", length = 255)
    private String nodeName;

    @Column(name = "nodeKey", length = 36, nullable = false)
    private String nodeKey;

    public Containment() {
    }

    public Long getId() {
        return id;
    }

    public VersionableObject getParent() {
        return parent;
    }

    public void setParent(VersionableObject parent) {
        this.parent = parent;
    }

    public String getChildCanonicalGuid() {
        return childCanonicalGuid;
    }

    public void setChildCanonicalGuid(String childCanonicalGuid) {
        this.childCanonicalGuid = childCanonicalGuid;
    }

    public int getOrderNo() {
        return orderNo;
    }

    public void setOrderNo(int orderNo) {
        this.orderNo = orderNo;
    }

    public String getBindingLabel() {
        return bindingLabel;
    }

    public void setBindingLabel(String bindingLabel) {
        this.bindingLabel = bindingLabel;
    }

    public VersionableObject getBoundVersion() {
        return boundVersion;
    }

    public void setBoundVersion(VersionableObject boundVersion) {
        this.boundVersion = boundVersion;
    }

    public boolean isUseNodeLabel() {
        return useNodeLabel;
    }

    public void setUseNodeLabel(boolean useNodeLabel) {
        this.useNodeLabel = useNodeLabel;
    }

    public String getCopyBehavior() {
        return copyBehavior;
    }

    public void setCopyBehavior(String copyBehavior) {
        this.copyBehavior = copyBehavior;
    }

    public String getNodeName() {
        return nodeName;
    }

    public void setNodeName(String nodeName) {
        this.nodeName = nodeName;
    }

    public String getNodeKey() {
        return nodeKey;
    }

    public void setNodeKey(String nodeKey) {
        this.nodeKey = nodeKey;
    }
}
