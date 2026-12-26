package org.soutalab.facet.vulkan;

/**
 * The surface of a window that has no size right now: minimised, mid-resize, or not yet laid out.
 * <p>
 * No swapchain can be created for such a window, and the answer can stay the same for minutes. Building a surface
 * for every present just to hear it again cost a Win32 surface, a queue drain and two log lines per frame, over 200
 * times a second. The surface belongs to the window, so it is kept and only asked for its size.
 */
final class SizelessSurface {

    /** The driver calls, apart so the rule can be checked without a window. */
    interface Driver {
        /** {@return whether the surface still pins a 0x0 extent}; false when it cannot be asked. */
        boolean hasNoSize(long surface);

        void destroy(long surface);
    }

    private long surface;
    private long window;

    /** Keeps a surface whose creation stopped because the window reported no size. */
    void keep(long surface, long window) {
        this.surface = surface;
        this.window = window;
    }

    /** {@return whether the window still has no size, so there is nothing to create for this present}. */
    boolean stillWaiting(long window, Driver driver) {
        if (this.surface != 0L && this.window != window) {
            release(driver);
        }
        return this.surface != 0L && driver.hasNoSize(this.surface);
    }

    /** {@return the kept surface, now the caller's}, or 0 when none is kept. */
    long take() {
        long taken = this.surface;
        this.surface = 0L;
        this.window = 0L;
        return taken;
    }

    /** Destroys the kept surface, when the window or the device goes away while it waits. */
    void release(Driver driver) {
        long dropped = take();
        if (dropped != 0L) {
            driver.destroy(dropped);
        }
    }
}
