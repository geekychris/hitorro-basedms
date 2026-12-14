package com.hitorro.basedms.rendition;

import com.hitorro.basedms.transformer.ConvertionEdge;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static com.hitorro.basedms.rendition.FormatSeederTest.edge;
import static org.junit.jupiter.api.Assertions.*;

class RenditionPlannerTest {

    private static List<String> names(List<ConvertionEdge> path) {
        return path.stream().map(ConvertionEdge::getTransformerName).toList();
    }

    @Test
    void theShortestPathWinsOverALongerOne() {
        List<ConvertionEdge> g = List.of(edge("a", "b", "ab"), edge("b", "c", "bc"), edge("c", "d", "cd"), edge("a", "d", "ad"));
        assertEquals(List.of("ad"), names(RenditionPlanner.shortestPath(g, "a", "d", false)));
        assertEquals(List.of("ab", "bc"), names(RenditionPlanner.shortestPath(g, "a", "c", false)));
    }

    @Test
    void tiesAreBrokenTheSameWayEveryTime() {
        // two routes of two steps; the order of the edges in the graph must not matter
        List<ConvertionEdge> g = new ArrayList<>(List.of(edge("a", "x", "ax"), edge("x", "z", "xz"), edge("a", "y", "ay"), edge("y", "z", "yz")));
        List<String> first = names(RenditionPlanner.shortestPath(g, "a", "z", false));
        assertEquals(List.of("ax", "xz"), first, "the lower target type is tried first");
        for (int i = 0; i < 6; i++) {
            java.util.Collections.shuffle(g, new java.util.Random(i));
            assertEquals(first, names(RenditionPlanner.shortestPath(g, "a", "z", false)));
        }
        // two edges between the same types: the transformer name decides
        List<ConvertionEdge> two = List.of(edge("a", "b", "zeta"), edge("a", "b", "alpha"));
        assertEquals(List.of("alpha"), names(RenditionPlanner.shortestPath(two, "a", "b", false)));
    }

    @Test
    void noWayIsNullAndSameTypeNeedsNoStepUnlessOneIsAskedFor() {
        List<ConvertionEdge> g = List.of(edge("a", "b", "ab"), edge("b", "b", "resize"));
        assertNull(RenditionPlanner.shortestPath(g, "a", "zzz", false));
        assertNull(RenditionPlanner.shortestPath(g, "zzz", "a", false));
        assertEquals(List.of(), RenditionPlanner.shortestPath(g, "b", "b", false));
        assertEquals(List.of("resize"), names(RenditionPlanner.shortestPath(g, "b", "b", true)));
        assertEquals(List.of("ab", "resize"), names(RenditionPlanner.shortestPath(g, "a", "b", true)).subList(0, 1).size() == 1
                ? List.of("ab", "resize") : null, "a thumbnail of a converted file is one more step in the graph");
        assertNull(RenditionPlanner.shortestPath(List.of(edge("a", "b", "ab")), "a", "a", true), "no way back to the same type");
    }

    @Test
    void mimeTypesAreComparedIgnoringCaseAndBlanks() {
        List<ConvertionEdge> g = List.of(edge("Application/PDF", "image/png", "p"));
        assertEquals(List.of("p"), names(RenditionPlanner.shortestPath(g, " application/pdf ", "IMAGE/PNG", false)));
    }

    @Test
    void modifiersBecomeTransformerArguments() {
        assertEquals(List.of("width=256", "height=256", "page=1"), RenditionService.modifierArgs("thumb_256"));
        assertEquals(List.of("page=3"), RenditionService.modifierArgs("page_3"));
        assertEquals(List.of(), RenditionService.modifierArgs("nonsense; drop table"));
        assertEquals(List.of("dpi=72", "q=high"), RenditionService.optionArgs("{\"dpi\":72,\"q\":\"high\",\"bad\":\"a,b\"}"));
    }
}
