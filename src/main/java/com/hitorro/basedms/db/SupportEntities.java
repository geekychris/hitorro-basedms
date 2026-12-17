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
package com.hitorro.basedms.db;

import com.hitorro.base.objects.Acl;
import com.hitorro.base.objects.AclEntry;
import com.hitorro.base.objects.AssemblyNode;
import com.hitorro.base.objects.AuditEvent;
import com.hitorro.base.objects.Containment;
import com.hitorro.base.objects.Lifecycle;
import com.hitorro.base.objects.LifecycleState;
import com.hitorro.base.objects.FolderMigrationLog;
import com.hitorro.base.objects.Format;
import com.hitorro.base.objects.PendingFileDelete;
import com.hitorro.base.objects.RenditionDescriptor;
import com.hitorro.base.objects.RenditionPolicy;
import com.hitorro.base.objects.VersionLabel;

/**
 * The entities that are not DMS types (no type definition, no guid): access control lists, version labels, the
 * audit trail, formats, rendition policies and the folder migration log. {@link HibernateService} registers them next to the persisted types.
 */
public final class SupportEntities {
    public static final Class<?>[] ALL = {Acl.class, AclEntry.class, VersionLabel.class, AuditEvent.class,
            Format.class, RenditionPolicy.class, RenditionDescriptor.class, FolderMigrationLog.class,
            Containment.class, AssemblyNode.class, Lifecycle.class, LifecycleState.class, PendingFileDelete.class};

    private SupportEntities() {
    }

    /**
     * True for an instance of a support entity. The Hibernate listeners skip the type triggers for these: they have no
     * type definition, and asking the TypeManager logs "No type found" for every load and persist.
     */
    public static boolean is(Object o) {
        return o instanceof Acl || o instanceof AclEntry || o instanceof VersionLabel || o instanceof AuditEvent
                || o instanceof Containment || o instanceof AssemblyNode || o instanceof Lifecycle || o instanceof LifecycleState
                || o instanceof PendingFileDelete;
    }
}
