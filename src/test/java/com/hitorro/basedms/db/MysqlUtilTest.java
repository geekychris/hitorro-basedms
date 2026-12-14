package com.hitorro.basedms.db;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** MysqlUtil returns SQL text, so a value that is not a date or a period is rejected rather than quoted. */
class MysqlUtilTest {
    @Test
    void validDatesAndPeriodsProduceSql() {
        assertEquals(" unix_timestamp('2026-12-14') ", MysqlUtil.toTimestamp("2026-12-14"));
        assertTrue(MysqlUtil.toDateInterval("2026/12/14", "day", 3).contains("INTERVAL 3 DAY"));
        assertTrue(MysqlUtil.getFirstDayOfWeek("2026-12-14 10:00:00").startsWith("DATE_SUB('2026-12-14 10:00:00'"));
    }

    @Test
    void injectionAttemptsAreRejected() {
        assertThrows(IllegalArgumentException.class, () -> MysqlUtil.toTimestamp("2026-12-14') or ('1'='1"));
        assertThrows(IllegalArgumentException.class, () -> MysqlUtil.toDateInterval("2026-12-14", "DAY) or (1=1", 1));
        assertThrows(IllegalArgumentException.class, () -> MysqlUtil.toDateInterval("x'", "DAY", 1));
        assertThrows(IllegalArgumentException.class, () -> MysqlUtil.getFirstDayOfWeek(null));
    }
}
