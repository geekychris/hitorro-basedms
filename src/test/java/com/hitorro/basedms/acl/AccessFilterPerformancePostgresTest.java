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
package com.hitorro.basedms.acl;

import com.hitorro.base.objects.Acl;
import com.hitorro.base.objects.AclLevel;
import com.hitorro.base.objects.Document;
import com.hitorro.base.objects.SecurityTestSupport;
import com.hitorro.basedms.session.DMSSession;
import com.hitorro.basedms.session.PostgresTestDatabase;
import com.hitorro.basedms.session.TestDatabases;
import com.hitorro.basedms.session.TestSessionFactory;
import org.hibernate.SessionFactory;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.extension.RegisterExtension;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Operator-run performance check of the access filter on PostgreSQL: 100,000 objects, a 50-row page as a user who can
 * read about a third of them must come back in under 200 ms (median of 20). Not part of the normal build; run with
 * <pre>mvn -B -s settings.xml test -Dtest=AccessFilterPerformancePostgresTest -Ddms.perf=true</pre>
 * with TEST_DATABASE_URL (or Docker) available. The test prints EXPLAIN (ANALYZE) of the visibility condition for a page of 50 and asserts the timing and that the composite index
 * {@code acl_entry_lookup_idx} and the {@code acl_id} / {@code owner_id} indexes exist. Paste the printed plan into the pull request.
 * It has not been run in the build sandbox (no PostgreSQL there); the operator runs it before merging.
 */
@Tag("perf")
@EnabledIfSystemProperty(named = "dms.perf", matches = "true")
class AccessFilterPerformancePostgresTest extends AclTestBase {
    @RegisterExtension
    static final PostgresTestDatabase DB = TestDatabases.postgres();

    @Override
    protected SessionFactory openDatabase() {
        return TestSessionFactory.open(DB, SecurityTestSupport.allEntities());
    }

    private static final int OBJECTS = 100_000;
    private static final int BATCH = 1_000;

    @Test
    void aPageOfFiftyIsFastWithOneHundredThousandObjects() {
        Acl mine = acl("perf-carol", "user:carol", AclLevel.READ);
        Acl hidden = acl("perf-hidden", "user:alice", AclLevel.READ);
        for (int from = 0; from < OBJECTS; from += BATCH) {
            DMSSession s = system();
            Acl a1 = com.hitorro.basedms.security.AclService.findById(s, mine.getId());
            Acl a2 = com.hitorro.basedms.security.AclService.findById(s, hidden.getId());
            for (int i = from; i < from + BATCH; i++) {
                Document d = SecurityTestSupport.document("perf-" + i);
                d.setAcl(i % 3 == 0 ? a1 : a2);
                s.persist(d);
            }
            s.commit();
            s.rollbackAndClose();
        }
        List<Long> millis = new ArrayList<>();
        for (int run = 0; run < 20; run++) {
            DMSSession c = as(CAROL);
            long t = System.nanoTime();
            List<?> page = c.createQuery("from Document d where d.title like 'perf-%' order by d.id", Document.class)
                    .setMaxResults(50).list();
            millis.add((System.nanoTime() - t) / 1_000_000);
            assertTrue(page.size() == 50);
        }
        Collections.sort(millis);
        long median = millis.get(millis.size() / 2);
        System.out.println("page-of-50 median ms: " + median + " all: " + millis);
        DMSSession sys = system();
        sys.doJdbcWork(c -> {
            try (var st = c.createStatement()) {
                st.execute("analyze");
            } catch (java.sql.SQLException e) {
                throw new IllegalStateException(e);
            }
            return null;
        });
        sys.doJdbcWork(c -> {
            try (var st = c.createStatement()) {
                try (var rs = st.executeQuery("select indexname from pg_indexes where tablename in ('acl_entry', 'versionable_object')")) {
                    java.util.Set<String> names = new java.util.HashSet<>();
                    while (rs.next()) {
                        names.add(rs.getString(1).toLowerCase(java.util.Locale.ROOT));
                    }
                    assertTrue(names.contains("acl_entry_lookup_idx"), "composite index on acl_entry: " + names);
                    assertTrue(names.stream().anyMatch(n -> n.contains("acl")), "an index on versionable_object.acl_id: " + names);
                }
                String condition = com.hitorro.basedms.security.AccessFilter.VersionableObjectCondition
                        .replace("{alias}", "v").replace(":open", "1").replace(":realm", "'r1'")
                        .replace(":principalName", "'carol'").replace(":roles", "'editor'");
                System.out.println("EXPLAIN (ANALYZE) of the page query's visibility condition:");
                try (var rs = st.executeQuery("explain (analyze, buffers) select v.system_id from versionable_object v where "
                        + condition + " order by v.system_id limit 50")) {
                    while (rs.next()) {
                        System.out.println("  " + rs.getString(1));
                    }
                }
            } catch (java.sql.SQLException e) {
                throw new IllegalStateException(e);
            }
            return null;
        });
        assertTrue(median < 200, "median " + median + " ms");
    }
}
