package com.hitorro.base.objects;

import com.hitorro.basedms.session.DMSSession;
import com.hitorro.basedms.session.DMSSessionFactory;
import com.hitorro.basedms.session.TestSessionFactory;
import com.hitorro.basedms.transformer.debugcommand.DumpWorkflowTranscodeQueue;
import com.hitorro.basedms.workflow.OutstandingWorkflowItem;
import com.hitorro.basedms.workflow.WorkFlowItem;
import com.hitorro.basedms.workflow.WorkFlowItemEntry;
import com.hitorro.util.typesystem.BaseSessionFactory;
import org.hibernate.SessionFactory;
import org.hibernate.cfg.Configuration;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.sql.Blob;
import java.util.Date;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * basedms's whole entity model (every @Entity it ships, as HibernateService registers them) on a
 * real schema: Hibernate creates it, a second factory validates it, a blob column round-trips, and
 * the native SQL basedms runs works. On H2 here; on PostgreSQL and MySQL in DmsSchemaPostgresTest
 * and DmsSchemaMySqlTest.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class DmsSchemaTest {

    static final Class<?>[] ALL_ENTITIES = {
            VersionableObject.class, Content.class, Container.class, Document.class, Folder.class,
            Post.class, Forum.class, Category.class, SubjectArea.class, Reference.class,
            RenditionDescriptor.class, PersistedSerializedObject.class, Client.class, ExtractedRelation.class,
            ContentType.class, User.class, Role.class, Permission.class, Store.class, Extension.class,
            DomainInfo.class, NamedLongEntry.class, RssFeedIn.class, ScheduledJob.class,
            WorkFlowItem.class, WorkFlowItemEntry.class, OutstandingWorkflowItem.class,
            Acl.class, AclEntry.class, VersionLabel.class, AuditEvent.class,
            Format.class, RenditionPolicy.class, FolderMigrationLog.class, Containment.class, AssemblyNode.class, Lifecycle.class, LifecycleState.class, Assembly.class,
    };

    private SessionFactory sessionFactory;
    private SessionFactory previousDefault;

    /** A factory over the whole model on the database under test (H2 here). */
    protected SessionFactory openDatabase() {
        return TestSessionFactory.configuration(
                "jdbc:h2:mem:basedms-schema;DB_CLOSE_DELAY=-1", "sa", "", ALL_ENTITIES).buildSessionFactory();
    }

    /** The same database with hbm2ddl=validate, or null where validation does not apply. */
    protected Configuration validatingConfiguration() {
        return TestSessionFactory.configuration(
                "jdbc:h2:mem:basedms-schema;DB_CLOSE_DELAY=-1", "sa", "", ALL_ENTITIES);
    }

    @BeforeAll
    void open() {
        // workflowQueueGuids goes through the registered factory: register it here, not by test class order
        BaseSessionFactory.setFactory(new DMSSessionFactory());
        sessionFactory = openDatabase();
        previousDefault = TestSessionFactory.useAsDefault(sessionFactory);
    }

    @AfterAll
    void close() {
        TestSessionFactory.useAsDefault(previousDefault);
        sessionFactory.close();
    }

    @Test
    void createdSchemaValidates() {
        Configuration cfg = validatingConfiguration();
        cfg.setProperty("hibernate.hbm2ddl.auto", "validate");
        try (SessionFactory validated = cfg.buildSessionFactory()) {
            assertNotNull(validated);
        }
    }

    @Test
    void everyEntityIsMappedAndQueryable() {
        DMSSession s = TestSessionFactory.newSession(false);
        try {
            for (Class<?> c : ALL_ENTITIES) {
                List<Object> rows = new java.util.ArrayList<>();
                rows.addAll(s.findAll(c, "where id < 0", java.util.Map.of()));
                assertTrue(rows.isEmpty(), c.getSimpleName());
            }
        } finally {
            s.rollback();
        }
    }

    /**
     * Every index the mapping declares exists on its table, under its own name. Index names are
     * schema-wide on PostgreSQL (and H2): a name reused on a second table is never created there.
     */
    @Test
    void everyDeclaredIndexExistsOnItsTable() {
        java.util.Map<String, String> declared = new java.util.TreeMap<>();   // index -> table
        java.util.List<String> problems = new java.util.ArrayList<>();
        for (Class<?> c : ALL_ENTITIES) {
            jakarta.persistence.Table t = c.getAnnotation(jakarta.persistence.Table.class);
            if (t == null) continue;
            for (jakarta.persistence.Index ix : t.indexes()) {
                String other = declared.put(ix.name().toLowerCase(), t.name());
                if (other != null) {
                    problems.add(ix.name() + " is declared on both " + other + " and " + t.name());
                }
            }
        }
        DMSSession s = TestSessionFactory.newSystemSession();
        try {
            s.doJdbcWork(connection -> {
              try {
                java.sql.DatabaseMetaData md = connection.getMetaData();
                for (var e : declared.entrySet()) {
                    String table = actualTableName(md, e.getValue());
                    java.util.Set<String> found = new java.util.TreeSet<>();
                    if (table != null) {
                        try (java.sql.ResultSet rs = md.getIndexInfo(connection.getCatalog(), null, table, false, false)) {
                            while (rs.next()) {
                                if (rs.getString("INDEX_NAME") != null) found.add(rs.getString("INDEX_NAME").toLowerCase());
                            }
                        }
                    }
                    // H2 makes a unique index a constraint and names its index <name>_index_<n>
                    boolean h2UniqueIndex = found.stream().anyMatch(n -> n.startsWith(e.getKey() + "_index_"));
                    if (!found.contains(e.getKey()) && !h2UniqueIndex) {
                        problems.add("index " + e.getKey() + " missing on " + e.getValue() + " (has " + found + ")");
                    }
                }
                return null;
              } catch (java.sql.SQLException ex) {
                throw new RuntimeException(ex);
              }
            });
        } finally {
            s.rollback();
        }
        assertTrue(problems.isEmpty(), String.join("\n", problems));
    }

    /** The table's name as the database stores it (case differs by database). */
    private static String actualTableName(java.sql.DatabaseMetaData md, String mapped) throws java.sql.SQLException {
        try (java.sql.ResultSet rs = md.getTables(md.getConnection().getCatalog(), null, "%", new String[]{"TABLE"})) {
            while (rs.next()) {
                String name = rs.getString("TABLE_NAME");
                String schema = rs.getString("TABLE_SCHEM");
                if (name.equalsIgnoreCase(mapped)
                        && (schema == null || !schema.equalsIgnoreCase("information_schema"))) {
                    return name;
                }
            }
        }
        return null;
    }

    private static PersistedSerializedObject<?> pso(DMSSession s, String name, int collection, byte[] content) {
        PersistedSerializedObject<?> p = new PersistedSerializedObject<>();
        p.setGuid("pso:" + UUID.randomUUID());
        p.setName(name);
        p.setCollectionId(collection);
        p.setEffectiveFrom(new Date());
        p.setBlobContent(s.createBlob(new ByteArrayInputStream(content), content.length));
        return p;
    }

    @Test
    void blobColumnRoundTrips() throws Exception {
        String name = "blob-" + UUID.randomUUID();
        byte[] content = ("a blob: " + "x".repeat(70_000)).getBytes(StandardCharsets.UTF_8);
        DMSSession w = TestSessionFactory.newSession(false);
        w.persist(pso(w, name, PersistedSerializedObject.CollectionID_Queue, content));
        w.commit();

        // read it back as PersistedSerializedObject.getPSO does: load, then stream the blob
        DMSSession r = TestSessionFactory.newSession(false);
        try {
            PersistedSerializedObject<?> loaded = (PersistedSerializedObject<?>) r.findOne(
                    PersistedSerializedObject.class, "where collectionId= :a and name= :b",
                    DMSSession.params("a", PersistedSerializedObject.CollectionID_Queue, "b", name));
            assertNotNull(loaded);
            Blob blob = loaded.getBlobContent();
            assertEquals(content.length, blob.length());
            try (InputStream in = blob.getBinaryStream()) {
                assertArrayEquals(content, in.readAllBytes());
            }
        } finally {
            r.rollback();
        }
    }

    @Test
    void workflowQueueNativeQueryRuns() {
        DMSSession w = TestSessionFactory.newSession(false);
        PersistedSerializedObject<?> older = pso(w, "q-older", PersistedSerializedObject.CollectionID_UIJobQueue, new byte[]{1});
        older.setEffectiveFrom(new Date(System.currentTimeMillis() - 60_000));
        PersistedSerializedObject<?> newer = pso(w, "q-newer", PersistedSerializedObject.CollectionID_UIJobQueue, new byte[]{2});
        PersistedSerializedObject<?> other = pso(w, "q-other", PersistedSerializedObject.CollectionID_Queue, new byte[]{3});
        w.persist(older);
        w.persist(newer);
        w.persist(other);
        w.commit();

        DMSSession r = TestSessionFactory.newSession(false);
        try {
            List<String> guids = DumpWorkflowTranscodeQueue.workflowQueueGuids(r);
            assertEquals(List.of(newer.getGuid(), older.getGuid()), guids, "UI job queue, newest first");
        } finally {
            r.rollback();
        }
    }
}
