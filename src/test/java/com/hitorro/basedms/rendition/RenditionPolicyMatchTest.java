package com.hitorro.basedms.rendition;

import com.hitorro.base.objects.Document;
import com.hitorro.base.objects.Format;
import com.hitorro.base.objects.User;
import com.hitorro.base.objects.RenditionDescriptor;
import com.hitorro.base.objects.RenditionPolicy;
import com.hitorro.base.objects.RenditionPolicy.Trigger;
import com.hitorro.base.objects.VersionableObject;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class RenditionPolicyMatchTest {
    private static final Format PDF = new Format("pdf", "application/pdf", "pdf", true, null);
    private static final Format DOCX = new Format("docx", "x/docx", "docx", true, null);
    private static final Format THUMB = new Format("png_thumb", "image/png", "png", true, null);

    private static RenditionPolicy policy(String name, Trigger trigger) {
        RenditionPolicy p = new RenditionPolicy();
        p.setName(name);
        p.setTrigger(trigger);
        return p;
    }

    private static boolean applies(RenditionPolicy p, Class<?> type, String folder, String format, boolean first) {
        return PolicyService.matches(p, type, folder, format, first);
    }

    @Test
    void typeMatchesIncludingSubclasses() {
        RenditionPolicy any = policy("any", Trigger.ON_CHECKIN);
        RenditionPolicy docs = policy("docs", Trigger.ON_CHECKIN);
        docs.setAppliesToType("Document");
        RenditionPolicy base = policy("base", Trigger.ON_CHECKIN);
        base.setAppliesToType("VersionableObject");
        assertTrue(applies(any, User.class, null, null, true));
        assertTrue(applies(docs, Document.class, null, null, true));
        assertFalse(applies(docs, User.class, null, null, true));
        assertTrue(applies(base, Document.class, null, null, true), "a policy for the base type reaches its subclasses");
        class Sub extends Document {
        }
        assertTrue(applies(docs, Sub.class, null, null, true));
    }

    @Test
    void folderPrefixMatchesOnASegmentBoundary() {
        RenditionPolicy p = policy("f", Trigger.ON_CHECKIN);
        p.setAppliesToFolderPath("/Projects");
        assertTrue(applies(p, Document.class, "/Projects", null, true));
        assertTrue(applies(p, Document.class, "/projects/Hitorro/Specs", null, true));
        assertFalse(applies(p, Document.class, "/ProjectsOld", null, true));
        assertFalse(applies(p, Document.class, "/ProjectsOld/x", null, true));
        assertFalse(applies(p, Document.class, null, null, true), "an object without a folder is not under a folder prefix");
        p.setAppliesToFolderPath("Projects/");
        assertTrue(applies(p, Document.class, "/Projects/a", null, true), "slashes at the ends do not matter");
    }

    @Test
    void sourceFormatMustMatchWhenTheOnePolicyNamesOne() {
        RenditionPolicy p = policy("s", Trigger.ON_CHECKIN);
        p.setSourceFormat(DOCX);
        assertTrue(applies(p, Document.class, null, "docx", true));
        assertTrue(applies(p, Document.class, null, "DOCX", true));
        assertFalse(applies(p, Document.class, null, "pdf", true));
        assertFalse(applies(p, Document.class, null, null, true));
    }

    @Test
    void triggersDecideWhenAPolicyRuns() {
        RenditionPolicy create = policy("c", Trigger.ON_CREATE);
        RenditionPolicy checkin = policy("i", Trigger.ON_CHECKIN);
        RenditionPolicy demand = policy("d", Trigger.ON_DEMAND);
        assertTrue(applies(create, Document.class, null, null, true));
        assertFalse(applies(create, Document.class, null, null, false), "on-create is the first version only");
        assertTrue(applies(checkin, Document.class, null, null, true), "on-checkin covers the first version too");
        assertTrue(applies(checkin, Document.class, null, null, false));
        assertFalse(applies(demand, Document.class, null, null, true));
        assertFalse(applies(demand, Document.class, null, null, false));
    }

    @Test
    void disabledPoliciesAreIgnored() {
        RenditionPolicy p = policy("off", Trigger.ON_CHECKIN);
        p.setEnabled(false);
        assertFalse(applies(p, Document.class, null, null, true));
    }

    @Test
    void policiesRunInPriorityOrderAndEqualTargetsAreMadeOnce() {
        RenditionPolicy late = policy("late", Trigger.ON_CHECKIN);
        late.setPriority(200);
        late.getDescriptors().add(new RenditionDescriptor("pdf-again", PDF, null));
        late.getDescriptors().add(new RenditionDescriptor("thumb-big", THUMB, "thumb_512"));
        RenditionPolicy early = policy("early", Trigger.ON_CHECKIN);
        early.setPriority(10);
        early.getDescriptors().add(new RenditionDescriptor("pdf", PDF, null));
        early.getDescriptors().add(new RenditionDescriptor("thumb", THUMB, "thumb_256"));
        RenditionPolicy other = policy("other", Trigger.ON_CREATE);
        other.setAppliesToType("User");
        List<RenditionPolicy> chosen = PolicyService.select(List.of(late, other, early), Document.class, null, null, true);
        assertEquals(List.of("early", "late"), chosen.stream().map(RenditionPolicy::getName).toList());
        List<RenditionDescriptor> d = PolicyService.descriptors(chosen);
        assertEquals(List.of("pdf", "thumb", "thumb-big"), d.stream().map(RenditionDescriptor::getName).toList(),
                "pdf is asked for twice and made once; the same format with another size is another target");
    }

    @Test
    void theVersionableObjectBaseClassIsNotAnAcceptedTypeNameForOthers() {
        RenditionPolicy p = policy("only-docs", Trigger.ON_CHECKIN);
        p.setAppliesToType("Document");
        assertFalse(applies(p, VersionableObject.class, null, null, true));
    }
}
