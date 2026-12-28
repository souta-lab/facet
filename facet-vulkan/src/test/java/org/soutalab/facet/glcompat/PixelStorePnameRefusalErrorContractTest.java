package org.soutalab.facet.glcompat;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.lang.reflect.Field;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.soutalab.facet.glcompat.backend.DirectGlExecutor;
import org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry;
import org.soutalab.facet.glcompat.capture.GlFn;
import org.soutalab.facet.glcompat.states.PixelStoreState;
import org.soutalab.facet.vulkan.GlsmBufferState;

/**
 * {@code glPixelStorei}/{@code glPixelStoref} with a pname outside the
 * defined pixel-store families: GL refuses it with
 * {@code GL_INVALID_ENUM} and moves no state. The seat previously
 * refused only an illegal value for a known pname; an undefined pname
 * fell through with {@code GL_NO_ERROR}, wrote no ctx state, and the
 * executor ledger stored the bogus pname/value. The defined but
 * untracked compressed-block family (0x9127-0x912E) stays accepted
 * without error, the sixteen tracked pnames keep their value rules
 * (illegal value still {@code GL_INVALID_VALUE}), and the refusal is
 * recorded after display-list recording, so compile-only stays silent
 * and replay records the error.
 */
final class PixelStorePnameRefusalErrorContractTest {

    private static final int GL_COMPILE = 0x1300;
    private static final int GL_COMPILE_AND_EXECUTE = 0x1301;
    // Id no other test in this module compiles, so the shared static cache cannot collide.
    private static final int LIST_ID = 780341;

    private static final int[] SEEDED = {
            GL11.GL_UNPACK_ALIGNMENT, GL11.GL_PACK_ROW_LENGTH, GL11.GL_PACK_SWAP_BYTES
    };

    private DirectGlCaptureEntry previousEntry;
    private DirectGlCaptureEntry stub;
    private Field installedField;
    private Thread savedHolder;
    private boolean savedBypass;
    private PixelStoreState savedUnpack;
    private PixelStoreState savedPack;
    private int[] savedBufferValues;
    private int[] savedTrackerValues;

    private static int error() {
        return DirectGlExecutor.EXECUTOR.getError();
    }

    @BeforeEach
    void saveAndInstall() throws Exception {
        savedHolder = GLStateManager.getDrawableGLHolder();
        savedBypass = GLStateManager.BYPASS_CACHE;
        GLStateManager.setDrawableGLHolder(Thread.currentThread());
        savedUnpack = GLStateManager.ctx().pixelUnpackState;
        savedPack = GLStateManager.ctx().pixelPackState;
        GlsmBufferState buffers = GlsmBufferState.current();
        savedBufferValues = new int[SEEDED.length];
        savedTrackerValues = new int[SEEDED.length];
        for (int i = 0; i < SEEDED.length; i++) {
            savedBufferValues[i] = buffers.pixelStore(SEEDED[i]);
            savedTrackerValues[i] = DirectGlExecutor.EXECUTOR.getInteger(SEEDED[i]);
        }
        error();

        var ctor = DirectGlCaptureEntry.class.getDeclaredConstructor();
        ctor.setAccessible(true);
        installedField = DirectGlCaptureEntry.class.getDeclaredField("installed");
        installedField.setAccessible(true);
        previousEntry = (DirectGlCaptureEntry) installedField.get(null);
        stub = ctor.newInstance();
        installedField.set(null, stub);
    }

    @AfterEach
    void restore() throws Exception {
        try {
            DisplayListManager.glDeleteLists(LIST_ID, 1);
            DisplayListManager.abortIfLeaked();
            GLStateManager.ctx().pixelUnpackState = savedUnpack;
            GLStateManager.ctx().pixelPackState = savedPack;
            GlsmBufferState buffers = GlsmBufferState.current();
            for (int i = 0; i < SEEDED.length; i++) {
                buffers.pixelStore(SEEDED[i], savedBufferValues[i]);
                DirectGlExecutor.EXECUTOR.pixelStorei(SEEDED[i], savedTrackerValues[i]);
            }
            // The accepted compressed-block calls below leave ledger
            // entries behind (there is no removal route); park them at 0.
            DirectGlExecutor.EXECUTOR.pixelStorei(0x9127, 0);
            DirectGlExecutor.EXECUTOR.pixelStorei(0x912E, 0);
            error();
        } finally {
            installedField.set(null, previousEntry);
            GLStateManager.BYPASS_CACHE = savedBypass;
            GLStateManager.setDrawableGLHolder(savedHolder);
        }
    }

    private static void seed() {
        GLSMTextures.glPixelStorei(GL11.GL_UNPACK_ALIGNMENT, 2);
        GLSMTextures.glPixelStorei(GL11.GL_PACK_ROW_LENGTH, 7);
        GLSMTextures.glPixelStorei(GL11.GL_PACK_SWAP_BYTES, 1);
        error();
    }

    private static void assertSeeded(String where) {
        // Assert at the owning seats (ctx, buffer state, executor
        // ledger), not through a query route that bypass mode reroutes.
        assertEquals(2, GLStateManager.ctx().pixelUnpackState.alignment(),
                "unpack alignment stands " + where);
        assertEquals(7, GLStateManager.ctx().pixelPackState.rowLength(),
                "pack row length stands " + where);
        assertEquals(2, GlsmBufferState.current().pixelStore(GL11.GL_UNPACK_ALIGNMENT),
                "buffer unpack alignment stands " + where);
        assertEquals(7, GlsmBufferState.current().pixelStore(GL11.GL_PACK_ROW_LENGTH),
                "buffer pack row length stands " + where);
        assertEquals(2, DirectGlExecutor.EXECUTOR.getInteger(GL11.GL_UNPACK_ALIGNMENT),
                "ledger unpack alignment stands " + where);
        assertEquals(7, DirectGlExecutor.EXECUTOR.getInteger(GL11.GL_PACK_ROW_LENGTH),
                "ledger pack row length stands " + where);
        assertEquals(1, DirectGlExecutor.EXECUTOR.getInteger(GL11.GL_PACK_SWAP_BYTES),
                "ledger pack swap bytes stands " + where);
    }

    @Test
    void undefinedPnameRecordsInvalidEnumAndMovesNothingInBothCacheModes() throws Exception {
        for (boolean bypass : new boolean[] {false, true}) {
            GLStateManager.BYPASS_CACHE = bypass;
            seed();
            final long bufferVersion = GlsmBufferState.current().version();
            final String where = "(BYPASS_CACHE=" + bypass + ")";

            GLSMTextures.glPixelStorei(0, 1);
            assertEquals(GL11.GL_INVALID_ENUM, error(),
                    "pname 0 records GL_INVALID_ENUM " + where);
            GLSMTextures.glPixelStorei(-1, 1);
            assertEquals(GL11.GL_INVALID_ENUM, error(),
                    "pname -1 records GL_INVALID_ENUM " + where);
            GLSMTextures.glPixelStorei(GL11.GL_TEXTURE_2D, 1);
            assertEquals(GL11.GL_INVALID_ENUM, error(),
                    "a defined non-pixel-store enum records GL_INVALID_ENUM " + where);
            GLStateManager.glPixelStorei(0x9126, 1);
            assertEquals(GL11.GL_INVALID_ENUM, error(),
                    "just below the compressed-block family records GL_INVALID_ENUM " + where);
            GLStateManager.glPixelStoref(0x912F, 1.0f);
            assertEquals(GL11.GL_INVALID_ENUM, error(),
                    "just above the compressed-block family records GL_INVALID_ENUM " + where);
            dispatch("glPixelStorei", 0x1234, 5);
            assertEquals(GL11.GL_INVALID_ENUM, error(),
                    "the raw capture route records GL_INVALID_ENUM " + where);
            dispatch("glPixelStoref", 0x1234, Float.floatToRawIntBits(2.0f));
            assertEquals(GL11.GL_INVALID_ENUM, error(),
                    "the raw capture float route records GL_INVALID_ENUM " + where);

            assertSeeded(where);
            assertEquals(bufferVersion, GlsmBufferState.current().version(),
                    "a refused pname bumps no buffer-state version " + where);
            assertEquals(GL11.GL_NO_ERROR, error(), "the recorded error is read-and-clear");
        }
    }

    @Test
    void definedAndTrackedPnamesKeepTheirBehaviour() {
        seed();

        // Defined but untracked compressed-block family: accepted, no error.
        GLSMTextures.glPixelStorei(0x9127, 4); // GL_UNPACK_COMPRESSED_BLOCK_WIDTH
        GLSMTextures.glPixelStorei(0x912E, 16); // GL_PACK_COMPRESSED_BLOCK_SIZE
        assertEquals(GL11.GL_NO_ERROR, error(),
                "the compressed-block family stays accepted without error");
        assertSeeded("(compressed-block)");

        // Tracked pnames: valid values land, illegal values keep
        // GL_INVALID_VALUE, booleans normalize nonzero to 1.
        GLSMTextures.glPixelStorei(GL11.GL_UNPACK_ALIGNMENT, 8);
        assertEquals(GL11.GL_NO_ERROR, error(), "a valid alignment records no error");
        assertEquals(8, GLStateManager.ctx().pixelUnpackState.alignment(),
                "a valid alignment lands");
        GLSMTextures.glPixelStorei(GL11.GL_UNPACK_ALIGNMENT, 3);
        assertEquals(GL11.GL_INVALID_VALUE, error(),
                "an illegal alignment still records GL_INVALID_VALUE");
        assertEquals(8, GLStateManager.ctx().pixelUnpackState.alignment(),
                "an illegal alignment moves nothing");
        GLSMTextures.glPixelStorei(GL12.GL_UNPACK_SKIP_IMAGES, -1);
        assertEquals(GL11.GL_INVALID_VALUE, error(),
                "a negative skip still records GL_INVALID_VALUE");
        GLSMTextures.glPixelStorei(GL11.GL_PACK_SWAP_BYTES, 2);
        assertEquals(GL11.GL_NO_ERROR, error(), "a boolean pname accepts any integer");
        assertEquals(1, DirectGlExecutor.EXECUTOR.getInteger(GL11.GL_PACK_SWAP_BYTES),
                "a boolean value normalizes nonzero to 1");
    }

    @Test
    void displayListRecordsFirstThenRefusesOnReplay() {
        seed();

        DisplayListManager.glNewList(LIST_ID, GL_COMPILE);
        GLSMTextures.glPixelStorei(0x1234, 5);
        GLSMTextures.glPixelStorei(GL11.GL_PACK_ROW_LENGTH, 9);
        assertEquals(GL11.GL_NO_ERROR, error(),
                "compile-only records silently, no error at record time");
        DisplayListManager.glEndList();
        assertSeeded("(compile-only)");

        DisplayListManager.glCallList(LIST_ID);
        assertEquals(GL11.GL_INVALID_ENUM, error(),
                "replay validates and records GL_INVALID_ENUM");
        assertEquals(9, GLStateManager.ctx().pixelPackState.rowLength(),
                "the valid recorded call still lands on replay");
        assertEquals(2, GLStateManager.ctx().pixelUnpackState.alignment(),
                "the refused recorded call moved nothing on replay");

        DisplayListManager.glNewList(LIST_ID, GL_COMPILE_AND_EXECUTE);
        GLSMTextures.glPixelStorei(0x1234, 5);
        assertEquals(GL11.GL_INVALID_ENUM, error(),
                "compile-and-execute records the error at once");
        DisplayListManager.glEndList();
        DisplayListManager.glCallList(LIST_ID);
        assertEquals(GL11.GL_INVALID_ENUM, error(),
                "compile-and-execute records the error again on replay");
    }

    private void dispatch(String name, long... callArgs) throws Exception {
        var dispatch = DirectGlCaptureEntry.class.getDeclaredMethod(
                "dispatchArgs", GlFn.class, long[].class);
        dispatch.setAccessible(true);
        long[] args = new long[16];
        System.arraycopy(callArgs, 0, args, 0, callArgs.length);
        dispatch.invoke(stub, DirectGlCaptureEntry.row(
                DirectGlCaptureEntry.ids().get(name)), args);
    }
}
