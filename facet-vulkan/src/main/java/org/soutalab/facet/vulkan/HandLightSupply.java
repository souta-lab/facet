package org.soutalab.facet.vulkan;

import org.soutalab.facet.shader.shaderpack.PackDirectives;

/**
 * The host-facing bridge for the frame's hand-light supply (#2761).
 *
 * <p>{@link GroupLighting} - the payload seat that consumes the supply - is
 * package-private to the vulkan module, so the forge122 host feeder cannot
 * name it. This bridge is the one public door: the host supplies the frame's
 * main-hand and off-hand held-item light levels together with the active
 * pack's {@link PackDirectives} (or {@code null} when no pack is active, in
 * which case the era defaults - dynamic on, main-hand model - apply), and
 * the payload seat remains the only reader of the two directive getters.
 * The snapshot accessors exist so contract tests and diagnostics can read
 * back what the last supply landed, without a second consumer of the
 * directives themselves.
 */
public final class HandLightSupply {

    private HandLightSupply() {
    }

    /**
     * Supplies one frame's held-item light levels and the active pack's
     * hand-light directives to the hand payload seat. Called by the host
     * feeder at the hand pass' head, before any hand-bracket draw reads the
     * payload.
     */
    public static void supply(int mainHandLightLevel, int offHandLightLevel,
            PackDirectives directives) {
        GroupLighting.facet$supplyHandLight(mainHandLightLevel, offHandLightLevel, directives);
    }

    /** The main-hand light level of the last supply (0 until the first one). */
    public static int suppliedMainHandLightLevel() {
        return GroupLighting.facet$suppliedMainHandLightLevel();
    }

    /** The off-hand light level of the last supply (0 until the first one). */
    public static int suppliedOffHandLightLevel() {
        return GroupLighting.facet$suppliedOffHandLightLevel();
    }

    /** Whether the last supply's directives leave the dynamic hand light on (era default true). */
    public static boolean suppliedDynamicHandLight() {
        return GroupLighting.facet$suppliedDynamicHandLight();
    }

    /** Whether the last supply's directives select the main-hand-only model (era default true). */
    public static boolean suppliedOldHandLight() {
        return GroupLighting.facet$suppliedOldHandLight();
    }
}
