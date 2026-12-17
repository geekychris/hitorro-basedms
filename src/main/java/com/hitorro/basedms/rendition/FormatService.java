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
package com.hitorro.basedms.rendition;

import com.hitorro.base.objects.Content;
import com.hitorro.base.objects.Format;
import com.hitorro.basedms.session.DMSSession;

import java.util.List;
import java.util.Locale;

/** Lookup of {@link Format}s by name and by MIME type. Formats are not protected data, the queries are the plain secured ones. */
public final class FormatService {
    private FormatService() {
    }

    public static Format find(DMSSession s, String name) {
        if (name == null) {
            return null;
        }
        List<Format> l = s.createQuery("from Format f where lower(f.name) = :n", Format.class)
                .setParameter("n", name.toLowerCase(Locale.ROOT)).list();
        return l.isEmpty() ? null : l.get(0);
    }

    /**
     * The format of that name read as the system. The registry is not protected data, but a principal's session can carry
     * a realm filter that hides it; callers that only need the name or the MIME type use this. The result is detached.
     */
    public static Format findAsSystem(String name) {
        DMSSession s = ((com.hitorro.basedms.session.DMSSessionFactory) com.hitorro.basedms.session.DMSSessionFactory.getFactory()).getSystemSession();
        try {
            return find(s, name);
        } finally {
            com.hitorro.basedms.session.DMSSessionFactory.getFactory().rollbackClose(s);
        }
    }

    /** {@link #forMime} read as the system (see {@link #findAsSystem}). */
    public static Format forMimeAsSystem(String mimeType) {
        DMSSession s = ((com.hitorro.basedms.session.DMSSessionFactory) com.hitorro.basedms.session.DMSSessionFactory.getFactory()).getSystemSession();
        try {
            return forMime(s, mimeType);
        } finally {
            com.hitorro.basedms.session.DMSSessionFactory.getFactory().rollbackClose(s);
        }
    }

    public static List<Format> all(DMSSession s) {
        return s.createQuery("from Format f order by f.name", Format.class).list();
    }

    /**
     * The format a MIME type stands for when nothing more specific is known: the format named like the MIME type's
     * usual name ({@code pdf} for application/pdf), else the one with the lowest id.
     */
    public static Format forMime(DMSSession s, String mimeType) {
        if (mimeType == null) {
            return null;
        }
        List<Format> l = s.createQuery("from Format f where lower(f.mimeType) = :m order by f.id", Format.class)
                .setParameter("m", mimeType.toLowerCase(Locale.ROOT)).list();
        if (l.isEmpty()) {
            return null;
        }
        String preferred = FormatSeeder.nameFor(mimeType);
        for (Format f : l) {
            if (f.getName().equals(preferred)) {
                return f;
            }
        }
        return l.get(0);
    }

    /**
     * The format of a content: the one it has, else the one its content type's MIME type stands for (which is then
     * set on the content). Null if neither is known.
     */
    public static Format resolve(DMSSession s, Content c) {
        if (c.getFormat() != null) {
            return c.getFormat();
        }
        Format f = infer(s, c);
        if (f == null) {
            f = inferAsSystem(c);
        }
        if (f != null) {
            c.setFormat(f);
        }
        return f;
    }

    /** The format a content's MIME type, else its file name's extension, stands for; the content is not changed. */
    public static Format infer(DMSSession s, Content c) {
        Format f = forMime(s, mimeOf(c));
        return f != null ? f : forFileName(s, fileNameOf(c));
    }

    /** {@link #infer} read as the system (see {@link #findAsSystem}); never throws, null when nothing is known. */
    public static Format inferAsSystem(Content c) {
        DMSSession s = ((com.hitorro.basedms.session.DMSSessionFactory) com.hitorro.basedms.session.DMSSessionFactory.getFactory()).getSystemSession();
        try {
            return infer(s, c);
        } catch (RuntimeException e) {
            return null;
        } finally {
            com.hitorro.basedms.session.DMSSessionFactory.getFactory().rollbackClose(s);
        }
    }

    private static String fileNameOf(Content c) {
        return c.getOriginalFileName() != null ? c.getOriginalFileName() : c.getFileName();
    }

    /** The format a file name's extension stands for (by extension, else by a format named like it); null when unknown. */
    public static Format forFileName(DMSSession s, String fileName) {
        if (fileName == null) {
            return null;
        }
        int dot = fileName.lastIndexOf('.');
        if (dot < 0 || dot == fileName.length() - 1) {
            return null;
        }
        String ext = fileName.substring(dot + 1).toLowerCase(Locale.ROOT);
        List<Format> l = s.createQuery("from Format f where lower(f.extension) = :e order by f.id", Format.class)
                .setParameter("e", ext).list();
        for (Format f : l) {
            if (f.getName().equalsIgnoreCase(ext)) {
                return f;
            }
        }
        if (!l.isEmpty()) {
            return l.get(0);
        }
        return find(s, ext);
    }

    /** The MIME type of a content, from its content type; null when it has none. */
    public static String mimeOf(Content c) {
        com.hitorro.base.objects.ContentType ct = c.getContentType();
        return ct == null ? null : ct.getMimeType();
    }
}
