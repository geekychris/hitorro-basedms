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

import com.hitorro.base.typesystem.GuidBaseType;
import com.hitorro.base.typesystem.accessors.GuidAccessor;
import com.hitorro.base.typesystem.btadapter.rssadapters.VersionableObjectRssItem;
import com.hitorro.basedms.Log;
import com.hitorro.basedms.cache.ContentTypeCache;
import com.hitorro.basedms.contentconstraints.FileNameMatchContentConstraint;
import com.hitorro.basedms.contentconstraints.TagConstraint;
import com.hitorro.basedms.exceptions.CategoryException;
import com.hitorro.basetext.indexer.DomainValueIndexerAdapter;
import com.hitorro.util.basefile.fs.BaseFile;
import com.hitorro.util.core.Constants;
import com.hitorro.util.core.ListUtil;
import com.hitorro.util.core.ListValue;
import com.hitorro.util.core.ListValue.ListValueSource;
import com.hitorro.util.core.opers.HTPredicate;
import com.hitorro.util.core.opers.LogicalOrOperator;
import com.hitorro.util.core.string.Fmt;
import com.hitorro.util.core.string.StringUtil;
import com.hitorro.util.core.valuemap.DomainValueIntf;
import com.hitorro.util.core.valuemap.ValueMap;
import com.hitorro.util.io.StoreException;
import com.hitorro.util.versioning.VersioningUtil;

import jakarta.persistence.*;
import org.hibernate.annotations.Filter;
import org.hibernate.annotations.FilterDef;
import org.hibernate.annotations.ParamDef;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.util.*;

@Entity
@Table(name = "versionable_object", indexes = {
        // was @org.hibernate.annotations.Index on the field (removed in Hibernate 7)
        @jakarta.persistence.Index(name = "versionable_object_guid_idx", columnList = "guid"),
        @jakarta.persistence.Index(name = "canonguid_idx", columnList = "canonicalGuid"),
        @jakarta.persistence.Index(name = "identityHash_idx", columnList = "identityHash"),
        @jakarta.persistence.Index(name = "versionable_object_acl_idx", columnList = "acl_id"),
        @jakarta.persistence.Index(name = "versionable_object_owner_idx", columnList = "owner_id"),
        @jakarta.persistence.Index(name = "versionable_object_parent_idx", columnList = "parentVersion")})
@Inheritance(strategy = InheritanceType.JOINED)
@FilterDef(name = "statusFilter", parameters = @ParamDef(name = "statusParam", type = String.class))
@Filter(name = "statusFilter", condition = ":statusParam=realm")
@FilterDef(name = com.hitorro.basedms.security.AccessFilter.Name, parameters = {
        @ParamDef(name = com.hitorro.basedms.security.AccessFilter.ParamOpen, type = Integer.class),
        @ParamDef(name = com.hitorro.basedms.security.AccessFilter.ParamRealm, type = String.class),
        @ParamDef(name = com.hitorro.basedms.security.AccessFilter.ParamName, type = String.class),
        @ParamDef(name = com.hitorro.basedms.security.AccessFilter.ParamRoles, type = String.class)})
@Filter(name = com.hitorro.basedms.security.AccessFilter.Name, condition = com.hitorro.basedms.security.AccessFilter.VersionableObjectCondition,
        aliases = @org.hibernate.annotations.SqlFragmentAlias(alias = "alias", table = "versionable_object"))
@com.hitorro.util.typesystem.annotation.TypeClassMetaInfo(shortTypeName = com.hitorro.util.typesystem.annotation.TypeClassMetaInfo.VersionableObject,
        onTriggers = {@com.hitorro.util.typesystem.annotation.ImplClassMeta(className = VersionableObjectOnTriggerGeneric.class, trigger = com.hitorro.util.typesystem.OnTrigger.TriggerType.OnNew),
                @com.hitorro.util.typesystem.annotation.ImplClassMeta(className = VersionableObjectOnTriggerGeneric.class, trigger = com.hitorro.util.typesystem.OnTrigger.TriggerType.BeforeSave),
                @com.hitorro.util.typesystem.annotation.ImplClassMeta(className = VersionableObjectOnTriggerGeneric.class, trigger = com.hitorro.util.typesystem.OnTrigger.TriggerType.BeforeDelete),
                @com.hitorro.util.typesystem.annotation.ImplClassMeta(className = VersionableObjectOnTriggerGeneric.class, trigger = com.hitorro.util.typesystem.OnTrigger.TriggerType.BeforePersist),
                @com.hitorro.util.typesystem.annotation.ImplClassMeta(className = VersionableObjectOnTriggerGeneric.class, trigger = com.hitorro.util.typesystem.OnTrigger.TriggerType.OnLoad)},
        adapters = {@com.hitorro.util.typesystem.annotation.AdapterClassMeta(className = VersionableObjectRssItem.class, adapterGroup = VersionableObjectRssItem.AdapterGroup)},
        isView = false,
        isPersisted = true,
        schemaVersion = VersionableObject.SerializationVersion,
        softLinkField = "guid",
        guidAccessor = GuidAccessor.class)
@com.hitorro.util.typesystem.annotation.UiTypeProperties(name = "System Object",
        views = {@com.hitorro.util.typesystem.annotation.ViewClassReference(name = com.hitorro.util.typesystem.annotation.ViewClassReference.SearchView, viewClass = VersionableObject.VersionableObjectSearchView.class)})
public class VersionableObject extends GuidBaseType implements com.hitorro.util.typesystem.HTSerializableClone<VersionableObject>, com.hitorro.basedms.CategoryBaseInterface, ListValueSource {
    public static final String TypeOrSubtypeKey = "objectTypeSubclasses";
    public static final String TypeKey = "objectType";

    public static final String CreateDateKey = "createDate";
    public static final String ModifiedDateKey = "modifiedDate";
    public static final String AuthoredDateKey = "authoredDate";


    public static final int SerializationVersion = 4;
    // CATEGORIES
    public static final String CategoriesKey = "categories";
    
    @Column(name = "creationDate", nullable = false)
    @Temporal(TemporalType.TIMESTAMP)
    protected Date creationDate = new Date();
    
    @Column(name = "modifiedDate", nullable = false)
    @Temporal(TemporalType.TIMESTAMP)
    protected Date modifiedDate = new Date();
    
    @Column(name = "authoredDate", nullable = false)
    @Temporal(TemporalType.TIMESTAMP)
    protected Date authoredDate = new Date();
    
    @Column(name = "note")
    protected String note = null;
    
    @Column(name = "creator", length = 80)
    protected String creator = null;
    
    @Column(name = "effectiveUser", length = 80)
    protected String effectiveUser = null;
    
    @Column(name = "realm", length = 80)
    protected String realm = null;
    
    @Column(name = "versionLabel", nullable = false)
    protected String versionLabel = new String("1.0");
    
    @Column(name = "canonicalGuid", nullable = false)
    protected String canonicalGuid = null;
    
    // root version is the canonical version
    @ManyToOne(fetch = FetchType.EAGER)
    @JoinColumn(name = "canonical")
    @org.hibernate.annotations.Fetch(org.hibernate.annotations.FetchMode.SELECT)
    protected VersionableObject canonical = null;
    
    @ManyToOne(fetch = FetchType.EAGER)
    @JoinColumn(name = "nextVersion")
    @org.hibernate.annotations.Fetch(org.hibernate.annotations.FetchMode.SELECT)
    protected VersionableObject nextVersion = null;
    
    @ManyToOne(fetch = FetchType.EAGER)
    @JoinColumn(name = "branchVersion")
    @org.hibernate.annotations.Fetch(org.hibernate.annotations.FetchMode.SELECT)
    protected VersionableObject branchVersion = null;
    
    @ManyToOne(fetch = FetchType.EAGER)
    @JoinColumn(name = "parentVersion")
    @org.hibernate.annotations.Fetch(org.hibernate.annotations.FetchMode.SELECT)
    protected VersionableObject parentVersion = null;

    // index fields
    @Column(name = "shouldIndex")
    protected boolean shouldIndex = false;
    
    @Column(name = "isIndexed")
    protected boolean isIndexed = false;
    
    @Column(name = "indexName")
    protected String indexName = null;

    @Column(name = "identityHash")
    protected long identityHash;
    
    @ElementCollection(fetch = FetchType.LAZY)
    @Filter(name = com.hitorro.basedms.security.AccessFilter.Name, condition = com.hitorro.basedms.security.AccessFilter.VersionableObjectCategoryCondition, aliases = @org.hibernate.annotations.SqlFragmentAlias(alias = "alias", table = "versionableobject_category"))
    @CollectionTable(name = "versionableobject_category", joinColumns = @JoinColumn(name = "system_id"))
    @AttributeOverrides({
        @AttributeOverride(name = "m_domain", column = @Column(name = "domain")),
        @AttributeOverride(name = "m_value", column = @Column(name = "`value`"))
    })
    protected Set<com.hitorro.util.objects.EmbeddableDomainValue> categories = new HashSet<com.hitorro.util.objects.EmbeddableDomainValue>();
    
    @Column(name = "state")
    private int state;
    
    @Column(name = "adapterSource")
    private String adapterSource;
    
    @Transient
    private String content;
    
    @ManyToMany(fetch = FetchType.LAZY, cascade = {CascadeType.PERSIST, CascadeType.MERGE})
    @Filter(name = com.hitorro.basedms.security.AccessFilter.Name, condition = com.hitorro.basedms.security.AccessFilter.CollectionContentCondition)
    @JoinTable(
        name = "versionableobject_contents",
        joinColumns = @JoinColumn(name = "system_id"),
        inverseJoinColumns = @JoinColumn(name = "content_id")
    )
    private Set<Content> contents = new HashSet<Content>();
    
    @ManyToMany(fetch = FetchType.LAZY, cascade = {CascadeType.PERSIST, CascadeType.MERGE})
    // no collection filter: the target is a versionable object, which the entity-level dmsAccess filter covers in every join
    @JoinTable(
        name = "versionableobject_container",
        joinColumns = @JoinColumn(name = "system_id"),
        inverseJoinColumns = @JoinColumn(name = "container_id")
    )
    private Set<Container> containers = new HashSet<Container>();
    
    /** Who owns this object (the "owner" accessor of its ACL). Null for objects from before phase 2. */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "owner_id")
    private User owner = null;

    /** The access control list; null for objects from before phase 2 (the legacy realm rule applies). */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "acl_id")
    private Acl acl = null;

    /** The lifecycle this object follows, and the state it is in; both null for an object without one. */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "lifecycle_id")
    private Lifecycle lifecycle = null;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "lifecycle_state_id")
    private LifecycleState lifecycleState = null;

    // check-out lock: only changed through CheckoutService
    @Column(name = "lockOwner", length = 80)
    private String lockOwner = null;

    @Column(name = "lockDate")
    @Temporal(TemporalType.TIMESTAMP)
    private Date lockDate = null;

    @Column(name = "lockMachine", length = 255)
    private String lockMachine = null;

    /** Set by createBranchVersion(true): the new branch version takes CURRENT when it is persisted. */
    @Transient
    private boolean takeCurrentOnPersist = false;

    @ManyToOne(fetch = FetchType.EAGER)
    @JoinColumn(name = "owningContainer")
    @org.hibernate.annotations.Fetch(org.hibernate.annotations.FetchMode.SELECT)
    private Container owningContainer = null;

    public Lifecycle getLifecycle() {
        return lifecycle;
    }

    public void setLifecycle(Lifecycle lifecycle) {
        this.lifecycle = lifecycle;
    }

    public LifecycleState getLifecycleState() {
        return lifecycleState;
    }

    public void setLifecycleState(LifecycleState lifecycleState) {
        this.lifecycleState = lifecycleState;
    }

    public VersionableObject() {
        //this(true);
        state = Constants.ActiveState;
    }

    public VersionableObject(boolean fireNewTrigger) {
        executeNewTrigger(fireNewTrigger);
        state = Constants.ActiveState;
    }

    @com.hitorro.util.typesystem.annotation.FullTextAttributeMetaInfo(displayName = "identityHash",
            isFullTextIndexable = true, luceneIndexingFilters = "STANDARD,CASE,PORTERSTEM",
            luceneFieldName = "identityHash", stringLiteral = true, allField = false, stored = true)
    public long getIdentityHash() {
        return identityHash;
    }

    public void setIdentityHash(long hash) {
        identityHash = hash;
    }

    @com.hitorro.util.typesystem.annotation.FullTextAttributeMetaInfo(displayName = TypeKey,
            isFullTextIndexable = true, luceneIndexingFilters = "STANDARD,CASE",
            luceneFieldName = TypeKey, stringLiteral = false, allField = false, stored = true)
    public String getObjectType() {
        com.hitorro.util.typesystem.Type t = com.hitorro.util.typesystem.TypeManager.getTypeManager().getTypeForClass(this.getClass());
        if (t == null) {
            return null;
        }
        return t.getName();
    }

    @com.hitorro.util.typesystem.annotation.FullTextAttributeMetaInfo(displayName = TypeOrSubtypeKey,
            isFullTextIndexable = true, luceneIndexingFilters = "STANDARD,CASE",
            luceneFieldName = TypeOrSubtypeKey, stringLiteral = false, allField = false, stored = true)
    public String getObjectTypeSubclasses() {
        com.hitorro.util.typesystem.Type t = com.hitorro.util.typesystem.TypeManager.getTypeManager().getTypeForClass(this.getClass());
        if (t == null) {
            return null;
        }
        return t.getSubclassString();
    }

    @com.hitorro.util.typesystem.annotation.FullTextAttributeMetaInfo(displayName = "indexName",
            isFullTextIndexable = true, luceneIndexingFilters = "STANDARD,CASE,PORTERSTEM",
            luceneFieldName = "indexName", stringLiteral = true, allField = false, stored = true)
    public String getIndexName() {
        return indexName;
    }

    public void setIndexName(String name) {
        indexName = name;
    }

    public boolean getIsIndexed() {
        return isIndexed;
    }

    public void setIsIndexed(boolean flag) {
        isIndexed = flag;
    }

    /**
     * Fluff all content up with any properties we can derive from the file itself.
     */
    public void fluffAllContent() {
        for (Content cont : contents) {
            cont.fluff();
        }
    }

    /**
     * Check to see if object is part of a specific realm or if the object is not realm "tied".  If that
     * is the case there is a test.
     *
     * @param realm
     * @return
     */
    public boolean isMemberOfRealm(String realm, boolean includeRealmlessObjects) {
        // compared the argument with itself, so it was always true; compare with this object's realm
        if (includeRealmlessObjects && this.realm == null) {
            return true;
        }
        return realm != null && realm.equals(this.realm);
    }

    /**
     * @param constraint - content constraint to filter upon.
     */
    public void fluffContentByConstraint(HTPredicate<Content> constraint) {
        for (Content content : contents) {
            if (constraint.test(content)) {
                content.fluff();
            }
        }
    }

    public boolean getShouldIndex() {
        return shouldIndex;
    }

    public void setShouldIndex(boolean flag) {
        shouldIndex = flag;
    }

    /**
     * Deleting myself requires removing any references
     *
     * @param session
     */
    public void delete(com.hitorro.util.typesystem.BaseSession session) {
        for (Content c : contents) {
            c.decrementRefCount();
            if (c.getReferenceCount() == 0) {
                c.delete(session);
            }
        }
        super.delete(session);
    }

    @com.hitorro.util.typesystem.annotation.FullTextAttributeMetaInfo(displayName = CategoriesKey,
            isFullTextIndexable = true, luceneIndexingFilters = "STANDARD,CASE,PORTERSTEM",
            luceneFieldName = CategoriesKey, stringLiteral = true, allField = false, stored = true,
            indexerClass = DomainValueIndexerAdapter.class)
    public Set<DomainValueIntf> getCategories() {
        // Return as interface type for compatibility
        return new HashSet<DomainValueIntf>(categories);
    }

    public void setCategories(Set<DomainValueIntf> cat) {
        // Convert from interface to embeddable implementation
        categories.clear();
        if (cat != null) {
            for (DomainValueIntf dv : cat) {
                if (dv instanceof com.hitorro.util.objects.EmbeddableDomainValue) {
                    categories.add((com.hitorro.util.objects.EmbeddableDomainValue) dv);
                } else {
                    categories.add(new com.hitorro.util.objects.EmbeddableDomainValue(dv.getDomain(), dv.getValue()));
                }
            }
        }
    }

    /**
     * Remove a container from this set,
     *
     * @param c
     * @return if it exists return true
     */
    public boolean removeContainer(Container c) {
        return categories.remove(c);
    }

    public void addCategory(String domain, String value) throws CategoryException {
        com.hitorro.basedms.CategoryBaseUtil.addCategory(domain, value, this);
    }

    public Container getOwningContainer() {
        return owningContainer;
    }

    public void setOwningContainer(Container container) {
        owningContainer = container;
    }

    public void processUnique(ValueMap<Category> cats, String domain, String value) {
        if (cats.isUniqueOverSystemVersions()) {
            // if we are something like a label that has to be unique over all versions then we must look for
            // previous fodder.  For now I assume we cannot use a query since the tree may still be in memory and
            // not persisted yet.
            com.hitorro.basedms.UniqueLabelVersionableObjectVisitor visitor = new com.hitorro.basedms.UniqueLabelVersionableObjectVisitor(this, domain, value);
            visitVersionTree(visitor);
        }
    }

    /**
     * Evaluates if the domain value pair exists for this system object.
     *
     * @param domain
     * @param value
     * @return true if exists.
     */
    public boolean getCategoryValueExists(String domain, String value) {
        return com.hitorro.basedms.CategoryBaseUtil.getCategoryValueExists(domain, value, this);
    }

    /**
     * Remove a category if it exists.
     *
     * @param domain
     * @param value
     * @return true if a category was removed.
     */
    public boolean removeCategory(String domain, String value) {
        return com.hitorro.basedms.CategoryBaseUtil.removeCategory(domain, value, this);
    }

    private void executeNewTrigger(boolean fireNewTrigger) {
        if (fireNewTrigger) {
            com.hitorro.util.typesystem.TypeManager.executeTrigger(com.hitorro.util.typesystem.OnTrigger.TriggerType.OnNew, this, true);
        }
    }

    /**
     * Create a Major
     *
     * @return
     */
    public VersionableObject createMajorVersion() throws com.hitorro.basedms.SystemVersionException {
        VersionableObject newObject = createMajorMinorVersion();
        newObject.setVersionLabel(com.hitorro.basedms.BranchLabels.isBranchLabel(this.getVersionLabel())
                ? com.hitorro.basedms.BranchLabels.nextOnBranch(this.getVersionLabel())   // a branch only has one counter
                : VersioningUtil.getMajorVersion(this.getVersionLabel()));
        return newObject;
    }

    public VersionableObject createMinorVersion() throws com.hitorro.basedms.SystemVersionException {
        VersionableObject newObject = createMajorMinorVersion();
        newObject.setVersionLabel(com.hitorro.basedms.BranchLabels.isBranchLabel(this.getVersionLabel())
                ? com.hitorro.basedms.BranchLabels.nextOnBranch(this.getVersionLabel())
                : VersioningUtil.getMinorVersion(this.getVersionLabel()));
        return newObject;
    }

    /**
     * Start a branch at this version. A version can have any number of branches: they are labelled 1.0.1.0, 1.0.2.0,
     * ... (see {@link com.hitorro.basedms.BranchLabels}). The branch version does not become CURRENT.
     */
    public VersionableObject createBranchVersion() throws com.hitorro.basedms.SystemVersionException {
        return createBranchVersion(false);
    }

    /**
     * @param takeCurrent whether the new branch version takes the CURRENT label when it is persisted
     */
    public VersionableObject createBranchVersion(boolean takeCurrent) throws com.hitorro.basedms.SystemVersionException {
        return createBranchVersion(getSession() instanceof com.hitorro.basedms.session.DMSSession ds ? ds : null, takeCurrent);
    }

    /**
     * Start a branch, numbering it against the branches that already exist (read through {@code session}, with a row
     * lock on this version so two callers get different numbers). Prefer this form: a version only knows its session
     * when the session caches objects.
     *
     * @param session the session this version is loaded in; may be null for a version nobody has stored yet
     */
    public VersionableObject createBranchVersion(com.hitorro.basedms.session.DMSSession session, boolean takeCurrent)
            throws com.hitorro.basedms.SystemVersionException {
        List<String> siblings = new ArrayList<>();
        boolean pointerTakenInDatabase = false;
        if (session != null && getId() != null) {
            com.hitorro.basedms.session.DMSSession ds = session;
            // serialise concurrent branch creation on this version, so two callers get different numbers
            ds.lockForUpdate(this);
            // another caller may have made the first branch while we waited for the lock: leave the pointer alone then
            // (an unchanged row is not written, so we do not collide with their update)
            pointerTakenInDatabase = ds.withoutAccessFilter(() -> ds.createUnsecuredQuery(
                    "select v.branchVersion.id from VersionableObject v where v.id = :id", Long.class)
                    .setParameter("id", getId()).uniqueResult()) != null;
            for (VersionableObject c : com.hitorro.basedms.VersionTree.branchChildren(ds, this)) {
                siblings.add(c.getVersionLabel());
            }
        } else if (branchVersion != null) {
            throw new com.hitorro.basedms.SystemVersionException("a session is needed to number another branch of "
                    + getGuid() + " (load the version through a DMSSession)");
        }
        if (branchVersion != null && !siblings.contains(branchVersion.getVersionLabel())) {
            siblings.add(branchVersion.getVersionLabel());   // not stored yet
        }
        VersionableObject newObject = copyForNewVersion();
        newObject.setParentVersion(this);
        newObject.setCanonicalGuid(this.getCanonicalGuid());
        newObject.setCanonical(this.getCanonical());
        newObject.takeCurrentOnPersist = takeCurrent;
        if (branchVersion == null && !pointerTakenInDatabase) {
            branchVersion = newObject;   // the compatibility pointer names the first branch only
        }
        newObject.setVersionLabel(com.hitorro.basedms.BranchLabels.next(this.getVersionLabel(), siblings));
        return newObject;
    }

    /** True when this (new) branch version asked to become CURRENT; read by the session when it persists it. */
    public boolean isTakeCurrentOnPersist() {
        return takeCurrentOnPersist;
    }

    /**
     * A copy of this version for a new version. The type manager's copy hands back a plain VersionableObject for
     * subclasses (a new version of a Document lost its type and title), so a subclass is copied with the
     * class's own constructor and {@link #copy(VersionableObject)}.
     */
    private VersionableObject copyForNewVersion() {
        Class<?> real = org.hibernate.Hibernate.getClass(this);
        if (real == VersionableObject.class) {
            return (VersionableObject) com.hitorro.util.typesystem.TypeManager.getTypeManager().getCopy(this);
        }
        // (copy() bumps the content reference counts, so the type manager's copy must not be made and thrown away)
        try {
            VersionableObject n = (VersionableObject) real.getDeclaredConstructor().newInstance();
            n.copy(this);
            return n;
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("cannot copy a " + real.getName() + " for a new version", e);
        }
    }

    protected VersionableObject createMajorMinorVersion() throws com.hitorro.basedms.SystemVersionException {
        if (nextVersion != null) {
            throw new com.hitorro.basedms.SystemVersionException("Not at head version");
        }
        VersionableObject newObject = copyForNewVersion();
        nextVersion = newObject;
        newObject.setParentVersion(this);
        newObject.setCanonicalGuid(this.getCanonicalGuid());
        newObject.setCanonical(this.getCanonical());
        return newObject;
    }

    public void copy(VersionableObject orig) {
        note = orig.note;
        versionLabel = orig.versionLabel;
        canonicalGuid = orig.canonicalGuid;
        canonical = orig.canonical;
        creationDate = new Date();
        nextVersion = null;
        branchVersion = null;
        parentVersion = orig;
        identityHash = orig.identityHash;
        state = orig.state;
        creator = orig.creator;
        effectiveUser = orig.effectiveUser;

        // content
        content = orig.content;

        // content
        HashSet<Content> temp = new HashSet<Content>();
        // have to copy this way because of hibernate
        for (Content c : orig.contents) {
            // renditions are not copied forward: the rendition policy makes them for the new version, and the old
            // version keeps its own (a rendition is a child of its content, never a content of the version itself)
            if (c.getParentRendition() == null) {
                temp.add(c);
            }
        }
        contents = temp;

        HashSet<Container> cont = new HashSet<Container>();
        for (Container c : orig.containers) {
            cont.add(c);
        }
        owningContainer = orig.owningContainer;
        // a new version keeps the access rules and the owner of its source; the lock is not inherited
        owner = orig.owner;
        acl = orig.acl;
        // the lifecycle is kept, the state is not: a new version starts in the first state (DMSSession sets it when the
        // version is persisted, it needs a session to find the state and to apply what entering it does)
        lifecycle = orig.lifecycle;
        lifecycleState = null;

        for (Content c : temp) {
            c.incrementRefCount();
        }

        this.containers = cont;
        this.adapterSource = orig.adapterSource;
    }


    /**
     * Cascade upgrade.  Deal with the lowest to highest current schema revision applying changes as you go.
     *
     * @param currentSchemaVersion
     * @return
     */
    public boolean upgradeAllInstances(long currentSchemaVersion) {
        switch ((int) currentSchemaVersion) {
            case 2:
                //upgrade 2-3
            case 3:
                //upgrade 3-4
                return true;
            default:
                return false;
        }
    }


    public String getVersionLabel() {
        return versionLabel;
    }

    void setVersionLabel(String version) {
        versionLabel = version;
    }

    public String getCanonicalGuid() {
        return canonicalGuid;
    }

    void setCanonicalGuid(String guid) {
        canonicalGuid = guid;
    }

    public VersionableObject getCanonical() {
        return canonical;
    }

    void setCanonical(VersionableObject so) {
        canonical = so;
    }

    /**
     * A new root version is its own canonical version. The BeforePersist trigger does this as well, but only once
     * BaseDMSService is initialized: what is persisted before that (Phase2Migration's audit permission at start-up) or
     * without the trigger must still be a valid row. New versions have their canonical guid already.
     */
    @Override
    @PrePersist
    protected void ensureGuidBeforePersist() {
        super.ensureGuidBeforePersist();
        if (canonicalGuid == null && guid != null) {
            canonicalGuid = guid;
            canonical = this;
        }
    }

    public VersionableObject getNextVersion() {
        return nextVersion;
    }

    /**
     * Package private methods, ones that we only want package level objects to see. Note this is specific so that users
     * of these objects do not have access to api's that could break the referential integrity, or break the semantics
     * we wish to impose, such as ensuring content copy on write behavior
     */

    void setNextVersion(VersionableObject so) {
        nextVersion = so;
    }

    /**
     * The state of the object.
     *
     * @return a state constant (one of the constants on app.Constants)
     */
    @com.hitorro.util.typesystem.annotation.UiProperties(displayName = "State", displayType = com.hitorro.util.typesystem.annotation.UiProperties.SelectListDisplay, order = 25)
    public int getState() {
        return state;
    }

    public void setState(int st) {
        state = st;
    }

    public boolean isActive() {
        return state == Constants.ActiveState;
    }

    /**
     * The first branch of this version, or null. Kept for compatibility: a version can have several branches, find
     * them with {@link com.hitorro.basedms.VersionTree#branchChildren}. Read-only.
     */
    public VersionableObject getBranchVersion() {
        return branchVersion;
    }

    /**
     * @deprecated ignored: branches are found by their parent ({@link com.hitorro.basedms.VersionTree#branchChildren});
     * this field is kept for one release so 4.2.0 can still read what 4.3.0 wrote.
     */
    @Deprecated
    public void setBranchVersion(VersionableObject so) {
        // intentionally ignored
    }

    public User getOwner() {
        return owner;
    }

    /** Package private: change the owner through DMSSession.setOwner, which checks CHANGE_OWNER and audits. */
    public void setOwner(User owner) {
        this.owner = owner;
    }

    public Acl getAcl() {
        return acl;
    }

    /** Change the ACL through DMSSession.setAcl, which checks CHANGE_PERMISSION and audits. */
    public void setAcl(Acl acl) {
        this.acl = acl;
    }

    public String getLockOwner() {
        return lockOwner;
    }

    public Date getLockDate() {
        return lockDate;
    }

    public String getLockMachine() {
        return lockMachine;
    }

    public boolean isLocked() {
        return lockOwner != null;
    }

    /** Only CheckoutService changes the lock. */
    public void applyLock(String owner, Date date, String machine) {
        this.lockOwner = owner;
        this.lockDate = date;
        this.lockMachine = machine;
    }

    public VersionableObject getParentVersion() {
        return parentVersion;
    }

    private static final String VersionReferencesQuery =
            "select v from VersionableObject v where v <> :o and "
            + "(v.canonical = :o or v.nextVersion = :o or v.parentVersion = :o or v.branchVersion = :o)";

    /** What {@link #unlinkFromVersionTreeReport} did. */
    public record UnlinkReport(List<VersionableObject> changed, List<String> droppedLabels, VersionableObject newCurrent) {
    }

    /**
     * Take this object out of its version tree so it can be deleted on its own.
     *
     * <p>Other versions reference a version through {@code canonical} (the root of the tree),
     * {@code nextVersion}, {@code parentVersion} and {@code branchVersion}. Deleting a version that
     * is still referenced fails (a foreign-key violation on Hibernate 6, a
     * TransientPropertyValueException on Hibernate 7). This splices the version out:
     * <ul>
     *   <li>a predecessor's {@code nextVersion} moves on to this version's next version;</li>
     *   <li>versions whose parent is this one (its successor and every branch) get this version's parent;</li>
     *   <li>if this is the root, its successor (next version, else the first branch, else the oldest remaining
     *       version) becomes the root: {@code canonical} and {@code canonicalGuid} of the remaining
     *       versions point to it, and the other branches of the old root hang off it;</li>
     *   <li>the labels of this version are re-homed: CURRENT moves to the new head of the main line, the others are
     *       dropped (see {@link #unlinkFromVersionTreeReport}).</li>
     * </ul>
     * The changed versions are managed by the session and are written when it commits.
     *
     * @return the versions that were changed
     */
    public List<VersionableObject> unlinkFromVersionTree(com.hitorro.basedms.session.DMSSession session) {
        return unlinkFromVersionTreeReport(session).changed();
    }

    public UnlinkReport unlinkFromVersionTreeReport(com.hitorro.basedms.session.DMSSession session) {
        return session.withoutAccessFilter(() -> unlinkAux(session));
    }

    private UnlinkReport unlinkAux(com.hitorro.basedms.session.DMSSession session) {
        // before anything is unlinked or dropped: a version that an assembly or an early-bound row names cannot go
        com.hitorro.basedms.assembly.AssemblyService.requireNotReferenced(session, this);
        // the structure of this version goes with it
        com.hitorro.basedms.containment.ContainmentService.deleteRowsOf(session, this);
        List<VersionableObject> refs = new ArrayList<>(
                // integrity work on a version the caller was already allowed to delete: it must see every version that
                // points at this one, whatever its realm
                session.createUnsecuredQuery(VersionReferencesQuery, VersionableObject.class)
                        .setParameter("o", this)
                        .list());
        refs.sort(Comparator.comparing(VersionableObject::getId, Comparator.nullsLast(Comparator.naturalOrder())));
        boolean carriedCurrent = com.hitorro.basedms.security.LabelService.hasCurrent(session, this);
        List<String> dropped = com.hitorro.basedms.security.LabelService.dropLabelsOf(session, this);
        if (refs.isEmpty()) {
            return new UnlinkReport(refs, dropped, null);
        }

        VersionableObject parent = sameObject(parentVersion, this) ? null : parentVersion;
        VersionableObject next = sameObject(nextVersion, this) ? null : nextVersion;

        VersionableObject newRoot = null;
        for (VersionableObject v : refs) {
            if (sameObject(v.canonical, this)) {
                newRoot = pickNewRoot(refs, next);
                break;
            }
        }

        if (newRoot != null) {
            // rows that name this tree by its root keep pointing at it
            com.hitorro.basedms.containment.ContainmentService.rekeyChild(session, canonicalGuid, newRoot.getGuid());
        }
        for (VersionableObject v : refs) {
            if (sameObject(v.nextVersion, this)) {
                v.nextVersion = next;
            }
            if (sameObject(v.branchVersion, this)) {
                v.branchVersion = next;
            }
            if (sameObject(v.parentVersion, this)) {
                // the root has no parent: the new root takes over, and the other branches of the old root hang off it
                v.parentVersion = parent == null && newRoot != null && !sameObject(v, newRoot) ? newRoot : parent;
            }
            if (newRoot != null && sameObject(v.canonical, this)) {
                v.canonical = newRoot;
                v.canonicalGuid = newRoot.getGuid();
            }
        }
        // the compatibility pointer names the first branch of a version: repair it where it pointed at this version
        repairBranchPointer(session, parent);
        repairBranchPointer(session, newRoot);
        VersionableObject newCurrent = null;
        if (carriedCurrent) {
            VersionableObject head = com.hitorro.basedms.VersionTree.mainLineHead(newRoot != null ? newRoot
                    : (parent != null ? parent : refs.get(0)));
            if (!sameObject(head, this)) {
                com.hitorro.basedms.security.LabelService.setCurrentInternal(session, head);
                newCurrent = head;
            }
        }
        return new UnlinkReport(refs, dropped, newCurrent);
    }

    private void repairBranchPointer(com.hitorro.basedms.session.DMSSession session, VersionableObject holder) {
        if (holder == null) {
            return;
        }
        VersionableObject p = holder.branchVersion;
        boolean valid = p != null && !sameObject(p, this) && sameObject(p.parentVersion, holder)
                && !sameObject(p, holder.nextVersion);
        if (valid) {
            return;
        }
        VersionableObject first = null;
        for (VersionableObject c : com.hitorro.basedms.VersionTree.branchChildren(session, holder)) {
            if (!sameObject(c, this)) {
                first = c;
                break;
            }
        }
        holder.branchVersion = first;
    }

    private VersionableObject pickNewRoot(List<VersionableObject> refs, VersionableObject next) {
        for (VersionableObject candidate : new VersionableObject[]{next, sameObject(branchVersion, this) ? null : branchVersion}) {
            if (candidate != null) {
                for (VersionableObject v : refs) {
                    if (sameObject(v, candidate)) {
                        return v;
                    }
                }
            }
        }
        for (VersionableObject v : refs) {
            if (sameObject(v.canonical, this)) {
                return v;   // refs is sorted by id: the oldest remaining version
            }
        }
        return null;
    }

    /** Identity by id: a reference may be an uninitialized Hibernate proxy. */
    private static boolean sameObject(VersionableObject a, VersionableObject b) {
        if (a == null || b == null) {
            return false;
        }
        if (a == b) {
            return true;
        }
        return a.getId() != null && a.getId().equals(b.getId());
    }

    void setParentVersion(VersionableObject so) {
        parentVersion = so;
    }

    public String getNote() {
        return note;
    }

    public void setNote(String note) {
        this.note = note;
    }

    public Content addContentIfNotNull(String url, String domain, String value, ContentType ct, long playLength, long fileSize) throws CategoryException {
        if (!StringUtil.nullOrEmptyString(url)) {
            if (ct == null) {
                ct = ContentTypeCache.getCache().getTypeFromFileWithDefault(url);
            }
            Content c = setContentLink(url, ct);
            if (playLength != 0) {
                c.setDurationSeconds((int) (playLength / com.hitorro.util.core.Constants.MillisInSecond));
            }
            c.setContentSize(fileSize);
            c.addCategory(domain, value);
            return c;
        }
        return null;
    }

    public List<ExternalContent> getExternalContentByTag(String domain, String... values) {
        TagConstraint tc[] = new TagConstraint[values.length];
        for (int i = 0; i < values.length; i++) {
            tc[i] = new TagConstraint(domain, values[i]);
        }
        HTPredicate<Content> constraint = new LogicalOrOperator<Content>(tc);
        List<Content> contents = this.getAllContentByConstraint(constraint, true);
        if (ListUtil.nullOrEmpty(contents)) {
            return null;
        }
        List<ExternalContent> encs = new ArrayList<ExternalContent>();
        for (Content c : contents) {
            ExternalContent e = new ExternalContent();
            e.setType(c.getContentType().getMimeType());
            e.setUrl(c.getExternalURL());
            e.setPlayLength(c.getDurationSeconds());
            e.setFileLength(c.getContentSize());
            encs.add(e);
        }
        return encs;
    }

    /**
     * This field is to be overiden by subclasses that know how to get their "content".  For example, an Post would
     * return its BodyText part.
     * <p/>
     * For now this is a short hack.  Really this should be data driven, that perhaps generates a fulltext content
     * file.
     *
     * @return
     */

    @com.hitorro.util.typesystem.annotation.FullTextAttributeMetaInfo(displayName = "contenttext",
            isFullTextIndexable = true, luceneIndexingFilters = "STANDARD,CASE,PORTERSTEM",
            luceneFieldName = "contenttext", stringLiteral = false, allField = true, stored = false)

    public String getContentText() {
        return "";
    }

    @com.hitorro.util.typesystem.annotation.FullTextAttributeMetaInfo(displayName = CreateDateKey,
            isFullTextIndexable = true, luceneIndexingFilters = "STANDARD,CASE,PORTERSTEM",
            luceneFieldName = CreateDateKey, stringLiteral = false, isDate = true, allField = true, stored = false)
    public Date getCreationDate() {
        return creationDate;
    }

    /**
     * Dont set creation date.
     *
     * @param creationDate
     */
    protected void setCreationDate(Date creationDate) {
        this.creationDate = creationDate;
    }

    public void touch() {
        setModifiedDate(new Date());
    }

    @com.hitorro.util.typesystem.annotation.FullTextAttributeMetaInfo(displayName = "modifiedDate",
            isFullTextIndexable = true, luceneIndexingFilters = "STANDARD,CASE,PORTERSTEM",
            luceneFieldName = "modifiedDate", stringLiteral = false, isDate = true, allField = true, stored = false)

    public Date getModifiedDate() {
        return modifiedDate;
    }

    /**
     * Not to be called, should be called only from
     *
     * @param modifiedDate
     */
    protected void setModifiedDate(Date modifiedDate) {
        this.modifiedDate = modifiedDate;
    }

    @com.hitorro.util.typesystem.annotation.FullTextAttributeMetaInfo(displayName = "authoredDate",
            isFullTextIndexable = true, luceneIndexingFilters = "STANDARD,CASE,PORTERSTEM",
            luceneFieldName = "authoredDate", stringLiteral = false, isDate = true, allField = true, stored = false)
    public Date getAuthoredDate() {
        return authoredDate;
    }

    public void setAuthoredDate(Date authoredDate) {
        this.authoredDate = authoredDate;
    }

    public String getRealm() {
        return realm;
    }

    public void setRealm(String realm) {
        this.realm = realm;
    }

    public String getCreator() {
        return creator;
    }

    public void setCreator(String creator) {
        this.creator = creator;
    }

    public String getEffectiveUser() {
        return effectiveUser;
    }

    public void setEffectiveUser(String effectiveUser) {
        this.effectiveUser = effectiveUser;
    }

    public boolean visitVersionTree(com.hitorro.basedms.VersionableObjectVisitor visitor) {
        return visitVersionTree(getSession() instanceof com.hitorro.basedms.session.DMSSession ds ? ds : null, visitor);
    }

    /**
     * Visit every version of the tree once: this version's tree, depth first (a version, its next versions, then each
     * branch in label order). The visitor returns false to stop.
     *
     * @param session the session this version is loaded in, needed to find the branches of more than the first one
     * @return true if the whole tree was visited, false if the visitor stopped it
     */
    public boolean visitVersionTree(com.hitorro.basedms.session.DMSSession session, com.hitorro.basedms.VersionableObjectVisitor visitor) {
        // root version if (this.m != null)
        if (StringUtil.nullOrEmptyOrBlankString(canonicalGuid)) {
            return visitVersionTreeAux(session, visitor);
        } else {
            VersionableObject root = this.getCanonical();
            if (root == null) {
                return false;
            }
            return root.visitVersionTreeAux(session, visitor);
        }
    }

    /**
     * Kept so subclasses that override or call the 4.2.0 form still compile. Without a session only the first branch
     * (the stored pointer) is known.
     *
     * @deprecated since 4.3.0, use {@link #visitVersionTreeAux(com.hitorro.basedms.session.DMSSession, com.hitorro.basedms.VersionableObjectVisitor)}
     */
    @Deprecated
    protected boolean visitVersionTreeAux(com.hitorro.basedms.VersionableObjectVisitor visitor) {
        return visitVersionTreeAux(null, visitor);
    }

    /**
     * Visit every version of the tree once, depth first: a version, then its next versions, then each branch (in label
     * order). The visitor returns false to stop.
     *
     * @return true if the whole tree was visited, false if the visitor stopped it
     */
    protected boolean visitVersionTreeAux(com.hitorro.basedms.session.DMSSession ds, com.hitorro.basedms.VersionableObjectVisitor visitor) {
        List<VersionableObject> branches = new ArrayList<>();
        // branch children are collected before the visitor can change the tree; the walk follows nextVersion
        for (VersionableObject v = this; v != null; v = v.nextVersion) {
            if (!visitor.visit(v)) {
                return false;
            }
            if (ds != null && v.getId() != null) {
                branches.addAll(com.hitorro.basedms.VersionTree.branchChildren(ds, v));
            } else if (v.branchVersion != null) {
                branches.add(v.branchVersion);
            }
        }
        for (VersionableObject b : branches) {
            if (!b.visitVersionTreeAux(ds, visitor)) {
                return false;
            }
        }
        return true;
    }

    public void addContainer(Container c) {
        containers.add(c);
    }

    public Set<Container> getContainers() {
        return containers;
    }

    //************** CONTENT STUFF ******************************

    public void setContainers(Set<Container> containers) {
        this.containers = containers;
    }

    // ----------------- ListValueSource
    public ListValue[] getValues(Object obj, String fieldName, String tag) {
        if (fieldName.equals("state")) {
            return com.hitorro.basedms.Constants.getStateListValues();
        }

        return null;
    }

    public void serialize(com.hitorro.util.typesystem.HTObjectOutputStream os) throws IOException, StoreException {
        os.writeInt(getSerializationVersion());
        super.serialize(os);

        // version 4
        os.writeString(adapterSource);

        // version 3
        os.writeString(effectiveUser);
        os.writeString(creator);
        os.writeString(realm);

        // version 2
        os.writeLong(identityHash);

        // version 1
        os.writeDate(creationDate);
        os.writeDate(modifiedDate);
        os.writeDate(authoredDate);
        os.writeString(note);
        os.writeString(versionLabel);
        os.writeString(canonicalGuid);
        os.writeVersionedObject(canonical);
        os.writeVersionedObject(nextVersion);
        os.writeVersionedObject(branchVersion);
        os.writeVersionedObject(parentVersion);
        os.writeInt(state);

        os.writeString(content);
        os.writeSetOfBaseType(contents);
        os.writeSetOfBaseType(containers);
        os.writeVersionedObject(owningContainer);
        // Convert to interface type for serialization
        Set<DomainValueIntf> categoriesIntf = new HashSet<DomainValueIntf>(categories);
        os.writeSetOfDomainValue(categoriesIntf);

        os.writeBoolean(shouldIndex);
        // we should not say its indexed on the other side but this may be a simple reload.
        // need to figure out how to deal with reloads of different content
        os.writeBoolean(isIndexed);
        os.writeString(indexName);
    }

    /**
     * @param is
     * @return
     */
    public void deserialize(com.hitorro.util.typesystem.HTObjectInputStream is)
            throws IOException, ClassNotFoundException, StoreException {
        int version = is.readInt();
        super.deserialize(is);
        switch (version) {
            case 4:
                adapterSource = is.readString();
            case 3:
                effectiveUser = is.readString();
                creator = is.readString();
                realm = is.readString();

            case 2:
                identityHash = is.readLong();
            case 1:
                creationDate = is.readDate();
                modifiedDate = is.readDate();
                authoredDate = is.readDate();
                note = is.readString();
                versionLabel = is.readString();
                canonicalGuid = is.readString();
                canonical = (VersionableObject) is.readVersionedObject();
                nextVersion = (VersionableObject) is.readVersionedObject();
                branchVersion = (VersionableObject) is.readVersionedObject();
                parentVersion = (VersionableObject) is.readVersionedObject();

                state = is.readInt();
                // content
                content = is.readString();
                is.readSetOfHTSerializable(contents);
                is.readSetOfHTSerializable(containers);
                owningContainer = (Container) is.readVersionedObject();
                // Read into temp set and convert to embeddable
                Set<DomainValueIntf> tempCategories = new HashSet<DomainValueIntf>();
                is.readSetOfDomainValue(tempCategories);
                setCategories(tempCategories);
                shouldIndex = is.readBoolean();
                isIndexed = is.readBoolean();
                indexName = is.readString();
                break;
        }
    }

    public int getSerializationVersion() {
        return SerializationVersion;
    }

    public Content setStringContent(String domain, String label, String filename, String value, String contentType) {
        ContentType htmlType = ContentTypeCache.getCache().getContentTypeByMimeType(contentType);
        return setStringContent(domain, label, filename, value, htmlType);
    }

    public Content setStringContent(String domain, String label, String filename, String value) {
        ContentType htmlType = ContentTypeCache.getCache().getContentTypeByMimeType("text/html");
        Content c = setStringContent(domain, label, filename, value, htmlType);
        this.getContents().add(c);
        return c;
    }

    public Content setHTSerializableContent(String domain,
                                            String label,
                                            String filename,
                                            com.hitorro.util.typesystem.HTSerializable pts,
                                            ContentType contentType) {
        return setHTSerializableContent(domain, label, filename, pts, contentType, null);
    }

    public Content setHTSerializableContent(String domain,
                                            String label,
                                            String filename,
                                            com.hitorro.util.typesystem.HTSerializable pts,
                                            ContentType contentType,
                                            Store store) {
        return setHTSerializableContent(domain, label, filename, pts, contentType, store, false);
    }

    /**
     * Persist a serialized object as content.
     *
     * @param domain
     * @param label
     * @param filename
     * @param pts
     * @param contentType
     * @return
     */
    public Content setHTSerializableContent(String domain,
                                            String label,
                                            String filename,
                                            com.hitorro.util.typesystem.HTSerializable pts,
                                            ContentType contentType,
                                            Store store,
                                            boolean reStore) {
        Content theContent = null;
        try {
            byte buff[] = com.hitorro.util.typesystem.HTSerializableUtil.getHTSerializableBuffer(pts);
            ByteArrayInputStream ins = new ByteArrayInputStream(buff);
            if (reStore) {
                // attempt to see if the content already exists
                theContent = getContentByConstraint(new TagConstraint(domain, label), true);
                if (theContent != null) {
                    theContent.setContent(filename, ins, contentType);
                    theContent.addCategory(domain, label);
                    return theContent;
                }
            }
            theContent = setContent(filename, contentType, ins, store);
            theContent.addCategory(domain, label);
        } catch (StoreException se) {
            Log.basedms.error("Setting content ", se);
            theContent = null;
        } catch (IOException ioe) {
            Log.basedms.error("Setting content ", ioe);
            theContent = null;
        } catch (CategoryException ce) {
            Log.basedms.error("Setting content ", ce);
            theContent = null;
        }
        return theContent;
    }

    public Content setStringContent(String domain,
                                    String label,
                                    String filename,
                                    String value,
                                    ContentType contentType) {
        return setStringContent(domain, label, filename, value, contentType, null);
    }

    public Content setStringContent(String domain,
                                    String label,
                                    String filename,
                                    String value,
                                    ContentType contentType,
                                    Store store) {
        Content theContent = null;
        try {
            byte[] bytes;
            if (value == null) {
                // we'll treat a null the same as an empty string
                bytes = new byte[0];
            } else {
                bytes = value.getBytes(StringUtil.UTF8Encoding);
            }
            ByteArrayInputStream ins = new ByteArrayInputStream(bytes);
            theContent = setContent(filename, contentType, ins, store);
            theContent.addCategory(domain, label);
        } catch (StoreException se) {
            Log.basedms.error("Setting content ", se);
            theContent = null;
        } catch (IOException ioe) {
            Log.basedms.error("Setting content ", ioe);
            theContent = null;
        } catch (CategoryException ce) {
            Log.basedms.error("Setting content ", ce);
            theContent = null;
        }
        return theContent;
    }

    public com.hitorro.util.typesystem.HTSerializable getHTSerializableContent(String domain, String label) {
        InputStream is = null;
        try {
            Content contRetrieved = getContentByConstraint(new TagConstraint(domain, label), true);
            if (contRetrieved == null) {
                // no such content
                return null;
            }
            is = contRetrieved.getContent();
            return com.hitorro.util.typesystem.HTSerializableUtil.readHTSerializableFromBuffer(is, null);
        } catch (StoreException se) {
            Log.basedms.error("Getting content ", se);
            return null;
        } catch (IOException ioe) {
            Log.basedms.error("Getting content ", ioe);
            return null;
        } finally {
            if (is != null) {
                try {
                    is.close();
                } catch (IOException e) {
                    Log.basedms.error("%s %e", e, e);
                }
            }
        }
    }

    public String getStringContent(String domain, String label) {
        Content contRetrieved = getContentByConstraint(new TagConstraint(domain, label), true);
        return (contRetrieved != null) ? contRetrieved.getStringValue() : null;
    }

    public Content getContentByFileName(String name, boolean ignoreCase) {
        return getContentByConstraint(new FileNameMatchContentConstraint(name, ignoreCase), false);
    }

    public Content getContentByConstraint(HTPredicate<Content> constraint, boolean recurse) {
        return getContentByConstraint(contents, constraint, recurse);
    }

    /**
     * Get all the content that matches the constraint.
     *
     * @param constraint
     * @param recurse
     * @return
     */
    public List<Content> getAllContentByConstraint(HTPredicate<Content> constraint, boolean recurse) {
        List<Content> list = new ArrayList<Content>();
        if (constraint == null) {
            return list;
        }
        getContentsByConstraint(contents, constraint, recurse, list);

        return list;
    }

    public Content setContent(String externalFileName,
                              ContentType type,
                              BaseFile file)
            throws IOException, StoreException {
        Content c = setContentAux(externalFileName);
        c.setContent(externalFileName, file, type);
        return c;
    }

    public Content setContent(String externalFileName,
                              ContentType type,
                              File file)
            throws IOException, StoreException {
        Content c = setContentAux(externalFileName);
        c.setContent(externalFileName, file, type);
        return c;
    }

    public Content createEmptyContent(String externalFileName,
                                      ContentType type,
                                      InputStream is,
                                      Store store)
            throws IOException, StoreException {
        Content c = createEmptyContent(externalFileName, type, store);
        if (c == null) {
            return null;
        }
        c.setContent(externalFileName, is, type);
        return c;
    }

    /**
     * Not the most efficient way to create a zero length file.
     *
     * @param externalFileName
     * @param type
     * @param store
     * @return
     * @throws IOException
     * @throws StoreException
     */
    public Content createZeroLengthContent(String externalFileName,
                                           ContentType type,
                                           Store store)
            throws IOException, StoreException {
        byte b[] = new byte[0];
        ByteArrayInputStream bios = new ByteArrayInputStream(b);
        return setContent(externalFileName, type, bios, store);

    }

    public Content setContent(String externalFileName,
                              ContentType type,
                              InputStream is,
                              Store store)
            throws IOException, StoreException {
        Content c = createEmptyContent(externalFileName, type, store);
        if (c == null) {
            return null;
        }
        c.setContent(externalFileName, is, type);
        return c;
    }

    private Content createEmptyContent(String externalFileName,
                                       ContentType type,
                                       Store store) {
        Content c = setContentAux(externalFileName);
        if (store != null) {
            c.setStoreName(store.getSoftGuid());
        }
        return c;
    }

    public Content setContentLink(String externalFileName, ContentType type) {
        Content c = setContentAux(externalFileName);
        c.setOriginalFileName(externalFileName);
        c.setStoreName(com.hitorro.basedms.StoreUtil.getLinkStore().getSoftGuid());
        c.setContentType(type);
        return c;
    }

    /**
     * Store content link file for an unmanaged file system. This means we have been provided a root to the file system
     * and a file.  We will mask off the root part of the file system and store only the trailing aspect
     *
     * @param file
     * @param type
     * @param fs
     * @return
     * @throws StoreException
     */
    public Content setContentLinkForUnmanagedFileStore(File file, ContentType type, Store fs)
            throws StoreException {
        if (fs == null) {
            throw new StoreException("Store not provided");
        }
        if (!fs.getStoreTypeType().isUnmanagedFileStore()) {
            throw new StoreException(Fmt.S("Store %s is not an unmanaged store", fs.getStoreType()));
        }
        String externalFileName = file.getAbsolutePath();
        String rootPath = fs.getRootPathPath().getAbsolutePath();
        if (!externalFileName.startsWith(rootPath)) {
            throw new StoreException(Fmt.S("File %s is not managed by %s is not an unmanaged store",
                    externalFileName, fs.getStoreType()));
        }
        Content c = setContentAux(externalFileName);
        c.setOriginalFileName(externalFileName);
        // the stored name excludes the full path.
        c.setFileName(externalFileName.substring(rootPath.length()));
        c.setStoreName(fs.getSoftGuid());
        return c;
    }

    @com.hitorro.util.typesystem.annotation.FullTextAttributeMetaInfo(displayName = "content",
            isFullTextIndexable = true, luceneIndexingFilters = "STANDARD,CASE,PORTERSTEM",
            luceneFieldName = "body", stringLiteral = false, allField = true)
    @com.hitorro.util.typesystem.annotation.UiProperties(displayName = "Content", displayType = com.hitorro.util.typesystem.annotation.UiProperties.TextAreaDisplay)
    public String getContent() {
        return content;
    }

    public void setContent(String m_content) {
        this.content = m_content;
    }

    private Content setContentAux(String externalFileName) {
        Content c = getContentByFileName(externalFileName, true);
        if (c != null) {
            // we have to replace the current content and unlink it from this guy.
            // this should deal with the content object being orphaned, and
            c.decrementRefCount();
            contents.remove(c);
        }
        c = new Content();
        getContents().add(c);
        // increment ref count
        c.incrementRefCount();
        return c;
    }

    /**
     * get the first content that matches the criteria
     *
     * @param contents
     * @param constraint
     * @param recurse
     * @return
     */
    private Content getContentByConstraint(Set<Content> contents, HTPredicate<Content> constraint, boolean recurse) {
        if (contents == null) {
            return null;
        }
        Iterator<Content> cont = contents.iterator();
        while (cont.hasNext()) {
            Content c = cont.next();
            if (constraint.test(c)) {
                return c;
            }
            if (recurse) {
                c = getContentByConstraint(c.getRenditions(), constraint, recurse);
                if (c != null) {
                    return c;
                }
            }
        }
        return null;
    }

    /**
     * Get all content that matches a constraint
     *
     * @param contents
     * @param constraint
     * @param recurse
     * @return
     */
    private void getContentsByConstraint(Set<Content> contents, HTPredicate<Content> constraint, boolean recurse, List<Content> l) {
        if (contents == null) {
            return;
        }
        Iterator<Content> cont = contents.iterator();
        while (cont.hasNext()) {
            Content c = cont.next();
            if (constraint.test(c)) {
                l.add(c);
            }
            if (recurse) {
                getContentsByConstraint(c.getRenditions(), constraint, recurse, l);
            }
        }
    }

    @com.hitorro.util.typesystem.annotation.UiProperties(displayName = "Contents", displayType = com.hitorro.util.typesystem.annotation.UiProperties.ContentsDisplay, order = 400)
    public Set<Content> getContents() {
        return contents;
    }
    
    /**
     * Get all content including child renditions recursively.
     * This returns direct content attached to this object plus all renditions
     * of that content, and renditions of those renditions, etc.
     * 
     * @return List of all content including nested renditions
     */
    public java.util.List<Content> getAllContentsRecursively() {
        java.util.List<Content> result = new java.util.ArrayList<>();
        if (contents != null) {
            for (Content content : contents) {
                collectContentRecursively(content, result);
            }
        }
        return result;
    }
    
    /**
     * Helper method to recursively collect content and all its child renditions
     */
    private void collectContentRecursively(Content content, java.util.List<Content> result) {
        // Add the current content
        result.add(content);
        
        // Get child renditions if they exist
        if (content.getRenditions() != null && !content.getRenditions().isEmpty()) {
            for (Content childRendition : content.getRenditions()) {
                // Recursively collect children
                collectContentRecursively(childRendition, result);
            }
        }
    }

    protected void setContents(Set<Content> m_contents) {
        this.contents = m_contents;
    }

    public int removeAllContentWithDomainValue(String domain, String label) {
        return removeAllContentByConstraint(new TagConstraint(domain, label), true);
    }

    public int removeAllContentByConstraint(HTPredicate<Content> constraint, boolean recurse) {
        return removeAllContentByConstraint(contents, constraint, recurse);
    }

    private int removeAllContentByConstraint(Set<Content> contents, HTPredicate<Content> constraint, boolean recurse) {
        int counter = 0;
        if (contents != null) {
            Iterator<Content> cont = contents.iterator();
            while (cont.hasNext()) {
                Content c = cont.next();
                if (constraint.test(c)) {
                    cont.remove();
                    counter++;
                }
                if (recurse) {
                    counter += removeAllContentByConstraint(c.getRenditions(), constraint, recurse);
                }

            }
        }
        return counter;
    }

    void setMinorVersion(VersionableObject so) {
        nextVersion = so;
    }

    public String getAdapterSource() {
        return adapterSource;
    }

    public void setAdapterSource(String adapterSource) {
        this.adapterSource = adapterSource;
    }

    @com.hitorro.util.typesystem.annotation.TypeClassMetaInfo(shortTypeName = "VersionableObjectSearchView",
            isView = true,
            isPersisted = false,
            schemaVersion = SerializationVersion)
    public abstract static class VersionableObjectSearchView {
        public abstract String getTitle();


    }
}
