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

import java.util.ArrayList;
import java.util.List;

/**
 * An access control list: a named set of {@link AclEntry} rows. Objects point at an ACL ({@code
 * VersionableObject.acl}); a template ACL is one that is meant to be copied by reference onto new objects (a type
 * default or the system default).
 */
@Entity
@Table(name = "acl", uniqueConstraints = @UniqueConstraint(name = "acl_name_uq", columnNames = "name"))
public class Acl {
    /** Template used when nothing else applies: the owner may do everything, the world nothing. */
    public static final String SystemDefault = "sys.default";
    /** ACL of user rows: only the user itself (the owner) and administrators. */
    public static final String SystemUser = "sys.user";
    /** Prefix of the per-type default templates, {@code default.<ShortTypeName>}. */
    public static final String TypeDefaultPrefix = "default.";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id")
    private Long id;

    @Column(name = "name", length = 120, nullable = false)
    private String name;

    @Column(name = "owner_name", length = 80)
    private String owner;

    @Column(name = "description", length = 255)
    private String description;

    @Column(name = "is_template", nullable = false)
    private boolean isTemplate;

    @OneToMany(mappedBy = "acl", cascade = CascadeType.ALL, orphanRemoval = true, fetch = FetchType.LAZY)
    private List<AclEntry> entries = new ArrayList<>();

    public Acl() {
    }

    public Acl(String name, String owner, String description, boolean isTemplate) {
        this.name = name;
        this.owner = owner;
        this.description = description;
        this.isTemplate = isTemplate;
    }

    public Long getId() {
        return id;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public String getOwner() {
        return owner;
    }

    public void setOwner(String owner) {
        this.owner = owner;
    }

    public String getDescription() {
        return description;
    }

    public void setDescription(String description) {
        this.description = description;
    }

    public boolean getIsTemplate() {
        return isTemplate;
    }

    public void setIsTemplate(boolean template) {
        isTemplate = template;
    }

    public List<AclEntry> getEntries() {
        return entries;
    }

    public AclEntry addEntry(AclEntry.AccessorType type, String accessorName, AclLevel level,
                             java.util.Collection<ExtendedPermit> permits) {
        AclEntry e = new AclEntry(this, type, accessorName, level, permits);
        entries.add(e);
        return e;
    }
}
