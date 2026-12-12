package org.soutalab.facet.forge;

import net.minecraft.client.renderer.GlStateManager;
import org.junit.jupiter.api.Test;
import org.soutalab.facet.glcompat.GLContextState;
import org.soutalab.facet.glcompat.GLSMAttribStack;
import org.soutalab.facet.glcompat.GLStateManager;
import org.soutalab.facet.glcompat.GLSMTextures;
import org.soutalab.facet.glcompat.hooks.GLSMHooks;

import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The GLSM texture-bind mirror contract (census q-facet-v040-0943, seats (a)/(f);
 * wiring q-facet-v040-0948).
 * <p>
 * The invariant: <b>every executed {@code GL_TEXTURE_2D} bind through the converted
 * route writes vanilla's {@code GlStateManager} texture mirror for its unit - cache
 * hits included</b>. Before this wiring, GLSM raised the report on every bind and the
 * host callback it reports to was never registered, so the mirror kept whatever the
 * vanilla route last wrote (or its initial 0) while converted binds moved on; a
 * reflective reader restoring a prior binding from the mirror then unbound unit 0 or
 * restored a long-dead name.
 * <ul>
 * <li>the functional half installs the host callback and drives both the exact
 * dispatch GLSM performs per bind and real {@code GLSMTextures.glBindTexture}
 * binds on the caching path - a cache-hit rebind (mirror deliberately staled
 * first, so only a fresh report can repair it), a non-2D bind that must not
 * report, and an unbind included;</li>
 * <li>the no-arg {@code glPushAttrib()} mask matches vanilla's own entry (census
 * seat (d)): 8256, the mask {@code GlStateManager.pushAttrib()} passes to GL,
 * not the inherited enable-bit-only shape - executed and read back off the
 * attrib stack's saved {@code StateSet};</li>
 * <li>structural pins (AGENTS.md) remain only for the seats execution cannot
 * reach device-free: the non-caching bind path's report tail (that path asks
 * the executor for the active unit, a device query), the registration's
 * installation from mod construction (a game-bound seat), and the
 * access-transformer entries the mirror write stands on (shipped-artifact
 * shape).</li>
 * </ul>
 */
class VanillaTextureMirrorSyncContractTest {

    private static final int GL_TEXTURE_2D = 0x0DE1;
    private static final int GL_TEXTURE_CUBE_MAP = 0x8513;
    private static final int GL_TEXTURE0 = 0x84C0;
    private static final int GL_TEXTURE1 = 0x84C1;
    private static final int GL_ENABLE_BIT = 0x00002000;
    private static final int GL_LIGHTING_BIT = 0x00000040;

    @Test
    void theMirrorFollowsEveryReportedBind() {
        VanillaTextureMirrorSync.install();
        assertNotNull(GLSMHooks.textureBindSyncCallback,
                "install() must register the GLSM bind-sync callback; without it every "
                        + "converted bind report is dropped and the mirror goes stale");

        final int before1 = GlStateManager.textureState[1].textureName;
        final int before2 = GlStateManager.textureState[2].textureName;
        try {
            GLSMHooks.notifyTextureBindSync(1, 4242);
            assertEquals(4242, GlStateManager.textureState[1].textureName,
                    "a converted bind must land in the vanilla mirror for its unit");
            GLSMHooks.notifyTextureBindSync(1, 4242);
            assertEquals(4242, GlStateManager.textureState[1].textureName,
                    "a repeated report (the cache-hit shape: GLSM executed no new bind "
                            + "command) must still be written - the invariant is per "
                            + "executed bind request, not per state change");
            GLSMHooks.notifyTextureBindSync(2, 99);
            assertEquals(99, GlStateManager.textureState[2].textureName,
                    "the write is addressed by the reported unit, not by vanilla's own "
                            + "active-unit tracking");
            assertEquals(4242, GlStateManager.textureState[1].textureName,
                    "a bind on another unit must not disturb this unit's mirror");
            GLSMHooks.notifyTextureBindSync(1, 0);
            assertEquals(0, GlStateManager.textureState[1].textureName,
                    "an unbind is a bind of name 0 and must be mirrored as such");
        } finally {
            GlStateManager.textureState[1].textureName = before1;
            GlStateManager.textureState[2].textureName = before2;
        }
    }

    @Test
    void unitsOutsideVanillasTableAreDroppedQuietly() {
        VanillaTextureMirrorSync.install();
        assertDoesNotThrow(() -> GLSMHooks.notifyTextureBindSync(-1, 5),
                "a negative unit has no mirror slot and must be dropped, not thrown "
                        + "into the bind that reported it");
        assertDoesNotThrow(
                () -> GLSMHooks.notifyTextureBindSync(GlStateManager.textureState.length + 100, 5),
                "a unit beyond vanilla's own table has no mirror slot either");
    }

    @Test
    void convertedBindsDriveTheMirrorIncludingCacheHits() throws Exception {
        VanillaTextureMirrorSync.install();
        // Force the caching bind path regardless of which thread first loaded
        // GLStateManager: splashComplete is its always-cache switch, restored
        // afterwards so no other test observes the change.
        Field splashComplete = GLStateManager.class.getDeclaredField("splashComplete");
        splashComplete.setAccessible(true);
        boolean splashBefore = splashComplete.getBoolean(null);
        int activeBefore = GLSMTextures.getActiveTextureUnit();
        int mirrorBefore = GlStateManager.textureState[1].textureName;
        int texture = GLSMTextures.glGenTextures();
        try {
            splashComplete.setBoolean(null, true);
            assertTrue(GLStateManager.isCachingEnabled(),
                    "the caching bind path is the one under test");
            GLSMTextures.glActiveTexture(GL_TEXTURE1);

            GLSMTextures.glBindTexture(GL_TEXTURE_2D, texture);
            assertEquals(texture, GlStateManager.textureState[1].textureName,
                    "a converted 2D bind must land in the vanilla mirror for its unit");

            // Stale the mirror the way the unwired seat left it, then rebind the
            // same name: the executor runs no new bind command on this cache
            // hit, so only a report outside the cache-miss branch repairs it.
            GlStateManager.textureState[1].textureName = 7;
            GLSMTextures.glBindTexture(GL_TEXTURE_2D, texture);
            assertEquals(texture, GlStateManager.textureState[1].textureName,
                    "a cache-hit rebind must still report and repair the mirror");

            GLSMTextures.glBindTexture(GL_TEXTURE_CUBE_MAP, texture);
            assertEquals(texture, GlStateManager.textureState[1].textureName,
                    "a non-2D bind stays outside the fixed-function texture model "
                            + "and must not write the 2D mirror");

            GLSMTextures.glBindTexture(GL_TEXTURE_2D, 0);
            assertEquals(0, GlStateManager.textureState[1].textureName,
                    "a converted unbind is mirrored as name 0");
        } finally {
            GLSMTextures.glActiveTexture(GL_TEXTURE1);
            GLSMTextures.glBindTexture(GL_TEXTURE_2D, 0);
            GLSMTextures.glDeleteTextures(texture);
            GLSMTextures.glActiveTexture(GL_TEXTURE0 + activeBefore);
            GlStateManager.textureState[1].textureName = mirrorBefore;
            splashComplete.setBoolean(null, splashBefore);
        }
    }

    @Test
    void bothBindPathsShareTheReportingTail() throws Exception {
        // Structural pin (device-bound seat): the non-caching path resolves its
        // unit through an executor query, so it cannot be driven device-free;
        // what is pinned is that both paths end in the shared reporting tail,
        // with the caching path's tail call outside its cache-miss branch (the
        // cache-hit behaviour itself is executed above).
        final String textures = readSource(
                "facet-vulkan/src/main/java/org/soutalab/facet/glcompat/GLSMTextures.java");
        assertTrue(textures.contains("notifyTextureBindSync(target, activeUnit, texture);"),
                "finishTextureBind must carry the mirror report");
        final String report = "finishTextureBind(target, activeUnit, texture, claim);";
        final int first = textures.indexOf(report);
        final int second = textures.indexOf(report, first + 1);
        assertTrue(first >= 0 && second > first,
                "GLSMTextures.glBindTexture must report on both of its paths (the "
                        + "non-caching path and the caching path); found fewer than two "
                        + "report sites");

        final int cacheBranch = textures.indexOf("if (cachedBinding != texture");
        assertTrue(cacheBranch >= 0 && cacheBranch < second,
                "the caching path's report must follow the cache branch in the source");
        final String between = textures.substring(cacheBranch, second);
        final int setBinding = between.indexOf("mod(textureUnit).setBinding(texture, target);");
        assertTrue(setBinding >= 0, "the cache-miss branch body changed shape; re-pin this test");
        assertTrue(between.indexOf("\n        }\n", setBinding) >= 0,
                "the caching path's report must sit after the cache-miss branch closes: "
                        + "inside the branch it would fire only on cache misses and the "
                        + "mirror would go stale on every hit");
    }

    @Test
    void theRegistrationSeatAndItsAccessTransformerStayWired() throws Exception {
        // Structural pins: mod construction is a game-bound seat no unit test
        // stands up, and the AT file is shipped-artifact shape. The callback
        // registration and mirror write themselves are executed above.
        final String mod = readSource("forge122/src/main/java/org/soutalab/facet/FacetMod.java");
        assertTrue(mod.contains("org.soutalab.facet.forge.VanillaTextureMirrorSync.install();"),
                "FacetMod construction must install the sync; a registration that only "
                        + "exists as a class nobody calls is the unwired seat this fixes");

        final String at = readSource("forge122/src/main/resources/META-INF/facet_at.cfg");
        assertTrue(at.contains("public net.minecraft.client.renderer.GlStateManager$TextureState"),
                "the AT must widen GlStateManager$TextureState for the mirror write");
        assertTrue(at.contains("public net.minecraft.client.renderer.GlStateManager field_179174_p # textureState"),
                "the AT must widen GlStateManager.textureState (field_179174_p)");
        assertTrue(at.contains("public net.minecraft.client.renderer.GlStateManager$TextureState field_179059_b # textureName"),
                "the AT must widen TextureState.textureName (field_179059_b)");
    }

    @Test
    void theNoArgPushAttribPushesVanillasMask() {
        GLContextState ctx = GLStateManager.ctx();
        int depthBefore = ctx.attribDepth;
        GLSMAttribStack.glPushAttrib();
        try {
            assertEquals(depthBefore + 1, ctx.attribDepth,
                    "the no-arg push saves exactly one attrib level");
            int mask = ctx.attribSets[depthBefore].glMask;
            assertEquals(8256, mask,
                    "the no-arg glPushAttrib() must push 8256, the mask vanilla "
                            + "GlStateManager.pushAttrib() passes to GL11.glPushAttrib");
            assertEquals(GL_ENABLE_BIT | GL_LIGHTING_BIT, mask,
                    "8256 is GL_ENABLE_BIT | GL_LIGHTING_BIT: the enable-bit-only "
                            + "push is the inherited defect (census seat (d)) and "
                            + "drops the lighting group from the saved set");
        } finally {
            GLSMAttribStack.glPopAttrib();
        }
        assertEquals(depthBefore, ctx.attribDepth,
                "the pop restores the attrib depth the push found");
    }

    private static String read(Path source) throws Exception {
        return Files.readString(source).replace("\r\n", "\n");
    }

    /** Test working directories differ between the module gate and a repo-root run; the shapes are tried in turn. */
    private static String readSource(String repoRelative) throws Exception {
        final Path direct = Paths.get(repoRelative);
        if (Files.exists(direct)) {
            return read(direct);
        }
        final Path fromParent = Paths.get("..").resolve(repoRelative);
        if (Files.exists(fromParent)) {
            return read(fromParent);
        }
        final int slash = repoRelative.indexOf('/');
        if (slash > 0) {
            final Path stripped = Paths.get(repoRelative.substring(slash + 1));
            if (Files.exists(stripped)) {
                return read(stripped);
            }
        }
        throw new AssertionError("source not found from the test working directory: " + repoRelative);
    }
}
