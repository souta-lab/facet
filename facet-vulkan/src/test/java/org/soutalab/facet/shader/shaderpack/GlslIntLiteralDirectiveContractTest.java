package org.soutalab.facet.shader.shaderpack;

import org.joml.Vector3i;
import org.junit.jupiter.api.Test;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/**
 * Const directive values are GLSL literals, but the int / ivec3
 * consumers read them with {@link Integer#parseInt}: a hexadecimal
 * spelling ({@code const int shadowMapResolution = 0x800;}) errored
 * and dropped, and an octal spelling ({@code 010}) silently read as
 * decimal 10 instead of 8. Both forms now parse as GLSL spells them;
 * decimal spellings, signs and refusal of garbage are unchanged.
 */
class GlslIntLiteralDirectiveContractTest {

    private static ConstDirectiveParser.ConstDirective directive(ConstDirectiveParser.Type type, String key, String value) {
        return new ConstDirectiveParser.ConstDirective(type, key, value);
    }

    @Test
    void hexAndOctalIntDirectivesReachTheConsumer() {
        DispatchingDirectiveHolder holder = new DispatchingDirectiveHolder();
        AtomicInteger seen = new AtomicInteger(-1);
        holder.acceptConstIntDirective("shadowMapResolution", seen::set);

        holder.processDirective(directive(ConstDirectiveParser.Type.INT, "shadowMapResolution", "0x800"));
        assertEquals(2048, seen.get());

        holder.processDirective(directive(ConstDirectiveParser.Type.INT, "shadowMapResolution", "010"));
        assertEquals(8, seen.get(), "010 is octal in GLSL, not decimal 10");

        holder.processDirective(directive(ConstDirectiveParser.Type.INT, "shadowMapResolution", "-0X10"));
        assertEquals(-16, seen.get());
    }

    @Test
    void decimalSpellingsAndSignsAreUnchanged() {
        assertEquals(2048, ConstDirectiveParser.parseGlslInt("2048"));
        assertEquals(0, ConstDirectiveParser.parseGlslInt("0"));
        assertEquals(0, ConstDirectiveParser.parseGlslInt("00"));
        assertEquals(-7, ConstDirectiveParser.parseGlslInt("-7"));
        assertEquals(7, ConstDirectiveParser.parseGlslInt("+7"));
        assertEquals(Integer.MIN_VALUE, ConstDirectiveParser.parseGlslInt("-2147483648"));
    }

    @Test
    void invalidOctalAndGarbageAreRefused() {
        // 08 / 09 are not valid GLSL literals at all; the directive
        // must drop (logged) instead of reading as decimal.
        DispatchingDirectiveHolder holder = new DispatchingDirectiveHolder();
        AtomicInteger seen = new AtomicInteger(-1);
        holder.acceptConstIntDirective("someInt", seen::set);

        holder.processDirective(directive(ConstDirectiveParser.Type.INT, "someInt", "08"));
        assertEquals(-1, seen.get());

        assertThrows(NumberFormatException.class, () -> ConstDirectiveParser.parseGlslInt("0x"));
        assertThrows(NumberFormatException.class, () -> ConstDirectiveParser.parseGlslInt("12u"));
        assertThrows(NumberFormatException.class, () -> ConstDirectiveParser.parseGlslInt("0x100000000"));
        assertThrows(NumberFormatException.class, () -> ConstDirectiveParser.parseGlslInt(""));
    }

    @Test
    void ivec3AndWorkGroupsComponentsUseGlslLiterals() {
        DispatchingDirectiveHolder holder = new DispatchingDirectiveHolder();
        AtomicReference<Vector3i> seen = new AtomicReference<>();
        holder.acceptConstIVec3Directive("someVec", seen::set);

        holder.processDirective(directive(ConstDirectiveParser.Type.IVEC3, "someVec", "ivec3(0x8, 010, 12)"));
        assertEquals(new Vector3i(8, 8, 12), seen.get());

        ComputeSource source = new ComputeSource("comp", "", null);
        ComputeDirectiveParser.setComputeWorkGroups(source,
                directive(ConstDirectiveParser.Type.IVEC3, "workGroups", "ivec3(0x8, 010, 12)"));
        assertEquals(new Vector3i(8, 8, 12), source.getWorkGroups());

        ComputeSource bad = new ComputeSource("comp", "", null);
        ComputeDirectiveParser.setComputeWorkGroups(bad,
                directive(ConstDirectiveParser.Type.IVEC3, "workGroups", "ivec3(08, 8, 12)"));
        assertNull(bad.getWorkGroups());
    }
}
