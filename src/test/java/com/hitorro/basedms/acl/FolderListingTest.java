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
package com.hitorro.basedms.acl;

import com.hitorro.base.objects.Container;
import com.hitorro.base.objects.Document;
import com.hitorro.base.objects.Folder;
import com.hitorro.base.objects.SecurityTestSupport;
import com.hitorro.base.objects.VersionableObject;
import com.hitorro.basedms.security.DMSPrincipal;
import com.hitorro.basedms.session.DMSSession;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * A folder lists what it contains, the way an application uses it (hitorro-example-springboot's
 * FolderHierarchyIntegrationTest): persist a folder and two documents in it, commit, {@code folder.getList()}.
 * 4.3.0 broke this: {@code Folder} orders by {@code "id"}, the query joins the container, and Hibernate refused the
 * unqualified {@code id} as ambiguous.
 */
class FolderListingTest extends AclTestBase {

    private Folder folderWithTwoDocuments(DMSSession s, String name) {
        Folder folder = new Folder();
        SecurityTestSupport.initRoot(folder);
        folder.setName(name);
        folder.setDescription("Folder for documents");
        folder.setIsRootLevel(true);
        s.persist(folder);
        for (String title : new String[]{name + "-1.txt", name + "-2.txt"}) {
            Document d = SecurityTestSupport.document(title);
            d.addContainer(folder);
            s.persist(d);
        }
        s.commit();
        return folder;
    }

    private static Folder load(DMSSession s, Folder f) {
        return s.createQuery("from Folder f where f.id = :id", Folder.class).setParameter("id", f.getId()).uniqueResult();
    }

    private static Set<String> titles(List<VersionableObject> list) {
        return list.stream().map(o -> ((Document) o).getTitle()).collect(Collectors.toSet());
    }

    private void listsBoth(Supplier<DMSSession> sessions, String name) {
        DMSSession s = sessions.get();
        Folder folder = folderWithTwoDocuments(s, name);
        folder.setSession(s);
        List<VersionableObject> list = folder.getList();
        assertEquals(Set.of(name + "-1.txt", name + "-2.txt"), titles(list));

        // and from a fresh session, on the folder as loaded from the database
        DMSSession again = sessions.get();
        Folder loaded = load(again, folder);
        assertEquals(Set.of(name + "-1.txt", name + "-2.txt"), titles(loaded.getList(again)));
    }

    @Test
    void securityOffListsTheFolder() {
        listsBoth(this::securityOff, "open");
    }

    @Test
    void securityOnListsTheFolderForItsOwner() {
        listsBoth(() -> as(ALICE), "alice");
    }

    @Test
    void securityOnListsTheFolderForAnAdministrator() {
        listsBoth(() -> as(ADMIN), "admin");
    }

    @Test
    void anotherUserDoesNotSeeTheDocuments() {
        Folder folder = folderWithTwoDocuments(as(ALICE), "private");
        DMSSession other = as(new DMSPrincipal("erin", "erin", Set.of(), "r2"));
        assertEquals(Set.of(), titles(folder.getList(other)));
    }

    @Test
    void aFolderStoredBy430IsRepairedWhenRead() {
        Folder folder = folderWithTwoDocuments(securityOff(), "stored");
        DMSSession u = system();
        u.createUnsecuredQuery("update Container c set c.queryString = :q where c.id = :id")
                .setParameter("q", "from " + VersionableObject.class.getName() + " s join s.containers c where c.id = :id order by id")
                .setParameter("id", folder.getId()).executeUpdate();
        u.commit();
        DMSSession s = securityOff();
        Container loaded = load(s, folder);
        assertEquals(Set.of("stored-1.txt", "stored-2.txt"), titles(loaded.getList(s)));
    }
}
