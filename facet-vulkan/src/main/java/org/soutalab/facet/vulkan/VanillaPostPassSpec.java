package org.soutalab.facet.vulkan;

import java.nio.FloatBuffer;
import java.util.Objects;

/** A collected ShaderGroup pass. Array inputs and accessors are defensive copies. */
public record VanillaPostPassSpec(String program,
                                  int inFbId, int inW, int inH, int outFbId, int outW, int outH,
                                  boolean inIsMain, boolean outIsMain, int[] auxFbIds, int[] auxW, int[] auxH,
                                  float[] push, int pushBytes, String[] blockNames, int[] blockOffsets,
                                  int groupMainTextureId, int groupMainFbId, int groupMainW, int groupMainH) {
    public VanillaPostPassSpec {
        // The collector always supplies these four tables (empty aux arrays
        // when a pass has no auxiliary inputs, the packed uniform block
        // otherwise) and the executor dereferences their lengths and writes
        // the push block unconditionally, so a null one is never a legal
        // spec - it only died unnamed inside clone() below. Name it here,
        // where the spec freezes. blockNames/blockOffsets stay nullable:
        // a null layout is the documented "missing block layout" refusal,
        // and a null program reads as a foreign chain, not a bundled one.
        auxFbIds = Objects.requireNonNull(auxFbIds, "auxFbIds").clone();
        auxW = Objects.requireNonNull(auxW, "auxW").clone();
        auxH = Objects.requireNonNull(auxH, "auxH").clone();
        push = Objects.requireNonNull(push, "push").clone();
        blockNames = blockNames == null ? null : blockNames.clone();
        blockOffsets = blockOffsets == null ? null : blockOffsets.clone();
    }

    @Override public int[] auxFbIds() { return auxFbIds.clone(); }
    @Override public int[] auxW() { return auxW.clone(); }
    @Override public int[] auxH() { return auxH.clone(); }
    @Override public float[] push() { return push.clone(); }
    @Override public String[] blockNames() { return blockNames == null ? null : blockNames.clone(); }
    @Override public int[] blockOffsets() { return blockOffsets == null ? null : blockOffsets.clone(); }

    /**
     * The layout arrays themselves, for the executor's per-frame layout check: it only reads
     * them, and the defensive clones above cost two allocations per post pass per frame.
     * Package-private and read-only by contract - a caller that writes through either view
     * rewrites this spec for every other reader.
     */
    String[] blockNamesView() { return blockNames; }
    int[] blockOffsetsView() { return blockOffsets; }

    int uniformWordCount() { return push.length; }

    void writeUniforms(FloatBuffer destination) {
        destination.put(push, 0, pushBytes / Float.BYTES);
    }
}
