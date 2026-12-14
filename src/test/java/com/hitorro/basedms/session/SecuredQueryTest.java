package com.hitorro.basedms.session;

import jakarta.persistence.NoResultException;
import org.hibernate.query.Query;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.List;
import java.util.Optional;
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** HITORRO-80: the post-filter proxy drops rows the predicate refuses, whatever result method is used. */
class SecuredQueryTest {
    private static final Predicate<Object> NOT_DENIED = o -> !"denied".equals(o);

    @SuppressWarnings("unchecked")
    private static Query<Object> fake(List<Object> rows) {
        return (Query<Object>) Proxy.newProxyInstance(SecuredQueryTest.class.getClassLoader(), new Class<?>[] {Query.class},
                (proxy, m, args) -> switch (m.getName()) {
                    case "list", "getResultList" -> rows;
                    case "stream", "getResultStream" -> rows.stream();
                    case "uniqueResult", "getSingleResult", "getSingleResultOrNull" -> rows.isEmpty() ? null : rows.get(0);
                    case "uniqueResultOptional" -> rows.isEmpty() ? Optional.empty() : Optional.of(rows.get(0));
                    case "setMaxResults" -> proxy;
                    case "toString" -> "fake";
                    case "hashCode" -> 1;
                    case "equals" -> proxy == args[0];
                    default -> throw new UnsupportedOperationException(m.getName());
                });
    }

    @Test
    void listAndStreamDropDeniedRows() {
        Query<Object> q = SecuredQuery.wrap(fake(List.of("a", "denied", "b")), NOT_DENIED);
        assertEquals(List.of("a", "b"), q.list());
        assertEquals(List.of("a", "b"), q.getResultList());
        assertEquals(List.of("a", "b"), q.stream().toList());
    }

    @Test
    void columnsAreCheckedIndividually() {
        Query<Object> q = SecuredQuery.wrap(fake(List.of(new Object[] {"a", "b"}, new Object[] {"a", "denied"})), NOT_DENIED);
        assertEquals(1, q.list().size());
    }

    @Test
    void singleResultsOfDeniedRowsLookEmpty() {
        Query<Object> q = SecuredQuery.wrap(fake(List.of("denied")), NOT_DENIED);
        assertNull(q.uniqueResult());
        assertTrue(q.uniqueResultOptional().isEmpty());
        assertThrows(NoResultException.class, q::getSingleResult);
    }

    @Test
    void fluentSettersKeepTheWrapper() {
        Query<Object> q = SecuredQuery.wrap(fake(List.of("denied")), NOT_DENIED);
        assertSame(q, q.setMaxResults(5));
    }

    @Test
    void scrollIsRefused() {
        Query<Object> q = SecuredQuery.wrap(fake(List.of("a")), NOT_DENIED);
        assertThrows(SecurityException.class, () -> q.scroll());
    }
}
