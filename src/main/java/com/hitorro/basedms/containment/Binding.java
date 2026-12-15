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

/**
 * How a containment row picks the version of its child: {@link #late()} (the assembly label, else CURRENT),
 * {@link #label(String)} (late, a label of the child's tree), or {@link #version(VersionableObject)} (early, a fixed
 * version). {@link #useNodeLabel(boolean)} lets the row's own subtree use the label of this row; {@link #named(String)}
 * is an optional display name for the node.
 */
public final class Binding {
    public enum Kind {LATE, LABEL, VERSION}

    private final Kind kind;
    private final String label;
    private final VersionableObject version;
    private Boolean useNodeLabel;
    private String nodeName;

    private Binding(Kind kind, String label, VersionableObject version) {
        this.kind = kind;
        this.label = label;
        this.version = version;
    }

    public static Binding late() {
        return new Binding(Kind.LATE, null, null);
    }

    public static Binding label(String label) {
        if (label == null || label.isBlank()) {
            throw new IllegalArgumentException("a label binding needs a label");
        }
        return new Binding(Kind.LABEL, label, null);
    }

    public static Binding version(VersionableObject version) {
        if (version == null) {
            throw new IllegalArgumentException("a version binding needs a version");
        }
        return new Binding(Kind.VERSION, null, version);
    }

    public Binding useNodeLabel(boolean use) {
        this.useNodeLabel = use;
        return this;
    }

    public Binding named(String name) {
        this.nodeName = name;
        return this;
    }

    public Kind kind() {
        return kind;
    }

    public String label() {
        return label;
    }

    public VersionableObject version() {
        return version;
    }

    /** Null: not said (false for a new row, unchanged for a rebind). */
    public Boolean useNodeLabel() {
        return useNodeLabel;
    }

    public String nodeName() {
        return nodeName;
    }
}
