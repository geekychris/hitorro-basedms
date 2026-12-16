package com.hitorro.basedms;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;

/** HITORRO-84: reset() is public, idempotent and safe before first use. */
class StoreUtilResetTest {
    @Test
    void resetIsIdempotentAndSafeBeforeFirstUse() {
        assertDoesNotThrow(StoreUtil::reset);
        assertDoesNotThrow(StoreUtil::reset);
    }
}
