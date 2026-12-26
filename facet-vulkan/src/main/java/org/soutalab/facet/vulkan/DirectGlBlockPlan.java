package org.soutalab.facet.vulkan;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

import org.soutalab.facet.core.glcompat.DirectGlVulkanSink.BlockDesc;

/**
 * The descriptor plan for one converted program's named blocks: which bindings the
 * program's own set-0 layout must declare alongside the packed block at binding 0, and
 * the signature two programs must share to share one layout. Pure computation over the
 * registered block table - no device state - so the contract is unit-testable as-is.
 * <p>
 * The sink's layout has exactly two sets: set 0 (the packed uniform block plus, now, the
 * program's guest blocks) and set 1 (samplers). A block the translator seated outside
 * set 0, a duplicate binding, or a table past the per-program cap makes the plan
 * unsupported: the sink then refuses the program's draws under the refusal census
 * instead of drawing them with silently missing blocks. Which seat a block carries is
 * the translator's own assignment - the direct route never seats a guest block at the
 * packed block's binding 0 - so the plan judges only the table's shape (set,
 * duplicates, cap), never a seat's value. Guest blocks an ordinary 1.12.2 mod declares
 * - Colored Lux's light buffers are the measured shape - carry no set at all in source
 * and are always assigned set 0 by the translator, so the supported form is the common
 * one.
 */
final class DirectGlBlockPlan {

    /** Most blocks one program's layout declares; past this the plan is unsupported. */
    static final int MAX_BLOCKS = 32;

    /** One block binding of the plan: its set-0 binding and whether it is storage. */
    record Binding(int binding, boolean storage) {
    }

    /**
     * The plan for one block table: {@code signature} identifies the layout shape (the
     * empty string for a program with no blocks, which keeps the shared layout),
     * {@code bindings} are sorted by binding for deterministic layout construction, and
     * {@code unsupportedReason} is non-null exactly when the plan cannot be served.
     */
    record Plan(String signature, List<Binding> bindings, String unsupportedReason) {

        Plan {
            // The three fields are one verdict read together: supported()
            // trusts the reason, hasBlocks() and the layout walk trust the
            // bindings, and layout sharing trusts the signature. Nothing
            // checked they agree, so an unsupported plan could still carry
            // bindings and a signature a consumer keyed on either would
            // serve, a supported plan could sign a shape its bindings do
            // not declare (two programs sharing one layout their blocks do
            // not match), unsorted or duplicate bindings broke the sorted
            // table the layout walk assumes, and a null table died unnamed
            // in hasBlocks(). Refuse the desync where the plan is frozen;
            // plan() above is the sole producer and already builds every
            // shape this accepts, so no real program's plan changes. Which
            // seat a binding carries stays unjudged, as documented above.
            if (signature == null || bindings == null) {
                throw new IllegalArgumentException("block plan signature and bindings must not be null");
            }
            for (Binding binding : bindings) {
                if (binding == null) {
                    throw new IllegalArgumentException("block plan bindings must not contain null");
                }
            }
            bindings = List.copyOf(bindings);
            if (unsupportedReason != null) {
                if (unsupportedReason.isBlank() || !signature.isEmpty() || !bindings.isEmpty()) {
                    throw new IllegalArgumentException(
                            "unsupported block plan must name its reason and carry no signature or bindings: reason="
                                    + unsupportedReason + " signature=" + signature
                                    + " bindings=" + bindings);
                }
            } else {
                StringBuilder expected = new StringBuilder();
                int previous = 0;
                boolean first = true;
                for (Binding binding : bindings) {
                    if (!first && binding.binding() <= previous) {
                        throw new IllegalArgumentException(
                                "block plan bindings must be sorted without duplicates: " + bindings);
                    }
                    first = false;
                    previous = binding.binding();
                    if (expected.length() > 0) {
                        expected.append(',');
                    }
                    expected.append(binding.binding()).append(binding.storage() ? 'S' : 'U');
                }
                if (!signature.contentEquals(expected)) {
                    throw new IllegalArgumentException(
                            "block plan signature " + signature + " does not sign its bindings "
                                    + bindings + " (expected " + expected + ")");
                }
            }
        }

        boolean supported() {
            return this.unsupportedReason == null;
        }

        boolean hasBlocks() {
            return !this.bindings.isEmpty();
        }
    }

    private static final Plan NO_BLOCKS = new Plan("", List.of(), null);

    static Plan plan(BlockDesc[] blocks) {
        if (blocks == null || blocks.length == 0) {
            return NO_BLOCKS;
        }
        if (blocks.length > MAX_BLOCKS) {
            return new Plan("", List.of(),
                    "program declares " + blocks.length + " blocks, past the layout cap of " + MAX_BLOCKS);
        }
        List<Binding> bindings = new ArrayList<>(blocks.length);
        for (BlockDesc block : blocks) {
            if (block.set() != 0) {
                return new Plan("", List.of(), "block " + block.name() + " is seated at set "
                        + block.set() + "; the converter layout serves guest blocks in set 0 only");
            }
            for (Binding existing : bindings) {
                if (existing.binding() == block.binding()) {
                    return new Plan("", List.of(), "block " + block.name()
                            + " duplicates binding " + block.binding() + " in set 0");
                }
            }
            bindings.add(new Binding(block.binding(), block.storage()));
        }
        bindings.sort(Comparator.comparingInt(Binding::binding));
        StringBuilder signature = new StringBuilder();
        for (Binding binding : bindings) {
            if (signature.length() > 0) {
                signature.append(',');
            }
            signature.append(binding.binding()).append(binding.storage() ? 'S' : 'U');
        }
        return new Plan(signature.toString(), List.copyOf(bindings), null);
    }

    private DirectGlBlockPlan() {
    }
}
