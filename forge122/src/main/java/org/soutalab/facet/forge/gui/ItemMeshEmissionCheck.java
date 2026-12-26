package org.soutalab.facet.forge.gui;

import java.nio.ByteBuffer;

import net.minecraft.client.renderer.BufferBuilder;

/**
 * Tells whether an item mesh cache plan still holds what the game would emit now.
 * <p>
 * The plan's key is the model and the colour the caller passed, but other mods hook the code that
 * writes a quad's colour: Never Enough Animations multiplies the alpha of every item quad while a
 * screen opens or closes. A plan built in that moment kept the faded colour for good, so a freshly
 * crafted tool stayed see-through in the hand, and a plan built outside it did not fade. One quad
 * emitted through the genuine path, compared with the stored one, sees any such hook.
 */
public final class ItemMeshEmissionCheck {
    /** Four {@code ITEM} vertices of seven ints. */
    public static final int QUAD_INTS = 28;

    private ItemMeshEmissionCheck() {
    }

    /**
     * {@return whether the finished builder holds exactly one quad and it equals the first stored one}
     *
     * @param emitted a finished builder the plan's first quad was just emitted into
     * @param stored the plan's first segment
     */
    public static boolean matches(BufferBuilder emitted, int[] stored) {
        ByteBuffer bytes = emitted.getByteBuffer();
        if (stored.length < QUAD_INTS || bytes.limit() != QUAD_INTS * Integer.BYTES) {
            return false;
        }
        for (int i = 0; i < QUAD_INTS; i++) {
            if (bytes.getInt(i * Integer.BYTES) != stored[i]) {
                return false;
            }
        }
        return true;
    }
}
