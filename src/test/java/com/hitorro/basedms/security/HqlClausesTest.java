package com.hitorro.basedms.security;

import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

/** The HQL scanner behind the realm filter: what it must ignore, what it must refuse. */
class HqlClausesTest {
    private static final RealmSecurityService SVC = RealmSecurityService.INSTANCE;
    private static final DMSPrincipal ALICE = new DMSPrincipal("alice", "alice", Set.of(), "r1");
    private static final DMSPrincipal ADMIN = new DMSPrincipal("root", "root", Set.of("admin"), null);

    private static String filter(String hql) {
        return SVC.applyReadFilter(hql, null, ALICE);
    }

    @Test
    void subqueries() {
        String f = filter("from Document d where d.id in (select o.id from Other o where o.x = 1 order by o.y) order by d.id");
        assertEquals("from Document d where (d.id in (select o.id from Other o where o.x = 1 order by o.y)) and "
                + "((d.realm = :__secRealm or d.realm is null)) order by d.id", f);
        // a subquery with its own where but none outside: the predicate lands on the outer query
        String g = filter("from Document d where exists (select 1 from Other o where o.x = d.x)");
        assertTrue(g.endsWith(") and ((d.realm = :__secRealm or d.realm is null))"), g);
        // only a subquery in the select list
        String h = filter("select (select count(o) from Other o where o.x = 1) from Document d");
        assertTrue(h.endsWith("from Document d where (d.realm = :__secRealm or d.realm is null)"), h);
    }

    @Test
    void unionAndSetOperations() {
        for (String op : new String[]{"union", "union all", "intersect", "except", "UNION"}) {
            String q = "select d.id from Document d " + op + " select e.id from Document e";
            assertTrue(HqlClauses.hasSetOperation(q), op);
            assertThrows(SecurityException.class, () -> filter(q), op);
            assertSame(q, SVC.applyReadFilter(q, null, ADMIN));
        }
        // inside parentheses it belongs to a subquery
        String sub = "from Document d where d.id in (select a.id from A a union select b.id from B b)";
        assertFalse(HqlClauses.hasSetOperation(sub));
        assertTrue(filter(sub).contains("realm"));
        // a word that merely contains it
        assertFalse(HqlClauses.hasSetOperation("from Document d where d.unionId = 1 and d.exceptions = 2"));
    }

    @Test
    void quotedKeywordsAndEscapes() {
        String f = filter("from Document d where d.title = 'where x order by y from z' order by d.id");
        assertEquals("from Document d where (d.title = 'where x order by y from z') and "
                + "((d.realm = :__secRealm or d.realm is null)) order by d.id", f);
        String g = filter("from Document d where d.title = 'it''s a where' and d.x = 1");
        assertTrue(g.startsWith("from Document d where (d.title = 'it''s a where' and d.x = 1) and ("), g);
        String h = filter("from Document d where d.\"order\" = 1 order by d.id");
        assertTrue(h.contains("where (d.\"order\" = 1) and ("), h);
        String i = filter("from Document d where d.\"a\"\"where\" = 1");
        assertTrue(i.contains("(d.\"a\"\"where\" = 1) and ("), i);
        // a backslash inside a quote is read differently by Hibernate and by us: refuse
        assertThrows(SecurityException.class, () -> filter("from Document d where d.title = '\\' or 1=1 --'"));
    }

    @Test
    void comments() {
        String f = filter("from Document d -- where 1 = 1 (\n where d.x = 1 /* order by ) */ order by d.id");
        assertEquals("from Document d -- where 1 = 1 (\n where (d.x = 1 /* order by ) */) and "
                + "((d.realm = :__secRealm or d.realm is null)) order by d.id", f);
        // a line comment at the end must not swallow the predicate
        String g = filter("from Document d where d.x = 1 -- trailing");
        assertTrue(g.contains("-- trailing\n) and ((d.realm"), g);
        String h = filter("from Document d -- trailing");
        assertTrue(h.contains("-- trailing\nwhere (d.realm"), h);
        String s = filter("from Document d // slash comment\n order by d.id");
        assertTrue(s.contains("where (d.realm = :__secRealm or d.realm is null) order by d.id"), s);
        // an unterminated block comment would swallow the predicate: refuse, and do not hang
        assertThrows(SecurityException.class, () -> filter("from Document d where d.x = 1 /* order by"));
        assertThrows(SecurityException.class, () -> filter("from Document d where d.x = 1 /*"));
        assertSame("from Document d /* x */", SVC.applyReadFilter("from Document d /* x */", null, ADMIN));
        assertEquals("d", HqlClauses.rootAlias("from Document /* c */ as /* c */ d"));
    }

    @Test
    void nestedParenthesesAndIdentifiers() {
        String deep = "from Document d where (((d.a = 1) or ((d.b = 2 and (d.c = 3))))) order by d.id";
        assertEquals("from Document d where ((((d.a = 1) or ((d.b = 2 and (d.c = 3)))))) and ("
                + "(d.realm = :__secRealm or d.realm is null)) order by d.id", filter(deep));
        // a stray ')' could end the wrapper early (where a) or (1=1 ...): refuse
        assertThrows(SecurityException.class, () -> filter("from Document d where d.a = 1) or (1 = 1"));
        assertThrows(SecurityException.class, () -> filter("from Document d where (d.a = 1"));
        // identifiers that contain keywords
        String ids = filter("select d.orderId, d.fromDate, d.group_name from Document as wherever where d.x = 1");
        assertTrue(ids.contains("where (d.x = 1) and ((wherever.realm = :__secRealm"), ids);
        // extract(year from d) is inside parentheses
        String ex = filter("select extract(year from d.created) from Document d");
        assertTrue(ex.endsWith("from Document d where (d.realm = :__secRealm or d.realm is null)"), ex);
        // fetch after join is part of the join
        String jf = filter("from Document d left join fetch d.contents order by d.id");
        assertEquals("from Document d left join fetch d.contents where (d.realm = :__secRealm or d.realm is null) order by d.id", jf);
    }

    @Test
    void rootEntityAndAlias() {
        assertEquals("Document", HqlClauses.rootEntity("from Document d"));
        assertEquals("d", HqlClauses.rootAlias("from Document d"));
        assertEquals("d", HqlClauses.rootAlias("from Document as d where 1=1"));
        assertEquals("com.hitorro.base.objects.Document", HqlClauses.rootEntity("select d.guid from com.hitorro.base.objects.Document d"));
        assertNull(HqlClauses.rootAlias("from Document"));
        assertNull(HqlClauses.rootAlias("from Document where x = 1"));
        assertNull(HqlClauses.rootAlias("from Document order by x"));
        assertNull(HqlClauses.rootAlias("from Document join x.y z"));
        assertEquals("s", HqlClauses.rootAlias("select s from VersionableObject s join s.containers c"));
        assertEquals("f", HqlClauses.rootAlias("select f from Folder as f"));
        assertNull(HqlClauses.rootEntity("select 1"));
        assertTrue(HqlClauses.analyse("from Document d join d.x y").joins());
        assertTrue(HqlClauses.analyse("from Document d, Other o").joins());
        assertFalse(HqlClauses.analyse("from Document d where d.x in (select 1 from A a join a.b)").joins());
        // an un-aliased root next to a join cannot be qualified
        assertThrows(SecurityException.class, () -> filter("from Document join contents c"));
        // a from clause that is not an entity
        assertThrows(SecurityException.class, () -> filter("from (select d from Document d) x"));
        assertThrows(SecurityException.class, () -> filter("with x as (select 1) select 1 from x"));
        assertThrows(SecurityException.class, () -> filter("select 1"));
    }

    @Test
    void joinsSelectOnlyEntityAliases() {
        assertTrue(filter("select d from Document d join d.x y").contains("realm"));
        assertTrue(filter("select distinct d, y from Document d, Other y").contains("realm"));
        assertTrue(filter("from Document d join d.x y").contains("realm"));
        assertTrue(filter("select d.title from Document d where d.x = 1").contains("realm"));
        // expressions of the root alias only are fine with a join: the root carries the predicate
        assertTrue(filter("select count(d) from Document d join d.x y where y.z = 1").contains("realm"));
        assertTrue(filter("select d.id, max(d.size) as biggest, type(d) from Document d, Other y").contains("realm"));
        for (String q : new String[]{"select y.title from Document d join d.x y", "select d, y.id from Document d, Other y",
                "select count(y) from Document d, Other y", "select d -- c\n from Document d, Other y",
                "select new Foo(y) from Document d, Other y", "select d.id as y, y.id from Document d, Other y",
                "select count(d) + y.n from Document d, Other y", "select d.x = :p from Document d, Other y",
                "select 'a' || y.n from Document d, Other y"}) {
            assertThrows(SecurityException.class, () -> filter(q), q);
            assertThrows(SecurityException.class, () -> SVC.applyReadFilter(q, null, ALICE, e -> false), q);
            assertSame(q, SVC.applyReadFilter(q, null, ADMIN));
        }
    }

    @Test
    void entityWithoutARealmIsLeftAlone() {
        String q = "from ApiToken t where t.prefix = :a";
        assertSame(q, SVC.applyReadFilter(q, null, ALICE, e -> !e.equals("ApiToken")));
        assertNotEquals(q, SVC.applyReadFilter(q, null, ALICE, e -> true));
        // set operations are refused even then
        assertThrows(SecurityException.class,
                () -> SVC.applyReadFilter("from ApiToken t union from ApiToken u", null, ALICE, e -> false));
    }

    @Test
    void addWhereKeepsOrBlocksSafe() {
        assertEquals("from Document d where (d.a = 1 or d.b = 2) and (P)",
                HqlClauses.addWhere("from Document d where d.a = 1 or d.b = 2", "P"));
        assertEquals("from Document d where P group by d.x having count(d) > 1 order by d.x",
                HqlClauses.addWhere("from Document d group by d.x having count(d) > 1 order by d.x", "P"));
        assertEquals("from Document d where P limit 5", HqlClauses.addWhere("from Document d limit 5", "P"));
        assertEquals("from Document d where P offset 5", HqlClauses.addWhere("from Document d offset 5", "P"));
        assertEquals("from Document d where P", HqlClauses.addWhere("from Document d   ", "P"));
    }
}
