package com.hitorro.basedms.db;

import com.hitorro.base.objects.VersionableObject;
import jakarta.persistence.Entity;
import jakarta.persistence.ManyToMany;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.OneToMany;
import jakarta.persistence.OneToOne;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.Type;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * HibernateService registers the persisted DMS types from the site's type configuration plus {@link SupportEntities#ALL}.
 * An entity a support entity points at, which is neither a DMS type nor in ALL, is unknown to a real application's
 * session factory: start-up then fails with "targets the type ... which does not belong to the same persistence unit"
 * (4.4.0: RenditionPolicy.descriptors -> RenditionDescriptor). Tests build their own session factories, so only this
 * check catches it.
 */
class SupportEntitiesTest {

    @Test
    void everyEntityASupportEntityReferencesIsRegistered() {
        Set<Class<?>> registered = Set.of(SupportEntities.ALL);
        List<String> missing = new ArrayList<>();
        for (Class<?> c : SupportEntities.ALL) {
            for (Class<?> k = c; k != null && k != Object.class; k = k.getSuperclass()) {
                for (Field f : k.getDeclaredFields()) {
                    if (!(f.isAnnotationPresent(ManyToMany.class) || f.isAnnotationPresent(OneToMany.class)
                            || f.isAnnotationPresent(ManyToOne.class) || f.isAnnotationPresent(OneToOne.class))) {
                        continue;
                    }
                    Class<?> target = target(f);
                    if (target == null || !target.isAnnotationPresent(Entity.class)) {
                        continue;
                    }
                    // DMS types (VersionableObject and its subclasses) come from the type configuration
                    if (VersionableObject.class.isAssignableFrom(target) || registered.contains(target)) {
                        continue;
                    }
                    missing.add(c.getSimpleName() + "." + f.getName() + " -> " + target.getName());
                }
            }
        }
        assertEquals(List.of(), missing);
    }

    private static Class<?> target(Field f) {
        Type t = f.getGenericType();
        if (t instanceof ParameterizedType p) {
            Type[] args = p.getActualTypeArguments();
            Type last = args[args.length - 1];
            return last instanceof Class<?> k ? k : null;
        }
        return f.getType();
    }
}
