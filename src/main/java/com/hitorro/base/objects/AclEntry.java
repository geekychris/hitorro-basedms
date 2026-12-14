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

import java.util.Collection;
import java.util.Locale;
import java.util.Set;

/**
 * One grant of an {@link Acl}: who ({@code accessorType} and name) gets which {@link AclLevel} and which {@link
 * ExtendedPermit}s. The effective level of a principal is the maximum over the entries that match it.
 */
@Entity
@Table(name = "acl_entry", indexes = {
        @Index(name = "acl_entry_lookup_idx", columnList = "acl_id,accessor_type,accessor_name")})
public class AclEntry {
    public enum AccessorType {
        USER("user"), ROLE("role"), OWNER("owner"), WORLD("world");

        private final String code;

        AccessorType(String code) {
            this.code = code;
        }

        /** The stored value. */
        public String code() {
            return code;
        }

        public static AccessorType of(String code) {
            for (AccessorType t : values()) {
                if (t.code.equalsIgnoreCase(code)) {
                    return t;
                }
            }
            throw new IllegalArgumentException("unknown accessor type: " + code);
        }
    }

    /** Stored accessor name of owner and world entries, which have no name of their own. */
    public static final String NoName = "";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id")
    private Long id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "acl_id", nullable = false)
    private Acl acl;

    @Column(name = "accessor_type", length = 8, nullable = false)
    private String accessorType;

    @Column(name = "accessor_name", length = 80, nullable = false)
    private String accessorName = NoName;

    @Column(name = "access_level", nullable = false)
    private int level;

    @Column(name = "extended_permits", nullable = false)
    private int extendedPermits;

    public AclEntry() {
    }

    public AclEntry(Acl acl, AccessorType type, String accessorName, AclLevel level, Collection<ExtendedPermit> permits) {
        this.acl = acl;
        this.accessorType = type.code();
        boolean named = type == AccessorType.USER || type == AccessorType.ROLE;
        if (named && (accessorName == null || accessorName.isBlank())) {
            throw new IllegalArgumentException(type + " entries need a name");
        }
        // role names are lower case everywhere (DMSPrincipal), user names are compared as stored
        this.accessorName = !named ? NoName : (type == AccessorType.ROLE ? accessorName.toLowerCase(Locale.ROOT) : accessorName);
        this.level = level.value();
        this.extendedPermits = ExtendedPermit.toMask(permits);
    }

    public Long getId() {
        return id;
    }

    public Acl getAcl() {
        return acl;
    }

    public AccessorType getAccessorType() {
        return AccessorType.of(accessorType);
    }

    public String getAccessorName() {
        return accessorName;
    }

    public AclLevel getLevel() {
        return AclLevel.of(level);
    }

    public void setLevel(AclLevel l) {
        this.level = l.value();
    }

    public int getExtendedPermitsMask() {
        return extendedPermits;
    }

    public Set<ExtendedPermit> getExtendedPermits() {
        return ExtendedPermit.fromMask(extendedPermits);
    }

    public void setExtendedPermits(Collection<ExtendedPermit> permits) {
        this.extendedPermits = ExtendedPermit.toMask(permits);
    }
}
