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
package com.hitorro.basedms.lifecycle;

import com.hitorro.base.objects.LifecycleState;
import com.hitorro.base.objects.VersionableObject;
import com.hitorro.basedms.session.DMSSession;

import java.util.ArrayList;
import java.util.List;

/** What an entry predicate is asked about: the object, the state it would enter, and the session of the one promoting. */
public final class PredicateContext {
    private final DMSSession session;
    private final VersionableObject object;
    private final LifecycleState target;
    private final List<String> failures = new ArrayList<>();

    PredicateContext(DMSSession session, VersionableObject object, LifecycleState target) {
        this.session = session;
        this.object = object;
        this.target = target;
    }

    public DMSSession session() {
        return session;
    }

    public VersionableObject object() {
        return object;
    }

    public LifecycleState target() {
        return target;
    }

    /** Say why the predicate is false. The text reaches the caller: it must not name what the caller may not browse. */
    public void fail(String message) {
        failures.add(message);
    }

    List<String> failures() {
        return failures;
    }
}
