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
package com.hitorro.basedms.files;

import com.hitorro.base.objects.Content;
import com.hitorro.base.objects.Document;
import com.hitorro.base.objects.PendingFileDelete;
import com.hitorro.base.objects.SecurityTestSupport;
import com.hitorro.base.objects.Store;
import com.hitorro.base.objects.VersionableObject;
import com.hitorro.basedms.StoreUtil;
import com.hitorro.basedms.acl.AclTestBase;
import com.hitorro.basedms.session.DMSSession;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.UUID;

/** HITORRO-106 helpers: a real File store in a temp directory, contents with files in it, documents that use them. */
public abstract class FileTestBase extends AclTestBase {
    @TempDir
    protected Path dir;

    protected Store store;
    protected String storeGuid;

    protected Store newStore(String prefix) throws IOException {
        Path root = Files.createDirectories(dir.resolve(prefix + "-" + UUID.randomUUID()));
        DMSSession s = system();
        Store st = new Store();
        st.setName(prefix + "-" + UUID.randomUUID());
        st.setStoreType("File");
        st.setRootPath("file:" + root);
        st.setDefaultStore(false);
        s.persist(st);
        s.commit();
        StoreUtil.reset();
        return StoreUtil.getStore(st.getName());
    }

    protected void useStore(String prefix) throws IOException {
        clearPending();   // the database is shared by the tests of a class
        store = newStore(prefix);
        storeGuid = store.getSoftGuid();
    }

    protected Path root(Store st) {
        return FileReaper.rootPathOf(st);
    }

    /** A file in the store, old enough for a sweep unless {@code age} says otherwise. */
    protected Path file(Store st, String rel, String text, java.time.Duration age) throws IOException {
        Path p = root(st).resolve(rel);
        Files.createDirectories(p.getParent());
        Files.writeString(p, text, StandardCharsets.UTF_8);
        Files.setLastModifiedTime(p, java.nio.file.attribute.FileTime.from(Instant.now().minus(age)));
        return p;
    }

    protected Path file(Store st, String rel, String text) throws IOException {
        return file(st, rel, text, java.time.Duration.ofDays(2));
    }

    /** A persisted Content that names the file (not yet attached to a document). */
    protected Content content(Store st, String rel) {
        DMSSession s = system();
        Content c = SecurityTestSupport.content("c.txt");
        c.setStoreName(st.getSoftGuid());
        c.setFileName(rel);
        s.persist(c);
        s.commit();
        return c;
    }

    protected Content rendition(Store st, Long primaryId, String rel, String modifier) {
        DMSSession s = system();
        Content primary = s.createUnsecuredQuery("from Content c where c.id = :i", Content.class).setParameter("i", primaryId).uniqueResult();
        Content r = SecurityTestSupport.content("r.txt");
        r.setStoreName(st.getSoftGuid());
        r.setFileName(rel);
        r.setPageModifier(modifier);
        r.setRenditionStatus(Content.RenditionReady);
        r.setParentRendition(primary);
        primary.getRenditions().add(r);
        s.persist(r);
        s.commit();
        return r;
    }

    /** A document using the given content rows. */
    protected String document(String title, Content... contents) {
        DMSSession s = system();
        Document d = SecurityTestSupport.document(title);
        for (Content c : contents) {
            d.getContents().add(s.createUnsecuredQuery("from Content c where c.id = :i", Content.class).setParameter("i", c.getId()).uniqueResult());
        }
        s.persist(d);
        s.commit();
        return d.getGuid();
    }

    /** A new minor version of the document that shares its content rows. */
    protected String newVersion(String guid) throws Exception {
        DMSSession s = system();
        VersionableObject src = (VersionableObject) s.getObjectFromGuid(guid);
        VersionableObject v = minor(src);
        s.persist(v);
        s.commit();
        return v.getGuid();
    }

    protected void deleteAndCommit(String guid) {
        DMSSession s = system();
        s.delete(s.getObjectFromGuid(guid));
        s.commit();
    }

    protected long contentRows(String storeGuid, String rel) {
        return system().createUnsecuredQuery("select count(c) from Content c where c.storeName = :s and c.fileName = :f", Long.class)
                .setParameter("s", storeGuid).setParameter("f", rel).uniqueResult();
    }

    protected long pending() {
        return system().createUnsecuredQuery("select count(p) from PendingFileDelete p", Long.class).uniqueResult();
    }

    protected PendingFileDelete onlyPending() {
        return system().createUnsecuredQuery("from PendingFileDelete p", PendingFileDelete.class).list().get(0);
    }

    protected void clearPending() {
        DMSSession s = system();
        s.createUnsecuredQuery("delete from PendingFileDelete").executeUpdate();
        s.commit();
    }
}
