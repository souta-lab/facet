package org.soutalab.facet.glcompat;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.lang.reflect.Field;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.lwjgl.opengl.GL11;
import org.soutalab.facet.vulkan.GlsmImmediateState;

/**
 * Harvest C-03 (0.3 display-list semantics parity): three small seats the 0.3 line
 * fixed individually and the current line was missing.
 * <ul>
 *   <li>One {@code glCallLists} run is bounded at 64 Ki names (0.3 {@code 8f73bdcdf}):
 *       the count is caller data and an unbounded one stalls the render thread. The
 *       pointer form is the only unbounded entry - every {@code glCallLists} route
 *       (the capture dispatch and the transformer hint) converges on it. The cap
 *       value is read by reflection; the clamp assignment itself is a structural
 *       seat (executing 64 Ki list replays device-free would not observe the bound
 *       without a live backend), documented here per AGENTS.md.</li>
 *   <li>{@code glGetInteger(GL_LIST_INDEX)} answers the list being compiled (the raw
 *       routes already did; the GLSM switch had MODE and BASE but not INDEX),
 *       executed through the GLSM query switch.</li>
 *   <li>A {@code GL_COMPILE} list leaves the caller's current colour current
 *       (0.3 {@code c08d23f5e}): the immediate state's save/restore pair, including
 *       the second-arrival drop and the snapshot being consumed either way, pinned
 *       behaviourally here; the DisplayListManager wiring is pinned by
 *       {@code DisplayListRegisterContractTest}.</li>
 * </ul>
 */
final class DisplayListSemanticsParityContractTest {

    @AfterEach
    void resetImmediateState() {
        GlsmImmediateState.current().discardCompileSave();
        GlsmImmediateState.current().color(1.0f, 1.0f, 1.0f, 1.0f);
    }

    @Test
    void callListsRunIsCappedAt64KiNames() throws Exception {
        Field cap = GLSMDraws.class.getDeclaredField("MAX_CALL_LIST_NAMES");
        cap.setAccessible(true);
        assertEquals(1 << 16, cap.getInt(null),
                "the 64 Ki name bound from 0.3 8f73bdcdf must exist");
        // An over-bound count with an unknown name type returns without reading
        // past the caller's buffer: the clamp bounds the run before decoding.
        GLSMDraws.glCallLists(Integer.MAX_VALUE, 0x7FFF, 1L);
        GLSMDraws.glCallLists(0, GL11.GL_UNSIGNED_BYTE, 1L);
        GLSMDraws.glCallLists(4, GL11.GL_UNSIGNED_BYTE, 0L);
    }

    @Test
    void getIntegerAnswersListIndex() throws Exception {
        Field glListId = DisplayListManager.class.getDeclaredField("glListId");
        glListId.setAccessible(true);
        Field glListMode = DisplayListManager.class.getDeclaredField("glListMode");
        glListMode.setAccessible(true);
        int previousId = glListId.getInt(null);
        int previousMode = glListMode.getInt(null);
        try {
            // The compiling state is the id/mode pair every production
            // writer moves together (idle is -1/0); seed both halves, as
            // glNewList does, not the id alone.
            glListId.setInt(null, -1);
            glListMode.setInt(null, 0);
            assertEquals(0, DisplayListManager.getRecordingListId(),
                    "GL_LIST_INDEX answers 0 when no list is being compiled");
            assertEquals(0, GLSMQueries.glGetInteger(GL11.GL_LIST_INDEX),
                    "the GLSM query answers 0 when no list is being compiled");
            glListId.setInt(null, 4242);
            glListMode.setInt(null, GL11.GL_COMPILE);
            assertEquals(4242, DisplayListManager.getRecordingListId());
            assertEquals(4242, GLSMQueries.glGetInteger(GL11.GL_LIST_INDEX),
                    "GL_LIST_INDEX must answer the recording list id, like GL_LIST_MODE beside it");
        } finally {
            glListId.setInt(null, previousId);
            glListMode.setInt(null, previousMode);
        }
    }

    @Test
    void compileSaveRestoreReturnsTheCallersColour() {
        GlsmImmediateState state = GlsmImmediateState.current();
        state.color(0.0f, 0.0f, 1.0f, 1.0f); // the caller's blue
        state.saveForCompile();
        state.color(1.0f, 0.0f, 0.0f, 1.0f); // the colour the list records
        state.restoreFromCompile();
        assertEquals(0.0f, state.red());
        assertEquals(0.0f, state.green());
        assertEquals(1.0f, state.blue());
        assertEquals(1.0f, state.alpha());
    }

    @Test
    void secondSaveForTheSameCompileIsDropped() {
        GlsmImmediateState state = GlsmImmediateState.current();
        state.color(0.0f, 0.0f, 1.0f, 1.0f);
        state.saveForCompile();
        state.color(1.0f, 0.0f, 0.0f, 1.0f);
        // The other layer's report of the same glNewList must not re-snapshot the
        // list's own colour as the caller's.
        state.saveForCompile();
        state.restoreFromCompile();
        assertEquals(1.0f, state.blue());
    }

    @Test
    void discardedSaveDoesNotBlockTheNextCompile() {
        GlsmImmediateState state = GlsmImmediateState.current();
        state.color(0.0f, 1.0f, 0.0f, 1.0f);
        state.saveForCompile();
        state.color(1.0f, 0.0f, 0.0f, 1.0f);
        state.discardCompileSave(); // a COMPILE_AND_EXECUTE close consumes, not restores
        state.color(0.0f, 0.0f, 1.0f, 1.0f);
        state.saveForCompile();
        state.color(1.0f, 1.0f, 0.0f, 1.0f);
        state.restoreFromCompile();
        assertEquals(1.0f, state.blue(), "the second compile's own snapshot must be the one restored");
    }

}
