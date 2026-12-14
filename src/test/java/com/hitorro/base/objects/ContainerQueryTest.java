package com.hitorro.base.objects;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Container queries without a select clause get an explicit result type on Hibernate 7. */
class ContainerQueryTest {

    @Test
    void detectsSelectClause() {
        assertFalse(Container.hasSelectClause("from com.hitorro.base.objects.VersionableObject s join s.containers c where c.id = :id"));
        assertFalse(Container.hasSelectClause("  FROM Document d"));
        assertTrue(Container.hasSelectClause("select s from VersionableObject s join s.containers c"));
        assertTrue(Container.hasSelectClause("  SELECT s, c from VersionableObject s join s.containers c"));
        assertFalse(Container.hasSelectClause(null));
    }

    @Test
    void orderByIsPartOfTheQueryAndTheFormatBugIsFixed() {
        // the format string had one %s for two arguments, so orderBy was silently dropped
        Container c = new Container(VersionableObject.class, "s.title desc");
        assertEquals("from com.hitorro.base.objects.VersionableObject s join s.containers c where c.id = :id order by s.title desc",
                c.getQueryString());
        assertEquals("from com.hitorro.base.objects.VersionableObject s join s.containers c where c.id = :id",
                new Container(VersionableObject.class, null).getQueryString());
        assertEquals("from com.hitorro.base.objects.VersionableObject s join s.containers c where c.id = :id order by s.title, s.id desc",
                new Container(VersionableObject.class, "s.title, s.id desc").getQueryString());
    }

    @Test
    void anUnqualifiedOrderByIsQualifiedWithTheContainedAlias() {
        // Folder and Forum order by "id"; next to the join on the container a bare id is ambiguous (4.3.0 regression)
        assertEquals("from com.hitorro.base.objects.VersionableObject s join s.containers c where c.id = :id order by s.id",
                new Folder().getQueryString());
        assertEquals("from com.hitorro.base.objects.VersionableObject s join s.containers c where c.id = :id order by s.title desc, s.id",
                new Container(VersionableObject.class, "title desc,id").getQueryString());
        assertEquals("s.title asc, c.id", Container.qualifyOrderBy("title asc , c.id"));
    }

    @Test
    void aQueryStoredBy430IsQualifiedWhenUsed() {
        Container c = new Folder();
        String stored = "from com.hitorro.base.objects.VersionableObject s join s.containers c where c.id = :id order by id";
        c.setQueryString(stored);
        assertEquals(stored.replace("order by id", "order by s.id"), c.effectiveQueryString());
        // a custom query is left alone
        c.setQueryString("select s from Document s join s.containers c where c.id = :id order by s.title");
        assertEquals("select s from Document s join s.containers c where c.id = :id order by s.title", c.effectiveQueryString());
    }

    @Test
    void anInvalidOrderByIsRejected() {
        for (String bad : new String[]{"title; drop table x", "s.title desc, (select 1)", "1", "s.title descending", "s.title' or '1'='1"}) {
            assertThrows(IllegalArgumentException.class, () -> new Container(VersionableObject.class, bad), bad);
        }
    }
}
