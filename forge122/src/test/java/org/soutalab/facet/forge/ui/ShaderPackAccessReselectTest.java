package org.soutalab.facet.forge.ui;

import org.junit.jupiter.api.Test;
import org.soutalab.facet.vulkan.pack.PackActivationMachine;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Re-clicking the selected shader pack (#2201): when the pack is already
 * the synced selection and ACTIVE, {@code selectPack} must be a no-op, or
 * the forced re-sync clears the pending option values (discarding
 * unapplied edits) and recompiles for no state change. The decision is the
 * pure {@code isRedundantReselection} predicate, exercised here directly;
 * every state that must keep the forced re-sync - above all the ruling Q-A
 * release of FAILED / COMPILE_FAILED by explicit re-selection - is pinned
 * to {@code false}.
 */
class ShaderPackAccessReselectTest {

    @Test
    void reselectingTheSyncedActivePackIsRedundant() {
        assertTrue(ShaderPackAccess.isRedundantReselection(
                "TestPack", "TestPack", "TestPack",
                PackActivationMachine.State.ACTIVE),
                "the synced, active pack re-selected is a no-op, so pending "
                        + "edits survive and nothing recompiles");
    }

    @Test
    void failedStatesKeepTheExplicitReselectionRelease() {
        assertFalse(ShaderPackAccess.isRedundantReselection(
                "TestPack", "TestPack", "TestPack",
                PackActivationMachine.State.FAILED),
                "FAILED is released by explicit re-selection (ruling Q-A)");
        assertFalse(ShaderPackAccess.isRedundantReselection(
                "TestPack", "TestPack", null,
                PackActivationMachine.State.COMPILE_FAILED),
                "COMPILE_FAILED is released by explicit re-selection (ruling Q-A)");
    }

    @Test
    void backoffAndOffKeepTheForcedResync() {
        assertFalse(ShaderPackAccess.isRedundantReselection(
                "TestPack", "TestPack", "TestPack",
                PackActivationMachine.State.BACKOFF),
                "BACKOFF re-selection still forces the re-sync");
        assertFalse(ShaderPackAccess.isRedundantReselection(
                "", "", null, PackActivationMachine.State.OFF),
                "re-selecting off is not the ACTIVE no-op");
    }

    @Test
    void aDifferentOrUnsyncedSelectionIsNeverRedundant() {
        assertFalse(ShaderPackAccess.isRedundantReselection(
                "OtherPack", "TestPack", "TestPack",
                PackActivationMachine.State.ACTIVE),
                "selecting a different pack always syncs");
        assertFalse(ShaderPackAccess.isRedundantReselection(
                "TestPack", null, "TestPack",
                PackActivationMachine.State.ACTIVE),
                "a selection that was never synced always syncs");
        assertFalse(ShaderPackAccess.isRedundantReselection(
                "TestPack", "OtherPack", "TestPack",
                PackActivationMachine.State.ACTIVE),
                "a selection that is not the synced one always syncs");
        assertFalse(ShaderPackAccess.isRedundantReselection(
                "TestPack", "TestPack", null,
                PackActivationMachine.State.ACTIVE),
                "no pack held active means the sync must run");
        assertFalse(ShaderPackAccess.isRedundantReselection(
                "TestPack", "TestPack", "OtherPack",
                PackActivationMachine.State.ACTIVE),
                "a different pack held active means the sync must run");
    }
}
