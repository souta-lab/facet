package org.soutalab.facet.forge.mcpatcher;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Feeder contract for {@link CemRenderRuntime} (issue #2154).
 * <p>
 * Structural-pin label (AGENTS.md, issue #451): the feeder seat is game-bound
 * (a live {@code EntityLivingBase} in the render mixin), so the entity-state
 * wiring stays pinned at the source seam, explicitly. Expression evaluation
 * of these params is executed in {@code CemG5ContractTest}.
 * {@code partial_ticks} is fed from {@code Minecraft.getRenderPartialTicks()}
 * (seat judgment in #2154: that is the exact value the {@code renderModel}
 * seat renders with, so no mixin signature change is needed).
 */
class CemRenderRuntimeWiringTest {

    @Test
    void entityStateParamsAreFedFromTheEntity() throws Exception {
        String runtime = readSource(
                "org/soutalab/facet/forge/mcpatcher/CemRenderRuntime.java");
        assertTrue(runtime.contains(".idleTime(entity.getIdleTime())"),
                "idle_time must be fed from entity.getIdleTime()");
        assertTrue(runtime.contains(".moveForward(entity.moveForward)"),
                "move_forward must be fed from entity.moveForward");
        assertTrue(runtime.contains(".moveStrafing(entity.moveStrafing)"),
                "move_strafing must be fed from entity.moveStrafing");
        assertTrue(runtime.contains(".isInLava(entity.isInLava())"),
                "is_in_lava must be fed from entity.isInLava()");
        assertTrue(runtime.contains(".isRidden(entity.isBeingRidden())"),
                "is_ridden must be fed from entity.isBeingRidden()");
        assertTrue(runtime.contains(".isWet(entity.isWet())"),
                "is_wet must be fed from entity.isWet()");
    }

    @Test
    void partialTicksIsFedFromTheClientTimer() throws Exception {
        String runtime = readSource(
                "org/soutalab/facet/forge/mcpatcher/CemRenderRuntime.java");
        assertTrue(runtime.contains("minecraft.getRenderPartialTicks()"),
                "partial_ticks must be fed from Minecraft.getRenderPartialTicks()");
        assertTrue(runtime.contains(".partialTicks(partialTicks)"),
                "partial_ticks must reach the CemRenderContext builder");
        assertTrue(runtime.contains(".swingProgress(entity.getSwingProgress(partialTicks))"),
                "swing_progress must be read with the same partial ticks, not a constant 0.0f");
    }

    @Test
    void cemRootSheetIsBoundAtTheEntityTextureSeat() throws Exception {
        // Structural pin, same label as above: the bind seat is game-bound, so the
        // wiring is pinned at the source seam; sheet resolution itself is executed
        // in CemTextureContractTest.
        String mixin = readSource(
                "org/soutalab/facet/forge/mixin/mcpatcher/RenderRandomEntitiesMixin.java");
        assertTrue(mixin.contains("CemRenderRuntime.entityTexture(living, base)"),
                "the CEM root sheet must be consulted at the bindEntityTexture seat");
        String runtime = readSource(
                "org/soutalab/facet/forge/mcpatcher/CemRenderRuntime.java");
        assertTrue(runtime.contains("program.resolvedTexturePath()"),
                "the bound sheet must be the program's resolved root texture");
    }

    @Test
    void shadowSizeIsConsumedAtTheShadowMixinSeat() throws Exception {
        // Structural pin, same label as above: the shadow seat is game-bound, so
        // the wiring is pinned at the source seam; resolution itself is executed
        // in CemShadowSizeResolverContractTest.
        String mixin = readSource(
                "org/soutalab/facet/forge/mixin/features/render/entity/RenderShadowMixin.java");
        int suppression = mixin.indexOf("shouldSuppressVanillaEntityShadows()");
        int resolver = mixin.indexOf("CemRenderRuntime.shadowSizeFor(entity, this.shadowSize)");
        int record = mixin.indexOf("EntityShadowBatch.instance().record(");
        assertTrue(suppression >= 0 && resolver > suppression,
                "shader-pack suppression must precede the CEM shadowSize resolution");
        assertTrue(record > resolver, "the batch record must follow the resolution");
        assertTrue(mixin.contains("partialTicks, effectiveShadowSize)"),
                "the resolved size, not this.shadowSize, must be the record argument");
        assertTrue(mixin.indexOf("effectiveShadowSize == 0.0f") > resolver
                        && mixin.indexOf("effectiveShadowSize == 0.0f") < record,
                "the zero branch must cancel before record");
    }

    private static String readSource(String relPath) throws Exception {
        Path[] candidates = {
                Paths.get("forge122/src/main/java").resolve(relPath),
                Paths.get("src/main/java").resolve(relPath),
                Paths.get("../forge122/src/main/java").resolve(relPath),
        };
        for (Path p : candidates) {
            if (Files.isRegularFile(p)) {
                return Files.readString(p).replace("\r\n", "\n");
            }
        }
        throw new IllegalStateException("source file not found: " + relPath);
    }
}
