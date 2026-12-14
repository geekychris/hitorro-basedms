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
 * A file format a content can have and a rendition can be made in: {@code pdf}, {@code docx}, {@code png_thumb}.
 * Seeded from the MIME types the transformer graph covers (see FormatSeeder). Several formats can share a MIME type
 * (a thumbnail and a full-size PNG are both {@code image/png}); the name is the key.
 */
@Entity
@Table(name = "format", indexes = {
        @Index(name = "format_name_uq", columnList = "name", unique = true),
        @Index(name = "format_mime_idx", columnList = "mimeType")})
public class Format {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "id")
    private Long id;

    @Column(name = "name", length = 64, nullable = false)
    private String name;

    @Column(name = "mimeType", length = 255, nullable = false)
    private String mimeType;

    @Column(name = "extension", length = 32)
    private String extension;

    /** Whether a rendition can be made in this format (it is the target of a transformation). */
    @Column(name = "isRenderable", nullable = false)
    private boolean renderable;

    @Column(name = "description", length = 500)
    private String description;

    public Format() {
    }

    public Format(String name, String mimeType, String extension, boolean renderable, String description) {
        this.name = name;
        this.mimeType = mimeType;
        this.extension = extension;
        this.renderable = renderable;
        this.description = description;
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

    public String getMimeType() {
        return mimeType;
    }

    public void setMimeType(String mimeType) {
        this.mimeType = mimeType;
    }

    public String getExtension() {
        return extension;
    }

    public void setExtension(String extension) {
        this.extension = extension;
    }

    public boolean getIsRenderable() {
        return renderable;
    }

    public void setIsRenderable(boolean renderable) {
        this.renderable = renderable;
    }

    public String getDescription() {
        return description;
    }

    public void setDescription(String description) {
        this.description = description;
    }

    @Override
    public String toString() {
        return name + " (" + mimeType + ")";
    }
}
