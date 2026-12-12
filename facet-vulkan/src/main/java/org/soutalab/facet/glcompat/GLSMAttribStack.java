package org.soutalab.facet.glcompat;
/*
 * Converted natively into facet from Angelica's GLSM (GTNewHorizons).
 * Original: com.gtnewhorizons.angelica.glsm (Angelica, LGPL-3.0).
 * License: LGPL-3.0 (with Mesa MIT pockets where the original file notes them).
 * See THIRD_PARTY_NOTICES.md. The supplier backend SPI (RenderBackend /
 * BackendManager) was NOT carried over; execution bottoms out on facet's
 * own DirectGlVulkanSink through DirectGlExecutor.
 */


import org.soutalab.facet.glcompat.GLContextState;
import org.soutalab.facet.glcompat.stacks.BooleanStateStack;
import org.soutalab.facet.glcompat.stacks.CowDispatch;
import org.soutalab.facet.glcompat.stacks.CowStateStack;
import org.soutalab.facet.glcompat.stacks.RetainedState;
import java.util.List;
import org.lwjgl.opengl.GL15;
import org.soutalab.facet.glcompat.DisplayListManager.RecordMode;
import org.soutalab.facet.glcompat.ffp.ShaderManager;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL30;

import static org.soutalab.facet.glcompat.GLStateManager.CLIENT_ATTRIB_STACK_DEPTH;
import static org.soutalab.facet.glcompat.GLStateManager.MAX_ATTRIB_STACK_DEPTH;
import static org.soutalab.facet.glcompat.GLStateManager.rejectExitCapture;
import static org.soutalab.facet.glcompat.GLStateManager.ctx;
import static org.soutalab.facet.glcompat.GLStateManager.restorePixelStore;
import static org.soutalab.facet.glcompat.GLStateManager.warnOnce;
import static org.soutalab.facet.glcompat.GLStateManager.RETAINED_SLOT;
import static org.soutalab.facet.glcompat.GLStateManager.applyHintState;
import static org.soutalab.facet.glcompat.GLStateManager.applyPointState;
import static org.soutalab.facet.glcompat.GLStateManager.applyPolygonOffset;
import static org.soutalab.facet.glcompat.GLStateManager.applyRetainedChanges;
import static org.soutalab.facet.glcompat.GLStateManager.glUseProgram;
import static org.soutalab.facet.glcompat.GLStateManager.issueBlendFunc;
import static org.soutalab.facet.glcompat.GLStateManager.lineWidthMax;
import static org.soutalab.facet.glcompat.GLStateManager.lineWidthMin;
import static org.soutalab.facet.glcompat.GLStateManager.programLifetimeGeneration;
import static org.soutalab.facet.glcompat.backend.DirectGlExecutor.EXECUTOR;

public final class GLSMAttribStack {

    private GLSMAttribStack() {}

    /** Records one display-list command; returns true when recording is COMPILE-only. */
    private static boolean compileOnly(Runnable record) {
        final RecordMode mode = DisplayListManager.getRecordMode();
        if (mode == RecordMode.NONE) {
            return false;
        }
        record.run();
        return mode == RecordMode.COMPILE;
    }

    public static void glPushClientAttrib(int mask) {
        rejectExitCapture();
        final int slot = ctx().clientAttribStackPointer;
        if (slot >= CLIENT_ATTRIB_STACK_DEPTH) {
            warnOnce("pushclientattrib-overflow", "glPushClientAttrib called with a full client attribute stack ({} deep); ignoring", CLIENT_ATTRIB_STACK_DEPTH);
            return;
        }
        ctx().vaos.saveClientArrays(slot, mask, ctx().boundVAO, ctx().boundVBO);
        ctx().clientAttribSavedTextureUnit[slot] = ctx().clientActiveTextureUnit;
        ctx().clientAttribSavedVertexFlags[slot] = ShaderManager.getInstance().getCurrentVertexFlags();
        if ((mask & GL11.GL_CLIENT_PIXEL_STORE_BIT) != 0) {
            ctx().clientAttribSavedPixelUnpack[slot] = ctx().pixelUnpackState;
            ctx().clientAttribSavedPixelPack[slot] = ctx().pixelPackState;
        }
        ctx().clientAttribStackPointer = slot + 1;
    }

    public static void glPopClientAttrib() {
        rejectExitCapture();
        if (ctx().clientAttribStackPointer == 0) {
            warnOnce("popclientattrib-underflow", "glPopClientAttrib called with an empty client attribute stack; ignoring");
            return;
        }
        final int slot = --ctx().clientAttribStackPointer;
        final int mask = ctx().vaos.savedClientAttribMask(slot);
        if ((mask & GL11.GL_CLIENT_PIXEL_STORE_BIT) != 0) {
            restorePixelStore(ctx().clientAttribSavedPixelUnpack[slot], ctx().clientAttribSavedPixelPack[slot]);
            ctx().clientAttribSavedPixelUnpack[slot] = null;
            ctx().clientAttribSavedPixelPack[slot] = null;
        }
        if ((mask & GL11.GL_CLIENT_VERTEX_ARRAY_BIT) == 0) return;
        ctx().vaos.restoreClientArrays(slot);
        ctx().clientActiveTextureUnit = ctx().clientAttribSavedTextureUnit[slot];
        ShaderManager.getInstance().setCurrentVertexFlags(ctx().clientAttribSavedVertexFlags[slot]);
    }

    public static void glPushAttrib(int mask) {
        if (compileOnly(() -> DisplayListManager.recordPushAttrib(mask))) {
            return;
        }
        GLDebug.pushGroup("pushState");
        GLStateManager.pushState(mask);
    }

    public static void glPopAttrib() {
        if (compileOnly(DisplayListManager::recordPopAttrib)) {
            return;
        }
        GLDebug.popGroup();
        ctx().poppingAttributes = true;
        try {
            popStateBracketed();
        } finally {
            ctx().poppingAttributes = false;
        }
    }

    /** Runs the pop inside its own debug group, closing the group on every exit path. */
    private static void popStateBracketed() {
        GLDebug.pushGroup("popState");
        try {
            popState();
        } finally {
            GLDebug.popGroup();
        }
    }

    public static void glPushAttrib() {
        // Vanilla GlStateManager.pushAttrib() passes 8256 to GL11.glPushAttrib; the
        // converted no-arg form must push the same mask. Pushing GL_ENABLE_BIT alone
        // (the inherited Angelica shape - census q-facet-v040-0943
        // seat (d)) drops the rest of vanilla's mask from the saved set.
        glPushAttrib(8256);
    }

    public static void registerModifiedState(int id) {
        registerModifiedState(ctx(), id);
    }

    public static void registerModifiedState(GLContextState c, int id) {
        if (c.attribDepth <= 0) return;
        final int depth = c.attribDepth - 1;
        c.modifiedIds[depth][c.modifiedCount[depth]++] = id;
    }

    public static int pushState(StateSet set) {
        return GLStateManager.pushState(set);
    }

    public static void pushState(int mask) {
        GLStateManager.pushState(mask);
    }

    public static void popStateTo(int depth) {
        GLStateManager.popStateTo(depth);
    }

    public static void popState() {
        GLStateManager.popState();
    }

    public static void retainModifiedState(int depth, RetainedState out) {
        final GLContextState glCtx = ctx();
        final boolean isOpenPush = depth >= 0 && depth == glCtx.attribDepth - 1;
        if (!isOpenPush) {
            throw new IllegalStateException("retainModifiedState: depth " + depth + " is not the open push (attrib depth " + glCtx.attribDepth + ")");
        }
        glCtx.retainedOwner = out;
        final int count = glCtx.modifiedCount[depth];
        out.ensureCapacity(count);
        final int[] ids = glCtx.modifiedIds[depth];
        int i = 0;
        while (i < count) {
            final int id = ids[i];
            glCtx.stackById[id].captureSlot(RETAINED_SLOT);
            out.ids[i] = id;
            i++;
        }
        out.count = count;
        out.program = glCtx.activeProgram;
        out.programGen = programLifetimeGeneration;
    }

    public static void applyRetainedState(RetainedState in) {
        rejectExitCapture();
        final GLContextState glCtx = ctx();
        if (glCtx.retainedOwner != in) return;
        int firstChanged = in.count;
        for (int i = 0; i < in.count; i++) {
            final int id = in.ids[i];
            if (CowDispatch.slotChanged(glCtx.kindById[id], glCtx.stackById[id], RETAINED_SLOT)) {
                firstChanged = i;
                break;
            }
        }
        if (firstChanged < in.count) applyRetainedChanges(glCtx, in, firstChanged);
        final boolean programStale = in.program != glCtx.activeProgram;
        if (programStale && (in.program == 0 || in.programGen == programLifetimeGeneration)) {
            glUseProgram(in.program);
        }
    }

    public static void replayStateToBackend() {
        rejectExitCapture();
        final GLContextState glCtx = ctx();
        replayBooleanStates(glCtx);
        replayBindings(glCtx);
        replayDepthBlendColor(glCtx);
        replayStencil(glCtx);
        replayViewportAndPolygon(glCtx);
    }

    private static void replayBooleanStates(GLContextState glCtx) {
        for (BooleanStateStack state : glCtx.allBooleanStates) {
            state.applyToBackend();
        }
    }

    private static void replayBindings(GLContextState glCtx) {
        final int vaoToBind = glCtx.boundVAO != 0 ? glCtx.boundVAO : glCtx.defaultVAO;
        EXECUTOR.bindVertexArray(vaoToBind);
        EXECUTOR.bindBuffer(GL15.GL_ARRAY_BUFFER, glCtx.boundVBO);
        EXECUTOR.useProgram(glCtx.activeProgram);
        glCtx.ffp.invalidateProgram();
    }

    private static void replayDepthBlendColor(GLContextState glCtx) {
        EXECUTOR.depthFunc(glCtx.depthState.getFunc());
        EXECUTOR.depthMask(glCtx.depthState.isMaskEnabled());
        EXECUTOR.clearDepth(glCtx.depthState.getClearValue());

        GLStateManager.issueBlendFunc(glCtx.blendState);
        EXECUTOR.blendEquationSeparate(glCtx.blendState.getEquationRgb(), glCtx.blendState.getEquationAlpha());
        EXECUTOR.blendColor(glCtx.blendState.getBlendColorR(), glCtx.blendState.getBlendColorG(), glCtx.blendState.getBlendColorB(), glCtx.blendState.getBlendColorA());
        EXECUTOR.colorMask(glCtx.colorMask.red, glCtx.colorMask.green, glCtx.colorMask.blue, glCtx.colorMask.alpha);
        EXECUTOR.clearColor(glCtx.clearColor.getRed(), glCtx.clearColor.getGreen(), glCtx.clearColor.getBlue(), glCtx.clearColor.getAlpha());
        EXECUTOR.logicOp(glCtx.logicOpMode.getValue());
    }

    private static void replayStencil(GLContextState glCtx) {
        // Per-operation front/back order is the backend emission order; keep it.
        EXECUTOR.stencilFuncSeparate(GL11.GL_FRONT, glCtx.stencilState.getFuncFront(), glCtx.stencilState.getRefFront(), glCtx.stencilState.getValueMaskFront());
        EXECUTOR.stencilFuncSeparate(GL11.GL_BACK, glCtx.stencilState.getFuncBack(), glCtx.stencilState.getRefBack(), glCtx.stencilState.getValueMaskBack());
        EXECUTOR.stencilOpSeparate(GL11.GL_FRONT, glCtx.stencilState.getFailOpFront(), glCtx.stencilState.getZFailOpFront(), glCtx.stencilState.getZPassOpFront());
        EXECUTOR.stencilOpSeparate(GL11.GL_BACK, glCtx.stencilState.getFailOpBack(), glCtx.stencilState.getZFailOpBack(), glCtx.stencilState.getZPassOpBack());
        EXECUTOR.stencilMaskSeparate(GL11.GL_FRONT, glCtx.stencilState.getWriteMaskFront());
        EXECUTOR.stencilMaskSeparate(GL11.GL_BACK, glCtx.stencilState.getWriteMaskBack());
        EXECUTOR.clearStencil(glCtx.stencilState.getClearValue());
    }

    private static void replayViewportAndPolygon(GLContextState glCtx) {
        EXECUTOR.viewport(glCtx.viewportState.x, glCtx.viewportState.y, glCtx.viewportState.width, glCtx.viewportState.height);
        EXECUTOR.depthRange(glCtx.viewportState.depthRangeNear, glCtx.viewportState.depthRangeFar);
        EXECUTOR.scissor(glCtx.scissorState.x, glCtx.scissorState.y, glCtx.scissorState.width, glCtx.scissorState.height);
        EXECUTOR.lineWidth(Math.max(lineWidthMin, Math.min(lineWidthMax, glCtx.lineState.getWidth())));
        applyPointState(glCtx);
        applyHintState(glCtx);

        EXECUTOR.polygonMode(GL11.GL_FRONT_AND_BACK, glCtx.polygonState.getFrontMode());
        applyPolygonOffset(glCtx);
        EXECUTOR.cullFace(glCtx.polygonState.getCullFaceMode());
        EXECUTOR.frontFace(glCtx.polygonState.getFrontFace());
        EXECUTOR.bindFramebuffer(GL30.GL_DRAW_FRAMEBUFFER, glCtx.drawFramebuffer);
        EXECUTOR.bindFramebuffer(GL30.GL_READ_FRAMEBUFFER, glCtx.readFramebuffer);
    }

    public static boolean isPoppingAttributes() {
        return ctx().poppingAttributes;
    }

    public static int getAttribDepth() {
        return ctx().attribDepth;
    }
}
