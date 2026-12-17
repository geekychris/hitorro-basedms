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
package com.hitorro.basedms.session;

import com.hitorro.base.objects.Acl;
import com.hitorro.base.objects.AclLevel;
import com.hitorro.base.objects.AuditEvent;
import com.hitorro.base.objects.Content;
import com.hitorro.base.objects.ExtendedPermit;
import com.hitorro.base.objects.User;
import com.hitorro.base.objects.Document;
import com.hitorro.base.objects.VersionableObject;
import com.hitorro.base.typesystem.accessors.GuidAccessor;
import com.hitorro.base.typesystem.listeners.HTHibernateOnSaveListener;
import com.hitorro.basedms.exceptions.AccessDeniedException;
import com.hitorro.basedms.security.AccessFilter;
import com.hitorro.basedms.security.AclService;
import com.hitorro.basedms.security.AuditService;
import com.hitorro.basedms.security.LabelService;
import com.hitorro.basedms.security.LockGuard;
import com.hitorro.basedms.security.DMSPrincipal;
import com.hitorro.basedms.security.SecurityService;
import com.hitorro.basedms.db.HibernateService;
import com.hitorro.basedms.db.HibernateUtil;
import com.hitorro.util.core.Console;
import com.hitorro.util.core.Log;
import com.hitorro.util.core.iterator.AbstractIterator;
import com.hitorro.util.core.string.Fmt;
import com.hitorro.util.core.string.StringUtil;
import com.hitorro.util.json.keys.propaccess.PropaccessError;
import com.hitorro.util.startupframework.ServiceContext;
import com.hitorro.util.typesystem.BaseSessionFactory;
import com.hitorro.util.typesystem.HTSerializable;
import com.hitorro.util.typesystem.SessionException;
import jakarta.persistence.FlushModeType;
import jakarta.persistence.LockModeType;
import org.hibernate.*;
import org.hibernate.engine.internal.ForeignKeys;
import org.hibernate.engine.spi.SessionImplementor;
import org.hibernate.persister.entity.EntityPersister;
import org.hibernate.proxy.HibernateProxy;
import org.hibernate.query.NativeQuery;
import org.hibernate.query.Query;

import java.io.InputStream;
import java.io.Serializable;
import java.sql.Blob;
import java.sql.Connection;
import java.util.*;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Document Management System Session.
 * <p/>
 * Provides the basic transactional services to hibernate and offers higher order accessors to the DMS objects.
 *
 * @author chris
 */


public class DMSSession extends com.hitorro.util.typesystem.BaseSession {
    private static final String NotSet = "Not Set";
    private static final String SOByIdentityHash = "select pst from VersionableObject as pst where identityHash= :a";
    private static final String SOByIdentityHashGuid = "select guid from VersionableObject as pst where identityHash= :a";
    private transient static long m_sessionId = 0;
    private long currentSessionId = m_sessionId++;
    private Session m_session = null;
    private boolean m_closed = false;
    private Transaction m_transaction = null;
    private String m_key = null;
    private boolean m_enableCache = false;
    private HashMap<String, com.hitorro.util.typesystem.BaseType> m_attatchedCache = new HashMap<String, com.hitorro.util.typesystem.BaseType>();
    private HashMap<String, com.hitorro.util.typesystem.BaseType> m_unattatchedCache = new HashMap<String, com.hitorro.util.typesystem.BaseType>();
    private List<String> objectsToDeleteFromAttatched = new ArrayList<String>();
    // debug info
    private String m_threadName = null;
    private String m_groupName = null;
    private Throwable m_throwable = null;
    private long createTime;
    private String m_name = NotSet;
    private String effectiveuserName = "system";
    private String userName = "system";
    private String realm = null;
    private DMSSecurityModel securityModel = DMSOpenSecurityModel.m;
    // who this session acts for; anonymous until a caller sets one. Only consulted when securityModel.isEnabled().
    private DMSPrincipal principal = DMSPrincipal.ANONYMOUS;
    // where the caller's request came from (audit); set by the REST layer per request
    private String clientIp = null;
    // while > 0 the session does not write update / new-version audit events (a service writes its own)
    private int quietAudit = 0;

    /** Work to do once the current transaction has committed (dropped on rollback). */
    private final List<Runnable> afterCommit = new ArrayList<>();

    /** Told, after commit, about every object or version that was persisted through a session (see RenditionService). */
    public interface VersionListener {
        /**
         * @param guid       the persisted object or version
         * @param newVersion true for a version made from another one (check-in), false for a first version
         */
        void versionPersisted(DMSSession session, String guid, boolean newVersion);
    }

    /**
     * Told, after commit, which objects a session changed and which folder subtrees it moved, so a search index can
     * follow. Installed by the search indexer; never called for a rolled back transaction.
     */
    public interface SearchHook {
        void changed(java.util.Set<String> guids, java.util.Set<String> subtrees);
    }

    private static volatile SearchHook searchHook;

    public static void setSearchHook(SearchHook hook) {
        searchHook = hook;
    }

    private final java.util.Set<String> searchDirty = new java.util.LinkedHashSet<>();
    private final java.util.Set<String> searchDirtySubtrees = new java.util.LinkedHashSet<>();

    /** Marks an object whose indexed text or attributes changed in this transaction: it is re-indexed after commit. */
    public void searchDirty(String guid) {
        if (guid != null && searchHook != null) {
            queueSearchWork(() -> searchDirty.add(guid));
        }
    }

    /** Marks a folder whose subtree moved or was renamed: the folder and everything below it is re-indexed after commit. */
    public void searchDirtySubtree(String folderGuid) {
        if (folderGuid != null && searchHook != null) {
            queueSearchWork(() -> searchDirtySubtrees.add(folderGuid));
        }
    }

    private void queueSearchWork(Runnable add) {
        boolean first = searchDirty.isEmpty() && searchDirtySubtrees.isEmpty();
        add.run();
        if (first) {
            afterCommit(this::flushSearchDirty);
        }
    }

    private void flushSearchDirty() {
        java.util.Set<String> guids = new java.util.LinkedHashSet<>(searchDirty);
        java.util.Set<String> subtrees = new java.util.LinkedHashSet<>(searchDirtySubtrees);
        searchDirty.clear();
        searchDirtySubtrees.clear();
        SearchHook hook = searchHook;
        if (hook != null && !(guids.isEmpty() && subtrees.isEmpty())) {
            try {
                hook.changed(guids, subtrees);
            } catch (RuntimeException | LinkageError e) {
                Log.dmssession.error("search index update failed: %s", e.getMessage());
            }
        }
    }

    private static final List<VersionListener> versionListeners = new java.util.concurrent.CopyOnWriteArrayList<>();

    public static void addVersionListener(VersionListener l) {
        versionListeners.add(l);
    }

    public static void removeVersionListener(VersionListener l) {
        versionListeners.remove(l);
    }

    /** Runs {@code r} after this session's transaction commits; a failure in it is logged and never reaches the caller. */
    public void afterCommit(Runnable r) {
        afterCommit.add(r);
    }

    private void runAfterCommit() {
        if (afterCommit.isEmpty()) {
            return;
        }
        List<Runnable> todo = new ArrayList<>(afterCommit);
        afterCommit.clear();
        reapQueued = false;
        for (Runnable r : todo) {
            try {
                r.run();
            } catch (RuntimeException e) {
                Log.dmssession.error("after-commit work failed: %s", e.getMessage());
            }
        }
    }
    /** Versions whose pending change already has an update event; cleared when the change is flushed or rolled back. */
    private final Set<Object> updateAudited = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
    // objects whose acl / owner change was authorised through setAcl / setOwner (identity)
    private final Set<Object> authorizedOwnership = Collections.newSetFromMap(new IdentityHashMap<>());
    private DMSSessionInterceptor m_interceptor = new DMSSessionInterceptor(this);
    /**
     * Hibernate 7 removed Session.update/saveOrUpdate, which re-attached a detached instance.
     * merge() attaches a managed copy instead, so the caller's instance stays detached. This
     * maps each managed copy to the caller's instance so its version stamp (and flushed mark)
     * can follow the copy; otherwise the next save of the caller's instance would fail the
     * optimistic-lock check.
     */
    private final IdentityHashMap<Object, Object> m_mergedOriginals = new IdentityHashMap<>();

    /**
     * Default constructor that uses a default database configuration
     */
    DMSSession() {

    }

    DMSSession(boolean enableCache) {
        m_enableCache = enableCache;

    }

    DMSSession(String key, boolean enableCache)
            throws SessionException {
        m_enableCache = enableCache;
        initDBKey(key);
    }

    DMSSession(String key)
            throws SessionException {
        initDBKey(key);
    }

    public DMSSecurityModel getSecurityModel() {
        return securityModel;
    }

    public BaseSessionFactory getSessionFactory() {
        return DMSSessionFactory.getFactory();
    }

    /**
     * reference by a key other than a guid.  handled by the guidaccessor. Used by those that know their type but do not
     * use a guid field to access their "stuff'
     *
     * @param key
     * @return
     */
    public HTSerializable getSoftReference(com.hitorro.util.typesystem.Type t, String key) {
        //XXX TODO should not cast, should have a better interface.
        GuidAccessor ga = (GuidAccessor) t.getGuidAccessor();
        return ga.getObjectSoftRef(key, this);
    }

    /**
     * id that could be a standard guid, or something that is
     *
     * @param guid
     * @param guidSansType
     * @return
     */
    public com.hitorro.util.typesystem.HTSerializable getGuidReference(com.hitorro.util.typesystem.Type type, String guid, String guidSansType) {
        //XXX TODO should not cast, should have a better interface.
        GuidAccessor ga = (GuidAccessor) type.getGuidAccessor();
        return ga.getObject(guid, guidSansType, this);
    }

    public Blob createBlob(InputStream is, int size) {
        ensureSession();
        return m_session.getLobHelper().createBlob(is, size);
    }

    /**
     * Get an object given the ordered listFiles of key parts that make up the key.
     *
     * @param parts
     * @return
     */
    public com.hitorro.util.typesystem.HTSerializable getGuidReference(com.hitorro.util.typesystem.Type t, String... parts) {
        //XXX TODO should not cast, should have a better interface.
        GuidAccessor ga = (GuidAccessor) t.getGuidAccessor();
        String glob = StringUtil.mergeWithJoinToken(parts, com.hitorro.util.typesystem.Type.SoftFieldSeperator);
        return ga.getObjectSoftRef(glob, this);
    }

    /**
     * get an object by its guid provided in a key apply (that is, a apply of key part name ->key value
     *
     * @param keyParts
     * @return
     */
    public com.hitorro.util.typesystem.HTSerializable getGuidReference(com.hitorro.util.typesystem.Type t, Map<String, String> keyParts) {
        //XXX TODO should not cast, should have a better interface.
        GuidAccessor ga = (GuidAccessor) t.getGuidAccessor();
        String[] keyPartsList = ga.softGuidKeyParts();
        StringBuilder builder = new StringBuilder();
        for (String key : keyPartsList) {
            String val = keyParts.get(key);
            if (StringUtil.nullOrEmptyOrBlankString(val)) {
                com.hitorro.util.typesystem.Log.typemanager.error("Key past in did not include key part %s", key);
                return null;
            }
            if (!builder.isEmpty()) {
                builder.append(com.hitorro.util.typesystem.Type.SoftFieldSeperator);
            }
            builder.append(val);
        }

        return ga.getObjectSoftRef(builder.toString(), this);
    }

    public String getEffectiveUser() {
        return effectiveuserName;
    }

    /**
     * User based DMS requests should be accessed under their appropriate realm.
     *
     * @param name
     * @param effectiveName
     * @param realm
     * @param secModel
     */
    public void setUser(String name, String effectiveName, String realm, DMSSecurityModel secModel) {
        userName = name;
        this.effectiveuserName = effectiveName;
        this.realm = realm;
        if (StringUtil.nullOrEmptyString(realm)) {
            this.realm = null;
        }
        this.securityModel = secModel;
        // the principal of a setUser caller: its user and realm, no roles
        this.principal = StringUtil.nullOrEmptyString(name)
                ? DMSPrincipal.ANONYMOUS
                : new DMSPrincipal(name, name, Set.of(), this.realm);
        applyAccessFilter();
    }

    /**
     * Set who this session acts for. The caller (a web filter, a command) decides; the session never looks one up.
     * With security enabled a session with no principal is anonymous and is denied.
     */
    public void setPrincipal(DMSPrincipal p) {
        if (p != null && p.isSystem()) {
            throw new IllegalArgumentException("the system principal is only available from DMSSessionFactory.getSystemSession()");
        }
        this.principal = p == null ? DMSPrincipal.ANONYMOUS : p;
        this.realm = this.principal.realm();
        if (!this.principal.isAnonymous()) {
            this.userName = this.principal.userName() != null ? this.principal.userName() : this.principal.subject();
            this.effectiveuserName = this.userName;
        }
        applyAccessFilter();
    }

    public DMSPrincipal getPrincipal() {
        return principal;
    }

    /**
     * Make this a system session: it acts as {@link DMSPrincipal#SYSTEM}. Only {@link DMSSessionFactory} calls this.
     */
    void markSystem() {
        this.principal = DMSPrincipal.SYSTEM;
        this.realm = null;
        this.userName = "system";
        this.effectiveuserName = "system";
        applyAccessFilter();
    }

    /**
     * True for a session from {@link DMSSessionFactory#getSystemSession()}: internal work that may use raw SQL.
     */
    public boolean isSystemSession() {
        return principal.isSystem();
    }

    private void requireSystem(String what) {
        if (!isSystemSession()) {
            throw new SecurityException(what + " is for system sessions only (DMSSessionFactory.getSystemSession()), "
                    + "this session acts for " + (principal.isAnonymous() ? "an anonymous caller" : "'" + principal.subject() + "'"));
        }
    }

    /**
     * Turn access checks on (a security model that is enabled) or off (the default).
     */
    public void setSecurityModel(DMSSecurityModel model) {
        this.securityModel = model == null ? DMSOpenSecurityModel.m : model;
        warnAboutCustomSecurityService(this.securityModel);
        applyAccessFilter();
    }

    /**
     * True if entities loaded in this Hibernate session must not expose credentials: the session belongs to a
     * {@code DMSSession} that is not a system session and has security on (admins included).
     */
    public static boolean masksCredentials(org.hibernate.engine.spi.SharedSessionContractImplementor hibernateSession) {
        return hibernateSession instanceof org.hibernate.Session hs
                && Boolean.TRUE.equals(hs.getProperties().get(MaskCredentialsProperty));
    }

    private static final String MaskCredentialsProperty = "hitorro.dms.maskCredentials";

    private static final java.util.Set<Class<?>> WarnedServices = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /**
     * Since 4.3.0 list visibility is a Hibernate filter and {@link SecurityService#applyReadFilter} is no longer called.
     * A custom service that relied on it would silently stop filtering lists, so say so once per class.
     */
    private static void warnAboutCustomSecurityService(DMSSecurityModel model) {
        if (!model.isEnabled()) {
            return;
        }
        SecurityService service = model.getSecurityService();
        if (service == null || service instanceof com.hitorro.basedms.security.AclSecurityService
                || service instanceof com.hitorro.basedms.security.OpenSecurityService
                || service instanceof com.hitorro.basedms.security.RealmSecurityService) {
            return;
        }
        if (WarnedServices.add(service.getClass())) {
            Log.dmssession.warn("custom SecurityService %s is in use. Since 4.3.0 query results are filtered by the"
                    + " dmsAccess Hibernate filter (ACLs and realm) and applyReadFilter/bind are no longer called;"
                    + " only canRead/canWrite/has(...) are consulted for single objects. Check that list visibility"
                    + " is what you expect.", service.getClass().getName());
        }
    }

    /**
     * The service all access decisions go through (the open one when security is off).
     */
    public SecurityService getSecurityService() {
        return securityModel.getSecurityService();
    }

    public String getRealm() {
        return realm;
    }

    private boolean securityOn() {
        return securityModel.isEnabled();
    }

    /** Is access control on for this session (an enabled security model)? */
    public boolean isSecurityOn() {
        return securityOn();
    }

    /** Where the current request comes from, for the audit trail. */
    public void setClientIp(String ip) {
        this.clientIp = ip;
    }

    public String getClientIp() {
        return clientIp;
    }

    /**
     * Is the {@code dmsAccess} Hibernate filter to be enabled? It is not for a session with security off, a system
     * session or an administrator, who see every row (an administrator still cannot read credentials).
     */
    private boolean accessFilterWanted() {
        return securityOn() && !principal.isSystem() && !(principal.isAdmin() && !principal.isAnonymous());
    }

    private void applyAccessFilter() {
        if (m_session == null || !m_session.isOpen()) {
            return;
        }
        m_session.setProperty(MaskCredentialsProperty, securityOn() && !isSystemSession());
        if (accessFilterWanted()) {
            AccessFilter.enable(m_session, !principal.isAnonymous(), principal.realm(), principal.userName(), principal.roles());
        } else {
            AccessFilter.disable(m_session);
        }
    }

    /**
     * Run internal work that has to see every row (integrity work on a version tree, label and audit bookkeeping)
     * with the access filter off. The filter comes back on afterwards, also when the work throws. Not for request
     * data: callers outside the allow-list in {@code QueryPathGuardTest} fail the build.
     */
    public <T> T withoutAccessFilter(Supplier<T> work) {
        ensureSession();
        boolean was = accessFilterWanted();
        if (was) {
            AccessFilter.disable(m_session);
        }
        try {
            return work.get();
        } finally {
            if (was) {
                applyAccessFilter();
            }
        }
    }

    private Object runUnfiltered(Supplier<Object> run) {
        return withoutAccessFilter(run);
    }

    public void withoutAccessFilter(Runnable work) {
        withoutAccessFilter(() -> {
            work.run();
            return null;
        });
    }

    /** Take a write lock on the row of an object (serialises work on a version tree). */
    public void lockForUpdate(Object o) {
        ensureSession();
        if (o instanceof com.hitorro.util.typesystem.BaseType bt && bt.getId() != null && o instanceof VersionableObject) {
            // a locking query: a row lock without loading or re-checking the version of an instance this session may
            // already hold (a lock() on a stale instance fails)
            withoutAccessFilter(() -> m_session.createQuery("select v.id from VersionableObject v where v.id = :id", Long.class)
                    .setParameter("id", bt.getId()).setLockMode(LockModeType.PESSIMISTIC_WRITE).uniqueResult());
        }
    }

    /** Persist a support entity (ACL, label, audit event) in this session's transaction. No access check. */
    public void persistSupport(Object o) {
        ensureSession();
        if (!(o instanceof Acl || o instanceof com.hitorro.base.objects.AclEntry || o instanceof com.hitorro.base.objects.VersionLabel
                || o instanceof AuditEvent || o instanceof com.hitorro.base.objects.Format
                || o instanceof com.hitorro.base.objects.RenditionPolicy || o instanceof com.hitorro.base.objects.Containment
                || o instanceof com.hitorro.base.objects.AssemblyNode || o instanceof com.hitorro.base.objects.Lifecycle
                || o instanceof com.hitorro.base.objects.LifecycleState
                || o instanceof com.hitorro.base.objects.PendingFileDelete)) {
            throw new IllegalArgumentException("not a support entity: " + o.getClass().getName());
        }
        m_session.persist(o);
    }

    public void removeSupport(Object o) {
        ensureSession();
        if (o instanceof AuditEvent) {
            throw new SecurityException("audit events are append-only");
        }
        m_session.remove(o);
    }

    /** Write pending changes without clearing the session (unlike {@link #flush()}). */
    public void flushSupport() {
        ensureSession();
        m_session.flush();
    }

    private static final String TakeLockSql =
            "update versionable_object set lockOwner = ?, lockDate = ?, lockMachine = ? where system_id = ? and lockOwner is null";
    private static final String SetLockSql =
            "update versionable_object set lockOwner = ?, lockDate = ?, lockMachine = ? where system_id = ?";

    /**
     * Take the check-out lock of a version if nobody holds it: one conditional statement, so of several callers racing
     * for it exactly one gets 1 back. (An HQL bulk update on this joined hierarchy goes through a temporary table in two
     * steps and would not be atomic.) Used by CheckoutService only.
     *
     * @return 1 if the lock is now ours, 0 if somebody else holds it
     */
    public int takeLock(Long versionId, String owner, Date date, String machine) {
        return writeLock(TakeLockSql, versionId, owner, date, machine);
    }

    /** Set or clear the lock columns of a version (owner null clears). Used by CheckoutService only. */
    public int setLock(Long versionId, String owner, Date date, String machine) {
        return writeLock(SetLockSql, versionId, owner, date, machine);
    }

    private int writeLock(String sql, Long id, String owner, Date date, String machine) {
        ensureSession();
        return m_session.doReturningWork(c -> {
            try (java.sql.PreparedStatement ps = c.prepareStatement(sql)) {
                ps.setString(1, owner);
                ps.setTimestamp(2, date == null ? null : new java.sql.Timestamp(date.getTime()));
                ps.setString(3, machine);
                ps.setLong(4, id);
                return ps.executeUpdate();
            }
        });
    }

    /**
     * After a bulk update changed the lock columns of a version in the database: tell Hibernate the entity's lock
     * values are the persisted ones, so it does not treat them as an unsaved change.
     */
    public void markLockPersisted(VersionableObject v) {
        ensureSession();
        SessionImplementor si = m_session.unwrap(SessionImplementor.class);
        var entry = si.getPersistenceContextInternal().getEntry(v);
        if (entry != null && entry.getLoadedState() != null) {
            EntityPersister persister = entry.getPersister();
            Object[] loaded = entry.getLoadedState();
            loaded[persister.getPropertyIndex("lockOwner")] = v.getLockOwner();
            loaded[persister.getPropertyIndex("lockDate")] = v.getLockDate();
            loaded[persister.getPropertyIndex("lockMachine")] = v.getLockMachine();
        }
    }

    /** Closeable without a checked exception. */
    public interface QuietScope extends AutoCloseable {
        @Override
        void close();
    }

    /** While open, update and new-version audit events are not written (the caller writes a more specific one). */
    public QuietScope quietAudit() {
        quietAudit++;
        return () -> quietAudit--;
    }

    /** Needs this level on the object, else {@link AccessDeniedException}. Always passes with security off. */
    public void requireLevel(Object o, AclLevel level) {
        if (securityOn() && o != null && !getSecurityService().has(principal, unproxy(o), level)) {
            throw new AccessDeniedException(level.name().toLowerCase(Locale.ROOT) + " access is required");
        }
    }

    public boolean hasLevel(Object o, AclLevel level) {
        return !securityOn() || o == null || getSecurityService().has(principal, unproxy(o), level);
    }

    public boolean hasPermit(Object o, ExtendedPermit permit) {
        return !securityOn() || o == null || getSecurityService().hasPermit(principal, unproxy(o), permit);
    }

    private static Object unproxy(Object o) {
        return o instanceof HibernateProxy hp ? hp.getHibernateLazyInitializer().getImplementation() : o;
    }

    /** The objects the principal may see only with BROWSE: the effective level of the principal on an object. */
    public AclLevel effectiveLevel(Object o) {
        return !securityOn() ? AclLevel.DELETE : getSecurityService().effectiveLevel(principal, unproxy(o));
    }

    /**
     * Give an object another ACL. Needs the CHANGE_PERMISSION permit. Audited.
     */
    public void setAcl(VersionableObject vo, Acl acl) {
        if (securityOn() && !hasPermit(vo, ExtendedPermit.CHANGE_PERMISSION)) {
            throw new AccessDeniedException("change permission is required");
        }
        String before = vo.getAcl() == null ? null : vo.getAcl().getName();
        vo.setAcl(acl);
        authorizedOwnership.add(vo);
        searchDirty(vo.getGuid());
        AuditService.record(this, AuditEvent.AclChange, vo, java.util.Map.of("from", String.valueOf(before),
                "to", acl == null ? "null" : acl.getName()));
    }

    /** Mark an object whose ACL or owner a trusted internal path (a lifecycle state) changed, so the change listener lets it pass. */
    public void allowOwnershipChange(VersionableObject vo) {
        authorizedOwnership.add(vo);
    }

    /** Change the owner of an object. Needs the CHANGE_OWNER permit. Audited. */
    public void setOwner(VersionableObject vo, User owner) {
        if (securityOn() && !hasPermit(vo, ExtendedPermit.CHANGE_OWNER)) {
            throw new AccessDeniedException("change owner is required");
        }
        String before = vo.getOwner() == null ? null : vo.getOwner().getName();
        vo.setOwner(owner);
        authorizedOwnership.add(vo);
        searchDirty(vo.getGuid());
        AuditService.record(this, AuditEvent.OwnerChange, vo, java.util.Map.of("from", String.valueOf(before),
                "to", owner == null ? "null" : owner.getName()));
    }

    /**
     * The audit trail of an object, oldest first. Needs BROWSE on the object and the {@code view_audit} permission
     * (administrators have it).
     */
    public List<AuditEvent> listAudit(VersionableObject vo) {
        requireLevel(vo, AclLevel.BROWSE);
        if (securityOn() && !principal.isAdmin() && !hasViewAudit()) {
            throw new AccessDeniedException("the view_audit permission is required");
        }
        return AuditService.list(this, vo.getGuid());
    }

    private boolean hasViewAudit() {
        if (principal.isAnonymous() || principal.roles().isEmpty()) {
            return false;
        }
        Long n = withoutAccessFilter(() -> createUnsecuredQuery(
                "select count(p) from Role r join r.permissions p where lower(r.name) in :roles and p.name = :p", Long.class)
                .setParameter("roles", principal.roles()).setParameter("p", AuditService.ViewAuditPermission).uniqueResult());
        return n != null && n > 0;
    }

    /** Refuses HQL that names a credential property: nobody but system code reads them, not even administrators. */
    private static final java.util.regex.Pattern CredentialProperty = java.util.regex.Pattern.compile(
            "(?<![:\\w])(passwordHash|password|_password|activationToken)(?![\\w])", java.util.regex.Pattern.CASE_INSENSITIVE);

    static void rejectCredentialReferences(String hql) {
        // literals may say anything; identifiers may not name a credential
        String noLiterals = hql.replaceAll("'(?:[^']|'')*'", "''");
        if (CredentialProperty.matcher(noLiterals).find()) {
            throw new SecurityException("credential properties (passwordHash, password, activationToken) cannot be queried");
        }
    }

    /**
     * May the current principal read this object? Always true when security is off. A {@link Content} is judged by
     * its owner.
     */
    public boolean canRead(Object o) {
        if (!securityOn() || o == null) {
            return true;
        }
        if (o instanceof HibernateProxy hp) {
            o = hp.getHibernateLazyInitializer().getImplementation();
        }
        if (o instanceof Content c) {
            return canReadContent(c);
        }
        return getSecurityService().canRead(principal, o);
    }

    public boolean canWrite(Object o) {
        if (!securityOn() || o == null) {
            return true;
        }
        if (o instanceof Content c) {
            return contentWritable(c);
        }
        return getSecurityService().canWrite(principal, o);
    }

    public boolean canDelete(Object o) {
        if (!securityOn() || o == null) {
            return true;
        }
        if (o instanceof Content c) {
            return contentWritable(c);
        }
        return getSecurityService().canDelete(principal, o);
    }

    /**
     * A content that is not stored yet belongs to whoever is creating it; a stored one follows its owner.
     */
    private boolean contentWritable(Content c) {
        if (principal.isAnonymous()) {
            return false;
        }
        return c.getId() == null || canReadContent(c);
    }

    /**
     * May the current principal read this content? It is judged by the object(s) that own it (a rendition by the
     * owner of its original); a content nobody owns is admin-only.
     */
    public boolean canReadContent(Content c) {
        if (!securityOn() || c == null) {
            return true;
        }
        SecurityService svc = getSecurityService();
        if (principal.isAdmin() && !principal.isAnonymous()) {
            return true;
        }
        Content root = c;
        int guard = 0;
        while (root.getParentRendition() != null && guard++ < 16) {
            root = root.getParentRendition();
        }
        List<VersionableObject> owners = root.getId() == null ? List.of() : ownersOf(root.getId());
        if (owners.isEmpty()) {
            return svc.canRead(principal, c, null);
        }
        for (VersionableObject owner : owners) {
            if (svc.canRead(principal, c, owner)) {
                return true;
            }
        }
        return false;
    }

    private void auditContentRead(Content c) {
        try {
            Content root = c;
            int guard = 0;
            while (root.getParentRendition() != null && guard++ < 16) {
                root = root.getParentRendition();
            }
            List<VersionableObject> owners = root.getId() == null ? List.of() : withoutAccessFilter(() -> ownersOf(c.getId() != null ? c.getId() : -1L));
            AuditService.recordRead(this, owners.isEmpty() ? null : owners.get(0),
                    java.util.Map.of("content", String.valueOf(c.getGuid()), "name", String.valueOf(c.getOriginalFileName())));
        } catch (RuntimeException e) {
            Log.dmssession.error("could not audit a content read: %s", e.getMessage());
        }
    }

    private List<VersionableObject> ownersOf(Long contentId) {
        ensureSession();
        return m_session.createQuery("select vo from VersionableObject vo join vo.contents c where c.id = :id",
                VersionableObject.class).setParameter("id", contentId).list();
    }

    /**
     * Open the bytes of a content for reading, after the access check. Use this instead of
     * {@code Content.getContent()} wherever the caller is not the DMS itself.
     *
     * @throws AccessDeniedException if security is on and the principal may not read the content
     */
    public InputStream openContent(Content c) throws java.io.IOException, com.hitorro.util.io.StoreException {
        if (!canReadContent(c)) {
            throw new AccessDeniedException("content not readable");
        }
        auditContentRead(c);
        return c.getContent();
    }

    /**
     * Returns the object if the principal may read it, else null.
     */
    public <T> T readable(T o) {
        return canRead(o) ? o : null;
    }

    private void checkWrite(Object o) {
        if (!canWrite(o)) {
            throw new AccessDeniedException("write not permitted");
        }
        checkLock(o);
    }

    private void checkDelete(Object o) {
        if (!canDelete(o)) {
            throw new AccessDeniedException("delete not permitted");
        }
        checkLock(o);
        Object t = unproxy(o);
        if (securityOn() && t instanceof VersionableObject vo && vo.getParentVersion() == null
                && !getSecurityService().hasPermit(principal, vo, ExtendedPermit.DELETE_OBJECT)) {
            throw new AccessDeniedException("deleting the whole object needs the delete-object permit");
        }
    }

    /** The check-out lock rule: while a version is checked out only its lock owner changes or deletes it. */
    private void checkLock(Object o) {
        Object t = unproxy(o);
        if (t instanceof VersionableObject vo && vo.getId() != null) {
            String owner = withoutAccessFilter(() -> m_session.createQuery(
                    "select v.lockOwner from VersionableObject v where v.id = :id", String.class)
                    .setParameter("id", vo.getId()).setHibernateFlushMode(org.hibernate.FlushMode.MANUAL).uniqueResult());
            LockGuard.check(principal, vo.getGuid(), owner);
        }
    }

    public String getUser() {
        return userName;
    }

    public String getName() {
        return m_name;
    }

    public void setName(String name) {
        m_name = name;
    }

    public String toString() {
        return m_name;
    }

    /**
     * Verify if the object is part of the session.
     *
     * @param o
     * @return
     */
    public boolean isObjectPartOfSession(Object o) {
        this.ensureSession();
        return m_session.contains(o);
    }

    public String dumpStats() {
        StringBuilder b = new StringBuilder();
        if (m_session != null) {
            // EntityMode
            //m_session.
            //TODO UPDATE`
            //Console.bprintln(b, "CacheMode: %s, EntityMode: %s", m_session.getCacheMode(), m_session.getEntityMode());
            Console.bprintln(b, "CacheMode: %s", m_session.getCacheMode());

        }

        return b.toString();
    }

    public void enableCache(boolean enableCache) {
        m_enableCache = enableCache;
        if (!m_enableCache) {
            this.clearCaches();
        }

    }

    public void setThreadInfo(boolean recordStack) {
        Thread t = Thread.currentThread();
        m_threadName = t.getName();
        ThreadGroup tg = t.getThreadGroup();
        createTime = System.currentTimeMillis();
        m_groupName = tg.getName();
        if (recordStack) {
            m_throwable = new Throwable();
        }
    }

    private void initDBKey(String key)
            throws SessionException {
        m_key = key;
        Object o = ServiceContext.getSC().getInitializedModule(HibernateService.class);
        if (o != null) {
            if (o instanceof HibernateService) {
                HibernateService hs = (HibernateService) o;
                try {
                    if (!hs.ensureSessionFactory(key)) {
                        throw new SessionException(Fmt.S("Unable to create factory for %s", key));
                    }
                } catch (PropaccessError propaccessError) {
                    new SessionException(Fmt.S("Unable to retrieve HibernateService %s %e", propaccessError, propaccessError));
                }
                return;
            }
        }
        throw new SessionException(Fmt.S("Unable to retrieve HibernateService"));
    }

    public void fetch(Object o) {
        ensureSession();
        m_session.refresh(o);
    }

    public void persist(Object o) {
        Log.dmssession.debug("Persisting (session: %s) )%s", currentSessionId, o);
        ensureSession();
        if (o instanceof com.hitorro.util.typesystem.BaseType) {
            com.hitorro.util.typesystem.BaseType bt = (com.hitorro.util.typesystem.BaseType) o;
            if (bt.getStale()) {
                Log.dmssession.error("Object %s is stale and being added to the cache, this should not happen!", bt.getGuid());
                return;
            }
        }
        //TypeManager.executeTrigger(OnTrigger.TriggerType.BeforeSave, o, true);
        if (o instanceof VersionableObject) {
            // fill in any VO related stuff
            VersionableObject vo = (VersionableObject) o;
            vo.setRealm(this.realm);
            vo.setEffectiveUser(this.getEffectiveUser());
            vo.setCreator(this.getUser());
        }
        if (securityOn() && o instanceof VersionableObject && principal.isAnonymous()) {
            throw new AccessDeniedException("write not permitted");
        }
        addToCache(o);
        if (o instanceof VersionableObject vo) {
            persistVersionable(vo);
        } else {
            m_session.persist(o);
        }
        invalidateStoreCache(o);
    }

    /**
     * HITORRO-84: a written Store makes the JVM-wide store registry stale. Reset it now (sessions without a
     * transaction never commit) and again after commit, so a reader that reloaded between the flush and the commit
     * cannot leave pre-commit state cached. A rollback drops the after-commit reset.
     */
    private void invalidateStoreCache(Object o) {
        if (o instanceof com.hitorro.base.objects.Store) {
            com.hitorro.basedms.StoreUtil.reset();
            afterCommit(com.hitorro.basedms.StoreUtil::reset);
        }
    }

    /**
     * A new object or version: it gets an ACL and an owner (inherited, see AclService), then the version tree
     * bookkeeping: CURRENT, and the create / new-version audit event.
     */
    private void persistVersionable(VersionableObject vo) {
        // no auto flush: the caller may still be linking the version tree, and a flush now would see half of it
        FlushMode previousMode = m_session.getHibernateFlushMode();
        m_session.setHibernateFlushMode(FlushMode.MANUAL);
        try {
            boolean newVersion = vo.getParentVersion() != null;
            VersionableObject parent = vo.getParentVersion();
            if (newVersion && securityOn() && !principal.isSystem()) {
                requireLevel(parent, AclLevel.VERSION);   // a new version needs VERSION on the version it continues
            }
            boolean continuesLine = newVersion && parent.getNextVersion() != null
                    && com.hitorro.basedms.VersionTree.same(parent.getNextVersion(), vo);
            Supplier<Boolean> wasCurrent = () -> LabelService.wasCurrentBeforeContinuation(this, parent);
            boolean parentWasCurrent = continuesLine && withoutAccessFilter(wasCurrent);
            withoutAccessFilter(() -> {
                if (vo.getAcl() == null) {
                    // with security off the system default is not applied: such objects stay "legacy" (realm rule), so
                    // turning security on later does not hide them. A folder's or type's ACL is applied in any case.
                    vo.setAcl(AclService.inheritFor(this, vo, securityOn()));
                }
                if (vo.getOwner() == null && !(vo instanceof User)) {
                    vo.setOwner(AclService.userNamed(this, getUser()));
                }
            });
            m_session.persist(vo);
            if (!(vo instanceof User)) {
                searchDirty(vo.getGuid());
                if (newVersion) {
                    searchDirty(parent.getGuid());   // no longer the head
                }
            }
            if (!versionListeners.isEmpty() && !(vo instanceof User)) {
                String persistedGuid = vo.getGuid();
                afterCommit(() -> versionListeners.forEach(l -> l.versionPersisted(this, persistedGuid, newVersion)));
            }
            if (vo instanceof User u && u.getOwner() == null) {
                u.setOwner(u);   // a user owns itself
                authorizedOwnership.add(u);
            }
            withoutAccessFilter(() -> {
                if (!newVersion || parentWasCurrent || vo.isTakeCurrentOnPersist()) {
                    LabelService.setCurrentInternal(this, vo);
                }
                if (quietAudit == 0) {
                    AuditService.record(this, newVersion ? AuditEvent.NewVersion : AuditEvent.Create, vo,
                            newVersion ? java.util.Map.of("from", String.valueOf(parent.getVersionLabel())) : null);
                }
                if (newVersion) {
                    // the structure of the version it continues: older versions keep theirs
                    com.hitorro.basedms.containment.ContainmentService.copyRows(this, parent, vo);
                }
                if (vo.getLifecycle() != null && vo.getLifecycleState() == null) {
                    com.hitorro.basedms.lifecycle.LifecycleService.enterInitialState(this, vo);
                }
            });
        } finally {
            m_session.setHibernateFlushMode(previousMode);
        }
    }

    public void update(Object o) {
        Log.dmssession.debug("Updating (session: %s) %s", currentSessionId, o);
        ensureSession();
        checkWrite(o);
        if (!m_session.contains(o) && isTransient(o)) {
            // Session.update() refused transient instances too
            throw new TransientObjectException("update() called on a transient instance: " + o);
        }
        mergeIntoSession(o);
        invalidateStoreCache(o);
        if (o instanceof VersionableObject vo) {
            searchDirty(vo.getGuid());
        }
    }

    public void flush() {
        ensureSession();
        inspectChanges(null);
        m_session.flush();
        syncMergedOriginals();
        m_session.clear();
        m_mergedOriginals.clear();
    }

    public void saveOrUpdate(Object o) {
        Log.dmssession.debug("Save Or Update (session: %s) %s", currentSessionId, o);
        checkWrite(o);
        addToCache(o);
        saveOrUpdateAux(o);
        invalidateStoreCache(o);
        if (o instanceof VersionableObject vo) {
            searchDirty(vo.getGuid());
        }
    }

    /**
     * An HQL query that honours the session's security. With security off it is the plain Hibernate query. With it
     * on, the principal's read predicate is added to the root entity (entities without a realm get none), its
     * parameter is bound, and the returned query drops any row that holds an object the principal may not read, so
     * {@code createQuery(...).list()} cannot return what the principal cannot read. HQL that cannot be rewritten
     * safely (union, an un-aliased root next to a join, unbalanced text) is refused with a {@link SecurityException}.
     * Internal code that must see everything uses {@link #createUnsecuredQuery(String)}.
     */
    public Query createQuery(String query) {
        ensureSession();
        return secured(query, null);
    }

    /** A query with an explicit result type (Hibernate 7 requires one for a select-less query with joins). Secured like {@link #createQuery(String)}. */
    public <T> Query<T> createQuery(String query, Class<T> resultType) {
        ensureSession();
        return secured(query, resultType);
    }

    /**
     * The raw Hibernate query: no realm predicate, no result filtering. Internal use only, for code that has to see
     * every row (schema checks, system maintenance). Calls outside the allow-list in {@code QueryPathGuardTest} fail
     * the build.
     */
    public Query createUnsecuredQuery(String query) {
        ensureSession();
        rejectAuditChanges(query);
        return SecuredQuery.unfiltered(m_session.createQuery(query), this::runUnfiltered);
    }

    /** Typed form of {@link #createUnsecuredQuery(String)}. */
    public <T> Query<T> createUnsecuredQuery(String query, Class<T> resultType) {
        ensureSession();
        rejectAuditChanges(query);
        return SecuredQuery.unfiltered(m_session.createQuery(query, resultType), this::runUnfiltered);
    }

    private <T> Query<T> secured(String hql, Class<T> type) {
        rejectAuditChanges(hql);
        if (!securityOn()) {
            return type == null ? m_session.createQuery(hql) : m_session.createQuery(hql, type);
        }
        if (!principal.isSystem()) {
            rejectCredentialReferences(hql);
        }
        // the dmsAccess Hibernate filter (enabled on this session) hides the rows the principal may not see, in the
        // query, its subqueries and joins; the wrapper below judges what comes out as a second layer
        Query<T> q = type == null ? m_session.createQuery(hql) : m_session.createQuery(hql, type);
        if (principal.isSystem() || (principal.isAdmin() && !principal.isAnonymous())) {
            return q;
        }
        return SecuredQuery.wrap(q, this::canRead);
    }

    private static final java.util.regex.Pattern AuditMutation = java.util.regex.Pattern.compile(
            "^\\s*(update|delete)\\b.*\\bAuditEvent\\b", java.util.regex.Pattern.CASE_INSENSITIVE | java.util.regex.Pattern.DOTALL);

    /** The audit trail is append-only: no HQL update or delete of it, from anyone. */
    static void rejectAuditChanges(String hql) {
        if (AuditMutation.matcher(hql).find()) {
            throw new SecurityException("audit events are append-only");
        }
    }

    public AbstractIterator getIteratorFromQuery(HibernateQueryResultObjectAdapter adapter, String query, Object... vals) {
        Query q = getQuery(query, vals);
        if (q == null) {
            return null;
        }
        return getIteratorFromQuery(adapter, q);
    }

    /**
     * iterate through a collection of results, that are not persisted objects, converting them into a single object
     * using the HibernateQueryResultObjectAdapter interface to perform the mapping.
     *
     * @param query
     * @param adapter
     * @return
     */
    public AbstractIterator getIteratorFromQuery(HibernateQueryResultObjectAdapter adapter, Query query) {
        return new HibernateQueryIteratorMapper(adapter, query);
    }

    /**
     * Raw JDBC. System sessions only ({@link DMSSessionFactory#getSystemSession()}): it bypasses every access check.
     *
     * @throws SecurityException for any other session, whatever its security model
     */
    public void doJdbcWork(Function<Connection, Object> work) {
        requireSystem("doJdbcWork");
        ensureSession();   // a fresh DMSSession has no Hibernate session yet (JDBCUtils uses one)
        m_session.doWork(connection -> {
            work.apply(connection);
        });
    }

    /**
     * Native SQL. System sessions only, for the same reason as {@link #doJdbcWork(Function)}.
     *
     * @throws SecurityException for any other session, whatever its security model
     */
    public NativeQuery createSQLQuery(String query) {
        requireSystem("createSQLQuery");
        ensureSession();
        return m_session.createNativeQuery(query);
    }

    public Iterator getIteratorFromQuery(String query) {
        return getIteratorFromQueryArgs(query, (Object) null);
    }

    /**
     * Run a query with parameters.
     *
     * @param query The query string, with ? parameters (jdbc style)
     * @param vals  Values to be placed in the parameters, in order.
     * @return An iterator containing the query results, null if there is a problem
     */
    public Iterator getIteratorFromQueryArgs(String query, Object... vals) {
        Query q = getQuery(query, vals);
        if (q != null) {
            return readFiltered(q.stream().iterator());
        }
        return null;
    }

    /**
     * With security on, drop the rows the principal may not read. A row is dropped if it is, or contains, an object
     * or content that is denied. This is the second layer behind the predicates the service puts in the queries we
     * build: it also covers HQL written by callers.
     */
    private Iterator readFiltered(Iterator source) {
        if (!securityOn() || source == null) {
            return source;
        }
        return new Iterator() {
            private Object nextRow;
            private boolean ready;

            public boolean hasNext() {
                while (!ready && source.hasNext()) {
                    Object row = source.next();
                    if (rowReadable(row)) {
                        nextRow = row;
                        ready = true;
                    }
                }
                return ready;
            }

            public Object next() {
                if (!hasNext()) {
                    throw new NoSuchElementException();
                }
                ready = false;
                return nextRow;
            }
        };
    }

    private boolean rowReadable(Object row) {
        if (row instanceof Object[] cols) {
            for (Object c : cols) {
                if (!canRead(c)) {
                    return false;
                }
            }
            return true;
        }
        return canRead(row);
    }

    public Query getQuery(String query, Object... vals) {
        Query q = createQuery(query);
        if (q != null) {
            if (vals != null && (vals.length >= 1 && vals[0] != null)) {
                int indx = 0;
                for (Object obj : vals) {
                    char c = (char) ((int) 'a' + indx++);
                    q.setParameter(String.valueOf(c), obj);
                }
            }
            // createQuery already added and bound the principal's read filter
            return q;
        }
        return null;
    }

    /**
     * Fetch objects with an HQL query.
     *
     * @param clazz       The class to be queried
     * @param query       a constraint (query without the classname).  May have :a, :b ... parameters.
     * @param list        Resulting objects are placed in this listFiles.
     * @param paramValues values, in order, to be placed in parameters
     * @deprecated the constraint is concatenated into the query text; use {@link #findAll(Class, String, Map)} with
     * named parameters, which also rejects literals in the constraint
     */
    @Deprecated(since = "4.2.0")
    public void getObjects(Class clazz, String query, List list, Object... paramValues) {
        getObjects(Fmt.S("from %s %s", clazz.getCanonicalName(), query), list, paramValues);
    }

    /**
     * Fetch objects with an HQL query.
     *
     * @param clazz The class to be queried
     * @param query a constraint (query without the classname).  No parameters allowed.
     * @param list  Resulting objects are placed in this listFiles.
     * @deprecated see {@link #findAll(Class, String, Map)}
     */
    @Deprecated(since = "4.2.0")
    public void getObjects(Class clazz, String query, List list) {
        getObjects(Fmt.S("from %s %s", clazz.getCanonicalName(), query), list, (Object) null);
    }

    /**
     * Fetch objects with an HQL query.
     *
     * @param query The full HQL query (including classname) to use.  No parameters allowed.
     * @param list  Resulting objects are placed in this listFiles.
     */
    public void getObjects(String query, List list) {
        getObjects(query, list, (Object) null);
    }

    /**
     * Fetch objects with an HQL query.
     *
     * @param query       The full HQL query (including classname) to use.  May have JDBC-style ? parameters.
     * @param list        Resulting objects are placed in this listFiles.
     * @param paramValues values, in order, to be placed in parameters
     */
    public void getObjects(String query, List list, Object... paramValues) {
        ensureSession();
        Iterator iter = getIteratorFromQueryArgs(query, paramValues);
        while (iter.hasNext()) {
            list.add(iter.next());
        }
    }

    /**
     * Fetch a single object with an HQL query.
     *
     * @param clazz       The class to be queried
     * @param query       a constraint (query without the classname).  May have JDBC-style ? parameters.
     * @param paramValues values, in order, to be placed in parameters
     * @return the found object or null if none, or more than one, object is found
     * @deprecated see {@link #findOne(Class, String, Map)}
     */
    @Deprecated(since = "4.2.0")
    public Object getObject(Class clazz, String query, Object... paramValues) {
        return getObjectElipses(Fmt.S("from %s %s", clazz.getCanonicalName(), query), paramValues);
    }

    /**
     * Fetch a single object with an HQL query.
     *
     * @param query       The full HQL query (including classname) to use.  May have JDBC-style ? parameters.
     * @param paramValues values, in order, to be placed in parameters
     * @return the found object or null if none, or more than one, object is found
     */
    public Object getObjectElipses(String query, Object... paramValues) {
        return getObject(query, false, false, paramValues);
    }

    public Object getObject(String query, boolean allowDupes, boolean warn, Object... paramValues) {
        ensureSession();
        Object result = null;
        Iterator iter = getIteratorFromQueryArgs(query, paramValues);
        if (iter.hasNext()) {
            // we want one result...
            result = iter.next();

            if (iter.hasNext()) {
                if (warn) {
                    Log.util.error("Duplicate row for query %s", query);
                }
                if (!allowDupes) {
                    // ... but not more
                    result = null;
                }
            }
        }

        return result;
    }

    public void deleteObjectIfExists(String guid) {
        com.hitorro.util.typesystem.HTSerializable pts = getObjectFromGuid(guid);
        if (pts != null) {
            delete(pts);
        }
    }

    public void delete(Object o) {
        ensureSession();
        checkDelete(o);
        Object target = o;
        if (!m_session.contains(o) && !isTransient(o)) {
            // Session.delete() accepted detached instances; remove() needs a managed one
            target = managedInstanceFor(o);
        }
        if (target instanceof VersionableObject vo) {
            // other versions may still point at this one (canonical/next/parent/branch)
            var report = vo.unlinkFromVersionTreeReport(this);
            Map<String, Object> details = new LinkedHashMap<>();
            if (!report.droppedLabels().isEmpty()) {
                details.put("droppedLabels", report.droppedLabels());
            }
            if (report.newCurrent() != null) {
                details.put("currentMovedTo", report.newCurrent().getVersionLabel());
            }
            AuditService.record(this, AuditEvent.Delete, vo, details);
            searchDirty(vo.getGuid());
            for (VersionableObject changed : report.changed()) {
                searchDirty(changed.getGuid());   // a version that became the head, labels that moved
            }
        }
        List<Content> fileOwners = new ArrayList<>();
        if (target instanceof VersionableObject vo) {
            fileOwners.addAll(contentsOnlyThisVersionUses(vo));
        } else if (target instanceof Content c) {
            collectWithRenditions(c, fileOwners);
        }
        m_session.remove(target);
        for (Content c : fileOwners) {
            if (target instanceof VersionableObject) {
                m_session.remove(c);   // no other version uses it; its renditions go with it (cascade)
            }
        }
        if (!fileOwners.isEmpty()) {
            // HITORRO-106: the files go once this transaction has committed; the queue rows commit or roll back with it
            List<Content> withRenditions = new ArrayList<>();
            for (Content c : fileOwners) {
                collectWithRenditions(c, withRenditions);
            }
            com.hitorro.basedms.files.FileReaper.enqueue(this, withRenditions);
            if (!reapQueued) {
                reapQueued = true;
                com.hitorro.basedms.files.FileReaper.reapAfterCommit(this);
            }
        }
        markForRemoval(o);
        invalidateStoreCache(o);
        invalidateStoreCache(target);
    }

    /** True once the post-commit file reap is registered for the current transaction. */
    private boolean reapQueued = false;

    private static void collectWithRenditions(Content c, List<Content> out) {
        if (out.contains(c)) {
            return;
        }
        out.add(c);
        for (Content r : c.getRenditions()) {
            collectWithRenditions(r, out);
        }
    }

    /**
     * HITORRO-106: the primary contents of a version that no other version's join row points at. A content is shared by
     * versions made from one another (and by copies), and is only removed with its last user.
     */
    private List<Content> contentsOnlyThisVersionUses(VersionableObject vo) {
        List<Content> only = new ArrayList<>();
        if (vo.getId() == null) {
            return only;
        }
        for (Content c : new ArrayList<>(vo.getContents())) {
            if (c.getId() == null || c.getParentRendition() != null) {
                continue;
            }
            Number others = (Number) m_session.createNativeQuery(
                            "select count(*) from versionableobject_contents where content_id = :c and system_id <> :v")
                    .setParameter("c", c.getId()).setParameter("v", vo.getId()).getSingleResult();
            if (others.longValue() == 0) {
                only.add(c);
            }
        }
        return only;
    }

    /**
     * Get an object from its hash.
     *
     * @param linkHash
     * @param ensureNotProxy
     * @return
     */
    public com.hitorro.util.typesystem.HTSerializable getObjectFromHash(long linkHash, boolean ensureNotProxy) {
        ensureSession();

        com.hitorro.util.typesystem.HTSerializable pts = (com.hitorro.util.typesystem.HTSerializable) getObject(
                SOByIdentityHash, true, true, linkHash);
        if (ensureNotProxy) {
            if (pts != null) {
                return getNonProxyObject(pts);
            }
        }
        return pts;
    }

    public String getObjectGuidFromHash(long linkHash, boolean ensureNotProxy) {
        ensureSession();

        return (String) getObject(SOByIdentityHashGuid, true, true, linkHash);
    }

    /**
     * @param guid
     * @return
     */
    public com.hitorro.util.typesystem.HTSerializable getObjectFromGuid(String guid) {
        ensureSession();
        if (guid == null) {
            return null;
        }
        com.hitorro.util.typesystem.HTSerializable pts;
        if (this.m_enableCache) {
            pts = m_attatchedCache.get(guid);
            if (pts != null) {
                // a cache hit skips GuidAccessor, so it needs the same check
                return readable(pts);
            }
            pts = m_unattatchedCache.get(guid);
            if (pts != null) {
                if (!canRead(pts)) {
                    return null;
                }
                // re-attach
                Log.dmssession.debug("getting object guid (session: %s) %s and adding to cache %s", currentSessionId, guid, pts);

                saveOrUpdateAux(pts);
                m_attatchedCache.put(guid, (com.hitorro.util.typesystem.BaseType) pts);
                m_unattatchedCache.remove(guid);
                return pts;
            }
        }
        /**
         * not enabled or not in cache!
         *
         * Note that because we have an interceptor in the cached case, we catch the onLoad and therefor put
         * to the cache.  No need to put to the cache here.
         *
         */
        return getHTSerializableFromGUID(guid);
    }

    private void resetVersionStamps() {
        if (this.m_enableCache) {
            Collection<com.hitorro.util.typesystem.BaseType> col = m_unattatchedCache.values();
            for (com.hitorro.util.typesystem.BaseType bt : col) {
                if (bt instanceof com.hitorro.util.typesystem.VersionBaseType) {
                    com.hitorro.util.typesystem.VersionBaseType vbt = (com.hitorro.util.typesystem.VersionBaseType) bt;
                    vbt.recoverSnapshotVersionStamp();
                    vbt.resetMarkedFlushed();
                }
            }
        }
    }

    public void dumpObjects(String description) {
        Console.println(description);
        dumpObjects(m_attatchedCache.values(), "attatched");
        dumpObjects(this.m_unattatchedCache.values(), "unattatched");
    }

    private void dumpObjects(Collection<com.hitorro.util.typesystem.BaseType> col, String attatchedState) {
        for (com.hitorro.util.typesystem.BaseType bt : col) {
            Console.println(formatBT(bt, attatchedState));
        }
    }

    private String formatBT(com.hitorro.util.typesystem.BaseType bt, String attatchedState) {
        return Fmt.S("S:%s, G:%s, C:%s, O:%s", attatchedState, bt.getGuid(), bt.getCommitCount(), bt.getStale());
    }

    private void snapshotVersionStampsPostCommit() {
        // should be an extra condition that the object was being ed
        if (this.m_enableCache) {
            Collection<com.hitorro.util.typesystem.BaseType> col = this.m_attatchedCache.values();
            for (com.hitorro.util.typesystem.BaseType bt : col) {
                if (bt instanceof com.hitorro.util.typesystem.VersionBaseType) {
                    com.hitorro.util.typesystem.VersionBaseType vbt = (com.hitorro.util.typesystem.VersionBaseType) bt;
                    if (vbt.isMarkedFlushed()) {
                        vbt.incrementCommitCount();
                        // only snapshot the version stamp IF we believe it was flushed to the db
                        vbt.snapshotVersionStamp();
                        vbt.resetMarkedFlushed();
                    }
                }
            }
        }
    }

    public Object refresh(Object o) {
        ensureSession();
        try {
            m_session.refresh(o);
            return o;
        } catch (UnresolvableObjectException e) {
            Log.dmssession.warn("Unable to fetch object, it no longer exists, %s", e);
            return null;
        }

    }

    public Document retrieveObjectById(Class c, Long id) {
        ensureSession();
        return readable((Document) m_session.get(c, id));
    }

    public Document retrieveDocumentById(Long id) {
        return retrieveObjectById(Document.class, id);
    }

    public Content retrieveContentById(Long id) {
        ensureSession();
        return readable(m_session.get(Content.class, id));
    }

    /**
     * retrieve a single object from the target class table with the optional constraint.
     *
     * @param cls        class to query
     * @param constraint extension to the from cls
     * @return deserialized object matching criteria
     * @deprecated see {@link #findFirst(Class, String, Map)}
     */
    @Deprecated(since = "4.2.0")
    public Object getSingleObject(Class cls, String constraint) {
        return getSingleObject(cls, constraint, (Object[]) null);
    }

    /**
     * Like {@link #getSingleObject(Class, String)} with bound parameters (:a, :b, ... in order). The constraint must
     * be a constant: values go in the parameters, never into the text.
     *
     * @deprecated see {@link #findFirst(Class, String, Map)}
     */
    @Deprecated(since = "4.2.0")
    public Object getSingleObject(Class cls, String constraint, Object... paramValues) {
        ensureSession();
        Iterator i = getIteratorFromQueryArgs(Fmt.S("from %s %s", cls.getCanonicalName(), constraint), paramValues);
        if (i != null && i.hasNext()) {
            return i.next();
        }
        return null;
    }

    public Object getSingleObjectById(Class cls, Serializable ser) {
        ensureSession();
        return readable(m_session.get(cls, ser));
    }

    private static final java.util.regex.Pattern NamedParameter = java.util.regex.Pattern.compile(":([A-Za-z_][A-Za-z0-9_]*)");
    private static final java.util.regex.Pattern ForbiddenInConstraint = java.util.regex.Pattern.compile("['\"`;\\\\]|--|/\\*|//");

    /**
     * Named parameters from name/value pairs: {@code params("a", x, "b", y)}. Unlike {@code Map.of} a value may be null.
     */
    public static Map<String, Object> params(Object... nameValuePairs) {
        if (nameValuePairs.length % 2 != 0) {
            throw new IllegalArgumentException("name/value pairs expected");
        }
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < nameValuePairs.length; i += 2) {
            m.put((String) nameValuePairs[i], nameValuePairs[i + 1]);
        }
        return m;
    }

    /** The parameters the older API bound by position: values[0] is :a, values[1] is :b and so on. */
    public static Map<String, Object> positional(Object... values) {
        Map<String, Object> m = new LinkedHashMap<>();
        if (values != null && !(values.length == 1 && values[0] == null)) {
            for (int i = 0; i < values.length; i++) {
                m.put(String.valueOf((char) ('a' + i)), values[i]);
            }
        }
        return m;
    }

    /**
     * Build "from Entity constraint" for {@link #findAll}: the constraint must be constant text (where/order by
     * clauses with :name parameters). A literal, quote, semicolon, comment or backslash is refused, as is a :name with
     * no value or a value with no :name, so values only ever reach the query as bound parameters.
     */
    private static String constrainedFrom(Class<?> clazz, String constraint, Map<String, ?> params) {
        String c = constraint == null ? "" : constraint;
        if (ForbiddenInConstraint.matcher(c).find()) {
            throw new IllegalArgumentException("a constraint takes named parameters, not literals or comments: " + c);
        }
        Set<String> used = new HashSet<>();
        java.util.regex.Matcher m = NamedParameter.matcher(c);
        while (m.find()) {
            used.add(m.group(1));
        }
        Set<String> given = params == null ? Set.of() : params.keySet();
        if (!given.containsAll(used)) {
            throw new IllegalArgumentException("no value for parameter(s) " + used.stream().filter(u -> !given.contains(u)).toList() + " in: " + c);
        }
        if (!used.containsAll(given)) {
            throw new IllegalArgumentException("parameter(s) not used by the constraint: " + given.stream().filter(u -> !used.contains(u)).toList() + " in: " + c);
        }
        return Fmt.S("from %s %s", clazz.getCanonicalName(), c);
    }

    /**
     * The objects of a class matching a constraint with named parameters, as the session's principal may read them.
     *
     * @param constraint the text after the class name, for example {@code "where name = :n order by id"}; may be empty
     * @param params     values for each :name in the constraint
     */
    public <T> List<T> findAll(Class<T> clazz, String constraint, Map<String, ?> params) {
        ensureSession();
        Query<T> q = createQuery(constrainedFrom(clazz, constraint, params), clazz);
        if (params != null) {
            params.forEach(q::setParameter);
        }
        return q.list();
    }

    /** All the objects of a class the principal may read. */
    public <T> List<T> findAll(Class<T> clazz) {
        return findAll(clazz, "", Map.of());
    }

    /** The one object matching the constraint, or null if there is none or more than one. */
    public <T> T findOne(Class<T> clazz, String constraint, Map<String, ?> params) {
        List<T> l = findAll(clazz, constraint, params);
        return l.size() == 1 ? l.get(0) : null;
    }

    /** The first object matching the constraint, or null if there is none. */
    public <T> T findFirst(Class<T> clazz, String constraint, Map<String, ?> params) {
        List<T> l = findAll(clazz, constraint, params);
        return l.isEmpty() ? null : l.get(0);
    }

    /**
     * Add the principal's visibility condition to an HQL query when security is on (see
     * {@link SecurityService#applyReadFilter}); the query is returned as is when it is off. Create the Query from the
     * result with {@link #getQuery(String, Object...)} or {@link #createQuery(String)} followed by
     * {@link #bindSecurity(Query)}.
     *
     * @deprecated {@link #createQuery(String)} is secured by itself
     */
    @Deprecated(since = "4.2.0")
    public String filtered(String hql, String rootAlias) {
        return hql;   // the dmsAccess Hibernate filter does this now
    }

    /**
     * Set the parameters a {@link #filtered(String, String)} query needs. No-op when security is off.
     *
     * @deprecated {@link #createQuery(String)} binds them itself
     */
    @Deprecated(since = "4.2.0")
    public void bindSecurity(Query q) {
        // nothing to bind: the dmsAccess Hibernate filter does this now
    }

    private static final java.util.regex.Pattern EntityName = java.util.regex.Pattern.compile("[A-Za-z_][A-Za-z0-9_.]*");

    public long getTableRowCount(String table) {
        ensureSession();
        if (table == null || !EntityName.matcher(table).matches()) {
            throw new IllegalArgumentException("not an entity name: " + table);
        }
        return (Long) (m_session.createQuery(Fmt.S("select count(*) from %s", table)).stream().iterator().next());
    }

    public void rollback() {
        afterCommit.clear();
        reapQueued = false;
        searchDirty.clear();
        searchDirtySubtrees.clear();
        authorizedOwnership.clear();
        updateAudited.clear();
        //TODO UPDATE
        //if (m_transaction != null && m_session != null && m_session.isConnected() && m_transaction.isActive())

        if (m_transaction != null && m_session != null && m_session.isConnected()) {
            m_transaction.rollback();
            m_transaction = null;
        }
        if (m_session != null) {
            m_session.clear();
        }
        m_mergedOriginals.clear();
    }

    public void commitList(List list) {
        ensureSession();
        for (Object o : list) {
            this.persist(o);
        }
        this.commit();
    }

    public void commit() {
        if (m_transaction != null) {
            inspectChanges(null);
            if (this.m_enableCache) {
                //Console.println("Commit: %s", m_name);
            }
            m_transaction.commit();
            syncMergedOriginals();
            // we should probably only do the objects that got really commited
            snapshotVersionStampsPostCommit();
            m_transaction = null;
            applyRemoveListPostCommit();
            runAfterCommit();
        }
    }

    /**
     * Disconnect the hibernate session
     */
    public void disconnectSession() {
        if (m_session != null) {
            if (this.m_enableCache) {
                //  Console.println("disconnect: %s", m_name);
            }
            Log.dmssession.debug("disconnectingSession %s", this.m_name);

            if (m_transaction != null) {
                m_transaction.rollback();
            }
            if (m_session.isConnected()) {
                m_session.close();
            }
            m_session = null;
            m_transaction = null;
            m_closed = true;
            m_mergedOriginals.clear();
        }
        moveAttatchedToUnattatched();
    }

    public void rollbackAndClose() {
        if (this.m_enableCache) {
            //  Console.println("rollback and close: %s", m_name);
        }
        rollback();
        close();
    }

    /**
     * We have completely finished with this session. XXX TODO Should not be public
     */
    public void close() {
        disconnectSession();
        m_attatchedCache.clear();
        m_unattatchedCache.clear();
    }

    /**
     * Clear the object caches for this session.
     */
    public void clearCaches() {
        if (m_enableCache) {
            m_attatchedCache.clear();
            m_unattatchedCache.clear();
        }
    }


    private void ensureSession() {

        if (m_session == null || !m_session.isConnected()) {
            if (m_session != null && !m_session.isConnected()) {
                Log.dmssession.error("DMSSession.ensureSession session was not null but session disconnected %s");
            }
            if (m_closed == true) {
                ((DMSSessionFactory) DMSSessionFactory.getFactory()).reRegisterAttatchSession(this);
                m_closed = false;
            }
            resetVersionStamps();
            if (m_key != null) {
                if (this.m_enableCache) {
                    // we need an interceptor to catch
                    m_session = HibernateUtil.getNonThreadBasedSession(m_key, this.m_interceptor);

                } else {
                    m_session = HibernateUtil.getNonThreadBasedSession(m_key);
                }
            } else {
                if (this.m_enableCache) {
                    // we need an interceptor to catch
                    m_session = HibernateUtil.getNonThreadBasedSession(this.m_interceptor);
                } else {
                    m_session = HibernateUtil.getNonThreadBasedSession();
                }
            }
            // TODO Switch off cache??
            m_session.setCacheMode(CacheMode.IGNORE);
            applyAccessFilter();
            CacheMode cm = m_session.getCacheMode();
            // ensure that the transaction is null before we go any further!
            if (m_transaction != null) {
                Log.hibernate.error("Transaction != when session was null...NULLING OUT");
                m_transaction = null;
            }
        }

        //TODO UPDATE
        //if (m_transaction == null || !m_transaction.isActive())
        if (m_transaction == null) {
            //EntityMode em = m_session.getEntityMode();
            FlushModeType fm = m_session.getFlushMode();
            //m_session.setFlushMode(FlushMode.COMMIT);
            m_transaction = m_session.beginTransaction();

        }
    }

    protected void addToCache(Object o) {
        if (m_enableCache) {
            if (o instanceof com.hitorro.util.typesystem.BaseType) {
                com.hitorro.util.typesystem.BaseType bt = (com.hitorro.util.typesystem.BaseType) o;
                String guid = ((com.hitorro.util.typesystem.BaseType) o).getGuid();
                applySessionToBaseType(bt);
                this.addToCache(guid, (com.hitorro.util.typesystem.BaseType) o);
            }
        }
    }

    protected void markForRemoval(Object o) {
        if (m_enableCache) {
            if (o instanceof com.hitorro.util.typesystem.BaseType) {

                String guid = ((com.hitorro.util.typesystem.BaseType) o).getGuid();
                objectsToDeleteFromAttatched.add(guid);
            }
        }
    }

    protected void applyRemoveListPostCommit() {
        if (objectsToDeleteFromAttatched.size() > 0) {
            for (String guid : objectsToDeleteFromAttatched) {
                this.m_attatchedCache.remove(guid);
            }
        }
        objectsToDeleteFromAttatched.clear();
    }


    protected void applySessionToBaseType(com.hitorro.util.typesystem.BaseType bt) {
        if (!bt.setSession(this)) {
            Log.dmssession.error("Attempted to set a different session on a persisted object %s", bt.getGuid());
        }
    }

    public void addToCache(String guid, com.hitorro.util.typesystem.BaseType pts) {
        if (pts.getStale()) {
            Log.dmssession.error("Object %s is stale and being added to the cache, this should not happen!", guid);
            return;
        }

        if (m_enableCache) {
            com.hitorro.util.typesystem.BaseType ptsOld = m_attatchedCache.put(guid, pts);
            if (ptsOld != null) {
                ptsOld.setStale();
            }
            // just in case this is through a query and we are reconstituting
            ptsOld = m_unattatchedCache.remove(guid);
            if (ptsOld != null) {
                ptsOld.setStale();
            }
        }
    }

    protected void removeFromCache(String guid) {
        if (m_enableCache) {
            com.hitorro.util.typesystem.BaseType bt = m_attatchedCache.remove(guid);
            if (bt != null) {
                bt.setStale();
            }
            bt = m_unattatchedCache.remove(guid);
            if (bt != null) {
                bt.setStale();
            }
        }
    }

    protected void moveAttatchedToUnattatched() {
        m_unattatchedCache.putAll(m_attatchedCache);
        m_attatchedCache.clear();
    }

    protected void saveOrUpdateAux(Object o) {
        Log.dmssession.debug("Save Or Update (AUX) (Session: %s) %s", currentSessionId, o);
        ensureSession();
        //TypeManager.executeTrigger(OnTrigger.TriggerType.BeforeSave, o, true);
        /*(BaseType bt = (BaseType)o;
        if (bt instanceof VersionBaseType)
        {
            VersionBaseType vbt = (VersionBaseType) bt;
            int versionStamp = vbt.getVersionStamp();
            if (versionStamp == 0)
            {
                m_session.persist(o);
                return;
            }
        } */
        if (!m_session.contains(o) && isTransient(o)) {
            // was save(): a new object is persisted as this very instance. The removed
            // SAVE_UPDATE listener ran the BeforeSave callbacks; persist also runs BeforePersist.
            HTHibernateOnSaveListener.beforeSave(o);
            m_session.persist(o);
        } else {
            // was update()/no-op: Hibernate 7 cannot re-attach, merge into a managed copy
            mergeIntoSession(o);
        }
    }

    /**
     * Whether Hibernate considers the instance new (no row yet), using the same check the
     * removed saveOrUpdate() used.
     */
    protected boolean isTransient(Object o) {
        SessionImplementor si = m_session.unwrap(SessionImplementor.class);
        return ForeignKeys.isTransient(null, o, null, si);
    }

    /**
     * Merge a managed or detached instance. The MERGE listener (HTHibernateOnSaveListener)
     * runs the BeforeSave callbacks on the caller's instance before its state is copied.
     */
    protected Object mergeIntoSession(Object o) {
        syncMergedOriginals();
        Object managed = m_session.merge(o);
        if (managed != o) {
            m_mergedOriginals.put(managed, o);
        }
        inspectChanges(managed);
        return managed;
    }

    /** The managed instance with the same identity as a detached instance. */
    protected Object managedInstanceFor(Object detached) {
        SessionImplementor si = m_session.unwrap(SessionImplementor.class);
        EntityPersister persister = si.getEntityPersister(null, detached);
        Object id = persister.getIdentifier(detached, si);
        return m_session.getReference(persister.getEntityName(), id);
    }

    /**
     * Copy the version stamp and flushed mark from each managed copy back to the caller's
     * detached instance, as if that instance had been re-attached (pre-Hibernate-7 behaviour).
     */
    protected void syncMergedOriginals() {
        if (m_mergedOriginals.isEmpty()) {
            return;
        }
        for (Map.Entry<Object, Object> e : m_mergedOriginals.entrySet()) {
            if (e.getKey() instanceof com.hitorro.util.typesystem.VersionBaseType managed
                    && e.getValue() instanceof com.hitorro.util.typesystem.VersionBaseType original) {
                original.setVersionStamp(managed.getVersionStamp());
                if (managed.isMarkedFlushed()) {
                    original.markFlushed();
                }
            }
        }
    }

    /**
     * Get an object back by its guid
     *
     * @param guid
     * @return
     */
    public com.hitorro.util.typesystem.HTSerializable getHTSerializableFromGUID(String guid) {
        String shortName[] = StringUtil.splitByToken(guid, ':');
        com.hitorro.util.typesystem.Type type = (com.hitorro.util.typesystem.Type) com.hitorro.util.typesystem.TypeManager.getTypeManager().getTypeByShortName(shortName[0]);

        return getGuidReference(type, guid, shortName[1]);
    }

    public com.hitorro.util.typesystem.HTSerializable getBySoftReference(Class c, String key) {
        com.hitorro.util.typesystem.Type type = com.hitorro.util.typesystem.TypeManager.getTypeManager().getTypeForClass(c);
        if (type == null) {
            return null;
        }
        return getSoftReference(type, key);
    }

    /**
     * Sometimes an object returned may not be the appropriate implementation...for instance the sysobject reference in
     * a sysobject may infact point to a blog.  In that case we may end up using the wrong logic on that object (for
     * instance serialization). https://forum.hibernate.org/viewtopic.php?f=1&t=987738&start=0
     *
     * @param pts
     * @return
     */
    public com.hitorro.util.typesystem.HTSerializable getNonProxyObject(com.hitorro.util.typesystem.HTSerializable pts) {
        if (pts.isPersisted() && pts.hasGuid()) {
            /*String guid = ((GuidBaseType) pts).getGuid();
            String shortName[] = StringUtil.splitByToken(guid, ':');
            Type t = TypeManager.getTypeManager().getTypeByShortName(shortName[0]);
            if (t == null)
            {
                com.hitorro.util.typesystem.Log.typemanager.warn("No Type defined for %s", pts.getClassification().getCanonicalName());
                return pts;
            }
            if (t.isInstanceOf(pts))
            {
                return pts;
            }
            return getGuidReference(t, guid, shortName[1]); */
            if (pts instanceof HibernateProxy) {
                return (com.hitorro.util.typesystem.HTSerializable) ((HibernateProxy) pts).getHibernateLazyInitializer().getImplementation();
            }
        }
        return pts;
    }


    public long getCreateTime() {
        return createTime;
    }

    public Date getCreateDate() {
        return new Date(createTime);
    }

    public String getReadableCreateTime() {
        return Fmt.formatDateTime(createTime);
    }

    public String getThreadName() {
        return m_threadName;
    }

    public String getGroupName() {
        return m_groupName;
    }

    public Throwable getThrowable() {
        return m_throwable;
    }

    private static final Set<String> BookkeepingProperties = Set.of("modifiedDate", "nextVersion", "branchVersion",
            "parentVersion", "canonical", "canonicalGuid", "versionStamp", "commitCount", "stale", "isIndexed", "indexName",
            "shouldIndex", "identityHash");
    private static final Set<String> LockProperties = Set.of("lockOwner", "lockDate", "lockMachine");
    private static final Set<String> OwnershipProperties = Set.of("acl", "owner", "lifecycle", "lifecycleState");

    /**
     * Look at the versionable objects of this session that have unsaved changes (all of them, or just {@code only}):
     * the check-out lock rule applies, the lock columns and the ACL and owner may only change through the check-out
     * service and {@link #setAcl}/{@link #setOwner}, and an {@code update} audit event is written for the change. A
     * refused change is undone (the entity is refreshed) before the exception is thrown, so a caller that goes on
     * and commits does not write it. Writes a Hibernate auto-flush made earlier in the transaction are not seen here.
     */
    private void inspectChanges(Object only) {
        if (m_session == null || !m_session.isOpen()) {
            return;
        }
        SessionImplementor si = m_session.unwrap(SessionImplementor.class);
        var entries = si.getPersistenceContextInternal().reentrantSafeEntityEntries();
        List<AuditEvent> events = new ArrayList<>();
        for (var e : entries) {
            Object entity = e.getKey();
            if (!(entity instanceof VersionableObject vo) || (only != null && entity != only)) {
                continue;
            }
            var entry = e.getValue();
            if (entry.getStatus() != org.hibernate.engine.spi.Status.MANAGED || entry.getLoadedState() == null) {
                continue;
            }
            EntityPersister persister = entry.getPersister();
            int[] dirty = persister.findDirty(persister.getValues(entity), entry.getLoadedState(), entity, si);
            if (dirty == null || dirty.length == 0) {
                continue;
            }
            String[] names = persister.getPropertyNames();
            List<String> changed = new ArrayList<>();
            for (int i : dirty) {
                changed.add(names[i]);
            }
            try {
                if (!principal.isSystem()) {
                    // the lock rule uses the lock owner as it was loaded
                    Object loadedLock = entry.getLoadedState()[persister.getPropertyIndex("lockOwner")];
                    LockGuard.check(principal, vo.getGuid(), loadedLock == null ? null : loadedLock.toString());
                    if (changed.stream().anyMatch(LockProperties::contains)) {
                        throw new AccessDeniedException("the check-out lock is changed by check-out and check-in only");
                    }
                    if (securityOn() && changed.stream().anyMatch(OwnershipProperties::contains)
                            && !authorizedOwnership.contains(vo) && !principal.isAdmin()) {
                        throw new AccessDeniedException("the ACL and the owner are changed with setAcl and setOwner");
                    }
                }
            } catch (RuntimeException ex) {
                m_session.refresh(entity);
                throw ex;
            }
            changed.removeIf(n -> BookkeepingProperties.contains(n) || LockProperties.contains(n) || OwnershipProperties.contains(n));
            if (!changed.isEmpty() && quietAudit == 0 && updateAudited.add(vo)) {
                events.add(AuditService.event(this, AuditEvent.Update, vo, Map.of("changed", changed)));
            }
        }
        for (AuditEvent ev : events) {
            m_session.persist(ev);
        }
    }

    class DMSSessionInterceptor implements Interceptor {
        private DMSSession m_sess;

        DMSSessionInterceptor(DMSSession sess) {
            m_sess = sess;
        }

        @Override
        public void postFlush(java.util.Iterator<Object> iterator) {
            m_sess.updateAudited.clear();
            if (iterator != null) {
                while (iterator.hasNext()) {
                    Object bt = iterator.next();
                    if (bt instanceof com.hitorro.util.typesystem.VersionBaseType) {
                        com.hitorro.util.typesystem.VersionBaseType vbt = (com.hitorro.util.typesystem.VersionBaseType) bt;
                        vbt.markFlushed();
                    }
                }
            }
        }

        @Override
        public void onRemove(java.lang.Object object, java.lang.Object id, java.lang.Object[] objects, java.lang.String[] strings, org.hibernate.type.Type[] types) {
            if (object instanceof com.hitorro.util.typesystem.BaseType) {
                ((com.hitorro.util.typesystem.BaseType) object).setSession(m_sess);
                String guid = ((com.hitorro.util.typesystem.BaseType) object).getGuid();
                m_sess.removeFromCache(guid);
            }
        }

        @Override
        public boolean onLoad(java.lang.Object object, java.lang.Object id, java.lang.Object[] objects, java.lang.String[] strings, org.hibernate.type.Type[] types) {
            if (object instanceof com.hitorro.util.typesystem.BaseType) {
                com.hitorro.util.typesystem.BaseType bt = (com.hitorro.util.typesystem.BaseType) object;
                bt.setSession(m_sess);
                m_sess.applySessionToBaseType(bt);
            }
            return true;
        }
    }
}


