package com.hitorro.basedms.folder;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class PageTest {
    @Test
    void carriesItemsTotalAndPosition() {
        Page<String> p = new Page<>(List.of("a", "b"), 7, 1, 2);
        assertEquals(List.of("a", "b"), p.items());
        assertEquals(7, p.total());
        assertEquals(1, p.page());
        assertEquals(2, p.size());
    }
}
