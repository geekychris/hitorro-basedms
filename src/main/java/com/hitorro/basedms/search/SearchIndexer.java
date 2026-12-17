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
package com.hitorro.basedms.search;

import com.hitorro.base.objects.Container;
import com.hitorro.base.objects.Content;
import com.hitorro.base.objects.Folder;
import com.hitorro.base.objects.Format;
import com.hitorro.base.objects.VersionableObject;
import com.hitorro.basedms.Log;
import com.hitorro.basedms.rendition.FormatService;
import com.hitorro.basedms.rendition.RenditionService;
import com.hitorro.basedms.security.LabelService;
import com.hitorro.basedms.session.DMSSession;
import com.hitorro.basedms.session.DMSSessionFactory;
import org.apache.lucene.document.Document;
import org.apache.lucene.document.Field;
import org.apache.lucene.document.LongPoint;
import org.apache.lucene.document.NumericDocValuesField;
import org.apache.lucene.document.SortedDocValuesField;
import org.apache.lucene.document.StoredField;
import org.apache.lucene.document.StringField;
import org.apache.lucene.document.TextField;
import org.apache.lucene.util.BytesRef;
import org.hibernate.Hibernate;

import java.io.InputStream;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Keeps the {@link SearchIndex} in step with the database. Mutations mark what they changed
 * ({@link DMSSession#searchDirty}); after the transaction commits, the marked objects are read again (as the system)
 * and their entry is replaced or dropped. A failure here is logged and never reaches the caller, so a broken index
 * cannot fail or roll back a mutation; {@link #reindexAll} repairs any drift.
 */
public final class SearchIndexer {
    private static final int Batch = 200;

    /** Opens the bytes of a content; replaceable so that tests need no content store. */
    @FunctionalInterface
    public interface ContentReader {
        InputStream open(Content c) throws Exception;
    }

    public static volatile ContentReader contentReader = Content::getContent;
    private static final int MaxDepth = 64;

    private SearchIndexer() {
    }

    /** Starts following the database (idempotent). */
    public static void install() {
        DMSSession.setSearchHook(SearchIndexer::onChanged);
    }

    public static void uninstall() {
        DMSSession.setSearchHook(null);
    }

    static void onChanged(Set<String> guids, Set<String> subtrees) {
        try {
            Set<String> all = new LinkedHashSet<>(guids);
            SearchIndex index = SearchIndex.get();
            for (String folder : subtrees) {
                all.add(folder);
                all.addAll(index.guidsBelow(folder));
            }
            reindex(all);
        } catch (RuntimeException | LinkageError e) {
            Log.basedms.error("search index update failed: %s", e.getMessage());
        }
    }

    /** Reads each object again and replaces its entry (or drops it: gone, no longer a head, not searchable). */
    public static void reindex(Collection<String> guids) {
        if (guids.isEmpty()) {
            return;
        }
        SearchIndex index = SearchIndex.get();
        DMSSession s = ((DMSSessionFactory) DMSSessionFactory.getFactory()).getSystemSession();
        try {
            for (String guid : guids) {
                try {
                    indexOne(s, index, guid);
                } catch (RuntimeException | LinkageError e) {
                    Log.basedms.error("search index: %s was not indexed: %s", guid, e.getMessage());
                }
            }
        } finally {
            DMSSessionFactory.getFactory().rollbackClose(s);
        }
        index.refresh();
    }

    public static void reindex(String guid) {
        reindex(List.of(guid));
    }

    private static void indexOne(DMSSession s, SearchIndex index, String guid) {
        Object o = s.getObjectFromGuid(guid);
        if (!(Hibernate.unproxy(o) instanceof VersionableObject vo) || !indexable(vo) || vo.getNextVersion() != null) {
            index.remove(guid);
            return;
        }
        index.upsert(guid, build(s, vo));
    }

    static boolean indexable(VersionableObject vo) {
        return vo instanceof com.hitorro.base.objects.Document || vo instanceof Container;
    }

    /**
     * Rebuilds the whole index from the database: every head version of a document, folder or container. Searches
     * keep answering from the old index until the new one is complete. Returns the number of entries.
     */
    public static int reindexAll() {
        SearchIndex index = SearchIndex.get();
        int count = 0;
        index.beginBulk();
        try {
            long last = -1;
            while (true) {
                DMSSession s = ((DMSSessionFactory) DMSSessionFactory.getFactory()).getSystemSession();
                try {
                    List<VersionableObject> batch = s.createUnsecuredQuery(
                            "from VersionableObject s where s.nextVersion is null and s.id > :last "
                                    + "and type(s) in (Document, Folder, Container) order by s.id", VersionableObject.class)
                            .setParameter("last", last).setMaxResults(Batch).list();
                    if (batch.isEmpty()) {
                        break;
                    }
                    for (VersionableObject vo : batch) {
                        last = Math.max(last, vo.getId());
                        try {
                            index.upsert(vo.getGuid(), build(s, vo));
                            count++;
                        } catch (RuntimeException | LinkageError e) {
                            Log.basedms.error("search index: %s was not indexed: %s", vo.getGuid(), e.getMessage());
                        }
                    }
                } finally {
                    DMSSessionFactory.getFactory().rollbackClose(s);
                }
            }
        } finally {
            index.endBulk();
        }
        return count;
    }

    // ---------------------------------------------------------------- the entry of one object

    /** The index entry of a head version. */
    static Document build(DMSSession s, VersionableObject vo) {
        Document d = new Document();
        String guid = vo.getGuid();
        d.add(new StringField(SearchIndex.Guid, guid, Field.Store.YES));
        d.add(new StringField(SearchIndex.CanonicalGuid, vo.getCanonicalGuid() == null ? guid : vo.getCanonicalGuid(), Field.Store.YES));
        String type;
        String title;
        String name = null;
        if (vo instanceof Folder f) {
            type = "folder";
            title = f.getName();
            name = f.getName();
        } else if (vo instanceof Container c) {
            type = "container";
            title = c.getDescription();
        } else {
            type = "document";
            title = ((com.hitorro.base.objects.Document) vo).getTitle();
        }
        d.add(new StringField(SearchIndex.Type, type, Field.Store.YES));
        text(d, SearchIndex.Title, title);
        text(d, SearchIndex.Name, name);
        text(d, SearchIndex.Note, vo.getNote());
        d.add(new SortedDocValuesField(SearchIndex.TitleSort, new BytesRef(title == null ? "" : title.toLowerCase(Locale.ROOT))));
        exact(d, SearchIndex.Owner, vo.getOwner() == null ? null : vo.getOwner().getName());
        exact(d, SearchIndex.Creator, vo.getCreator());
        exact(d, SearchIndex.CheckedOutBy, vo.getLockOwner());
        long created = vo.getCreationDate() == null ? 0 : vo.getCreationDate().getTime();
        long modified = vo.getModifiedDate() == null ? created : vo.getModifiedDate().getTime();
        d.add(new LongPoint(SearchIndex.Created, created));
        d.add(new LongPoint(SearchIndex.Modified, modified));
        d.add(new StoredField(SearchIndex.Modified, modified));
        d.add(new NumericDocValuesField(SearchIndex.ModifiedSort, modified));
        for (String label : LabelService.labelsOf(s, vo)) {
            exact(d, SearchIndex.Label, label);
        }
        // where it is filed
        String path = null;
        Set<String> folderIds = new LinkedHashSet<>();
        if (vo instanceof Folder f) {
            path = f.getPath();
            addAncestors(folderIds, f.getParentFolder());
        } else {
            Object primary = Hibernate.unproxy(vo.getOwningContainer());
            if (primary instanceof Folder f) {
                path = f.getPath();
            }
            if (primary instanceof Container c) {
                addAncestors(folderIds, c);
            }
            for (Container c : vo.getContainers()) {
                Object u = Hibernate.unproxy(c);
                if (u instanceof Folder f) {
                    if (path == null) {
                        path = f.getPath();
                    }
                    addAncestors(folderIds, f);
                }
            }
        }
        if (path != null) {
            d.add(new StringField(SearchIndex.Path, path, Field.Store.YES));
        }
        for (String id : folderIds) {
            d.add(new StringField(SearchIndex.FolderId, id, Field.Store.NO));
        }
        // the content
        Content primary = RenditionService.primaryContent(vo);
        String body = "";
        if (primary != null) {
            Format format = primary.getFormat() != null ? primary.getFormat() : FormatService.infer(s, primary);
            String mime = FormatService.mimeOf(primary);
            if (mime == null && format != null) {
                mime = format.getMimeType();
            }
            exact(d, SearchIndex.Mime, mime);
            exact(d, SearchIndex.Format, format == null ? null : format.getName());
            body = bodyOf(primary, format == null ? null : format.getMimeType());
        }
        if (!body.isEmpty()) {
            d.add(new TextField(SearchIndex.Body, body, Field.Store.YES));
        }
        return d;
    }

    private static void addAncestors(Set<String> out, Container start) {
        Object u = Hibernate.unproxy(start);
        for (int depth = 0; u instanceof Folder f && depth < MaxDepth; depth++) {
            if (!out.add(f.getGuid())) {
                return;
            }
            u = Hibernate.unproxy(f.getParentFolder());
        }
    }

    /** The text of the primary content; when that has none (an image, a .doc) the text of its PDF rendition. */
    private static String bodyOf(Content primary, String formatMime) {
        String text = extract(primary, formatMime);
        if (!text.isBlank()) {
            return text;
        }
        for (Content r : primary.getRenditions()) {
            Format f = r.getFormat();
            boolean ready = r.getRenditionStatus() == null || Content.RenditionReady.equals(r.getRenditionStatus());
            if (ready && f != null && "pdf".equalsIgnoreCase(f.getName()) && r.getPageModifier() == null) {
                String t = extract(r, "application/pdf");
                if (!t.isBlank()) {
                    return t;
                }
            }
        }
        return "";
    }

    private static String extract(Content c, String formatMime) {
        String fileName = c.getOriginalFileName() != null ? c.getOriginalFileName() : c.getFileName();
        String mime = FormatService.mimeOf(c);
        if (mime == null || mime.equals("application/octet-stream")) {
            mime = formatMime;
        }
        if (!TextExtractor.canExtract(fileName, mime)) {
            return "";
        }
        try (InputStream in = contentReader.open(c)) {
            return TextExtractor.extract(in, fileName, mime);
        } catch (Exception e) {
            Log.basedms.error("search index: the text of %s could not be read: %s", fileName, e.getMessage());
            return "";
        }
    }

    private static void text(Document d, String field, String value) {
        if (value != null && !value.isBlank()) {
            d.add(new TextField(field, value, Field.Store.YES));
        }
    }

    private static void exact(Document d, String field, String value) {
        if (value != null && !value.isBlank()) {
            d.add(new StringField(field, value.toLowerCase(Locale.ROOT), Field.Store.NO));
        }
    }
}
