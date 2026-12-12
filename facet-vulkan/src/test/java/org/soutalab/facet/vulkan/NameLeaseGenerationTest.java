package org.soutalab.facet.vulkan;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * A GL name is a lease, not an identity: the same integer is handed out again for a different
 * texture once it is deleted and generated again. The caches that can outlive a lease - the
 * registry's retained announced image, its lookup memo, and the pre-backend pending-upload
 * list - stamp their entries with the name's lease generation
 * ({@link GlsmNameLedger#leaseGeneration(int)}) and refuse an entry whose stamp no longer
 * matches, so a recycled name cannot be filled or answered from the previous owner's state.
 * <p>
 * The one sequence that must keep working is the game's delete-and-reallocate: TextureUtil
 * deletes the id inside the call that announced its image and reuses the same id for the same
 * logical texture without a gen call. That is not a new lease, and the generation must not
 * move for it, or the retained announcement the panorama/menu path depends on would be
 * dropped as stale.
 * <p>
 * Names are drawn from a high range no other test uses: the ledger is the process-wide
 * singleton production uses, and these tests must not move a generation another test reads.
 */
class NameLeaseGenerationTest {

    private static final int BASE = 910_000;

    @Test
    void generatingADeletedNameAgainStartsANewLease() {
        GlsmNameLedger ledger = GlsmNameLedger.current();
        int name = BASE + 1;
        assertEquals(0, ledger.leaseGeneration(name));

        ledger.addName(name, GlsmNameLedger.NameKind.TEXTURE);
        int firstLease = ledger.leaseGeneration(name);
        assertTrue(firstLease > 0);

        // A second surface seeing the same live name is the same lease, not a new one.
        ledger.addName(name, GlsmNameLedger.NameKind.TEXTURE);
        ledger.markNullAllocated(name);
        assertEquals(firstLease, ledger.leaseGeneration(name));

        ledger.removeName(name);
        // Delete alone does not move the generation: delete-and-reallocate reuses the id for
        // the same logical texture with no gen call in between.
        assertEquals(firstLease, ledger.leaseGeneration(name));

        // Generated again, the integer is a different texture: a new lease.
        ledger.addName(name, GlsmNameLedger.NameKind.TEXTURE);
        assertEquals(firstLease + 1, ledger.leaseGeneration(name));
        ledger.removeName(name);
    }

    @Test
    void aRangeGenerationStampsEveryNameInTheRange() {
        GlsmNameLedger ledger = GlsmNameLedger.current();
        int first = BASE + 100;
        ledger.addNames(first, 3, GlsmNameLedger.NameKind.TEXTURE);
        for (int name = first; name < first + 3; name++) {
            assertEquals(1, ledger.leaseGeneration(name));
            ledger.removeName(name);
        }
        ledger.addNames(first, 3);
        for (int name = first; name < first + 3; name++) {
            assertEquals(2, ledger.leaseGeneration(name));
            ledger.removeName(name);
        }
    }

    @Test
    void stampsFromAPreviousLeaseAreRefusedAndCurrentOnesKept() {
        GlsmNameLedger ledger = GlsmNameLedger.current();
        int name = BASE + 2;
        ledger.addName(name, GlsmNameLedger.NameKind.TEXTURE);
        int stamped = ledger.leaseGeneration(name);

        // Same lease: the retained announcement and the memo entry still describe this name.
        assertTrue(VulkanTextureRegistry.facet$announcedLeaseCurrent(stamped, ledger.leaseGeneration(name)));
        assertTrue(VulkanTextureRegistry.facet$memoLeaseCurrent(stamped, ledger.leaseGeneration(name)));

        // The name is deleted and generated again for a different texture.
        ledger.removeName(name);
        ledger.addName(name, GlsmNameLedger.NameKind.TEXTURE);

        // Entries stamped under the previous owner must not answer for the recycled name.
        assertFalse(VulkanTextureRegistry.facet$announcedLeaseCurrent(stamped, ledger.leaseGeneration(name)));
        assertFalse(VulkanTextureRegistry.facet$memoLeaseCurrent(stamped, ledger.leaseGeneration(name)));
        ledger.removeName(name);
    }

    @Test
    void aPendingUploadForARecycledNameIsNotReplayedIntoTheNewTexture() {
        GlsmNameLedger ledger = GlsmNameLedger.current();
        int recycled = BASE + 3;
        int kept = BASE + 4;
        ledger.addName(recycled, GlsmNameLedger.NameKind.TEXTURE);
        ledger.addName(kept, GlsmNameLedger.NameKind.TEXTURE);
        BufferedImage image = new BufferedImage(2, 2, BufferedImage.TYPE_INT_ARGB);
        FacetBackends.notePendingTextureUpload(recycled, image);
        FacetBackends.notePendingTextureUpload(kept, image);

        // Before any backend installs, the first name's lease ends and the integer is
        // generated again for a different texture. The second name is untouched.
        ledger.removeName(recycled);
        ledger.addName(recycled, GlsmNameLedger.NameKind.TEXTURE);

        List<Integer> replayed = new ArrayList<Integer>();
        FacetBackend previous = FacetBackends.current();
        try {
            FacetBackends.install(new FacetBackend() {
                @Override
                public String getName() {
                    return "lease-test";
                }

                @Override
                public void updateTimings() {
                }

                @Override
                public String getTransferQueueDebugString() {
                    return "";
                }

                @Override
                public void delete() {
                }

                @Override
                public void announceTextureUpload(int glTextureId, BufferedImage announced) {
                    replayed.add(Integer.valueOf(glTextureId));
                }
            });
        } finally {
            FacetBackends.install(previous);
            ledger.removeName(recycled);
            ledger.removeName(kept);
        }

        assertFalse(replayed.contains(Integer.valueOf(recycled)),
                "the previous owner's pixels must not replay into the recycled name");
        assertTrue(replayed.contains(Integer.valueOf(kept)),
                "a name still in its original lease keeps its pending announcement");
    }
}
