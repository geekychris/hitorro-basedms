package com.hitorro.basedms.db;

import com.hitorro.base.objects.Document;
import com.hitorro.base.objects.Folder;
import com.hitorro.base.objects.SecurityTestSupport;
import com.hitorro.basedms.acl.AclTestBase;
import com.hitorro.basedms.session.DMSSession;
import org.junit.jupiter.api.Test;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * A database with 4.3.0-style folders (name column of 20, no paths, nesting by links) is migrated. H2 here; the
 * PostgreSQL and MySQL subclasses run the same test.
 */
class FolderMigrationTest extends AclTestBase {
    private final String tag = UUID.randomUUID().toString().substring(0, 6);

    private String n(String s) {
        return s + "-" + tag;
    }

    private Folder folder(String name, boolean root) {
        DMSSession s = system();
        Folder f = new Folder();
        SecurityTestSupport.initRoot(f);
        f.setName(name);
        f.setIsRootLevel(root);
        s.persist(f);
        s.commit();
        return f;
    }

    private void linkInto(Folder child, Folder parent) {
        DMSSession s = system();
        Folder c = (Folder) s.getObjectFromGuid(child.getGuid());
        c.addContainer((Folder) s.getObjectFromGuid(parent.getGuid()));
        s.commit();
    }

    private void owningIn(Folder child, Folder parent) {
        DMSSession s = system();
        Folder c = (Folder) s.getObjectFromGuid(child.getGuid());
        c.setOwningContainer((Folder) s.getObjectFromGuid(parent.getGuid()));
        s.commit();
    }

    private void sql(String... statementsPerDialect) {
        // {h2/default, postgres, mysql}
        DMSSession s = system();
        s.doJdbcWork(c -> {
            try (Statement st = c.createStatement()) {
                String product = c.getMetaData().getDatabaseProductName().toLowerCase(Locale.ROOT);
                st.execute(product.contains("postgres") ? statementsPerDialect[1] : product.contains("mysql") ? statementsPerDialect[2] : statementsPerDialect[0]);
            } catch (java.sql.SQLException e) {
                throw new IllegalStateException(e);
            }
            return null;
        });
        s.commit();
    }

    /** Back to what 4.3.0 had: a 20 character name and no unique index on the hash. */
    private void makeItLegacy() {
        sql("alter table Folder alter column name set data type varchar(20)",
                "alter table Folder alter column name type varchar(20)",
                "alter table Folder modify column name varchar(20) not null");
        // hbm2ddl makes the unique index a constraint on some databases and an index on others
        sql("alter table Folder drop constraint if exists folder_path_hash_uq", "alter table Folder drop constraint if exists folder_path_hash_uq", "select 1");
        sql("drop index if exists folder_path_hash_uq", "drop index if exists folder_path_hash_uq", "drop index folder_path_hash_uq on Folder");
    }

    private int nameColumnSize() {
        int[] size = {-1};
        system().doJdbcWork(c -> {
            try {
                DatabaseMetaData md = c.getMetaData();
                try (ResultSet rs = md.getColumns(c.getCatalog(), c.getSchema(), "%", "%")) {
                    while (rs.next()) {
                        if ("folder".equalsIgnoreCase(rs.getString("TABLE_NAME")) && "name".equalsIgnoreCase(rs.getString("COLUMN_NAME"))) {
                            size[0] = rs.getInt("COLUMN_SIZE");
                        }
                    }
                }
            } catch (java.sql.SQLException e) {
                throw new IllegalStateException(e);
            }
            return null;
        });
        return size[0];
    }

    private Set<String> indexNames() {
        Set<String> names = new HashSet<>();
        system().doJdbcWork(c -> {
            try {
                String table = null;
                try (ResultSet rs = c.getMetaData().getTables(c.getCatalog(), c.getSchema(), "%", new String[]{"TABLE"})) {
                    while (rs.next()) {
                        if ("folder".equalsIgnoreCase(rs.getString("TABLE_NAME"))) {
                            table = rs.getString("TABLE_NAME");
                        }
                    }
                }
                try (ResultSet rs = c.getMetaData().getIndexInfo(c.getCatalog(), c.getSchema(), table, false, false)) {
                    while (rs.next()) {
                        if (rs.getString("INDEX_NAME") != null) {
                            names.add(rs.getString("INDEX_NAME").toLowerCase(Locale.ROOT));
                        }
                    }
                }
            } catch (java.sql.SQLException e) {
                throw new IllegalStateException(e);
            }
            return null;
        });
        return names;
    }

    private Folder reload(Folder f) {
        closeAll();
        return (Folder) system().getObjectFromGuid(f.getGuid());
    }

    private List<String> logActions(Folder f) {
        closeAll();
        return system().createUnsecuredQuery("select l.action from FolderMigrationLog l where l.folderId = :id order by l.id", String.class)
                .setParameter("id", f.getId()).list();
    }

    @Test
    void legacyFoldersBecomeATreeAndEveryDecisionIsLogged() {
        makeItLegacy();
        Folder r1 = folder(n("Root"), true);
        Folder r2 = folder(n("ROOT"), true);          // same name as r1, differing by case
        Folder c1 = folder(n("Kid"), false);
        Folder c2 = folder(n("kid"), false);          // duplicate of c1 under the same parent
        Folder gc = folder(n("Grand"), false);
        Folder owned = folder(n("Owned"), false);
        Folder orphan = folder(n("Orphan"), false);
        Folder x = folder(n("LoopX"), false);
        Folder y = folder(n("LoopY"), false);
        linkInto(c1, r1);
        linkInto(c2, r1);
        linkInto(gc, c1);
        owningIn(owned, r1);
        linkInto(x, y);
        linkInto(y, x);
        DMSSession ds = system();
        Document d = SecurityTestSupport.document("doc");
        d.setOwningContainer((Folder) ds.getObjectFromGuid(r1.getGuid()));
        d.addContainer((Folder) ds.getObjectFromGuid(r1.getGuid()));
        ds.persist(d);
        ds.commit();

        FolderMigration.Result first = new FolderMigration().run();

        assertTrue(first.changedAnything());
        assertTrue(first.widened(), "the name column was 20 wide");
        assertEquals(255, nameColumnSize());
        assertTrue(indexNames().contains("folder_path_hash_uq"), indexNames().toString());
        Folder fr1 = reload(r1);
        String fr1Path = fr1.getPath();
        boolean fr1Cabinet = fr1.isCabinet() && fr1.getIsRootLevel();
        Folder fr2 = reload(r2);
        assertEquals("/" + n("Root"), fr1Path);
        assertTrue(fr1Cabinet);
        assertEquals("/" + n("ROOT") + " (2)", fr2.getPath(), "a second cabinet with the same name is renamed");
        assertEquals(n("ROOT") + " (2)", fr2.getName());
        assertEquals(fr1Path + "/" + n("Kid"), reload(c1).getPath());
        assertEquals(fr1Path + "/" + n("kid") + " (2)", reload(c2).getPath());
        assertEquals(fr1Path + "/" + n("Kid") + "/" + n("Grand"), reload(gc).getPath());
        assertEquals(r1.getId(), reload(c1).getParentFolder().getId());
        assertEquals(r1.getId(), reload(c1).getOwningContainer().getId());
        assertEquals(fr1Path + "/" + n("Owned"), reload(owned).getPath(), "an owning container that is a folder is the parent");
        assertTrue(reload(orphan).getPath().startsWith("/" + com.hitorro.basedms.db.FolderMigration.LegacyName + "/"), reload(orphan).getPath());
        Folder lx = reload(x);
        String lxPath = lx.getPath();
        Folder ly = reload(y);
        assertTrue(lxPath != null && ly.getPath() != null, "a loop is broken, both get a place");
        assertTrue(lxPath.startsWith("/Legacy/") || ly.getPath().startsWith("/Legacy/"));
        // every folder it touched has a log row; the actions say what happened
        for (Folder f : List.of(r1, r2, c1, c2, gc, owned, orphan, x, y)) {
            assertFalse(logActions(f).isEmpty(), f.getName());
        }
        assertTrue(logActions(r1).contains("cabinet"));
        assertTrue(logActions(gc).contains("nested"));
        assertTrue(logActions(orphan).contains("legacy"));
        assertTrue(logActions(c2).contains("renamed"));
        assertTrue(logActions(x).contains("cycle") || logActions(y).contains("cycle"));
        // other objects are untouched
        assertEquals(r1.getId(), ((Document) system().getObjectFromGuid(d.getGuid())).getOwningContainer().getId());
        // paths are unique
        List<String> hashes = system().createUnsecuredQuery("select f.pathHash from Folder f where f.pathHash is not null", String.class).list();
        assertEquals(hashes.size(), new HashSet<>(hashes).size());

        FolderMigration.Result second = new FolderMigration().run();
        assertFalse(second.changedAnything(), second.toString());
        assertEquals(fr1Path + "/" + n("Kid"), reload(c1).getPath());
    }

    @Test
    void afterTheMigrationTheFolderServiceWorksOnTheMigratedTree() {
        makeItLegacy();
        Folder r = folder(n("Svc"), true);
        Folder k = folder(n("Sub"), false);
        linkInto(k, r);
        new FolderMigration().run();
        DMSSession s = system();
        Folder found = com.hitorro.basedms.folder.FolderService.resolvePath(s, "/" + n("Svc") + "/" + n("Sub"));
        assertEquals(k.getId(), found.getId());
        Folder made = com.hitorro.basedms.folder.FolderService.mkdirs(s, "/" + n("Svc") + "/" + n("Sub") + "/New");
        s.commit();
        assertEquals(found.getId(), reload(made).getParentFolder().getId());
    }

    @Test
    void aTreeWithNothingToDoIsLeftAlone() {
        new FolderMigration().run();
        assertFalse(new FolderMigration().run().changedAnything());
        // ... and a normal tree made by the service afterwards is not touched either
        DMSSession s = system();
        com.hitorro.basedms.folder.FolderService.mkdirs(s, "/" + n("Fresh") + "/A");
        s.commit();
        assertFalse(new FolderMigration().run().changedAnything());
        assertNotNull(new ArrayList<>(indexNames()));
    }
}
