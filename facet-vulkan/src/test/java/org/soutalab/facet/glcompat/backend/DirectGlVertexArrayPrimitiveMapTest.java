package org.soutalab.facet.glcompat.backend;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import it.unimi.dsi.fastutil.objects.Int2ObjectOpenHashMap;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * The vertex-array record's attrib/binding ledgers are primitive-keyed: the
 * assembler's divisor scan iterates {@code attribs.values()} on every instanced
 * draw, and the resolved-layout rebuild walks both maps on every
 * {@code attribsVersion} change, with attrib and binding indices quickly passing
 * the {@code Integer} cache. Semantics must stay identical to the boxed maps this
 * replaced: an absent index reads as null (the query and binding lookups rely on
 * it), {@code computeIfAbsent} creates exactly one record per index, and the
 * resolved-layout rebuild still sees every key through a sorted copy.
 */
class DirectGlVertexArrayPrimitiveMapTest {

    @Test
    void ledgersArePrimitiveKeyed() {
        DirectGlRecords.VertexArray vao = new DirectGlRecords.VertexArray();
        assertTrue(vao.attribs instanceof Int2ObjectOpenHashMap);
        assertTrue(vao.bindings instanceof Int2ObjectOpenHashMap);
    }

    @Test
    void absentIndexReadsNullAndComputeIfAbsentCreatesOnce() {
        DirectGlRecords.VertexArray vao = new DirectGlRecords.VertexArray();
        assertNull(vao.attribs.get(300));
        assertNull(vao.bindings.get(300));

        DirectGlRecords.Attrib first = vao.attribs.computeIfAbsent(300, key -> new DirectGlRecords.Attrib());
        DirectGlRecords.Attrib second = vao.attribs.computeIfAbsent(300, key -> new DirectGlRecords.Attrib());
        assertSame(first, second);
        assertSame(first, vao.attribs.get(300));

        DirectGlRecords.Binding binding = vao.bindings.computeIfAbsent(300, key -> new DirectGlRecords.Binding());
        assertSame(binding, vao.bindings.get(300));
        assertNull(vao.bindings.get(301));
    }

    @Test
    void resolvedLayoutWalkSeesEveryKeyPastTheIntegerCache() {
        DirectGlRecords.VertexArray vao = new DirectGlRecords.VertexArray();
        // 200 attribs/bindings: the indices that matter sit far past the Integer cache (127).
        for (int i = 0; i < 200; i++) {
            DirectGlRecords.Attrib attrib = vao.attribs.computeIfAbsent(i, key -> new DirectGlRecords.Attrib());
            attrib.bindingIndex = i;
            vao.bindings.computeIfAbsent(i, key -> new DirectGlRecords.Binding()).buffer = 1000 + i;
        }

        // The resolved-layout rebuild copies the key set, sorts it, and reads each
        // attrib and its binding back; every entry must survive that walk.
        List<Integer> indices = new ArrayList<>(vao.attribs.keySet());
        Collections.sort(indices);
        assertEquals(200, indices.size());
        for (int i = 0; i < 200; i++) {
            assertEquals(i, indices.get(i).intValue());
            DirectGlRecords.Attrib attrib = vao.attribs.get(indices.get(i));
            DirectGlRecords.Binding binding = vao.bindings.get(attrib.bindingIndex);
            assertEquals(1000 + i, binding.buffer);
        }

        int attribCount = 0;
        for (DirectGlRecords.Attrib ignored : vao.attribs.values()) {
            attribCount++;
        }
        assertEquals(200, attribCount);
    }
}
