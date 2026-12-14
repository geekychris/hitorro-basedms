package com.hitorro.basedms.rendition;

import com.hitorro.base.objects.Format;
import com.hitorro.base.objects.RenditionDescriptor;
import com.hitorro.basedms.acl.AclTestBase;
import com.hitorro.basedms.session.DMSSession;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

public class RenditionDescriptorFormatTest extends AclTestBase {

    @Test
    void targetFormatModifierAndOptionsPersistAndReload() {
        DMSSession s = system();
        FormatSeeder.seed(s, java.util.List.of());
        Format thumb = FormatService.find(s, "png_thumb");
        RenditionDescriptor d = new RenditionDescriptor("thumb", thumb, "thumb_256");
        d.setOptions("{\"quality\":\"80\"}");
        s.persist(d);
        s.commit();
        Long id = d.getId();

        RenditionDescriptor back = system().createQuery("from RenditionDescriptor r where r.id = :i", RenditionDescriptor.class)
                .setParameter("i", id).uniqueResult();
        assertEquals("png_thumb", back.getTargetFormat().getName());
        assertEquals("thumb_256", back.getModifier());
        assertEquals("{\"quality\":\"80\"}", back.getOptions());
        assertEquals("png_thumb", back.getFormat(), "the legacy format string follows the target format");
    }

    @Test
    void legacyWidthHeightAndFormatStringStillWork() {
        DMSSession s = system();
        RenditionDescriptor d = new RenditionDescriptor();
        d.setName("legacy");
        d.setWidth(100);
        d.setHeight(50);
        d.setFormat("jpg");
        s.persist(d);
        s.commit();
        RenditionDescriptor back = system().createQuery("from RenditionDescriptor r where r.id = :i", RenditionDescriptor.class)
                .setParameter("i", d.getId()).uniqueResult();
        assertEquals(100, back.getWidth());
        assertEquals(50, back.getHeight());
        assertEquals("jpg", back.getFormat());
        assertNull(back.getTargetFormat());
    }
}
