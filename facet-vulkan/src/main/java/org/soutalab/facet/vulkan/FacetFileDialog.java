package org.soutalab.facet.vulkan;

import org.lwjgl.system.MemoryUtil;

import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

/**
 * The native open-file dialog seat (SDL3), behind the video settings screen's
 * font picker. SDL runs the dialog on its own machinery - the desktop portal
 * on Linux, the native panels elsewhere - and reports through a callback, so
 * opening a dialog never blocks the caller's frame loop; the callback only
 * reads the result out of SDL's memory and hands it to the caller's consumer,
 * which is responsible for hopping back to its own thread before touching
 * game state.
 *
 * <p>Every failure mode resolves to "no selection": a GLFW (non-SDL) build,
 * the SDL binding missing at runtime, a dialog already open, the platform
 * having no dialog implementation, the user cancelling. {@link #openFontFile}
 * returns false when no dialog could be opened, and the consumer simply
 * never runs for a cancelled or failed dialog, so callers keep their
 * non-dialog path (for the font setting, the fonts-folder cycle) as the
 * fallback.
 */
public final class FacetFileDialog {

    private static final AtomicBoolean DIALOG_OPEN = new AtomicBoolean();

    private FacetFileDialog() {
    }

    /** {@return whether the native dialog can be offered at all on this build}. */
    public static boolean isAvailable() {
        try {
            return FacetWindow.sdl();
        } catch (Throwable unavailable) {
            return false;
        }
    }

    /**
     * Opens the system open-file dialog filtered to font files (TTF/OTF/TTC),
     * starting in {@code startDirectory} when given. On a pick, the chosen
     * file is delivered to {@code onSelected} from the dialog callback (not
     * the caller's thread - hand off before touching game state); on cancel
     * or failure the consumer never runs.
     *
     * @return true when the dialog was opened, false when none could be
     * (unavailable, or one is already open)
     */
    public static boolean openFontFile(Path startDirectory, Consumer<Path> onSelected) {
        if (onSelected == null || !isAvailable()) {
            return false;
        }
        if (!DIALOG_OPEN.compareAndSet(false, true)) {
            return false;
        }
        try {
            return SdlPicker.open(startDirectory, picked -> {
                DIALOG_OPEN.set(false);
                onSelected.accept(picked);
            }, () -> DIALOG_OPEN.set(false));
        } catch (Throwable failed) {
            DIALOG_OPEN.set(false);
            return false;
        }
    }

    /**
     * {@return the first path in SDL's result list - a NUL-terminated array of
     * NUL-terminated UTF-8 strings - or null when the list itself is null (the
     * dialog errored) or empty (the user cancelled)}.
     */
    static String firstSelectedPath(long filelist) {
        if (filelist == MemoryUtil.NULL) {
            return null;
        }
        long first = MemoryUtil.memGetAddress(filelist);
        if (first == MemoryUtil.NULL) {
            return null;
        }
        return MemoryUtil.memUTF8(first);
    }

    /**
     * The SDL-touching half of the seat. It lives in its own class so the
     * outer seat links and answers {@link #isAvailable()} even on a runtime
     * where the SDL binding is absent entirely: this class is only loaded
     * once a dialog is actually being opened, past the availability check.
     */
    private static final class SdlPicker {

        /**
         * The previous dialog's callback closure. A callback is never freed
         * from inside its own invocation; because only one dialog can be
         * open at a time, the previous closure has always completed by the
         * time the next dialog opens, and is released there.
         */
        private static org.lwjgl.sdl.SDL_DialogFileCallback previousCallback;

        private SdlPicker() {
        }

        static boolean open(Path startDirectory, Consumer<Path> deliver, Runnable settled) {
            if (previousCallback != null) {
                previousCallback.free();
                previousCallback = null;
            }
            org.lwjgl.sdl.SDL_DialogFileFilter.Buffer filters =
                    org.lwjgl.sdl.SDL_DialogFileFilter.create(1);
            java.nio.ByteBuffer filterName = MemoryUtil.memUTF8("Font files");
            java.nio.ByteBuffer filterPattern = MemoryUtil.memUTF8("ttf;otf;ttc");
            filters.get(0).name(filterName).pattern(filterPattern);
            org.lwjgl.sdl.SDL_DialogFileCallback callback =
                    org.lwjgl.sdl.SDL_DialogFileCallback.create((userdata, filelist, filterIndex) -> {
                        String picked = null;
                        try {
                            picked = firstSelectedPath(filelist);
                        } catch (Throwable ignored) {
                            // A dialog result must never take the game down.
                        }
                        try {
                            settled.run();
                        } catch (Throwable ignored) {
                            // Same: the callback runs inside SDL's event processing.
                        }
                        filters.free();
                        MemoryUtil.memFree(filterName);
                        MemoryUtil.memFree(filterPattern);
                        if (picked != null && !picked.isEmpty()) {
                            try {
                                deliver.accept(Path.of(picked));
                            } catch (Throwable ignored) {
                                // The consumer's failure is not the dialog's to surface.
                            }
                        }
                    });
            previousCallback = callback;
            try {
                org.lwjgl.sdl.SDLDialog.SDL_ShowOpenFileDialog(callback, 0L,
                        FacetWindow.sdlWindowPointer(), filters,
                        startDirectory != null ? startDirectory.toString() : null, false);
            } catch (Throwable failed) {
                // The dialog never opened, so the callback never runs and the
                // one-shot resources are released here instead.
                callback.free();
                previousCallback = null;
                filters.free();
                MemoryUtil.memFree(filterName);
                MemoryUtil.memFree(filterPattern);
                throw failed;
            }
            return true;
        }
    }
}
