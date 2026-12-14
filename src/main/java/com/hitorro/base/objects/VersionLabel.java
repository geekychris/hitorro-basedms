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
 * A symbolic label ("CURRENT", "approved", ...) on one version of a version tree. A label names at most one version
 * of a tree: unique on ({@code canonicalGuid}, {@code label}). The numeric label ({@code versionLabel}, "1.2") stays
 * on the version itself. {@code CURRENT} is stored as a row; {@code LATEST} is never stored (the head of the main
 * line).
 */
@Entity
@Table(name = "version_label",
        uniqueConstraints = @UniqueConstraint(name = "version_label_tree_label_uq", columnNames = {"canonicalGuid", "label"}),
        indexes = @Index(name = "version_label_version_idx", columnList = "version_id"))
public class VersionLabel {
    public static final String Current = "CURRENT";
    public static final String Latest = "LATEST";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id")
    private Long id;

    @Column(name = "canonicalGuid", length = 255, nullable = false)
    private String canonicalGuid;

    @Column(name = "label", length = 80, nullable = false)
    private String label;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "version_id", nullable = false)
    private VersionableObject version;

    public VersionLabel() {
    }

    public VersionLabel(String canonicalGuid, String label, VersionableObject version) {
        this.canonicalGuid = canonicalGuid;
        this.label = label;
        this.version = version;
    }

    public static boolean isReserved(String label) {
        return Current.equalsIgnoreCase(label) || Latest.equalsIgnoreCase(label);
    }

    public Long getId() {
        return id;
    }

    public String getCanonicalGuid() {
        return canonicalGuid;
    }

    public String getLabel() {
        return label;
    }

    public VersionableObject getVersion() {
        return version;
    }

    public void setVersion(VersionableObject version) {
        this.version = version;
    }
}
