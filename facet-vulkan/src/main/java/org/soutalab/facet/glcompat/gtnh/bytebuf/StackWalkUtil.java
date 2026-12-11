/*
 * Copyright LWJGL. All rights reserved. License terms: https://www.lwjgl.org/license
 */
package org.soutalab.facet.glcompat.gtnh.bytebuf;

/*
 * Minimal subset carried into facet from GTNHLib (LGPL-3.0),
 * GTNewHorizons/GTNHLib (LGPL-3.0).
 * Only the types the converted GLSM front references are carried; the library
 * as a whole is NOT imported. See THIRD_PARTY_NOTICES.md.
 */


import java.util.Arrays;
import java.util.Objects;
import java.util.Iterator;

import org.jetbrains.annotations.Nullable;

/**
 * Stack-walking utilities.
 *
 * <p>
 * On Java 9 these methods are implemented using {@code java.lang.StackWalker}, which has much lower overhead.
 * </p>
 */
final class StackWalkUtil {
    private static final StackWalker STACK_WALKER = Runtime.version().feature() >= 17
            ? StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE)
            : null;

    private StackWalkUtil() {}

    /** Java 17+ path (StackWalker); below that the Thread stack-trace fallback runs. */
    private static boolean modern() {
        return Runtime.version().feature() >= 17;
    }

    public static int classVersion() {
        return modern() ? 17 : 8;
    }

    static StackTraceElement[] stackWalkArray(Object[] a) {
        if (modern()) {
            return Arrays.stream(((StackWalker.StackFrame[]) a)).map(StackWalker.StackFrame::toStackTraceElement)
                    .toArray(StackTraceElement[]::new);
        }
        return (StackTraceElement[]) a;
    }

    /**
     * First frame past the two walker-internal frames whose declaring class is not
     * {@code after}. The do-while runs once unconditionally, so at stream end an
     * {@code after} frame can be returned (kept as-is).
     */
    private static StackWalker.StackFrame firstFrameAfter(Iterator<StackWalker.StackFrame> iter, Class<?> after) {
        for (int skipped = 0; skipped < 2; skipped++) {
            iter.next();
        }
        StackWalker.StackFrame frame = iter.next();
        while (frame.getDeclaringClass() == after && iter.hasNext()) {
            frame = iter.next();
        }
        return frame;
    }

    /** Legacy scan: first index from 3 whose class name does not start with {@code afterName}, or -1. */
    private static int firstLegacyFrameOutside(StackTraceElement[] stackTrace, String afterName) {
        for (int i = 3; i < stackTrace.length; i++) {
            if (!stackTrace[i].getClassName().startsWith(afterName)) return i;
        }
        return -1;
    }

    static Object stackWalkGetMethod(Class<?> after) {
        if (modern()) {
            return STACK_WALKER.walk(stream -> firstFrameAfter(stream.iterator(), after));
        }
        StackTraceElement[] trace = Thread.currentThread().getStackTrace();
        int hit = firstLegacyFrameOutside(trace, after.getName());
        if (hit < 0) {
            throw new IllegalStateException();
        }
        return trace[hit];
    }

    private static boolean isSameMethod(StackTraceElement a, StackTraceElement b) {
        return isSameMethod(a, b, b.getMethodName());
    }

    private static boolean isSameMethod(StackTraceElement a, StackTraceElement b, String methodName) {
        if (!methodName.equals(a.getMethodName())) {
            return false;
        }
        if (!b.getClassName().equals(a.getClassName())) {
            return false;
        }
        return Objects.equals(a.getFileName(), b.getFileName());
    }

    private static boolean isSameMethod(StackWalker.StackFrame a, StackWalker.StackFrame b) {
        return isSameMethod(a, b, b.getMethodName());
    }

    private static boolean isSameMethod(StackWalker.StackFrame a, StackWalker.StackFrame b, String methodName) {
        boolean sameClass = a.getDeclaringClass() == b.getDeclaringClass();
        return sameClass && methodName.equals(a.getMethodName());
    }

    private static boolean isAutoCloseable(StackTraceElement element, StackTraceElement pushed) {
        // try-with-resources desugars to a synthetic $closeResource call on modern JDKs.
        boolean syntheticClose = isSameMethod(element, pushed, "$closeResource");
        // Kotlin's T.use ends in AutoCloseable.kt's closeFinally frame.
        boolean kotlinUse = "AutoCloseable.kt".equals(element.getFileName())
                && "closeFinally".equals(element.getMethodName());
        return syntheticClose || kotlinUse;
    }

    private static boolean isAutoCloseable(StackWalker.StackFrame element, StackWalker.StackFrame pushed) {
        boolean kotlinUse = "closeFinally".equals(element.getMethodName())
                && "kotlin.jdk7.AutoCloseableKt".equals(element.getClassName());
        return kotlinUse || isSameMethod(element, pushed, "$closeResource");
    }

    static @Nullable Object stackWalkCheckPop(Class<?> after, Object pushedObj) {
        if (modern()) {
            StackWalker.StackFrame pushed = (StackWalker.StackFrame) pushedObj;

            // Fresh walker here (not STACK_WALKER), as before.
            return StackWalker.getInstance(StackWalker.Option.RETAIN_CLASS_REFERENCE).walk(stream -> {
                Iterator<StackWalker.StackFrame> iter = stream.iterator();
                StackWalker.StackFrame element = firstFrameAfter(iter, after);
                boolean matched = isSameMethod(element, pushed);
                if (!matched && iter.hasNext() && isAutoCloseable(element, pushed)) {
                    element = iter.next();
                    matched = isSameMethod(element, pushed);
                }
                return matched ? null : element;
            });
        }
        StackTraceElement[] trace = Thread.currentThread().getStackTrace();
        int i = firstLegacyFrameOutside(trace, after.getName());
        if (i < 0) {
            throw new IllegalStateException();
        }
        StackTraceElement pushed = (StackTraceElement) pushedObj;
        StackTraceElement element = trace[i];
        if (isSameMethod(element, pushed)) {
            return null;
        }
        // Certain runtimes interpose a close-suppressing helper frame for
        // try-with-resources, shifting the expected pop one frame deeper.
        // The reversed argument order in the deeper comparison is deliberate
        // (inherited behaviour); a mismatch returns that deeper frame.
        boolean hasDeeper = i + 1 < trace.length;
        if (hasDeeper && isAutoCloseable(element, pushed)) {
            element = trace[i + 1];
            if (isSameMethod(pushed, element)) {
                return null;
            }
        }
        return element;
    }

    static Object[] stackWalkGetTrace() {
        if (modern()) {
            return StackWalker.getInstance().walk(stream -> stream.skip(2)
                    .dropWhile(frame -> frame.getClassName().startsWith("org.lwjgl.system.Memory"))
                    .toArray(StackWalker.StackFrame[]::new));
        }
        StackTraceElement[] trace = Thread.currentThread().getStackTrace();
        int start = 3;
        while (start < trace.length && trace[start].getClassName().startsWith("org.lwjgl.system.Memory")) {
            start++;
        }
        return Arrays.copyOfRange(trace, start, trace.length);
    }

}
