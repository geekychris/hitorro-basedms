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
package com.hitorro.basedms.session;

import jakarta.persistence.NoResultException;
import jakarta.persistence.Tuple;
import org.hibernate.query.Query;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.stream.Stream;

/**
 * Wraps a Hibernate query so everything it returns is judged by the session's {@link
 * com.hitorro.basedms.security.SecurityService}: rows holding an object (or content) the principal may not read are
 * dropped. This is the second layer behind the predicate added to the HQL; it also covers entities reached through a
 * join or a select list, which the predicate on the root entity does not.
 *
 * <p>Only the result methods are intercepted. Cursor style access ({@code scroll}) is refused because it would bypass
 * the filter; use {@code list()} or {@code stream()}.
 */
final class SecuredQuery {
    private SecuredQuery() {
    }

    @SuppressWarnings("unchecked")
    static <T> Query<T> wrap(Query<T> target, Predicate<Object> readable) {
        InvocationHandler h = new InvocationHandler() {
            @Override
            public Object invoke(Object proxy, Method m, Object[] args) throws Throwable {
                String name = m.getName();
                if (m.getDeclaringClass() == Object.class) {
                    return switch (name) {
                        case "equals" -> proxy == args[0];
                        case "hashCode" -> System.identityHashCode(proxy);
                        default -> target.toString();
                    };
                }
                switch (name) {
                    case "list", "getResultList" -> {
                        List<Object> out = new ArrayList<>();
                        for (Object row : (List<Object>) call(m, args)) {
                            if (rowReadable(row, readable)) {
                                out.add(row);
                            }
                        }
                        return out;
                    }
                    case "stream", "getResultStream" -> {
                        return ((Stream<Object>) call(m, args)).filter(r -> rowReadable(r, readable));
                    }
                    case "uniqueResult", "getSingleResultOrNull" -> {
                        Object r = call(m, args);
                        return rowReadable(r, readable) ? r : null;
                    }
                    case "getSingleResult" -> {
                        Object r = call(m, args);
                        if (!rowReadable(r, readable)) {
                            throw new NoResultException("No result");
                        }
                        return r;
                    }
                    case "uniqueResultOptional" -> {
                        Optional<Object> r = (Optional<Object>) call(m, args);
                        return r.filter(x -> rowReadable(x, readable));
                    }
                    case "scroll" -> throw new SecurityException("scroll() would bypass the read filter, use list() or stream()");
                    default -> {
                        Object r = call(m, args);
                        // fluent setters return the query itself: keep returning the wrapper
                        return r == target ? proxy : r;
                    }
                }
            }

            private Object call(Method m, Object[] args) throws Throwable {
                try {
                    return m.invoke(target, args);
                } catch (InvocationTargetException e) {
                    throw e.getCause();
                }
            }
        };
        return (Query<T>) Proxy.newProxyInstance(SecuredQuery.class.getClassLoader(), interfacesOf(target.getClass()), h);
    }

    /**
     * Wraps a query so that the methods that run it execute with the access filter off ({@code
     * DMSSession.createUnsecuredQuery}). A Hibernate filter applies when the query is executed, not when it is
     * created, so the switch has to surround the execution.
     */
    @SuppressWarnings("unchecked")
    static <T> Query<T> unfiltered(Query<T> target, java.util.function.Function<Supplier<Object>, Object> runner) {
        InvocationHandler h = (proxy, m, args) -> {
            String name = m.getName();
            if (m.getDeclaringClass() == Object.class) {
                return switch (name) {
                    case "equals" -> proxy == args[0];
                    case "hashCode" -> System.identityHashCode(proxy);
                    default -> target.toString();
                };
            }
            Supplier<Object> call = () -> {
                try {
                    Object r = m.invoke(target, args);
                    return r instanceof Stream<?> st ? st.toList().stream() : r;   // materialise inside the switch
                } catch (InvocationTargetException e) {
                    if (e.getCause() instanceof RuntimeException re) {
                        throw re;
                    }
                    throw new IllegalStateException(e.getCause());
                } catch (IllegalAccessException e) {
                    throw new IllegalStateException(e);
                }
            };
            switch (name) {
                case "list", "getResultList", "stream", "getResultStream", "uniqueResult", "uniqueResultOptional",
                     "getSingleResult", "getSingleResultOrNull", "executeUpdate", "scroll" -> {
                    return runner.apply(call);
                }
                default -> {
                    Object r = call.get();
                    return r == target ? proxy : r;
                }
            }
        };
        return (Query<T>) Proxy.newProxyInstance(SecuredQuery.class.getClassLoader(), interfacesOf(target.getClass()), h);
    }

    private static boolean rowReadable(Object row, Predicate<Object> readable) {
        if (row == null) {
            return true;
        }
        if (row instanceof Object[] cols) {
            for (Object c : cols) {
                if (!readable.test(c)) {
                    return false;
                }
            }
            return true;
        }
        if (row instanceof Tuple t) {
            for (Object c : t.toArray()) {
                if (!readable.test(c)) {
                    return false;
                }
            }
            return true;
        }
        return readable.test(row);
    }

    private static Class<?>[] interfacesOf(Class<?> c) {
        Set<Class<?>> all = new LinkedHashSet<>();
        all.add(Query.class);
        for (Class<?> k = c; k != null; k = k.getSuperclass()) {
            for (Class<?> i : k.getInterfaces()) {
                collect(i, all);
            }
        }
        return all.toArray(new Class<?>[0]);
    }

    private static void collect(Class<?> i, Set<Class<?>> all) {
        if (Modifier.isPublic(i.getModifiers())) {
            all.add(i);
        }
        for (Class<?> s : i.getInterfaces()) {
            collect(s, all);
        }
    }
}
