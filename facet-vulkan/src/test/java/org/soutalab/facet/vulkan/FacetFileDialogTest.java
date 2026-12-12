package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;
import org.lwjgl.PointerBuffer;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.system.MemoryUtil;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * The file dialog seat's result handling: SDL hands back a NUL-terminated
 * array of NUL-terminated UTF-8 paths, where a null array is an error and an
 * empty array is a cancel. The parsing runs against real native memory in
 * the shape SDL delivers, and the no-consumer call pins that opening a
 * dialog without a consumer is refused before anything native is touched.
 */
class FacetFileDialogTest {

    @Test
    void nullResultListIsAnErrorNotASelection() {
        assertNull(FacetFileDialog.firstSelectedPath(MemoryUtil.NULL),
                "a null filelist means the dialog failed, not that a file was picked");
    }

    @Test
    void emptyResultListIsACancel() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            PointerBuffer list = stack.mallocPointer(1);
            list.put(0, MemoryUtil.NULL);
            assertNull(FacetFileDialog.firstSelectedPath(list.address()),
                    "an empty filelist is the user cancelling");
        }
    }

    @Test
    void firstEntryOfTheResultListIsThePick() {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            PointerBuffer list = stack.mallocPointer(3);
            list.put(0, MemoryUtil.memAddress(stack.UTF8("/home/player/fonts/First.ttf")));
            list.put(1, MemoryUtil.memAddress(stack.UTF8("/home/player/fonts/Second.otf")));
            list.put(2, MemoryUtil.NULL);
            assertEquals("/home/player/fonts/First.ttf",
                    FacetFileDialog.firstSelectedPath(list.address()),
                    "the dialog is single-pick, so the first entry is the selection");
        }
    }

    @Test
    void openingWithoutAConsumerIsRefused() {
        assertFalse(FacetFileDialog.openFontFile(Path.of("."), null),
                "a dialog with nowhere to deliver its result is never opened");
    }
}
