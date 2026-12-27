package org.soutalab.facet.glcompat;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.IntBuffer;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.lwjgl.system.MemoryUtil;
import org.soutalab.facet.core.state.LightStateRegister;
import org.soutalab.facet.glcompat.backend.DirectGlExecutor;
import org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry;
import org.soutalab.facet.glcompat.capture.GlFn;
import org.soutalab.facet.glcompat.texture.TextureInfoCache;
import org.soutalab.facet.vulkan.FramebufferAttachmentTable;
import org.soutalab.facet.vulkan.GlsmClientArrayState;
import org.soutalab.facet.vulkan.GlsmNameLedger;
import org.soutalab.facet.vulkan.NativeTextureBindings;
import org.soutalab.facet.vulkan.lane2.Lane2StateMirror;
import org.soutalab.facet.vulkan.lane2.RenderStateTable;

/**
 * Raw GL delete routes must settle the owning GLSM and executor state, not just the name
 * ledger: deleting a bound VAO restores the context default binding and retires the executor
 * record; deleting an attached renderbuffer detaches it from its framebuffer and retires the
 * executor record; deleting a texture clears the capture/parameter records, runs the deferred
 * texture lifetime, and removes the executor record on flush.
 *
 * <p>Driven through the production GLSM entry points against the production executor
 * singleton, following the {@code FramebufferAttachmentLifetimeContractTest} and
 * {@code ClientArrayDrawContractTest} harnesses.
 */
class RawGlDeleteGlsmStateContractTest {

    private static final int GL_TEXTURE_2D = 0x0DE1;
    private static final int GL_TEXTURE0 = 0x84C0;
    private static final int GL_FRAMEBUFFER = 0x8D40;
    private static final int GL_RENDERBUFFER = 0x8D41;
    private static final int GL_COLOR_ATTACHMENT0 = 0x8CE0;
    private static final int GL_FRAMEBUFFER_ATTACHMENT_OBJECT_NAME = 0x8CD1;
    private static final int GL_FRAMEBUFFER_INCOMPLETE_MISSING_ATTACHMENT = 0x8CD7;
    private static final int GL_RGBA8 = 0x8058;

    private final DirectGlExecutor executor = DirectGlExecutor.EXECUTOR;

    private Field splashField;
    private boolean savedSplash;
    private Field installedField;
    private DirectGlCaptureEntry previousInstalled;
    private GLContextState ctx;
    private int savedActiveUnit;
    private int savedTexture2d;

    @BeforeEach
    void installCaptureEntryAndSplash() throws Exception {
        GLSMTextureLifetime.resetForTesting();
        this.splashField = GLStateManager.class.getDeclaredField("splashComplete");
        this.splashField.setAccessible(true);
        this.savedSplash = this.splashField.getBoolean(null);
        this.splashField.setBoolean(null, true);

        this.installedField = DirectGlCaptureEntry.class.getDeclaredField("installed");
        this.installedField.setAccessible(true);
        this.previousInstalled = (DirectGlCaptureEntry) this.installedField.get(null);
        var ctor = DirectGlCaptureEntry.class.getDeclaredConstructor();
        ctor.setAccessible(true);
        this.installedField.set(null, ctor.newInstance());

        this.ctx = GLStateManager.ctx();
        this.savedActiveUnit = this.ctx.activeTextureUnit.getValue();
        this.savedTexture2d = GLSMTextures.getBoundTextureForServerState(Math.max(0, this.savedActiveUnit));
        if (this.ctx.defaultVAO == 0) {
            this.ctx.defaultVAO = this.executor.genVertexArrays();
        }
        if (!this.ctx.vaos.isInitialized()) {
            this.ctx.boundVAO = this.ctx.defaultVAO;
            this.ctx.vaos.init(this.ctx.defaultVAO);
        }
        GlsmClientArrayState.current().bindVertexArray(0);
        GlsmClientArrayState.current().bindRenderbuffer(0);
    }

    @AfterEach
    void restoreCaptureEntryAndContext() throws Exception {
        GlsmClientArrayState.current().bindVertexArray(0);
        GlsmClientArrayState.current().bindRenderbuffer(0);
        GLSMTextureLifetime.resetForTesting();
        GLSMTextures.glActiveTexture(GL_TEXTURE0 + Math.max(0, this.savedActiveUnit));
        if (this.savedTexture2d >= 0) {
            GLSMTextures.glBindTexture(GL_TEXTURE_2D, this.savedTexture2d);
        }
        this.splashField.setBoolean(null, this.savedSplash);
        this.installedField.set(null, this.previousInstalled);
    }

    @Test
    void rawArrayVertexArrayDeleteRestoresDefaultAndRetiresGlsmAndExecutorRecords() {
        int vao = GLSMVertexInput.glGenVertexArrays();
        GlsmNameLedger ledger = GlsmNameLedger.current();
        ledger.addName(vao, GlsmNameLedger.NameKind.VERTEX_ARRAY);
        GLSMVertexInput.glBindVertexArray(vao);
        GlsmClientArrayState.current().bindVertexArray(vao);
        GlsmClientArrayState.current().bindAttribs(vao);
        IntBuffer names = MemoryUtil.memAllocInt(1);
        try {
            names.put(0, vao);
            assertEquals(vao, this.ctx.boundVAO);
            assertTrue(this.executor.isVertexArray(vao));

            DirectGlCaptureEntry.deleteObjects("glDeleteVertexArrays", 1, MemoryUtil.memAddress(names));

            assertEquals(this.ctx.defaultVAO, this.ctx.boundVAO,
                    "deleting the bound VAO restores the context default binding");
            assertEquals(0, GlsmClientArrayState.current().boundVertexArray(),
                    "the client-array bound VAO is cleared");
            assertFalse(this.executor.isVertexArray(vao), "the executor VAO record is retired");
            assertFalse(ledger.isLive(vao), "the name ledger claim is retired");
        } finally {
            MemoryUtil.memFree(names);
            if (this.executor.isVertexArray(vao)) {
                GLSMVertexInput.glDeleteVertexArrays(vao);
            }
            ledger.removeName(vao);
            GlsmClientArrayState.current().bindVertexArray(0);
        }
    }

    @Test
    void rawScalarVertexArrayDeleteUsesTheSameSettlement() {
        int vao = GLSMVertexInput.glGenVertexArrays();
        GlsmNameLedger ledger = GlsmNameLedger.current();
        ledger.addName(vao, GlsmNameLedger.NameKind.VERTEX_ARRAY);
        GLSMVertexInput.glBindVertexArray(vao);
        GlsmClientArrayState.current().bindVertexArray(vao);
        try {
            DirectGlCaptureEntry.deleteObject("glDeleteVertexArrays", vao);

            assertEquals(this.ctx.defaultVAO, this.ctx.boundVAO);
            assertEquals(0, GlsmClientArrayState.current().boundVertexArray());
            assertFalse(this.executor.isVertexArray(vao));
            assertFalse(ledger.isLive(vao));
        } finally {
            if (this.executor.isVertexArray(vao)) {
                GLSMVertexInput.glDeleteVertexArrays(vao);
            }
            ledger.removeName(vao);
            GlsmClientArrayState.current().bindVertexArray(0);
        }
    }

    @Test
    void rawArrayRenderbufferDeleteDetachesFramebufferAndRetiresState() {
        int fbo = GLSMFramebuffer.glGenFramebuffers();
        int rbo = GLSMFramebuffer.glGenRenderbuffers();
        GlsmNameLedger ledger = GlsmNameLedger.current();
        // Framebuffer and renderbuffer names are separate GL namespaces and both counters
        // start at 1, so claiming FRAMEBUFFER on fbo as well would share this integer's
        // ledger entry and keep it live after the renderbuffer delete. Claim only the
        // renderbuffer kind under test.
        ledger.addName(rbo, GlsmNameLedger.NameKind.RENDERBUFFER);
        GLSMFramebuffer.glBindFramebuffer(GL_FRAMEBUFFER, fbo);
        GLSMFramebuffer.glBindRenderbuffer(GL_RENDERBUFFER, rbo);
        GLSMFramebuffer.glRenderbufferStorage(GL_RENDERBUFFER, GL_RGBA8, 16, 16);
        GLSMFramebuffer.glFramebufferRenderbuffer(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_RENDERBUFFER, rbo);
        GlsmClientArrayState.current().bindRenderbuffer(rbo);
        GlsmClientArrayState.current().renderbufferStorage(rbo, 16, 16);
        IntBuffer names = MemoryUtil.memAllocInt(1);
        try {
            names.put(0, rbo);
            assertTrue(this.executor.isRenderbuffer(rbo));
            assertEquals(rbo, this.executor.getFramebufferAttachmentParameteri(GL_FRAMEBUFFER,
                    GL_COLOR_ATTACHMENT0, GL_FRAMEBUFFER_ATTACHMENT_OBJECT_NAME));

            DirectGlCaptureEntry.deleteObjects("glDeleteRenderbuffers", 1, MemoryUtil.memAddress(names));

            assertEquals(0, GlsmClientArrayState.current().boundRenderbuffer(),
                    "the client-array bound renderbuffer is cleared");
            assertNull(GlsmClientArrayState.current().renderbufferSize(rbo),
                    "the client-array renderbuffer size is forgotten");
            assertFalse(this.executor.isRenderbuffer(rbo), "the executor renderbuffer record is retired");
            assertEquals(0, this.executor.getFramebufferAttachmentParameteri(GL_FRAMEBUFFER,
                    GL_COLOR_ATTACHMENT0, GL_FRAMEBUFFER_ATTACHMENT_OBJECT_NAME),
                    "the deleted renderbuffer is detached from its framebuffer attachment");
            assertEquals(GL_FRAMEBUFFER_INCOMPLETE_MISSING_ATTACHMENT,
                    this.executor.checkFramebufferStatus(GL_FRAMEBUFFER));
            assertFalse(ledger.isLive(rbo), "the name ledger claim is retired");
        } finally {
            MemoryUtil.memFree(names);
            GLSMFramebuffer.glBindFramebuffer(GL_FRAMEBUFFER, 0);
            GLSMFramebuffer.glDeleteFramebuffers(fbo);
            if (this.executor.isRenderbuffer(rbo)) {
                GLSMFramebuffer.glDeleteRenderbuffers(rbo);
            }
            ledger.removeName(fbo);
            ledger.removeName(rbo);
            GlsmClientArrayState.current().removeRenderbufferSize(rbo);
            GlsmClientArrayState.current().bindRenderbuffer(0);
        }
    }

    @Test
    void rawScalarRenderbufferDeleteDetachesFramebufferAndRetiresState() {
        int fbo = GLSMFramebuffer.glGenFramebuffers();
        int rbo = GLSMFramebuffer.glGenRenderbuffers();
        GlsmNameLedger ledger = GlsmNameLedger.current();
        // Framebuffer and renderbuffer names are separate GL namespaces and both counters
        // start at 1, so claiming FRAMEBUFFER on fbo as well would share this integer's
        // ledger entry and keep it live after the renderbuffer delete. Claim only the
        // renderbuffer kind under test.
        ledger.addName(rbo, GlsmNameLedger.NameKind.RENDERBUFFER);
        GLSMFramebuffer.glBindFramebuffer(GL_FRAMEBUFFER, fbo);
        GLSMFramebuffer.glFramebufferRenderbuffer(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_RENDERBUFFER, rbo);
        try {
            DirectGlCaptureEntry.deleteObject("glDeleteRenderbuffers", rbo);

            assertFalse(this.executor.isRenderbuffer(rbo));
            assertEquals(0, this.executor.getFramebufferAttachmentParameteri(GL_FRAMEBUFFER,
                    GL_COLOR_ATTACHMENT0, GL_FRAMEBUFFER_ATTACHMENT_OBJECT_NAME));
            assertFalse(ledger.isLive(rbo));
        } finally {
            GLSMFramebuffer.glBindFramebuffer(GL_FRAMEBUFFER, 0);
            GLSMFramebuffer.glDeleteFramebuffers(fbo);
            if (this.executor.isRenderbuffer(rbo)) {
                GLSMFramebuffer.glDeleteRenderbuffers(rbo);
            }
            ledger.removeName(fbo);
            ledger.removeName(rbo);
        }
    }

    @Test
    void rawTextureDeletesSettleCaptureRecordsCacheAndDeferredExecutorRecord() throws Exception {
        IntBuffer names = MemoryUtil.memAllocInt(1);
        int fbo = GLSMFramebuffer.glGenFramebuffers();
        int texByArray = 0;
        int texByRoute = 0;
        int texByScalar = 0;
        try {
            texByArray = createBoundTexture();
            FramebufferAttachmentTable.current().attachColor(fbo, 0, texByArray);
            names.put(0, texByArray);
            int deletesBefore = TextureInfoCache.INSTANCE.deleteCount();
            DirectGlCaptureEntry.deleteObjects("glDeleteTextures", 1, MemoryUtil.memAddress(names));
            assertEquals(0, FramebufferAttachmentTable.current().colorTexture(fbo),
                    "the raw attachment table drops the deleted texture");
            assertTextureSettledAfterFlush(texByArray, deletesBefore);

            texByRoute = createBoundTexture();
            names.put(0, texByRoute);
            deletesBefore = TextureInfoCache.INSTANCE.deleteCount();
            DirectGlCaptureEntry.deleteTexturesRoute(1, MemoryUtil.memAddress(names));
            assertTextureSettledAfterFlush(texByRoute, deletesBefore);

            texByScalar = createBoundTexture();
            deletesBefore = TextureInfoCache.INSTANCE.deleteCount();
            DirectGlCaptureEntry.deleteObject("glDeleteTextures", texByScalar);
            assertTextureSettledAfterFlush(texByScalar, deletesBefore);
        } finally {
            MemoryUtil.memFree(names);
            FramebufferAttachmentTable.current().framebufferDeleted(fbo);
            GLSMFramebuffer.glDeleteFramebuffers(fbo);
            retireTextureIfPresent(texByArray);
            retireTextureIfPresent(texByRoute);
            retireTextureIfPresent(texByScalar);
        }
    }

    private int createBoundTexture() throws Exception {
        int texture = generateRawTexture();
        DirectGlCaptureEntry.activeTextureRoute(GL_TEXTURE0);
        DirectGlCaptureEntry.bindTextureRoute(GL_TEXTURE_2D, texture);
        return texture;
    }

    private void assertTextureSettledAfterFlush(int texture, int deletesBefore) throws Exception {
        assertNull(TextureInfoCache.INSTANCE.peekInfo(texture),
                "TextureInfoCache drops the deleted texture's parameter record");
        assertTrue(TextureInfoCache.INSTANCE.deleteCount() > deletesBefore,
                "onDeleteTexture ran for the raw texture delete");
        assertFalse(GLSMTextures.glIsTexture(texture),
                "GLSM glIsTexture answers false for the deferred-delete name");
        assertFalse(GlsmNameLedger.current().isLive(texture), "the name ledger claim is retired");
        assertEquals(0, NativeTextureBindings.current().texture2d(),
                "the native texture binding is cleared");
        assertTrue(this.executor.isTexture(texture),
                "the deferred delete keeps the executor record until the lifetime flush");
        int flushed = generateRawTexture();
        try {
            assertFalse(this.executor.isTexture(texture),
                    "the executor texture record is removed after the raw generation flush");
            assertEquals(0, GLSMTextures.getBoundTextureForServerState(),
                    "GLSM cached texture bindings are cleared by the deferred flush");
            assertEquals(0, GLSMTextureLifetime.deferredTexturesAwaitingRelease(),
                    "the deferred delete map is retired by the raw texture generation");
        } finally {
            retireTextureIfPresent(flushed);
        }
        retireTextureIfPresent(texture);
    }

    @Test
    void rawTextureDeleteClearsPublishedBindingsForTheNextExcursion() throws Exception {
        LightStateRegister register = Lane2StateMirror.current().register();
        LightStateRegister previousRegister = DirectGlDispatcher.register();
        RenderStateTable table = RenderStateTable.current();
        NativeTextureBindings ledger = NativeTextureBindings.current();
        int savedTableUnit = table.activeTextureUnit();
        int[] savedTableBindings = new int[RenderStateTable.TEXTURE_UNITS];
        for (int unit = 0; unit < savedTableBindings.length; unit++) {
            savedTableBindings[unit] = table.boundTextureId(unit);
        }
        int savedLedgerUnit = ledger.activeUnit();
        int[] savedLedgerBindings = new int[NativeTextureBindings.UNIT_COUNT];
        for (int unit = 0; unit < savedLedgerBindings.length; unit++) {
            savedLedgerBindings[unit] = ledger.texture2d(unit);
        }
        int savedRegisterTexture = register.boundTextureId();
        int savedGlsm0 = GLStateManager.getTextures().getTextureUnitBindings(0).getBinding();
        int savedGlsm1 = GLStateManager.getTextures().getTextureUnitBindings(1).getBinding();
        int texture = 0;
        try {
            table.setActiveTextureUnit(0);
            for (int unit = 0; unit < RenderStateTable.TEXTURE_UNITS; unit++) {
                table.bindTexture(unit, 0);
            }
            register.setBoundTextureId(0);
            for (int unit = 0; unit < NativeTextureBindings.UNIT_COUNT; unit++) {
                ledger.activeUnit(unit);
                ledger.bindTexture2d(0);
            }
            ledger.activeUnit(0);
            DirectGlDispatcher.attachRegister(register);

            texture = generateRawTexture();
            DirectGlCaptureEntry.activeTextureRoute(GL_TEXTURE0 + 1);
            DirectGlCaptureEntry.bindTextureRoute(GL_TEXTURE_2D, texture);
            DirectGlCaptureEntry.activeTextureRoute(GL_TEXTURE0);
            DirectGlCaptureEntry.bindTextureRoute(GL_TEXTURE_2D, texture);
            assertEquals(texture, table.boundTextureId(0));
            assertEquals(texture, table.boundTextureId(1));
            assertEquals(texture, register.boundTextureId());
            assertEquals(texture, ledger.texture2d(0));
            assertEquals(texture, ledger.texture2d(1));

            IntBuffer names = MemoryUtil.memAllocInt(1);
            try {
                names.put(0, texture);
                DirectGlCaptureEntry.deleteTexturesRoute(1, MemoryUtil.memAddress(names));
            } finally {
                MemoryUtil.memFree(names);
            }

            assertEquals(0, table.boundTextureId(0), "the active unit slot drops the deleted name");
            assertEquals(0, table.boundTextureId(1), "every unit slot naming the deleted texture is cleared");
            assertEquals(0, register.boundTextureId(), "the register drops the deleted name");
            assertEquals(0, ledger.texture2d(0), "the native ledger drops unit 0's deleted name");
            assertEquals(0, ledger.texture2d(1), "the native ledger drops unit 1's deleted name");

            DirectGlDispatcher.enterLane3();
            DirectGlDispatcher.exitLane3();

            assertEquals(0, table.boundTextureId(0),
                    "the next syncToHousehold must not resurrect the deleted name on unit 0");
            assertEquals(0, table.boundTextureId(1),
                    "the next syncToHousehold must not resurrect the deleted name on unit 1");
            assertEquals(0, register.boundTextureId(),
                    "the next excursion must seed a zero binding");
            assertEquals(0, ledger.texture2d(0),
                    "the household adoption must republish zero on unit 0");
            assertEquals(0, ledger.texture2d(1),
                    "the household adoption must republish zero on unit 1");
            assertEquals(0, GLStateManager.getTextures().getTextureUnitBindings(0).getBinding(),
                    "the GLSM unit state is unbound");
            assertEquals(0, GLStateManager.getTextures().getTextureUnitBindings(1).getBinding(),
                    "the second GLSM unit state is unbound");
        } finally {
            retireTextureIfPresent(texture);
            DirectGlDispatcher.attachRegister(previousRegister);
            register.setBoundTextureId(savedRegisterTexture);
            table.setActiveTextureUnit(savedTableUnit);
            for (int unit = 0; unit < savedTableBindings.length; unit++) {
                table.bindTexture(unit, savedTableBindings[unit]);
            }
            for (int unit = 0; unit < savedLedgerBindings.length; unit++) {
                ledger.activeUnit(unit);
                ledger.bindTexture2d(savedLedgerBindings[unit]);
            }
            ledger.activeUnit(savedLedgerUnit);
            GLSMTextures.glActiveTexture(GL_TEXTURE0);
            GLSMTextures.glBindTexture(GL_TEXTURE_2D, savedGlsm0);
            GLSMTextures.glActiveTexture(GL_TEXTURE0 + 1);
            GLSMTextures.glBindTexture(GL_TEXTURE_2D, savedGlsm1);
        }
    }

    private int generateRawTexture() throws Exception {
        IntBuffer out = MemoryUtil.memAllocInt(1);
        try {
            callEntry("glGenTextures", 1, MemoryUtil.memAddress(out));
            int texture = out.get(0);
            assertTrue(texture > 0, "raw texture generation returns a non-zero name");
            return texture;
        } finally {
            MemoryUtil.memFree(out);
        }
    }

    private static void callEntry(String name, long... callArgs) throws Exception {
        Method dispatch = DirectGlCaptureEntry.class.getDeclaredMethod(
                "dispatchArgs", GlFn.class, long[].class);
        dispatch.setAccessible(true);
        long[] args = new long[16];
        System.arraycopy(callArgs, 0, args, 0, callArgs.length);
        dispatch.invoke(DirectGlCaptureEntry.installed(),
                DirectGlCaptureEntry.row(DirectGlCaptureEntry.ids().get(name)), args);
    }

    private static void retireTextureIfPresent(int texture) {
        if (texture == 0) {
            return;
        }
        GlsmNameLedger.current().removeName(texture);
        if (TextureInfoCache.INSTANCE.peekInfo(texture) != null) {
            TextureInfoCache.INSTANCE.onDeleteTexture(texture);
        }
        NativeTextureBindings.current().delete(texture);
        NativeTextureBindings.current().forgetBoundTexture(texture);
        if (DirectGlExecutor.EXECUTOR.isTexture(texture)) {
            DirectGlExecutor.EXECUTOR.deleteTextures(texture);
        }
    }
}
