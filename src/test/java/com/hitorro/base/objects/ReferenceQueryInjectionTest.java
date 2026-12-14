package com.hitorro.base.objects;

import com.hitorro.basedms.session.DMSSession;
import com.hitorro.basedms.session.DbMatrixTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Reference.getReferences binds its values: a quote in a guid cannot change the query, and the type filter works.
 * H2 here, PostgreSQL and MySQL in the subclasses.
 */
class ReferenceQueryInjectionTest extends DbMatrixTest {

    private String from;
    private String to;

    @BeforeEach
    void freshGuids() {
        // one instance runs all the tests (per-class lifecycle on a shared database): every test has its own rows
        from = "so:" + UUID.randomUUID();
        to = "so:" + UUID.randomUUID();
    }

    private Reference ref(String from, String to, String type) {
        Reference r = new Reference();
        r.setFromGuid(from);
        r.setToGuid(to);
        r.setRefType(type);
        r.setDate(new java.util.Date());
        DMSSession s = newSession();
        s.persist(r);
        s.commit();
        return r;
    }

    private List<Reference> find(String f, String t, String type) {
        DMSSession s = newSession();
        try {
            return Reference.getReferences(f, t, type, s);
        } finally {
            s.rollbackAndClose();
        }
    }

    @Test
    void anExistingReferenceIsFoundForNormalGuids() {
        ref(from, to, "share");
        assertEquals(1, find(from, to, null).size());
        assertEquals(1, find(from, to, "share").size());
    }

    @Test
    void aQuoteInAGuidCannotChangeTheQuery() {
        ref(from, to, "share");
        // the classic: with string concatenation this is "... fromGuid='x' or '1'='1' and toGuid='...'" and matches rows
        assertTrue(find("x' or '1'='1", to, null).isEmpty());
        assertTrue(find(from, "x' or '1'='1", null).isEmpty());
        assertTrue(find("x' or '1'='1", "y' or '1'='1", "share").isEmpty());
        assertTrue(find("'; drop table reference; --", to, null).isEmpty());
        // the table is still there and the row is intact
        assertEquals(1, find(from, to, null).size());
    }

    @Test
    void aGuidWithAQuoteIsFoundAsAValue() {
        String odd = "so:o'brien-" + UUID.randomUUID();
        ref(odd, to, "share");
        assertEquals(1, find(odd, to, null).size());
    }

    @Test
    void typeFiltersOnRefTypeWhenGivenAndNotWhenNull() {
        ref(from, to, "share");
        ref(from, to, "link");
        assertEquals(2, find(from, to, null).size());
        assertEquals(1, find(from, to, "share").size());
        assertEquals("share", find(from, to, "share").get(0).getRefType());
        assertEquals(1, find(from, to, "link").size());
        assertTrue(find(from, to, "nothing").isEmpty());
        assertTrue(find(from, to, "x' or '1'='1").isEmpty());
    }

    @Test
    void assertReferenceCountsOnlyTheType() {
        String f = "so:" + UUID.randomUUID();
        ref(f, to, "share");
        assertEquals(1, Reference.assertReference(f, to, "share"));
        assertEquals(0, Reference.assertReference(f, to, "link"));
    }
}
