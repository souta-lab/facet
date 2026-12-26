package org.soutalab.facet.glcompat.hooks;
/*
 * Converted natively into facet from Angelica's GLSM (GTNewHorizons).
 * Original: com.gtnewhorizons.angelica.glsm (Angelica, LGPL-3.0).
 * License: LGPL-3.0 (with Mesa MIT pockets where the original file notes them).
 * See THIRD_PARTY_NOTICES.md. The supplier backend SPI (RenderBackend /
 * BackendManager) was NOT carried over; execution bottoms out on facet's
 * own DirectGlVulkanSink through DirectGlExecutor.
 */


import org.soutalab.facet.glcompat.gtnh.client.renderer.DirectTessellator;
import org.soutalab.facet.glcompat.streaming.StreamingUploader;

import java.util.function.Consumer;

/**
 * Supplies host-owned integrations and initial OpenGL state to GLSM without coupling GLSM to the host mod.
 */
public final class GLSMInitConfig {
    private final boolean lwjglDebug;
    private final boolean noErrorChecks;
    private final StreamingUploader.UploadStrategy streamingUploadStrategy;
    private final boolean framebufferSupported;
    private final boolean fboEnabled;
    private final Consumer<DirectTessellator> directDrawer;
    private final Runnable streamingDrawerDestroy;
    private final int displayWidth;
    private final int displayHeight;
    private final Runnable postInitCallback;
    private final GpuCommandRecorder gpuCommandRecorder;

    private GLSMInitConfig(Builder builder) {
        if (builder.streamingUploadStrategy == null) {
            throw new IllegalArgumentException(
                    "GLSMInitConfig streamingUploadStrategy must not be null");
        }
        if (builder.displayWidth < 0 || builder.displayHeight < 0
                || (builder.displayWidth == 0) != (builder.displayHeight == 0)) {
            throw new IllegalArgumentException(
                    "GLSMInitConfig display size must be 0x0 (unknown) or positive in both "
                            + "dimensions: " + builder.displayWidth + "x" + builder.displayHeight);
        }
        this.lwjglDebug = builder.lwjglDebug;
        this.noErrorChecks = builder.noErrorChecks;
        this.streamingUploadStrategy = builder.streamingUploadStrategy;
        this.framebufferSupported = builder.framebufferSupported;
        this.fboEnabled = builder.fboEnabled;
        this.directDrawer = builder.directDrawer;
        this.streamingDrawerDestroy = builder.streamingDrawerDestroy;
        this.displayWidth = builder.displayWidth;
        this.displayHeight = builder.displayHeight;
        this.postInitCallback = builder.postInitCallback;
        this.gpuCommandRecorder = builder.gpuCommandRecorder;
    }

    public static Builder builder() {
        return new Builder();
    }

    public static GLSMInitConfig defaults() {
        return builder().build();
    }

    public boolean isLwjglDebug() { return lwjglDebug; }
    /**
     * Returns whether GL error queries are skipped for this session.
     *
     * @return {@code true} when the host disabled GL error reporting
     */
    public boolean isNoErrorChecks() { return noErrorChecks; }
    public StreamingUploader.UploadStrategy getStreamingUploadStrategy() { return streamingUploadStrategy; }
    public boolean isFramebufferSupported() { return framebufferSupported; }
    public boolean isFboEnabled() { return fboEnabled; }
    public Consumer<DirectTessellator> getDirectDrawer() { return directDrawer; }
    public Runnable getStreamingDrawerDestroy() { return streamingDrawerDestroy; }
    public int getDisplayWidth() { return displayWidth; }
    public int getDisplayHeight() { return displayHeight; }
    public Runnable getPostInitCallback() { return postInitCallback; }
    /**
     * Returns the optional allocation-free destination for GPU command diagnostics.
     *
     * @return configured recorder, or {@code null} when command diagnostics are disabled
     */
    public GpuCommandRecorder getGpuCommandRecorder() { return gpuCommandRecorder; }

    public static final class Builder {
        private boolean lwjglDebug = false;
        private boolean noErrorChecks = false;
        private StreamingUploader.UploadStrategy streamingUploadStrategy = StreamingUploader.UploadStrategy.BUFFER_DATA;
        private boolean framebufferSupported = false;
        private boolean fboEnabled = false;
        private Consumer<DirectTessellator> directDrawer;
        private Runnable streamingDrawerDestroy;
        private int displayWidth;
        private int displayHeight;
        private Runnable postInitCallback;
        private GpuCommandRecorder gpuCommandRecorder;

        private Builder() {
        }

        private Builder assign(java.util.function.Consumer<Builder> field) {
            field.accept(this);
            return this;
        }

        public Builder lwjglDebug(boolean lwjglDebug) {
            return assign(b -> b.lwjglDebug = lwjglDebug);
        }

        /**
         * Skips GL error queries issued through this library for the session.
         *
         * @param noErrorChecks {@code true} to stop querying and reporting GL errors
         * @return this builder
         */
        public Builder noErrorChecks(boolean noErrorChecks) {
            return assign(b -> b.noErrorChecks = noErrorChecks);
        }

        public Builder streamingUploadStrategy(StreamingUploader.UploadStrategy strategy) {
            return assign(b -> b.streamingUploadStrategy = strategy);
        }

        public Builder framebufferSupported(boolean framebufferSupported) {
            return assign(b -> b.framebufferSupported = framebufferSupported);
        }

        public Builder fboEnabled(boolean fboEnabled) {
            return assign(b -> b.fboEnabled = fboEnabled);
        }

        public Builder directDrawer(Consumer<DirectTessellator> directDrawer) {
            return assign(b -> b.directDrawer = directDrawer);
        }

        public Builder streamingDrawerDestroy(Runnable streamingDrawerDestroy) {
            return assign(b -> b.streamingDrawerDestroy = streamingDrawerDestroy);
        }

        public Builder displaySize(int width, int height) {
            return assign(b -> {
                b.displayWidth = width;
                b.displayHeight = height;
            });
        }

        public Builder postInitCallback(Runnable callback) {
            return assign(b -> b.postInitCallback = callback);
        }

        /**
         * Installs the host callback used to persist GPU command and checkpoint breadcrumbs.
         *
         * @param recorder callback destination, or {@code null} to disable command diagnostics
         * @return this builder
         */
        public Builder gpuCommandRecorder(GpuCommandRecorder recorder) {
            return assign(b -> b.gpuCommandRecorder = recorder);
        }

        public GLSMInitConfig build() {
            return new GLSMInitConfig(this);
        }
    }

}
