package com.hitorro.basedms.containment;

import com.hitorro.base.objects.VersionableObject;
import com.hitorro.basedms.session.DMSSession;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

/** The structure read says how each child is bound (G16). */
class StructureBindingTest extends ContainmentTestBase {
    @Test
    void everyResolvedChildCarriesItsBinding() {
        String root = newRoot("Root");
        String late = newRoot("Late");
        String labelled = newRoot("Labelled");
        String fixed = newRoot("Fixed");
        label(labelled, "APPROVED");
        add(root, late);
        addLabel(root, labelled, "APPROVED");
        addBound(root, fixed, fixed);
        Node tree = resolve(root, null, 2);
        assertNull(tree.binding(), "the root is bound to nothing");
        assertEquals(Binding.Kind.LATE, tree.children().get(0).binding().kind());
        Binding l = tree.children().get(1).binding();
        assertEquals(Binding.Kind.LABEL, l.kind());
        assertEquals("APPROVED", l.label());
        Binding v = tree.children().get(2).binding();
        assertEquals(Binding.Kind.VERSION, v.kind());
        assertEquals(fixed, v.version().getGuid());
    }

    @Test
    void aHiddenNodeTellsNothingAboutItsBinding() {
        assertNull(Node.hidden("/1000", 1L, 1000, "k").binding());
    }
}
