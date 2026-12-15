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

import com.hitorro.util.io.StoreException;
import com.hitorro.util.typesystem.HTObjectInputStream;
import com.hitorro.util.typesystem.HTObjectOutputStream;
import com.hitorro.util.typesystem.annotation.TypeClassMetaInfo;
import jakarta.persistence.*;

import java.io.IOException;
import java.util.Date;

/**
 * A snapshot of a virtual document: the tree of versions it resolved to at one moment ({@link AssemblyNode}). It is a
 * versionable object, so it has an ACL, an owner, labels, an audit trail and a folder like any document. A frozen
 * assembly keeps every version it names from being deleted, and cannot get new versions.
 */
@Entity
@Table(name = "assembly", indexes = @Index(name = "assembly_root_idx", columnList = "root_version_id"))
@PrimaryKeyJoinColumn(name = "system_id")
@TypeClassMetaInfo(shortTypeName = "Assembly",
        isView = false,
        isPersisted = true,
        schemaVersion = Assembly.SerializationVersion)
public class Assembly extends VersionableObject {
    public static final int SerializationVersion = 1;

    @Column(name = "name", length = 255)
    private String name;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "root_version_id")
    private VersionableObject rootVersion;

    /** The assembly label the tree was resolved under (null: none, CURRENT for late rows). */
    @Column(name = "labelUsed", length = 80)
    private String labelUsed;

    @Column(name = "createdBy", length = 80)
    private String createdBy;

    @Column(name = "createdAt")
    @Temporal(TemporalType.TIMESTAMP)
    private Date createdAt;

    @Column(name = "frozen", nullable = false)
    private boolean frozen;

    public Assembly() {
    }

    /** Make this a new root of its own version tree with the given guid. */
    public void initAsRoot(String newGuid) {
        setGuid(newGuid);
        setCanonicalGuid(newGuid);
        setCanonical(this);
    }

    public void copy(VersionableObject orig) {
        super.copy(orig);
        Assembly o = (Assembly) orig;
        name = o.name;
        rootVersion = o.rootVersion;
        labelUsed = o.labelUsed;
        createdBy = o.createdBy;
        createdAt = o.createdAt;
        frozen = o.frozen;
    }

    @Override
    protected VersionableObject createMajorMinorVersion() throws com.hitorro.basedms.SystemVersionException {
        if (frozen) {
            throw new com.hitorro.basedms.SystemVersionException("a frozen assembly cannot get a new version");
        }
        return super.createMajorMinorVersion();
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public VersionableObject getRootVersion() {
        return rootVersion;
    }

    public void setRootVersion(VersionableObject rootVersion) {
        this.rootVersion = rootVersion;
    }

    public String getLabelUsed() {
        return labelUsed;
    }

    public void setLabelUsed(String labelUsed) {
        this.labelUsed = labelUsed;
    }

    public String getCreatedBy() {
        return createdBy;
    }

    public void setCreatedBy(String createdBy) {
        this.createdBy = createdBy;
    }

    public Date getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(Date createdAt) {
        this.createdAt = createdAt;
    }

    public boolean isFrozen() {
        return frozen;
    }

    public void setFrozen(boolean frozen) {
        this.frozen = frozen;
    }

    @Override
    public int getSerializationVersion() {
        return SerializationVersion;
    }

    public void serialize(HTObjectOutputStream os) throws IOException, StoreException {
        os.writeInt(getSerializationVersion());
        super.serialize(os);
        os.writeString(name);
        os.writeString(labelUsed);
        os.writeString(createdBy);
        os.writeBoolean(frozen);
    }

    public void deserialize(HTObjectInputStream os) throws IOException, ClassNotFoundException, StoreException {
        int version = os.readInt();
        super.deserialize(os);
        if (version >= 1) {
            name = os.readString();
            labelUsed = os.readString();
            createdBy = os.readString();
            frozen = os.readBoolean();
        }
    }
}
