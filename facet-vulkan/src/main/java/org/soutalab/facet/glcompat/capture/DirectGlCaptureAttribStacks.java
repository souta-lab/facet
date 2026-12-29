package org.soutalab.facet.glcompat.capture;

import static org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.GL_DEPTH_WRITEMASK_CAP;
import static org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.setCapability;
import static org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.sharedEnabled;
import static org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry.vulkanBackend;
import static org.soutalab.facet.glcompat.backend.DirectGlExecutor.EXECUTOR;

import org.lwjgl.opengl.GL11;
import org.soutalab.facet.glcompat.GLSMDraws;
import org.soutalab.facet.glcompat.GLStateManager;
import org.soutalab.facet.vulkan.FramebufferViewportState;
import org.soutalab.facet.vulkan.GlsmAttribStacks;
import org.soutalab.facet.vulkan.GlsmClientArrayState;
import org.soutalab.facet.vulkan.GlsmEnableState;
import org.soutalab.facet.vulkan.GlsmImmediateState;
import org.soutalab.facet.vulkan.Lane2ImmediateRecorder;
import org.soutalab.facet.vulkan.LegacyAttribSnapshot;
import org.soutalab.facet.vulkan.NativeRasterState;
import org.soutalab.facet.vulkan.NativeTextureBindings;

/**
 * The attribute stacks ({@code glPushAttrib}/{@code glPopAttrib} and the client-attrib pair)
 * split out of {@link DirectGlCaptureEntry} (issue #449; the section was ported from the
 * monolith as E4-b2).
 *
 * <p>Pure structural split, no behaviour change: the snapshot capture, the per-group restore
 * through the same owners, and the client vertex-pointer save/restore keep the same seats.
 * The counters, the mask census ({@code attribMasks}/{@code noteAttribMask}) and the depth /
 * alpha attribute records stay on the installed entry, which keeps thin public delegating
 * entrances; this holder is stateless.
 */
final class DirectGlCaptureAttribStacks {

    private DirectGlCaptureAttribStacks() {
    }

    // 0x2A02/0x2A01 (GL_POLYGON_OFFSET_LINE/_POINT, #1822): the fill enable's siblings are
    // GL_ENABLE_BIT state too, and the capture now reads them, so a push/pop must not leak them.
    private static final int[] ATTRIB_CAPABILITIES = {
            0x0BE2, 0x0B44, 0x0B71, 0x0BD0, 0x0B60, 0x0B50, 0x0BC0, 0x0C11, 0x8037, 0x0DE1, 0x0B57, 0x0B90, 0x0B41, 0x809D,
            0x2A02, 0x2A01,
    };

    private static boolean attribDepthWritesLive(DirectGlCaptureEntry entry) {
        Lane2ImmediateRecorder vulkan = vulkanBackend();
        return vulkan != null ? vulkan.facet$depthWritesLive() : entry.attribDepthWrites;
    }

    private static int attribDepthFuncLive(DirectGlCaptureEntry entry) {
        Lane2ImmediateRecorder vulkan = vulkanBackend();
        return vulkan != null ? vulkan.facet$depthFuncGl() : entry.attribDepthFunc;
    }

    private static int attribAlphaFuncLive(DirectGlCaptureEntry entry) {
        Lane2ImmediateRecorder vulkan = vulkanBackend();
        return vulkan != null ? vulkan.facet$alphaTestFuncGl() : entry.attribAlphaFunc;
    }

    private static float attribAlphaReferenceLive(DirectGlCaptureEntry entry) {
        Lane2ImmediateRecorder vulkan = vulkanBackend();
        return vulkan != null ? vulkan.facet$alphaTestReference() : entry.attribAlphaReference;
    }

    /** The legacy vertex-pointer record (the clientPointer(GL_VERTEX_ARRAY) live record). */
    private static GlsmClientArrayState.Pointer vertexPointerRecord() {
        return GlsmClientArrayState.current().clientPointer(0x8074, true);
    }

    static void pushAttrib(int mask) {
        DirectGlCaptureEntry stub = DirectGlCaptureEntry.installed();
        if (stub == null) {
            return;
        }
        int caps = ATTRIB_CAPABILITIES.length;
        LegacyAttribSnapshot snapshot = new LegacyAttribSnapshot(caps);
        snapshot.mask = mask;
        for (int i = 0; i < caps; i++) {
            snapshot.capabilities[i] = sharedEnabled(ATTRIB_CAPABILITIES[i]);
        }
        snapshot.red = GlsmImmediateState.current().red();
        snapshot.green = GlsmImmediateState.current().green();
        snapshot.blue = GlsmImmediateState.current().blue();
        snapshot.alpha = GlsmImmediateState.current().alpha();
        snapshot.lineWidth = GlsmImmediateState.current().lineWidth();
        snapshot.pointSize = GlsmImmediateState.current().pointSize();
        snapshot.depthWrites = attribDepthWritesLive(stub);
        snapshot.depthFunc = attribDepthFuncLive(stub);
        snapshot.alphaFunc = attribAlphaFuncLive(stub);
        snapshot.alphaReference = attribAlphaReferenceLive(stub);
        snapshot.blendSourceRgb = NativeRasterState.current().blendSrcRgb();
        snapshot.blendDestinationRgb = NativeRasterState.current().blendDstRgb();
        snapshot.blendSourceAlpha = NativeRasterState.current().blendSrcAlpha();
        snapshot.blendDestinationAlpha = NativeRasterState.current().blendDstAlpha();
        snapshot.blendEquationRgb = NativeRasterState.current().blendEquationRgb();
        snapshot.blendEquationAlpha = NativeRasterState.current().blendEquationAlpha();
        snapshot.colorMask = NativeRasterState.current().colorMask();
        snapshot.cullFace = NativeRasterState.current().cullFace();
        snapshot.frontFace = NativeRasterState.current().frontFace();
        snapshot.scissorX = NativeRasterState.current().scissorX();
        snapshot.scissorY = NativeRasterState.current().scissorY();
        snapshot.scissorWidth = NativeRasterState.current().scissorWidth();
        snapshot.scissorHeight = NativeRasterState.current().scissorHeight();
        snapshot.polygonOffsetFactor = NativeRasterState.current().polygonOffsetFactor();
        snapshot.polygonOffsetUnits = NativeRasterState.current().polygonOffsetUnits();
        snapshot.viewportX = FramebufferViewportState.current().x();
        snapshot.viewportY = FramebufferViewportState.current().y();
        snapshot.viewportWidth = FramebufferViewportState.current().width();
        snapshot.viewportHeight = FramebufferViewportState.current().height();
        snapshot.listBase = GLStateManager.getListBase();
        snapshot.activeTextureUnit = NativeTextureBindings.current().activeUnit();
        snapshot.texture2d = NativeTextureBindings.current().texture2d();
        // The ledgers can be older than the game's own last call, so what the game set is saved beside them and
        // each store gets its own value back.
        org.soutalab.facet.vulkan.lane2.RenderStateTable game = DirectGlCaptureEntry.gameStateTable();
        if (game != null) {
            snapshot.gameCaptured = true;
            snapshot.gameBlendSourceRgb = game.blendSrcRgb();
            snapshot.gameBlendDestinationRgb = game.blendDstRgb();
            snapshot.gameBlendSourceAlpha = game.blendSrcAlpha();
            snapshot.gameBlendDestinationAlpha = game.blendDstAlpha();
            snapshot.gameBlendEquationRgb = game.blendEquationRgb();
            snapshot.gameBlendEquationAlpha = game.blendEquationAlpha();
            snapshot.gameTextureUnit = game.activeTextureUnit();
            snapshot.gameTexture2d = game.boundTextureId();
        }
        // GL_LIGHTING_BIT's restorable part. The authority is the backend's immediate-state mirror, which is where the
        // game's GlStateManager path and the raw glLightfv route both write; this stub keeps no second copy, and
        // reading one would be the "restore a copy of a copy" shape the rest of this push avoids.
        org.soutalab.facet.vulkan.Lane2ImmediateRecorder lighting = vulkanBackend();
        if (lighting != null) {
            System.arraycopy(lighting.facet$lightDirections(), 0, snapshot.lightDirections, 0, 6);
            System.arraycopy(lighting.facet$lightDiffuse(), 0, snapshot.lightDiffuse, 0, 6);
            System.arraycopy(lighting.facet$lightAmbient(), 0, snapshot.lightAmbient, 0, 3);
            snapshot.shadeModel = lighting.facet$shadeModel();
            snapshot.lightingCaptured = true;
        }
        // GL_FOG_BIT's restorable part. The authority is the fog owner, which the game's GlStateManager path and
        // the raw glFog route both write; it exists unconditionally, so there is no "not captured" case here of
        // the kind the lighting group needs. The enable is captured beside the parameters because GL keeps it in
        // the fog group too: a mask like AdvancedRocketry's 0xBC1 (fog group, no GL_ENABLE_BIT) still expects the
        // pop to put it back (ITEM382-SCAN section 3.1).
        org.soutalab.facet.vulkan.ImmediateFogState fog = org.soutalab.facet.vulkan.ImmediateFogState.current();
        snapshot.fogEnabled = fog.enabled();
        snapshot.fogMode = fog.glMode();
        snapshot.fogDensity = fog.getFogDensity();
        snapshot.fogStart = fog.getFogStart();
        snapshot.fogEnd = fog.getFogEnd();
        float[] fogColor = fog.getFogColor();
        snapshot.fogColor[0] = fogColor[0];
        snapshot.fogColor[1] = fogColor[1];
        snapshot.fogColor[2] = fogColor[2];
        snapshot.fogColor[3] = fog.colorAlpha();
        stub.attribPushes++;
        stub.noteAttribMask(mask);
        if (!GlsmAttribStacks.current().pushServer(snapshot)) {
            // A push past the stack bound is GL_STACK_OVERFLOW with the
            // stack unchanged; counting it in the census alone left
            // glGetError reporting GL_NO_ERROR.
            EXECUTOR.recordError(GL11.GL_STACK_OVERFLOW);
            stub.attribOverflow++;
            return;
        }
    }

    static void popAttrib() {
        DirectGlCaptureEntry stub = DirectGlCaptureEntry.installed();
        if (stub == null) {
            return;
        }
        LegacyAttribSnapshot snapshot = GlsmAttribStacks.current().popServer();
        if (snapshot == null) {
            // A pop with nothing pushed is GL_STACK_UNDERFLOW with nothing
            // restored, not just a census count.
            EXECUTOR.recordError(GL11.GL_STACK_UNDERFLOW);
            stub.attribUnmatchedPops++;
            return;
        }
        stub.attribPops++;
        restoreAttrib(stub, snapshot);
    }

    private static void restoreAttrib(DirectGlCaptureEntry entry, LegacyAttribSnapshot snapshot) {
        org.soutalab.facet.vulkan.FacetBackend backend =
                org.soutalab.facet.vulkan.FacetBackends.current();
        int restored = 0;
        if (restoresAttrib(snapshot, LegacyAttribSnapshot.ENABLE_BIT)) {
            for (int i = 0; i < ATTRIB_CAPABILITIES.length; i++) {
                setCapability(ATTRIB_CAPABILITIES[i], snapshot.capabilities[i]);
            }
            restored |= LegacyAttribSnapshot.ENABLE_BIT;
        }
        if (restoresAttrib(snapshot, LegacyAttribSnapshot.CURRENT_BIT)) {
            GlsmImmediateState.current().color(snapshot.red, snapshot.green, snapshot.blue, snapshot.alpha);
            // The group payload reads its colour from the backend mirror, not from these fields: restoring only the
            // stub would leave the popped draw's tint as the next vanilla group's colour.
            if (backend != null) {
                backend.setColor(GlsmImmediateState.current().red(), GlsmImmediateState.current().green(), GlsmImmediateState.current().blue(), GlsmImmediateState.current().alpha());
            }
            restored |= LegacyAttribSnapshot.CURRENT_BIT;
        }
        if (restoresAttrib(snapshot, LegacyAttribSnapshot.LINE_BIT)) {
            GlsmImmediateState.current().lineWidth(snapshot.lineWidth);
            restored |= LegacyAttribSnapshot.LINE_BIT;
        }
        if (restoresAttrib(snapshot, LegacyAttribSnapshot.POINT_BIT)) {
            GlsmImmediateState.current().pointSize(snapshot.pointSize);
            restored |= LegacyAttribSnapshot.POINT_BIT;
        }
        if (restoresAttrib(snapshot, LegacyAttribSnapshot.DEPTH_BUFFER_BIT)) {
            entry.attribDepthWrites = snapshot.depthWrites;
            entry.attribDepthFunc = snapshot.depthFunc;
            // GL_DEPTH_WRITEMASK is answered from the enable record when no backend mirror exists, and the restore has
            // to land there too or the query keeps reporting the pushed block's value.
            GlsmEnableState.current().set(GL_DEPTH_WRITEMASK_CAP, snapshot.depthWrites);
            if (backend != null) {
                backend.setDepthMask(snapshot.depthWrites);
                backend.depthFunc(snapshot.depthFunc);
            }
            restored |= LegacyAttribSnapshot.DEPTH_BUFFER_BIT;
        }
        if (restoresAttrib(snapshot, LegacyAttribSnapshot.COLOR_BUFFER_BIT)) {
            // GL puts the blend factors and equation, the colour write mask and the alpha test's comparison in
            // GL_COLOR_BUFFER_BIT - the *enables* are GL_ENABLE_BIT, which is why this is a separate group.
            NativeRasterState.current().blendFunc(snapshot.blendSourceRgb, snapshot.blendDestinationRgb,
                    snapshot.blendSourceAlpha, snapshot.blendDestinationAlpha);
            NativeRasterState.current().blendEquation(snapshot.blendEquationRgb, snapshot.blendEquationAlpha);
            NativeRasterState.current().colorMask(snapshot.colorMask);
            if (org.soutalab.facet.vulkan.lane2.RenderStateTable.SINGLE_TABLE) {
                org.soutalab.facet.vulkan.lane2.RenderStateTable table =
                        org.soutalab.facet.vulkan.lane2.RenderStateTable.current();
                if (snapshot.gameCaptured) {
                    table.setBlendFuncSeparate(snapshot.gameBlendSourceRgb, snapshot.gameBlendDestinationRgb,
                            snapshot.gameBlendSourceAlpha, snapshot.gameBlendDestinationAlpha);
                    table.setBlendEquation(snapshot.gameBlendEquationRgb, snapshot.gameBlendEquationAlpha);
                } else {
                    table.setBlendFuncSeparate(snapshot.blendSourceRgb, snapshot.blendDestinationRgb,
                            snapshot.blendSourceAlpha, snapshot.blendDestinationAlpha);
                    table.setBlendEquation(snapshot.blendEquationRgb, snapshot.blendEquationAlpha);
                }
                table.setColorMask(snapshot.colorMask);
            }
            if (!Float.isNaN(snapshot.alphaReference)) {
                float alphaReference = Math.max(0.0f, Math.min(1.0f, snapshot.alphaReference));
                entry.attribAlphaFunc = snapshot.alphaFunc;
                entry.attribAlphaReference = alphaReference;
                if (backend != null) {
                    backend.setAlphaFunc(snapshot.alphaFunc, alphaReference);
                }
            }
            restored |= LegacyAttribSnapshot.COLOR_BUFFER_BIT;
        }
        if (restoresAttrib(snapshot, LegacyAttribSnapshot.POLYGON_BIT)) {
            NativeRasterState.current().cullFace(snapshot.cullFace);
            NativeRasterState.current().frontFace(snapshot.frontFace);
            NativeRasterState.current().polygonOffset(snapshot.polygonOffsetFactor, snapshot.polygonOffsetUnits);
            restored |= LegacyAttribSnapshot.POLYGON_BIT;
        }
        if (restoresAttrib(snapshot, LegacyAttribSnapshot.SCISSOR_BIT)) {
            NativeRasterState.current().scissor(snapshot.scissorX, snapshot.scissorY,
                    snapshot.scissorWidth, snapshot.scissorHeight);
            restored |= LegacyAttribSnapshot.SCISSOR_BIT;
        }
        if (restoresAttrib(snapshot, LegacyAttribSnapshot.VIEWPORT_BIT)) {
            // Through the backend when there is one: it owns the group key's viewport term and the live sizes the
            // offers outside the full-target contract are refused against, and its own viewport writer updates the
            // packed rectangle and this stub's fields. Without a backend the packed value is still what the capture
            // reads, so it is written directly rather than left describing the popped block's rectangle.
            Lane2ImmediateRecorder vulkan = vulkanBackend();
            if (vulkan != null) {
                vulkan.viewport(snapshot.viewportX, snapshot.viewportY,
                        snapshot.viewportWidth, snapshot.viewportHeight);
            } else {
                FramebufferViewportState.current().set(snapshot.viewportX, snapshot.viewportY,
                        snapshot.viewportWidth, snapshot.viewportHeight);
            }
            restored |= LegacyAttribSnapshot.VIEWPORT_BIT;
        }
        if (restoresAttrib(snapshot, LegacyAttribSnapshot.LIST_BIT)) {
            GLSMDraws.glListBase(snapshot.listBase);
            restored |= LegacyAttribSnapshot.LIST_BIT;
        }
        if (restoresAttrib(snapshot, LegacyAttribSnapshot.TEXTURE_BIT)) {
            NativeTextureBindings.current().activeUnit(snapshot.activeTextureUnit);
            NativeTextureBindings.current().bindTexture2d(snapshot.texture2d);
            if (snapshot.gameCaptured) {
                // The game's next bind and draw read the table, not the ledger.
                org.soutalab.facet.vulkan.lane2.RenderStateTable table =
                        org.soutalab.facet.vulkan.lane2.RenderStateTable.current();
                table.setActiveTextureUnit(snapshot.gameTextureUnit);
                table.bindTexture(snapshot.gameTextureUnit, snapshot.gameTexture2d);
            }
            restored |= LegacyAttribSnapshot.TEXTURE_BIT;
        }
        if (restoresAttrib(snapshot, LegacyAttribSnapshot.LIGHTING_BIT) && snapshot.lightingCaptured
                && vulkanBackend() != null) {
            Lane2ImmediateRecorder lighting = vulkanBackend();
            // The group is restored in part (see LegacyAttribSnapshot.PARTIAL_GROUPS): the two directions, the two
            // diffuse colours, the scene ambient and the shade model. The material and per-light ambient/specular/spot
            // terms GL also keeps in this group do not exist in this renderer's payload, so they are counted as the
            // partial gap rather than silently claimed.
            if (lighting.facet$restoreLightState(snapshot.lightDirections, snapshot.lightDiffuse,
                    snapshot.lightAmbient, snapshot.shadeModel)) {
                entry.attribLightingRestoresChanged++;
            }
            entry.attribLightingRestores++;
            restored |= LegacyAttribSnapshot.LIGHTING_BIT;
        }
        if (restoresAttrib(snapshot, LegacyAttribSnapshot.FOG_BIT)) {
            // The group is restored in part (see LegacyAttribSnapshot.PARTIAL_GROUPS): the enable, the mode, the
            // density, the start/end and the colour go back through the fog owner's own setters, so a restore
            // that changes a value takes the same batch-boundary flush a game write would. GL_FOG_INDEX has no
            // counterpart in the owner and is the counted partial gap.
            org.soutalab.facet.vulkan.ImmediateFogState fog =
                    org.soutalab.facet.vulkan.ImmediateFogState.current();
            fog.enabled(snapshot.fogEnabled);
            fog.parameter(0x0B65, snapshot.fogMode);
            fog.parameter(0x0B62, snapshot.fogDensity);
            fog.parameter(0x0B63, snapshot.fogStart);
            fog.parameter(0x0B64, snapshot.fogEnd);
            fog.color(snapshot.fogColor[0], snapshot.fogColor[1], snapshot.fogColor[2], snapshot.fogColor[3]);
            restored |= LegacyAttribSnapshot.FOG_BIT;
        }
        entry.attribRestoredGroups += Integer.bitCount(restored);
        entry.attribUnrestoredGroups += Integer.bitCount(selectsAttrib(snapshot, LegacyAttribSnapshot.UNMODELLED_GROUPS));
        entry.attribPartialGroups += Integer.bitCount(selectsAttrib(snapshot, LegacyAttribSnapshot.PARTIAL_GROUPS));
        entry.lastAttribRestored = restored;
        entry.lastAttribMask = snapshot.mask;
    }

    /** {@return whether this pop restores {@code group}} - the mask rule, applied unconditionally. */
    private static boolean restoresAttrib(LegacyAttribSnapshot snapshot, int group) {
        return snapshot.restores(group);
    }

    /** {@return the groups a push with this mask selects that this renderer cannot put back}. */
    private static int selectsAttrib(LegacyAttribSnapshot snapshot, int groups) {
        return snapshot.mask & groups;
    }

    static void pushClientAttrib() {
        DirectGlCaptureEntry stub = DirectGlCaptureEntry.installed();
        if (stub == null) {
            return;
        }
        if (!GlsmAttribStacks.current().pushClient(new long[] {vertexPointerRecord().size, vertexPointerRecord().type,
                vertexPointerRecord().stride, vertexPointerRecord().offset, GlsmEnableState.current().enabled(0x8074) ? 1 : 0,
                vertexPointerRecord().normalized ? 1L : 0L, vertexPointerRecord().integer ? 1L : 0L})) {
            // A push past the client stack bound is GL_STACK_OVERFLOW with
            // the stack unchanged; dropping it silently left glGetError at
            // GL_NO_ERROR.
            EXECUTOR.recordError(GL11.GL_STACK_OVERFLOW);
        }
    }

    static void popClientAttrib() {
        DirectGlCaptureEntry stub = DirectGlCaptureEntry.installed();
        if (stub == null) {
            return;
        }
        long[] saved = GlsmAttribStacks.current().popClient();
        if (saved == null) {
            // A pop with nothing pushed is GL_STACK_UNDERFLOW with the
            // client pointer record unchanged.
            EXECUTOR.recordError(GL11.GL_STACK_UNDERFLOW);
            return;
        }
        vertexPointerRecord().size = (int) saved[0];
        vertexPointerRecord().type = (int) saved[1];
        vertexPointerRecord().stride = (int) saved[2];
        vertexPointerRecord().offset = saved[3];
        GlsmEnableState.current().set(0x8074, saved[4] != 0);
        vertexPointerRecord().normalized = saved.length > 5 && saved[5] != 0L;
        vertexPointerRecord().integer = saved.length > 6 && saved[6] != 0L;
        // The restored pointer is attribute 0's record too; the two views of it must not drift apart.
        GlsmClientArrayState.VaoAttrib attrib = GlsmClientArrayState.current().boundAttribs()[0];
        attrib.size = vertexPointerRecord().size;
        attrib.type = vertexPointerRecord().type;
        attrib.stride = vertexPointerRecord().stride;
        attrib.offset = vertexPointerRecord().offset;
        attrib.normalized = vertexPointerRecord().normalized;
        attrib.integer = vertexPointerRecord().integer;
        attrib.pointerSet = true;
    }
}
