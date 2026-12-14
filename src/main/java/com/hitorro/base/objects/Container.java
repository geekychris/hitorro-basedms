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

import com.hitorro.basedms.session.DMSSession;
import com.hitorro.util.core.string.Fmt;
import com.hitorro.util.core.string.StringUtil;
import com.hitorro.util.io.StoreException;
import com.hitorro.util.typesystem.BaseSession;
import com.hitorro.util.typesystem.HTObjectInputStream;
import com.hitorro.util.typesystem.HTObjectOutputStream;
import com.hitorro.util.typesystem.annotation.TypeClassMetaInfo;
import com.hitorro.util.typesystem.annotation.UiProperties;
import org.hibernate.query.Query;

import jakarta.persistence.*;

import java.io.IOException;
import java.util.Iterator;
import java.util.List;
import java.util.Set;

/**
 */

@Entity
@Table(name = "container_t")
@PrimaryKeyJoinColumn(name = "system_id")
@TypeClassMetaInfo(shortTypeName = TypeClassMetaInfo.Container,
        isView = false,
        isPersisted = true,
        schemaVersion = Container.SerializationVersion)
public class Container extends VersionableObject {
    public static final int SerializationVersion = 1;

    @Column(name = "queryString", nullable = false)
    private String queryString;
    
    @Column(name = "description")
    private String description;
    
    // no member for contained - get that data from the contained object side
    // we use the contained field only for hql queries.  Note that since we have containers that hold hundreds of
    // thousands of items (potentially) accessing the contained field from the container end would be bad
    
    @ManyToMany(mappedBy = "containers", fetch = FetchType.LAZY, cascade = {CascadeType.PERSIST, CascadeType.MERGE})
    private Set<VersionableObject> contained;

    public Container() {
        // needed for serialization and hybernate
    }

    private static final java.util.regex.Pattern OrderBy =
            java.util.regex.Pattern.compile("[A-Za-z_][A-Za-z0-9_.]*(\\s+(asc|desc))?(\\s*,\\s*[A-Za-z_][A-Za-z0-9_.]*(\\s+(asc|desc))?)*",
                    java.util.regex.Pattern.CASE_INSENSITIVE);

    /** The default query a container is created with, optionally followed by " order by ...". */
    private static final java.util.regex.Pattern DefaultQueryWithOrderBy = java.util.regex.Pattern.compile(
            "(from [A-Za-z_][A-Za-z0-9_.$]* s join s\\.containers c where c\\.id = :id) order by (.+)");

    /**
     * @param orderBy attribute names with optional asc/desc, comma separated, e.g. {@code "title desc"} or
     *                {@code "s.title desc"}; null or empty for none. An unqualified name is taken as an attribute of
     *                the contained object ({@code s}). Anything else is rejected, since it ends up in the query text.
     */
    public Container(Class minimimalClassConstraint, String orderBy) {
        String base = Fmt.S("from %s s join s.containers c where c.id = :id", minimimalClassConstraint.getCanonicalName());
        if (orderBy == null || orderBy.isBlank()) {
            queryString = base;
        } else if (OrderBy.matcher(orderBy.strip()).matches()) {
            queryString = base + " order by " + qualifyOrderBy(orderBy.strip());
        } else {
            throw new IllegalArgumentException("invalid orderBy: " + orderBy);
        }
    }

    /**
     * Prefix every unqualified attribute in an order-by list with the contained object's alias {@code s}. The query
     * joins the container ({@code c}), so a bare {@code id} is ambiguous and Hibernate refuses the whole query
     * ("Ambiguous unqualified attribute reference 'id'"). Folder and Forum order by {@code "id"}.
     */
    static String qualifyOrderBy(String orderBy) {
        StringBuilder out = new StringBuilder();
        for (String term : orderBy.split(",")) {
            String t = term.strip();
            if (out.length() > 0) {
                out.append(", ");
            }
            out.append(t.indexOf('.') < 0 ? "s." + t : t);
        }
        return out.toString();
    }

    /**
     * The stored query, with the order-by of a default query qualified. Containers created by 4.3.0 stored
     * {@code "... where c.id = :id order by id"}; this repairs those rows when they are read back.
     */
    String effectiveQueryString() {
        if (queryString == null) {
            return null;
        }
        java.util.regex.Matcher m = DefaultQueryWithOrderBy.matcher(queryString.strip());
        if (m.matches() && OrderBy.matcher(m.group(2).strip()).matches()) {
            return m.group(1) + " order by " + qualifyOrderBy(m.group(2).strip());
        }
        return queryString;
    }

    public Query getQuery(BaseSession sess) {
        return getQuery(sess, effectiveQueryString());
    }

    public Query getQueryWithAppend(DMSSession sess, String appendMe) {
        return getQuery(sess, StringUtil.strcat(effectiveQueryString(), " ", appendMe));
    }

    public Query getQuery(BaseSession sess, String queryString) {
        DMSSession dms = (DMSSession) sess;
        // createQuery adds the principal's read filter when security is on
        // The default query ("from X s join s.containers c ...") has no select clause. Hibernate 6
        // returned the root entity for it; Hibernate 7 needs the result type to do the same.
        Query q = hasSelectClause(queryString)
                ? dms.createQuery(queryString)
                : dms.createQuery(queryString, VersionableObject.class);
        q.setParameter("id", this.getId());
        return q;
    }

    static boolean hasSelectClause(String hql) {
        return hql != null && hql.stripLeading().regionMatches(true, 0, "select", 0, 6);
    }

    public int removeCategoryFromAllSubordinates(BaseSession session) {
        Iterator<Object[]> iter = getIterator(session);
        int hitCounter = 0;
        while (iter.hasNext()) {
            Object[] a = iter.next();
            VersionableObject so = (VersionableObject) a[0];
            so.removeContainer(this);
            session.saveOrUpdate(so);
            hitCounter++;
        }
        return hitCounter;
    }

    public Iterator<Object[]> getIterator() {
        return getIterator(getSession());
    }

    public Iterator<Object[]> getIterator(BaseSession sess) {
        return (Iterator<Object[]>) getQuery(sess).stream().iterator();
    }

    /**
     * THIS METHOD ASSUMES YOU HAVE SET A SESSION ON THIS OBJECT
     *
     * @return
     */
    public List<VersionableObject> getList() {
        return getList(getSession());
    }

    public List<VersionableObject> getList(BaseSession sess) {
        return (List<VersionableObject>) getQuery(sess).list();
    }

    String getQueryString() {
        return queryString;
    }

    public void setQueryString(String q) {
        queryString = q;
    }

    public String getDescription() {
        return description;
    }

    public void setDescription(String desc) {
        description = desc;
    }

    @UiProperties(displayName = "System Id", displayType = UiProperties.TextFieldDisplay)
    public Long getId() {
        return id;
    }

    public void setId(Long id) {
        this.id = id;
    }

    public Set<VersionableObject> getContained() {
        // no implementation - get the relationship from the containee's side
        return null;
    }

    public void setContained(Set<VersionableObject> vals) {
        // no implementation because we don't actually want to set the contained from here.
    }

    public void copy(VersionableObject orig) {
        super.copy(orig);
        Container origD = (Container) orig;
        description = origD.description;
        queryString = origD.queryString;
        // no contained field - see comment above
    }

    public void serialize(HTObjectOutputStream os) throws IOException, StoreException {
        os.writeInt(getSerializationVersion());
        super.serialize(os);
        os.writeString(description);
        os.writeString(queryString);
        // no contained field - see comment above
    }

    /**
     * @param os
     * @throws IOException
     * @throws ClassNotFoundException
     */
    public void deserialize(HTObjectInputStream os)
            throws IOException, ClassNotFoundException, StoreException {
        int version = os.readInt();
        super.deserialize(os);

        switch (version) {
            case 1:
                description = os.readString();
                queryString = os.readString();
        }
    }
}
