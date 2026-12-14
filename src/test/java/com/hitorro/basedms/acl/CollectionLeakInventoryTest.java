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

import jakarta.persistence.metamodel.EntityType;
import jakarta.persistence.metamodel.PluralAttribute;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.*;

/**
 * HITORRO-80 item 3: the inventory of collection attributes. A collection of plain values (element collections) has
 * no row of its own to filter, so each one is on this list with the reason it cannot leak, and a new one fails the
 * test until somebody has looked at it. Collections of entities are covered by the entity filters of their target.
 */
class CollectionLeakInventoryTest extends AclTestBase {
    /** Reviewed collections of plain (non-entity) values: owner entity.attribute -> why it is safe. */
    private static final Map<String, String> PLAIN = Map.of(
            "Content.categories", "filtered by the owning Content's own @Filter and a collection filter on its table",
            "VersionableObject.categories", "filtered by the owner's access filter and a collection filter on its table");

    @Test
    void everyPluralAttributeIsReviewed() {
        Map<String, String> plain = new TreeMap<>();
        Map<String, String> entities = new TreeMap<>();
        for (EntityType<?> et : sessionFactory.getMetamodel().getEntities()) {
            for (PluralAttribute<?, ?, ?> a : et.getDeclaredPluralAttributes()) {
                String key = et.getName() + "." + a.getName();
                (a.getElementType().getPersistenceType() == jakarta.persistence.metamodel.Type.PersistenceType.ENTITY ? entities : plain)
                        .put(key, a.getElementType().getJavaType().getSimpleName());
            }
        }
        assertEquals(new TreeMap<>(PLAIN).keySet(), plain.keySet(), "collections of plain values: " + plain);
        // collections of entities: the target's filter applies; the list pins the set so a new one is noticed
        assertEquals(java.util.Set.of("Acl.entries", "Category.children", "ContentType.fileExtensions", "SubjectArea._personalities", "Container.contained", "Content.renditions", "Content.versionableObjects",
                "RenditionPolicy.descriptors", "Role.permissions", "User._roles", "VersionableObject.containers", "VersionableObject.contents"),
                entities.keySet(), "collections of entities: " + entities);
    }
}
