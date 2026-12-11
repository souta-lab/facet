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


import java.nio.ByteBuffer;
import java.util.Objects;


/**
 * Simple index checks.
 *
 * <p>
 * On Java 9 these checks are replaced with the corresponding {@link java.util.Objects} methods, which perform better.
 * </p>
 */
public final class CheckIntrinsics {

    private CheckIntrinsics() {}

    public static int classVersion() {
        return Runtime.version().feature() >= 17 ? 17 : 8;
    }

    /** Java 9+ delegates to {@link Objects} (its exception messages included). */
    private static boolean objectsChecks() {
        return Runtime.version().feature() >= 9;
    }

    public static int checkIndex(int index, int length) {
        if (objectsChecks()) {
            return Objects.checkIndex(index, length);
        }
        boolean outOfRange = index < 0 || index >= length;
        if (outOfRange) {
            throw new IndexOutOfBoundsException();
        }
        return index;
    }

    public static int checkFromToIndex(int fromIndex, int toIndex, int length) {
        if (objectsChecks()) {
            return Objects.checkFromToIndex(fromIndex, toIndex, length);
        }
        boolean outOfRange = fromIndex < 0 || fromIndex > toIndex || toIndex > length;
        if (outOfRange) {
            throw new IndexOutOfBoundsException();
        }
        return fromIndex;
    }

    public static int checkFromIndexSize(int fromIndex, int size, int length) {
        if (objectsChecks()) {
            return Objects.checkFromIndexSize(fromIndex, size, length);
        }
        boolean outOfRange = length < 0 || fromIndex < 0 || size < 0 || size > length - fromIndex;
        if (outOfRange) {
            throw new IndexOutOfBoundsException();
        }
        return fromIndex;
    }

    public static ByteBuffer NewDirectByteBuffer(long address, int capacity) {
        return org.soutalab.facet.glcompat.gtnh.lwjgl2.memory.MemoryUtilities.memByteBuffer(address, capacity);
    }

    public static MemoryUtilities.MemoryAllocator getLwjgl3ifyAllocator() {
        return MemoryManage.getInstance();
    }

}
