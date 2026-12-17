package com.hitorro.base.objects;

import com.hitorro.basedms.session.DMSSession;
import com.hitorro.basedms.session.TestSessionFactory;
import org.hibernate.SessionFactory;
import org.hibernate.cfg.Configuration;

import java.util.UUID;

/**
 * Helpers for the security tests: the whole entity model, and objects built the way the DMS builds them (package
 * access to VersionableObject's version fields).
 */
public final class SecurityTestSupport {
    public static final Class<?>[] ENTITIES = {
            VersionableObject.class, Content.class, Container.class, Document.class, Folder.class,
            Post.class, Forum.class, Category.class, SubjectArea.class, Reference.class,
            RenditionDescriptor.class, PersistedSerializedObject.class, Client.class, ExtractedRelation.class,
            ContentType.class, User.class, Role.class, Permission.class, Store.class, Extension.class,
            DomainInfo.class, NamedLongEntry.class, RssFeedIn.class, ScheduledJob.class, ApiToken.class, Assembly.class,
    };
    /** Entities that are not DMS types (not registered with the TypeManager). */
    public static final Class<?>[] SUPPORT_ENTITIES = {Acl.class, AclEntry.class, VersionLabel.class, AuditEvent.class,
            Format.class, RenditionPolicy.class, FolderMigrationLog.class, Containment.class, AssemblyNode.class,
            Lifecycle.class, LifecycleState.class, PendingFileDelete.class};

    public static Class<?>[] allEntities() {
        Class<?>[] all = java.util.Arrays.copyOf(ENTITIES, ENTITIES.length + SUPPORT_ENTITIES.length);
        System.arraycopy(SUPPORT_ENTITIES, 0, all, ENTITIES.length, SUPPORT_ENTITIES.length);
        return all;
    }

    private SecurityTestSupport() {
    }

    /** The types the TypeManager must know to resolve guids (an app loads them from its type config). */
    public static void registerTypes() {
        com.hitorro.util.typesystem.TypeManager tm = com.hitorro.util.typesystem.TypeManager.getTypeManager();
        for (Class<?> c : ENTITIES) {
            tm.addTypeIfAbsent(c);
        }
    }

    public static Configuration configuration(String url, String user, String password) {
        return TestSessionFactory.configuration(url, user, password, allEntities());
    }

    public static SessionFactory h2(String name) {
        return configuration("jdbc:h2:mem:" + name + ";DB_CLOSE_DELAY=-1", "sa", "").buildSessionFactory();
    }

    /** A root version with a fresh guid. */
    public static VersionableObject vo() {
        VersionableObject v = new VersionableObject();
        initRoot(v);
        return v;
    }

    /** The guid type code the TypeManager knows a class by. */
    public static String typeCode(Class<?> c) {
        registerTypes();
        return com.hitorro.util.typesystem.TypeManager.getTypeManager().getTypeForClass(c).getName();
    }

    public static Document document(String title) {
        Document d = new Document();
        initRoot(d);
        d.setTitle(title);
        return d;
    }

    public static void initRoot(VersionableObject v) {
        v.setGuid(typeCode(v.getClass()) + ":" + UUID.randomUUID());
        v.setCanonical(v);
        v.setCanonicalGuid(v.getGuid());
    }

    public static Content content(String fileName) {
        Content c = new Content();
        c.setGuid(typeCode(Content.class) + ":" + UUID.randomUUID());
        c.setOriginalFileName(fileName);
        c.setStoreName("test-store");
        return c;
    }

    /**
     * Store an object as a principal-less, security-off session would: the realm is set directly.
     */
    public static void persistInRealm(VersionableObject v, String realm) {
        DMSSession s = TestSessionFactory.newSession(false);
        s.persist(v);
        // persist stamps the session's realm (null here); set the realm under test and save
        v.setRealm(realm);
        s.saveOrUpdate(v);
        s.commit();
    }
}
