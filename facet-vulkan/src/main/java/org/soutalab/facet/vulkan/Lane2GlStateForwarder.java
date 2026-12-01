package org.soutalab.facet.vulkan;

import org.lwjgl.system.MemoryStack;
import org.soutalab.facet.core.DebugProps;
import org.soutalab.facet.vulkan.lane2.Lane2ImmediateState;

import static org.lwjgl.vulkan.VK10.*;

/**
 * The GL-state forwarding surface of {@link Lane2ImmediateRecorder}: the matrix stack operations,
 * the state signature / offer-key caches, the pending raw-write application and the group
 * viewport/scissor issuance. Extracted from the recorder (monolith split Phase A3, pure
 * extraction: no behaviour change); the recorder keeps one-line delegations under the original
 * signatures. State shared with the submit core (the state scratch, the pending-write queue, the
 * raw-write counters, the pass viewport state) stays on the host and is reached through it; the
 * two caches and the group viewport scratch buffers are owned here outright.
 */
final class Lane2GlStateForwarder {

    final Lane2ImmediateRecorder host;

    Lane2GlStateForwarder(Lane2ImmediateRecorder host) {
        this.host = host;
    }

    static final boolean MATRIX_TRACE = DebugProps.bool("facet.vulkan.matrixTrace");

    static int matrixTraceDumps;

    /**
     * One line per distinct call site whose projection could not be mirrored, with the reason.
     * <p>
     * A skip is where the mirror and GL part company by construction: LWJGL returns before touching GL for these
     * arguments, so GL keeps the identity the mirrored {@code loadIdentity} left - which is what the stub's draw census
     * then reports as "the mirrored projection is the identity at draw time". Naming the site and the argument is what
     * tells that (correct, and vanilla's own behaviour) apart from the channel not arriving, which is the defect.
     */
    static final int GLU_PERSPECTIVE_CENSUS_CALLS = 256;

    /**
     * The last signature captured, and the three versions that decide whether it can be reused.
     * <p>
     * The capture reads twenty-one inputs, two of them through a hash map, and it runs on every offer (~220 a frame).
     * Every one of those inputs is owned by a version that moves when it moves: {@link Lane2ImmediateState#stateVersion()}
     * folds the wrapper's own fields and the raster mirror, {@link NativeTextureEnvironment#version()} covers the two
     * environment parameters, and the window-target bit is the identity the registry already tracks. So "all three
     * versions are the ones the cached signature was taken under" is exactly "the signature is the same", and the
     * capture can be skipped rather than repeated.
     * <p>
     * The contract is the one {@code Lane2ImmediateState.stateVersion} documents and {@code StateSignatureVersionContractTest}
     * checks input by input: a setter that moved a signature input without moving its version would make this cache
     * serve a stale signature, which is a wrong pipeline rather than a slow frame. That is why the test enumerates the
     * inputs instead of trusting the comment.
     * <p>
     * The cached array is a copy, not the scratch: {@code facet$stateSignature} is also called with the model
     * replay's own arrays ({@code ModelReplay}), and a hit has to fill those too.
     */
    final int[] facet$signatureCache = new int[ModelReplayFastPath.SIGNATURE];

    long facet$signatureCacheState = -1L;

    long facet$signatureCacheEnvironment = -1L;

    int facet$signatureCacheWindowTarget = -1;

    long facet$signatureCacheHits;

    long facet$signatureCacheMisses;


    int[] facet$stateSignature = new int[ModelReplayFastPath.SIGNATURE];

    /**
     * The offer state-key cache, one slot per layout id; see {@link #facet$offerStateKey}.
     * <p>
     * Parallel arrays rather than an entry object: a lookup reads the slot's six fields and the answer, and the arrays
     * are small enough that the whole table is a handful of cache lines. The slot is chosen by the id and the id is
     * compared, so a slot never answers for a layout it was not filled with.
     */
    static final int OFFER_KEY_CACHE_SLOTS = 16;

    final long[] facet$keyCacheKeys = new long[OFFER_KEY_CACHE_SLOTS];

    final long[] facet$keyCacheStates = new long[OFFER_KEY_CACHE_SLOTS];

    final long[] facet$keyCacheEnvironments = new long[OFFER_KEY_CACHE_SLOTS];

    final int[] facet$keyCacheWindowTargets = new int[OFFER_KEY_CACHE_SLOTS];

    final int[] facet$keyCacheFormats = new int[OFFER_KEY_CACHE_SLOTS];

    final boolean[] facet$keyCacheValids = new boolean[OFFER_KEY_CACHE_SLOTS];

    long facet$keyCacheHits;

    long facet$keyCacheMisses;

    /** Offer-key misses by first differing input, and misses whose recomputed key equalled the slot's previous key. */
    long facet$keyMissInvalid;

    long facet$keyMissState;

    long facet$keyMissEnvironment;

    long facet$keyMissWindow;

    long facet$keyMissSameKey;

    /** Hits answered by an equal signature after the version moved, and the per-slot signatures they compare. */
    long facet$keyValueHits;

    final int[][] facet$keyCacheSignatures = new int[OFFER_KEY_CACHE_SLOTS][ModelReplayFastPath.SIGNATURE];

    /** Whether {@link #facet$stateScratch} holds the state the current offer key was taken under. */
    boolean facet$offerStateFresh;

    org.lwjgl.vulkan.VkViewport.Buffer groupViewportScratch;

    org.lwjgl.vulkan.VkRect2D.Buffer groupScissorScratch;

    public void matrixMode(int glMode) {
        this.host.lastMatrixMode = glMode;
        this.host.matrixModeCallsByMode[glMode == 5889 ? 0 : glMode == 5888 ? 1 : 2]++;
        if (glMode == 5888 && this.host.derivedProjectionPending) {
            // 5888 is GL_MODELVIEW, which the world pass switches to immediately after its gluPerspective call - the
            // first point at which GL holds the frustum and the mirror should hold the same one.
            this.host.derivedProjectionPending = false;
            java.nio.FloatBuffer live = org.lwjgl.system.MemoryUtil.memAllocFloat(16);
            try {
                org.lwjgl.opengl.GL11.glGetFloatv(org.lwjgl.opengl.GL11.GL_PROJECTION_MATRIX, live);
                float[] mirrored = this.host.immediateState.peekMatrix(Lane2ImmediateState.MATRIX_MODE_PROJECTION);
                float delta = 0.0f;
                for (int i = 0; i < 16; i++) {
                    delta = Math.max(delta, Math.abs(mirrored[i] - live.get(i)));
                }
                this.host.derivedProjectionComparisons++;
                // Record the worst samples rather than the first forty: the cap filled with early events and hid the
                // sample the counter was reporting, which is the same mistake the matrix dump made two rounds ago.
                if (delta > this.host.traceWorstDelta) {
                    this.host.traceWorstDelta = delta;
                    while (this.host.trace.size() >= 12) {
                        this.host.trace.remove(0);
                    }
                    float[] mvBefore = this.host.immediateState.peekMatrix(Lane2ImmediateState.MATRIX_MODE_MODELVIEW);
                    java.nio.FloatBuffer glMv = org.lwjgl.system.MemoryUtil.memAllocFloat(16);
                    try {
                        org.lwjgl.opengl.GL11.glGetFloatv(org.lwjgl.opengl.GL11.GL_MODELVIEW_MATRIX, glMv);
                        this.host.trace.add("C" + this.host.framesSeen + "[mirror " + Lane2ImmediateRecorder.fmt3(mvBefore[12]) + "," + Lane2ImmediateRecorder.fmt3(mvBefore[13]) + ","
                                + Lane2ImmediateRecorder.fmt3(mvBefore[14]) + " gl " + Lane2ImmediateRecorder.fmt3(glMv.get(12)) + "," + Lane2ImmediateRecorder.fmt3(glMv.get(13)) + ","
                                + Lane2ImmediateRecorder.fmt3(glMv.get(14)) + "]");
                    } finally {
                        org.lwjgl.system.MemoryUtil.memFree(glMv);
                    }
                }
                this.host.derivedCompareIdentity = System.identityHashCode(mirrored);
                if (delta > this.host.derivedProjectionDelta) {
                    this.host.derivedProjectionDelta = delta;
                    this.host.derivedProjectionWorst = "mirror=" + java.util.Arrays.toString(mirrored)
                            + ";gl=" + live.toString();
                }
            } finally {
                org.lwjgl.system.MemoryUtil.memFree(live);
            }
        }
        this.host.matricesDirty = true;
        // OpenGL's constants, mapped onto the three stacks the state model keeps.
        if (glMode == 5889) {
            this.host.immediateState.matrixMode(Lane2ImmediateState.MATRIX_MODE_PROJECTION);
        } else if (glMode == 5890) {
            this.host.immediateState.matrixMode(Lane2ImmediateState.MATRIX_MODE_TEXTURE);
        } else {
            this.host.immediateState.matrixMode(Lane2ImmediateState.MATRIX_MODE_MODELVIEW);
        }
        this.host.immediateStatistics.noteImmediateStateCalls();
        this.host.matrixModeCalls++;
    }

    public void loadIdentity() {
        this.host.facet$fontMatrixBoundary();
        if (this.host.trace.size() < 40) {
            float[] v = this.host.immediateState.peekMatrix(Lane2ImmediateState.MATRIX_MODE_MODELVIEW);
            this.host.trace.add("L" + this.host.framesSeen + "[mv " + Lane2ImmediateRecorder.fmt3(v[12]) + "," + Lane2ImmediateRecorder.fmt3(v[13]) + "," + Lane2ImmediateRecorder.fmt3(v[14]) + "]");
        }
        this.host.mirrorMidSetup = true;
        this.host.loadIdentityByMode[this.host.lastMatrixMode == 5889 ? 0 : this.host.lastMatrixMode == 5888 ? 1 : 2]++;
        if (this.host.derivedProjectionPending) {
            this.host.loadIdentityWhilePending++;
        }
        this.host.matricesDirty = true;
        this.host.immediateState.loadIdentity();
        this.host.immediateStatistics.noteImmediateStateCalls();
        this.host.loadIdentityCalls++;
    }

    public void ortho(double left, double right, double bottom, double top, double near, double far) {
        this.host.facet$fontMatrixBoundary();
        // The GUI's projection arrives through this call. If it stops arriving, every GUI batch is drawn with whatever
        // perspective the world pass left in the mirror - which is a huge quad where the HUD should be.
        if (this.host.orthoCalls < 6) {
            this.host.orthoCalls++;
            System.out.println("[Facet] FACET_ORTHO l=" + (float) left + " r=" + (float) right + " b=" + (float) bottom
                    + " t=" + (float) top + " n=" + (float) near + " f=" + (float) far);
        }
        this.host.worldPassActive = false;
        this.host.matricesDirty = true;
        float[] matrix = this.host.matrixScratch;
        if (this.host.scratchZeroWanted("ortho")) {
            java.util.Arrays.fill(matrix, 0.0F);
        }
        // The OpenGL ortho matrix, written column-major, exactly as glOrtho builds it.
        matrix[0] = (float) (2.0 / (right - left));
        matrix[5] = (float) (2.0 / (top - bottom));
        matrix[10] = (float) (-2.0 / (far - near));
        matrix[12] = (float) (-(right + left) / (right - left));
        matrix[13] = (float) (-(top + bottom) / (top - bottom));
        matrix[14] = (float) (-(far + near) / (far - near));
        matrix[15] = 1.0f;
        this.host.immediateState.loadMatrix(matrix);
        this.host.immediateStatistics.noteImmediateStateCalls();
    }

    public void translate(double x, double y, double z) {
        this.host.facet$fontMatrixBoundary();
        this.host.translateCalls++;
        if (this.host.trace.size() < 40) {
            this.host.trace.add("T" + this.host.framesSeen + "(" + Lane2ImmediateRecorder.fmt3(x) + "," + Lane2ImmediateRecorder.fmt3(y) + "," + Lane2ImmediateRecorder.fmt3(z) + ")");
        }
        if (y == 0.0D && z == 0.0D && x == 0.0D) {
            this.host.translateZeroCalls++;
        }
        this.host.matricesDirty = true;
        this.host.immediateState.translate(x, y, z);
        this.host.immediateStatistics.noteImmediateStateCalls();
    }

    public void rotate(float angle, float x, float y, float z) {
        this.host.facet$fontMatrixBoundary();
        this.host.matricesDirty = true;
        if (Lane2ImmediateRecorder.GROUP_BOUNDS_DIAGNOSTICS) {
            while (this.host.rotationLog.size() >= Lane2ImmediateRecorder.ROTATION_LOG_LIMIT) {
                this.host.rotationLog.poll();
            }
            this.host.rotationLog.add(Lane2ImmediateRecorder.fmt3(angle) + "@" + Lane2ImmediateRecorder.fmt3(x) + "," + Lane2ImmediateRecorder.fmt3(y) + "," + Lane2ImmediateRecorder.fmt3(z));
        }
        this.host.immediateState.rotate(angle, x, y, z);
        this.host.immediateStatistics.noteImmediateStateCalls();
    }

    public void scale(float x, float y, float z) {
        this.host.facet$fontMatrixBoundary();
        this.host.matricesDirty = true;
        this.host.immediateState.scale(x, y, z);
        this.host.immediateStatistics.noteImmediateStateCalls();
    }

    public void perspective(float fovDegrees, float aspect, float near, float far) {
        this.host.facet$fontMatrixBoundary();
        if (aspect == 0.0f || near == far) {
            return;
        }
        // BH3-4: every other matrix entry sets this; without it a projection installed here
        // reaches facet$refreshMatricesIfDirty's readers in its previous form whenever no
        // other matrix call intervenes before the next captured batch. The degenerate
        // early return above changes no state and owes no dirty, like its siblings.
        this.host.matricesDirty = true;
        double f = 1.0 / Math.tan(Math.toRadians(fovDegrees) / 2.0);
        float[] frustum = this.host.matrixScratch;
        // Unconditional, and the one builder this fix has been verified on: the main menu's panorama reaches its
        // projection through here (mirrorGluPerspective -> this method, site GuiMainMenu.drawPanorama), and with the
        // scratch left dirty it inherited the GUI ortho's [12]=-1, [13]=+1 and [15]=1, so the cube was divided by
        // w = -x + y - 0.101z + 1 instead of w = -z. Measured (leg r212-panzeroF, jar with this fill):
        // FACET_GLUPERSPECTIVE after=[...,m33=0.0] instead of 1.0, the cube repaints 13.1% of the panorama's
        // 256x256 box per frame instead of 0.8%, and the presented menu goes from mean (163.7,164.5,168.9) /
        // distinct 26176 to mean (107.5,110.2,117.0) / distinct 113116 - the blurred panorama, as vanilla shows it.
        java.util.Arrays.fill(frustum, 0.0F);
        frustum[0] = (float) (f / aspect);
        frustum[5] = (float) f;
        frustum[10] = (far + near) / (near - far);
        frustum[11] = -1.0f;
        frustum[14] = (2.0f * far * near) / (near - far);
        // glFrustum multiplies, so the mirrored projection stack must multiply too.
        int mode = this.host.immediateState.matrixMode();
        this.host.immediateState.matrixMode(Lane2ImmediateState.MATRIX_MODE_PROJECTION);
        this.host.immediateState.multiplyMatrix(frustum);
        this.host.immediateState.matrixMode(mode);
        this.host.immediateStatistics.noteImmediateStateCalls();
    }

    /**
     * The GLU helper's whole call, mirrored as the load it is.
     * <p>
     * {@link #perspective} mirrors what {@code Project.gluPerspective} does to GL - multiply a fresh frustum in - but
     * not what the stack holds underneath it. Every call site in {@code EntityRenderer} puts
     * {@code matrixMode(GL_PROJECTION)} and {@code loadIdentity()} in front of the call, and the mirrored
     * {@code loadIdentity} does leave the mirror's projection at the identity - and then
     * {@code applyDerivedProjection} writes the pass projection over it, because the field of view is an argument to
     * this very call and its hook fires while the arguments are evaluated. So at the instant the frustum is
     * multiplied, GL is at the identity and the mirror is at the pass projection: the mirror has to reset the stack to
     * what GL holds first, or the pass projection is applied twice.
     * <p>
     * That double application is measured, not inferred. Hooking the channel without the reset ({@code f82bf4612})
     * took the visible sections from 23 to 8 on the same camera and fixture, because the culling reads this same
     * mirror through {@code ClippingHelperImpl.getInstance()} -> {@code GlStateManager.getFloat(GL_PROJECTION_MATRIX)}
     * and a squared projection culls the world away. With the reset, the camera's own call ends with the projection it
     * already had (the two are the same matrix: the same field of view, aspect, near and far), and only the calls that
     * genuinely install a different projection - the sky's ({@code farPlaneDistance * 2.0}), the clouds'
     * ({@code * 4.0}), the hand's ({@code getFOVModifier(partialTicks, false)}) - change what the mirror holds, each
     * to exactly the value GL holds.
     *
     * @return whether the call reached the mirror; {@code false} when LWJGL's own helper would have returned before
     *         touching GL, or when GL state was unavailable
     */
    public boolean mirrorGluPerspective(float fovDegrees, float aspect, float near, float far) {
        // The shapes LWJGL 2's Project.gluPerspective returns early on (its own `if (deltaZ == 0 || sine == 0 ||
        // aspect == 0) return;`, read from lwjgl_util-2.9.4's bytecode): it touches no GL state in either, so neither
        // may the mirror. A non-finite argument is added here rather than in LWJGL: multiplying NaN into the mirrored
        // projection would poison every later draw, and no guard downstream could tell that from a real projection.
        if (aspect == 0.0f || near == far || fovDegrees % 360.0f == 0.0f
                || !Float.isFinite(fovDegrees) || !Float.isFinite(aspect)
                || !Float.isFinite(near) || !Float.isFinite(far)) {
            this.host.skippedGluPerspectives++;
            reportSkippedGluPerspective(fovDegrees, aspect, near, far);
            return false;
        }
        boolean wantGluReport = this.host.gluPerspectiveShapes.size() < 12
                && this.host.mirroredGluPerspectives <= GLU_PERSPECTIVE_CENSUS_CALLS;
        float[] before = wantGluReport ? this.host.immediateState.matrix(Lane2ImmediateState.MATRIX_MODE_PROJECTION) : null;
        // The mirrored loadIdentity this call site always performs, applied to the projection stack whether or not the
        // mirror's mode still points at it: the stack whose value GL is replacing is the projection stack.
        int mode = this.host.immediateState.matrixMode();
        this.host.immediateState.matrixMode(Lane2ImmediateState.MATRIX_MODE_PROJECTION);
        this.host.immediateState.loadIdentity();
        this.host.immediateState.matrixMode(mode);
        this.host.perspective(fovDegrees, aspect, near, far);
        this.host.mirroredGluPerspectives++;
        if (before != null) {
            reportGluPerspective(fovDegrees, aspect, near, far, before);
        }
        return true;
    }

    /**
     * One line per distinct projection the GLU channel installs, named with the game-side call site that installed it.
     * <p>
     * This is the census that separates the explanations a wrong sky draw can have: the channel is not live (no line
     * at all), the channel is live but the call site is not the one that draws the sky, or the channel is live and
     * installed exactly what vanilla installs - which the projection itself says, since the field of view, the aspect
     * and the far plane are all printed. The value the mirror held <em>before</em> the call is printed beside it,
     * because the identity there is the defect this channel exists to remove.
     * <p>
     * Keyed on the call site rather than on the projection: the field of view moves every frame, so a value key fills
     * its bound with camera lines inside the first frames and hides the sites it was written to name - measured on the
     * first run of this hook, where eight shapes were the camera's and only two lines named anything else.
     */
    void reportGluPerspective(float fovDegrees, float aspect, float near, float far, float[] before) {
        // The site is a stack walk, and the census keeps it to the first calls: the few sites that exist all install
        // a projection in the first frames, and walking the stack three times a frame forever - the set never reaches
        // its bound of 12 with only three sites - was a per-frame Throwable on the client thread.
        if (this.host.gluPerspectiveShapes.size() >= 12 || this.host.mirroredGluPerspectives > GLU_PERSPECTIVE_CENSUS_CALLS) {
            return;
        }
        String site = gluPerspectiveSite();
        if (this.host.gluPerspectiveShapes.size() >= 12 || !this.host.gluPerspectiveShapes.add(site)) {
            return;
        }
        float[] after = this.host.immediateState.matrix(Lane2ImmediateState.MATRIX_MODE_PROJECTION);
        System.out.println("[Facet] FACET_GLUPERSPECTIVE fov=" + Lane2ImmediateRecorder.round3(fovDegrees) + " aspect=" + Lane2ImmediateRecorder.round3(aspect)
                + " near=" + Lane2ImmediateRecorder.round3(near) + " far=" + Lane2ImmediateRecorder.round3(far)
                + " after=[m00=" + Lane2ImmediateRecorder.round3(after[0]) + ",m11=" + Lane2ImmediateRecorder.round3(after[5]) + ",m22=" + Lane2ImmediateRecorder.round3(after[10])
                + ",m23=" + Lane2ImmediateRecorder.round3(after[11]) + ",m32=" + Lane2ImmediateRecorder.round3(after[14]) + ",m33=" + Lane2ImmediateRecorder.round3(after[15]) + "]"
                + " before=[m00=" + Lane2ImmediateRecorder.round3(before[0]) + ",m11=" + Lane2ImmediateRecorder.round3(before[5]) + ",m22=" + Lane2ImmediateRecorder.round3(before[10])
                + ",m23=" + Lane2ImmediateRecorder.round3(before[11]) + ",m32=" + Lane2ImmediateRecorder.round3(before[14]) + ",m33=" + Lane2ImmediateRecorder.round3(before[15]) + "]"
                + " site=[" + site + "]");
    }

    void reportSkippedGluPerspective(float fovDegrees, float aspect, float near, float far) {
        String reason = aspect == 0.0f ? "aspect=0 (LWJGL returns before touching GL)"
                : near == far ? "deltaZ=0 (LWJGL returns before touching GL)"
                : fovDegrees % 360.0f == 0.0f ? "fov is a multiple of 360 (sine=0)"
                : "a non-finite argument";
        String site = gluPerspectiveSite() + " " + reason;
        if (this.host.gluPerspectiveSkips.size() >= 8 || !this.host.gluPerspectiveSkips.add(site)) {
            return;
        }
        System.out.println("[Facet] FACET_GLUPERSPECTIVE_SKIP fov=" + Lane2ImmediateRecorder.round3(fovDegrees) + " aspect="
                + Lane2ImmediateRecorder.round3(aspect) + " near=" + Lane2ImmediateRecorder.round3(near) + " far=" + Lane2ImmediateRecorder.round3(far) + " reason=[" + reason
                + "] site=[" + gluPerspectiveSite() + "]");
    }

    static String gluPerspectiveSite() {
        StackTraceElement[] stack = new Throwable().getStackTrace();
        StringBuilder frames = new StringBuilder();
        int taken = 0;
        for (StackTraceElement frame : stack) {
            String name = frame.getClassName();
            if (name.startsWith("org.soutalab.facet")
                    || name.startsWith("org.spongepowered") || name.startsWith("org.lwjgl")) {
                continue;
            }
            if (taken > 0) {
                frames.append(" <- ");
            }
            frames.append(name).append('.').append(frame.getMethodName()).append(':').append(frame.getLineNumber());
            if (++taken >= 2) {
                break;
            }
        }
        return frames.length() == 0 ? "unknown" : frames.toString();
    }

    public void frustum(double left, double right, double bottom, double top, double near, double far) {
        this.host.facet$fontMatrixBoundary();
        double width = right - left;
        double height = top - bottom;
        double depth = far - near;
        if (width == 0.0 || height == 0.0 || depth == 0.0) {
            return;
        }
        // BH3-4: same missing dirty mark as perspective() - see there.
        this.host.matricesDirty = true;
        float[] matrix = this.host.matrixScratch;
        if (this.host.scratchZeroWanted("frustum")) {
            java.util.Arrays.fill(matrix, 0.0F);
        }
        matrix[0] = (float) ((2.0 * near) / width);
        matrix[5] = (float) ((2.0 * near) / height);
        matrix[8] = (float) ((right + left) / width);
        matrix[9] = (float) ((top + bottom) / height);
        matrix[10] = (float) (-(far + near) / depth);
        matrix[11] = -1.0f;
        matrix[14] = (float) (-(2.0 * far * near) / depth);
        int mode = this.host.immediateState.matrixMode();
        this.host.immediateState.matrixMode(Lane2ImmediateState.MATRIX_MODE_PROJECTION);
        this.host.immediateState.multiplyMatrix(matrix);
        this.host.immediateState.matrixMode(mode);
        this.host.immediateStatistics.noteImmediateStateCalls();
        this.host.frustumCalls++;
    }

    public void multiplyMatrix(java.nio.FloatBuffer buffer) {
        this.host.facet$fontMatrixBoundary();
        this.host.matricesDirty = true;
        this.host.immediateState.multiplyMatrixBuffer(buffer);
        this.host.immediateStatistics.noteImmediateStateCalls();
        // The application side of the raw glMultMatrixf census: the stub counts arrivals and applies nothing, on
        // purpose (one operation, one owner), and this counts the multiplies that actually reached the mirror -
        // whether from GlStateManager's own multMatrix or from ForgeHooksClientMixin's item camera transform.
        this.host.mirroredMultiplies++;
        if (MATRIX_TRACE && matrixTraceDumps < 24) {
            // Which stack the multiply landed on, and what the projection looks like after it. The stride-48 draw is
            // refused for an identity projection; this says whether the mod's multiply went to the projection stack at
            // all, which is the one question the count of refusals cannot answer.
            matrixTraceDumps++;
            float[] projection = this.host.immediateState.matrix(Lane2ImmediateState.MATRIX_MODE_PROJECTION);
            StringBuilder callers = new StringBuilder();
            StackTraceElement[] trace = Thread.currentThread().getStackTrace();
            for (int i = 2; i < Math.min(trace.length, 9); i++) {
                String type = trace[i].getClassName();
                if (type.startsWith("java.") || type.startsWith("org.lwjgl.") || type.startsWith("org.soutalab.")
                        || type.startsWith("org.taumc.")) {
                    continue;
                }
                if (callers.length() > 0) callers.append(" <- ");
                callers.append(type).append('.').append(trace[i].getMethodName());
                if (callers.length() > 180) break;
            }
            System.out.println("[Facet] FACET_MATRIX_TRACE site=multiply mode=" + this.host.immediateState.matrixMode()
                    + " projection=[m00=" + projection[0] + " m11=" + projection[5] + " m22=" + projection[10]
                    + " m33=" + projection[15] + "] callers=[" + callers + "]");
        }
    }

    public void pushMatrix() {
        this.host.facet$fontMatrixBoundary();
        this.host.matricesDirty = true;
        this.host.immediateState.pushMatrix();
        this.host.immediateStatistics.noteImmediateStateCalls();
    }

    public void popMatrix() {
        this.host.facet$fontMatrixBoundary();
        this.host.matricesDirty = true;
        this.host.immediateState.popMatrix();
        this.host.immediateStatistics.noteImmediateStateCalls();
    }

    String facet$signatureCacheSummary() {
        return this.facet$signatureCacheHits + "/" + this.facet$signatureCacheMisses;
    }

    /**
     * Whether the cached signature was taken under exactly these three keys.
     * <p>
     * Extracted so the arithmetic can be exercised without a device: the capture itself needs the live state objects,
     * but "which keys make a hit" is a comparison, and a green test here is not evidence that a capture was skipped.
     * The initial cache is {@code (-1, -1, -1)}, which no live key can equal: both version counters start at zero and
     * only increase, and the window-target bit is 0 or 1.
     */
    static boolean facet$signatureCacheHit(long stateVersion, long environmentVersion, int windowTarget,
            long cachedStateVersion, long cachedEnvironmentVersion, int cachedWindowTarget) {
        return stateVersion == cachedStateVersion
                && environmentVersion == cachedEnvironmentVersion
                && windowTarget == cachedWindowTarget;
    }

    void facet$stateSignature(int[] out) {
        long stateVersion = this.host.immediateState.keyStateVersion();
        NativeTextureEnvironment currentEnvironment = NativeTextureEnvironment.current();
        long environmentVersion = currentEnvironment.version();
        int windowTarget = this.host.targetRegistry.currentIdentity() == 0L ? 1 : 0;
        facet$stateSignature(out, stateVersion, currentEnvironment, environmentVersion, windowTarget);
    }

    void facet$stateSignature(int[] out, long stateVersion, NativeTextureEnvironment currentEnvironment,
            long environmentVersion, int windowTarget) {
        if (facet$signatureCacheHit(stateVersion, environmentVersion, windowTarget,
                this.facet$signatureCacheState, this.facet$signatureCacheEnvironment,
                this.facet$signatureCacheWindowTarget)) {
            this.facet$signatureCacheHits++;
            if (out != this.facet$signatureCache) {
                System.arraycopy(this.facet$signatureCache, 0, out, 0, ModelReplayFastPath.SIGNATURE);
            }
            return;
        }
        this.facet$signatureCacheMisses++;
        boolean blend = this.host.immediateState.blendEnabled();
        out[Lane2ImmediateRecorder.SIGNATURE_BLEND] = blend ? 1 : 0;
        // The GL values, not the Vulkan ones: the mapping is pure, so comparing what the game asked for is as strong
        // as comparing what it maps to, and the factors stay readable in a dump.
        out[Lane2ImmediateRecorder.SIGNATURE_SRC_RGB] = this.host.immediateState.blendSrcRgb();
        out[Lane2ImmediateRecorder.SIGNATURE_DST_RGB] = this.host.immediateState.blendDstRgb();
        out[Lane2ImmediateRecorder.SIGNATURE_SRC_ALPHA] = this.host.immediateState.blendSrcAlpha();
        out[Lane2ImmediateRecorder.SIGNATURE_DST_ALPHA] = this.host.immediateState.blendDstAlpha();
        out[Lane2ImmediateRecorder.SIGNATURE_EQ_RGB] = this.host.immediateState.blendEquationRgb();
        out[Lane2ImmediateRecorder.SIGNATURE_EQ_ALPHA] = this.host.immediateState.blendEquationAlpha();
        out[Lane2ImmediateRecorder.SIGNATURE_COLOR_MASK] = this.host.immediateState.colorMask();
        out[Lane2ImmediateRecorder.SIGNATURE_ALPHA_TEST] = this.host.immediateState.alphaTestEnabled() ? 1 : 0;
        out[Lane2ImmediateRecorder.SIGNATURE_ALPHA_REF] = Float.floatToIntBits(this.host.immediateState.alphaFuncReference());
        out[Lane2ImmediateRecorder.SIGNATURE_ALPHA_FUNC] = this.host.immediateState.alphaFunc();
        out[Lane2ImmediateRecorder.SIGNATURE_CULL] = this.host.immediateState.cullEnabled() ? 1 : 0;
        out[Lane2ImmediateRecorder.SIGNATURE_CULL_FACE] = this.host.immediateState.cullFace();
        out[Lane2ImmediateRecorder.SIGNATURE_FRONT_FACE] = this.host.immediateState.frontFace();
        out[Lane2ImmediateRecorder.SIGNATURE_DEPTH_TEST] = this.host.immediateState.depthTestEnabled() ? 1 : 0;
        out[Lane2ImmediateRecorder.SIGNATURE_DEPTH_WRITE] = this.host.immediateState.depthMask() ? 1 : 0;
        out[Lane2ImmediateRecorder.SIGNATURE_DEPTH_FUNC] = this.host.immediateState.depthFunc();
        out[Lane2ImmediateRecorder.SIGNATURE_LIGHTING] = this.host.immediateState.lightingEnabled() ? 1 : 0;
        NativeTextureEnvironment environment = currentEnvironment;
        out[Lane2ImmediateRecorder.SIGNATURE_ENV_MODE] = environment.unitParameter(0, NativeTextureEnvironment.MODE);
        out[Lane2ImmediateRecorder.SIGNATURE_ENV_RGB] = environment.unitParameter(0, NativeTextureEnvironment.RGB);
        out[Lane2ImmediateRecorder.SIGNATURE_WINDOW_TARGET] = windowTarget;
        // The cache is filled from what was just written, not from the inputs again: a hit has to reproduce exactly the
        // bytes this capture produced, and re-reading the inputs would be the capture it exists to avoid.
        System.arraycopy(out, 0, this.facet$signatureCache, 0, ModelReplayFastPath.SIGNATURE);
        this.facet$signatureCacheState = stateVersion;
        this.facet$signatureCacheEnvironment = environmentVersion;
        this.facet$signatureCacheWindowTarget = windowTarget;
    }

    /**
     * The sixteen-int state a signature maps to, with the lab switches applied.
     * <p>
     * Pure and static: the same signature always produces the same state, which is the property the model replay path
     * depends on when it keeps the array instead of capturing it again. The switches keep their meaning - each
     * substitutes the value the pipeline baked before a finding was fixed - and the window-target alpha mask stays
     * here because it is part of what a batch is told, not of the state the game asked for.
     */
    static void facet$stateFromSignature(int[] signature, int[] state) {
        boolean blend = signature[Lane2ImmediateRecorder.SIGNATURE_BLEND] != 0;
        int source = blend ? Lane2ImmediateRecorder.glBlendFactorToVk(signature[Lane2ImmediateRecorder.SIGNATURE_SRC_RGB]) : 0;
        int destination = blend ? Lane2ImmediateRecorder.glBlendFactorToVk(signature[Lane2ImmediateRecorder.SIGNATURE_DST_RGB]) : 0;
        int sourceAlpha = blend ? Lane2ImmediateRecorder.glBlendFactorToVk(signature[Lane2ImmediateRecorder.SIGNATURE_SRC_ALPHA]) : 0;
        int destinationAlpha = blend ? Lane2ImmediateRecorder.glBlendFactorToVk(signature[Lane2ImmediateRecorder.SIGNATURE_DST_ALPHA]) : 0;
        int colorOp = blend ? Lane2ImmediateRecorder.glBlendEquationToVk(signature[Lane2ImmediateRecorder.SIGNATURE_EQ_RGB]) : 0;
        int alphaOp = blend ? Lane2ImmediateRecorder.glBlendEquationToVk(signature[Lane2ImmediateRecorder.SIGNATURE_EQ_ALPHA]) : 0;
        int writeMask = signature[Lane2ImmediateRecorder.SIGNATURE_COLOR_MASK];
        // Comparison switch, default on: forcing the threshold to zero isolates alpha testing in one build.
        boolean alphaTest = Lane2ImmediateRecorder.ALPHA_TEST_ENABLED && signature[Lane2ImmediateRecorder.SIGNATURE_ALPHA_TEST] != 0;
        float alphaReference = alphaTest ? Float.intBitsToFloat(signature[Lane2ImmediateRecorder.SIGNATURE_ALPHA_REF]) : 0.0f;
        int alphaFunction = alphaTest ? signature[Lane2ImmediateRecorder.SIGNATURE_ALPHA_FUNC] : 0;
        // The one-flag controls. Each keeps the captured state but substitutes the value the pipeline baked before the
        // finding was fixed, so a single build can be run twice and the picture compared against itself rather than
        // against another build's picture - the difference between the legs is then the state and nothing else. The
        // census keeps reading the captured values (see facet$noteStateStatistics), because a control leg has to
        // report the same "the game asked for this" numbers as the fixed leg.
        if (!Lane2ImmediateRecorder.IMMEDIATE_BLEND_ALPHA) {
            sourceAlpha = org.lwjgl.vulkan.VK10.VK_BLEND_FACTOR_ONE;
            destinationAlpha = org.lwjgl.vulkan.VK10.VK_BLEND_FACTOR_ONE_MINUS_SRC_ALPHA;
        }
        if (!Lane2ImmediateRecorder.IMMEDIATE_BLEND_EQUATION) {
            colorOp = org.lwjgl.vulkan.VK10.VK_BLEND_OP_ADD;
            alphaOp = org.lwjgl.vulkan.VK10.VK_BLEND_OP_ADD;
        }
        if (!Lane2ImmediateRecorder.IMMEDIATE_COLOR_MASK) {
            writeMask = VulkanColorBlendState.allChannels();
        }
        // The delivered frame stands in for GL's default framebuffer, which has no alpha bits: a draw's alpha write is
        // not observable there, and every read of it - a glCopyTexSubImage2D or a native blit - must yield 1. Masking
        // the alpha write keeps the acquire's alpha-1 clear for the whole frame. Measured before this: the panorama's
        // quads blended SRC_ALPHA into the image's alpha, so the blurred panorama - itself blended by SRC_ALPHA - could
        // not cover the frame and the native window copy had to decline into a synchronous host readback, seven of them
        // per menu frame.
        if (signature[Lane2ImmediateRecorder.SIGNATURE_WINDOW_TARGET] != 0) {
            writeMask &= ~0x8;
        }
        if (alphaFunction != 0 && Lane2ImmediateRecorder.ALPHA_FUNC_OVERRIDE != 0) {
            alphaFunction = Lane2ImmediateRecorder.ALPHA_FUNC_OVERRIDE;
        }
        state[0] = blend ? 1 : 0;
        state[1] = source < 0 ? org.lwjgl.vulkan.VK10.VK_BLEND_FACTOR_SRC_ALPHA : source;
        state[2] = destination < 0 ? org.lwjgl.vulkan.VK10.VK_BLEND_FACTOR_ONE_MINUS_SRC_ALPHA : destination;
        state[3] = signature[Lane2ImmediateRecorder.SIGNATURE_DEPTH_TEST] != 0 ? 1 : 0;
        state[4] = signature[Lane2ImmediateRecorder.SIGNATURE_DEPTH_WRITE] != 0 ? 1 : 0;
        // The cull slot carries the enable, the face and the winding: the pipelines bake all three (VulkanCullState),
        // and with GL's default pair this is still 1, so every existing pipeline key is unchanged.
        state[5] = VulkanCullState.encode(signature[Lane2ImmediateRecorder.SIGNATURE_CULL] != 0, signature[Lane2ImmediateRecorder.SIGNATURE_CULL_FACE],
                signature[Lane2ImmediateRecorder.SIGNATURE_FRONT_FACE]);
        state[6] = Float.floatToIntBits(alphaReference);
        state[7] = signature[Lane2ImmediateRecorder.SIGNATURE_DEPTH_FUNC];
        state[8] = signature[Lane2ImmediateRecorder.SIGNATURE_LIGHTING] != 0 ? 1 : 0;
        // The first nine slots above keep their meaning; the appended ones follow.
        state[9] = sourceAlpha < 0 ? org.lwjgl.vulkan.VK10.VK_BLEND_FACTOR_ONE : sourceAlpha;
        state[10] = destinationAlpha < 0 ? org.lwjgl.vulkan.VK10.VK_BLEND_FACTOR_ONE_MINUS_SRC_ALPHA : destinationAlpha;
        state[11] = writeMask;
        state[12] = colorOp;
        state[13] = alphaOp;
        state[14] = alphaFunction;
        // The multi-unit light combine (COMBINE4's fragment stage): unit 0 COMBINE with a SUBTRACT RGB function is the
        // set-up GuiMap.setupTextures makes, and the only one that shader evaluates beyond MODULATE. In the key, so a
        // combined tile and a plain one never share a group.
        state[15] = signature[Lane2ImmediateRecorder.SIGNATURE_ENV_MODE] == NativeTextureEnvironment.COMBINE
                && signature[Lane2ImmediateRecorder.SIGNATURE_ENV_RGB] == 0x84E7 ? 1 : 0;
    }

    /**
     * The per-batch census a state capture performs, taken from a captured state rather than from the live mirror.
     * <p>
     * Separated so a replay served from {@link ModelReplayFastPath} can count itself: a hit does not capture the state,
     * and letting these numbers fall to the immediate path's offers alone would read as "the state stopped arriving".
     * Every value the census uses is in the array; {@code rawColorMask} is the mask the game asked for, which the
     * window-target alpha mask above does not change.
     */
    void facet$noteStateStatistics(int[] state, int rawColorMask) {
        if (state[5] != 0) {
            this.host.immediateStatistics.noteCullEnabledGroups();
        } else {
            this.host.immediateStatistics.noteCullDisabledGroups();
        }
        if (state[0] != 0) {
            if (state[9] != org.lwjgl.vulkan.VK10.VK_BLEND_FACTOR_ONE
                    || state[10] != org.lwjgl.vulkan.VK10.VK_BLEND_FACTOR_ONE_MINUS_SRC_ALPHA) {
                this.host.immediateStatistics.noteBlendAlphaNonDefaultGroups();
            }
            this.host.immediateStatistics.noteBlendGroups();
        }
        this.host.colorMaskHistogram[rawColorMask & 0xF]++;
        if (rawColorMask != VulkanColorBlendState.allChannels()) {
            this.host.immediateStatistics.notePartialColorMaskGroups();
            this.host.immediateStatistics.setLastPartialColorMask(rawColorMask);
        }
        if (state[12] != org.lwjgl.vulkan.VK10.VK_BLEND_OP_ADD
                || state[13] != org.lwjgl.vulkan.VK10.VK_BLEND_OP_ADD) {
            this.host.immediateStatistics.noteNonAddBlendEquationGroups();
        }
        if (state[14] != 0) {
            this.host.immediateStatistics.noteAlphaFuncGroups();
            this.host.immediateStatistics.setLastAlphaFunc(state[14]);
            if (state[14] != 0x0204) {
                this.host.immediateStatistics.noteNonGreaterAlphaFuncGroups();
            }
        } else {
            this.host.immediateStatistics.noteAlphaTestDisabledGroups();
        }
    }

    /**
     * Snapshots the drawing state that bakes into a pipeline.
     * <p>
     * Captured with the group, like the matrices: by the time the flush runs a frame later the live state has moved on,
     * and using it would draw with a blend or depth combination the batch never asked for.
     * <p>
     * The array is
     * {@code {blend, srcColorVk, dstColorVk, depthTest, depthWrite, cull, alphaRefBits, depthFunc, lighting,
     * srcAlphaVk, dstAlphaVk, colorWriteMask, colorOpVk, alphaOpVk, alphaFuncGl}} - the first nine slots are the
     * original layout and keep their meaning, everything BH-07/BH-10/BH-03 added is appended so a reader written
     * before the change still reads what it read. The key is computed over the whole array
     * ({@link #facet$stateKey}), which is what makes a batch that differs only in its alpha factors, its write mask
     * or its alpha comparison a different pipeline <em>and</em> a different group.
     */
    int[] facet$captureState() {
        int[] signature = this.facet$stateSignature;
        facet$stateSignature(signature);
        int[] state = this.host.facet$stateScratch;
        facet$stateFromSignature(signature, state);
        facet$noteStateStatistics(state, signature[Lane2ImmediateRecorder.SIGNATURE_COLOR_MASK]);
        return state;
    }

    /**
     * The offer path's state key, cached on the three versions the signature is cached on plus the layout id.
     * <p>
     * {@link #facet$stateKey} hashes the layout id and the sixteen mapped integers, and the mapping
     * ({@link #facet$stateFromSignature}) is a pure function of the signature. The signature is itself a pure
     * function of {@code Lane2ImmediateState.stateVersion()}, {@code NativeTextureEnvironment.version()} and the
     * window-target bit - the contract round 58 established and {@code StateSignatureVersionContractTest} enumerates
     * input by input. So the key is a pure function of those three versions and the layout id, and a cache keyed on
     * all four is exactly as sound as the signature cache: a hit cannot serve a key the capture would not have
     * produced.
     * <p>
     * <b>The layout id is in the key, and that was measured rather than assumed.</b> The first form of this cache
     * keyed on the three versions only and hashed on every offer, on the argument that the id alternates between
     * offers and would throw away hits to save a cheap hash. Legs {@code r59a-us} (four keys) and {@code r59b-us}
     * (three keys) are the same scene and flags on the same GPU, and the bracket that holds this work read
     * {@code offCapture} 17.8 us against 18.4 us a frame: the hash is ~31 ns, not the ~20 ns the argument assumed, and
     * 0.303 x 31 ns costs more than the 0.084 extra hits save. The two runs are not a controlled A/B (different
     * sessions, so different world content), so the direction is what is claimed and the margin is inside the
     * measurement's resolution - but the arithmetic above is what decides it, and it favours four keys.
     * <p>
     * What a hit skips is the mapping, the hash and the per-offer census ({@link #facet$noteStateStatistics}), and
     * what it leaves behind is a <em>stale</em> {@link #facet$stateScratch}: the values are only read by the slow
     * path, which calls {@link #facet$materializeOfferState} before it uses them. That is also why the census moved
     * here from the capture: it counts groups, and its counters are named {@code *Groups}, so counting it once per
     * group rather than once per offer is what makes the names true.
     */
    long facet$offerStateKey(int formatId) {
        long stateVersion = this.host.immediateState.keyStateVersion();
        NativeTextureEnvironment currentEnvironment = NativeTextureEnvironment.current();
        long environmentVersion = currentEnvironment.version();
        int windowTarget = this.host.targetRegistry.currentIdentity() == 0L ? 1 : 0;
        // One slot per layout id. The cache used to be a single entry, and the layout id is part of the key (see the
        // javadoc above), so a format switch could never hit: the entry that would have answered was the one the
        // previous offer overwrote. The merge census says format alternation is 63% of the group opens on the shipped
        // profile, which is the same statement about the offer stream - consecutive offers frequently carry different
        // ids - so the single entry was thrashing on exactly the pattern the census measured. Indexing by the id keeps
        // the id in the identity (a slot only answers for the id stored in it) and stops one layout evicting another.
        int slot = facet$offerKeyCacheSlot(formatId);
        if (facet$stateKeyCacheHit(stateVersion, environmentVersion, windowTarget, formatId,
                this.facet$keyCacheStates[slot], this.facet$keyCacheEnvironments[slot],
                this.facet$keyCacheWindowTargets[slot], this.facet$keyCacheFormats[slot],
                this.facet$keyCacheValids[slot])) {
            this.facet$keyCacheHits++;
            this.facet$offerStateFresh = false;
            return this.facet$keyCacheKeys[slot];
        }
        // A version that moved can still describe the same values: the GUI turns lighting or blend on around an item
        // and back (l21miss-amd: half the remaining misses recomputed an identical key). The key is a pure function of
        // the layout id and the state signature (facet$stateFromSignature and facet$stateKey read nothing else), so
        // a signature equal to the slot's own answers with the slot's key; only the versions are refreshed.
        // Read directly into facet$stateSignature so a real miss reuses it without re-capturing or copying back.
        boolean sameFormatValid = this.facet$keyCacheValids[slot] && this.facet$keyCacheFormats[slot] == formatId;
        int[] signature = this.facet$stateSignature;
        if (sameFormatValid) {
            facet$stateSignature(signature, stateVersion, currentEnvironment, environmentVersion, windowTarget);
            if (java.util.Arrays.equals(signature, this.facet$keyCacheSignatures[slot])) {
                this.facet$keyCacheStates[slot] = stateVersion;
                this.facet$keyCacheEnvironments[slot] = environmentVersion;
                this.facet$keyCacheWindowTargets[slot] = windowTarget;
                this.facet$keyCacheHits++;
                this.facet$keyValueHits++;
                this.facet$offerStateFresh = false;
                return this.facet$keyCacheKeys[slot];
            }
        }
        this.facet$keyCacheMisses++;
        // Why it missed, in priority order (the first differing input), and whether the recomputed key came out equal
        // to the slot's previous one - a version that moved and came back, which only a value-keyed cache could catch.
        if (!this.facet$keyCacheValids[slot]) this.facet$keyMissInvalid++;
        else if (stateVersion != this.facet$keyCacheStates[slot]) this.facet$keyMissState++;
        else if (environmentVersion != this.facet$keyCacheEnvironments[slot]) this.facet$keyMissEnvironment++;
        else this.facet$keyMissWindow++;
        this.facet$offerStateFresh = false;
        long captureStarted = Lane2ImmediateRecorder.BATCH_TIMINGS ? System.nanoTime() : 0L;
        if (!sameFormatValid) {
            facet$stateSignature(signature, stateVersion, currentEnvironment, environmentVersion, windowTarget);
        }
        facet$materializeSignature(signature, captureStarted);
        long key = facet$stateKey(formatId, this.host.facet$stateScratch);
        if (this.facet$keyCacheValids[slot] && key == this.facet$keyCacheKeys[slot]) this.facet$keyMissSameKey++;
        this.facet$keyCacheKeys[slot] = key;
        int[] previousSlotSignature = this.facet$keyCacheSignatures[slot];
        this.facet$keyCacheSignatures[slot] = signature;
        this.facet$stateSignature = previousSlotSignature;
        this.facet$keyCacheStates[slot] = stateVersion;
        this.facet$keyCacheEnvironments[slot] = environmentVersion;
        this.facet$keyCacheWindowTargets[slot] = windowTarget;
        this.facet$keyCacheFormats[slot] = formatId;
        this.facet$keyCacheValids[slot] = true;
        return key;
    }

    /**
     * The offer state-key cache slot a layout id uses.
     * <p>
     * Sixteen slots, indexed by the low four bits of the id, and the id is stored in the slot and compared on every
     * lookup - so the index is a hint and the comparison is the identity. Every layout the table maps is below sixteen
     * ({@link VulkanImmediateFormats#COUNT}), so in practice no two ids share a slot; an id outside that range would
     * share one and simply miss more often, never answer wrongly.
     * <p>
     * Extracted so the property that matters can be asserted without a device: the two ids the merge census names as
     * the dominant alternation (2 and 6, 52% of the format splits) must not land in the same slot, or the change would
     * be a rename of the single entry rather than a fix for it.
     */
    static int facet$offerKeyCacheSlot(int formatId) {
        return formatId & (OFFER_KEY_CACHE_SLOTS - 1);
    }

    /**
     * Whether the cached key was taken under exactly these four keys.
     * <p>
     * Extracted so the arithmetic can be exercised without a device, the same shape as
     * {@link #facet$signatureCacheHit}: the capture needs the live state objects, but "which keys make a hit" is a
     * comparison, and a green test here is not evidence that a capture was skipped. The initial cache is invalid, so
     * no live key can match it - a live key can legitimately be {@code (0, 0, 0, 0)} on the first offer of a session.
     */
    static boolean facet$stateKeyCacheHit(long stateVersion, long environmentVersion, int windowTarget,
            int formatId, long cachedStateVersion, long cachedEnvironmentVersion, int cachedWindowTarget,
            int cachedFormat, boolean cachedValid) {
        return cachedValid
                && stateVersion == cachedStateVersion
                && environmentVersion == cachedEnvironmentVersion
                && windowTarget == cachedWindowTarget
                && formatId == cachedFormat;
    }

    /**
     * Fills {@link #facet$stateScratch} with the state the cached key names, and counts it.
     * <p>
     * Called by the key resolution's miss branch (which needs the values to hash) and by the slow path (which reads
     * them). Idempotent: the flag says whether the array already holds the state the current key was taken under, so
     * a slow path that follows a miss pays nothing.
     */
    void facet$materializeOfferState() {
        if (this.facet$offerStateFresh) {
            return;
        }
        long started = Lane2ImmediateRecorder.BATCH_TIMINGS ? System.nanoTime() : 0L;
        int[] signature = this.facet$stateSignature;
        facet$stateSignature(signature);
        facet$materializeSignature(signature, started);
    }

    void facet$materializeSignature(int[] signature, long started) {
        facet$stateFromSignature(signature, this.host.facet$stateScratch);
        facet$noteStateStatistics(this.host.facet$stateScratch, signature[Lane2ImmediateRecorder.SIGNATURE_COLOR_MASK]);
        this.facet$offerStateFresh = true;
        if (Lane2ImmediateRecorder.BATCH_TIMINGS) this.host.immediateStatistics.addCaptureStateNanos(System.nanoTime() - started);
    }

    String facet$stateKeyCacheSummary() {
        return this.facet$keyCacheHits + "/" + this.facet$keyCacheMisses
                + "[invalid=" + this.facet$keyMissInvalid + " state=" + this.facet$keyMissState
                + " env=" + this.facet$keyMissEnvironment + " window=" + this.facet$keyMissWindow
                + " sameKey=" + this.facet$keyMissSameKey + " valueHits=" + this.facet$keyValueHits + "]";
    }

    static final class PendingRawWrite {
        final org.soutalab.facet.vulkan.VulkanGlTexture mirror;

        PendingRawWrite(org.soutalab.facet.vulkan.VulkanGlTexture mirror) {
            this.mirror = mirror;
        }
    }

    /**
     * {@return whether a pending coalesced copy targets a texture the batch about to be accepted samples}.
     * <p>
     * A batch samples the bound texture and, for the two lightmapped layouts, the lightmap. The lightmap's GL id is
     * what a copy into it is keyed by, so both are asked by name. The check is two map lookups on a map that is empty
     * on almost every offer (the caller already tested that), against a window that costs ~17 us.
     */
    boolean facet$pendingRawWriteSamples(int formatId) {
        int bound = this.host.immediateState.boundTextureName();
        if (bound != 0 && this.host.pendingRawWrites.containsKey(bound)) {
            return true;
        }
        return (formatId == VulkanImmediateFormats.BLOCK
                        || formatId == VulkanImmediateFormats.PARTICLE)
                && this.host.lightmapGlId > 0
                && this.host.pendingRawWrites.containsKey(this.host.lightmapGlId);
    }

    void facet$applyPendingRawWrites() {
        if (!Lane2ImmediateRecorder.COALESCE_RAW_WRITES || this.host.pendingRawWrites.isEmpty()) {
            return;
        }
        if (org.soutalab.facet.vulkan.CrashBreadcrumbs.enabled()) {
            org.soutalab.facet.vulkan.CrashBreadcrumbs.note(org.soutalab.facet.vulkan.CrashBreadcrumbs.COALESCED_COPY,
                    this.host.pendingRawWrites.size(), this.host.frame.frameId);
        }
        int[] textures = this.host.pendingRawWrites.keySet().toIntArray();
        for (int i = 0; i < textures.length; i++) {
            PendingRawWrite pending = this.host.pendingRawWrites.get(textures[i]);
            if (pending == null || pending.mirror == null || pending.mirror.image() == 0L
                    || pending.mirror.view() == 0L || !pending.mirror.facet$ownsImage()) {
                continue;
            }
            if (VulkanTextureRegistry.captureStore().facet$levelHasNothingToRead(textures[i], 0)) {
                // The write the queue recorded left no pixels the stub can read (a re-allocation with no data, or a
                // fill through a path that carries none). The upload would throw the capture-miss; the mirror keeps
                // what it had, which is the same picture without the exception.
                this.host.lazyMirrorEmptyDeferrals++;
                continue;
            }
            try {
                pending.mirror.uploadFromGlTexture(textures[i], org.lwjgl.opengl.GL11C.GL_TEXTURE_2D);
                this.host.rawWriteRefreshes++;
            } catch (RuntimeException | LinkageError error) {
                this.host.lazyMirrorFailures++;
                this.host.coalescedRawWriteFailures++;
                this.host.lastLazyMirrorFailure = textures[i] + " (coalesced raw write): " + error;
            }
        }
        this.host.pendingRawWrites.clear();
    }

    boolean facet$applyRawWrites(int texture, org.soutalab.facet.vulkan.VulkanGlTexture mirror) {
        if (org.soutalab.facet.vulkan.CrashBreadcrumbs.enabled()) {
            org.soutalab.facet.vulkan.CrashBreadcrumbs.note(org.soutalab.facet.vulkan.CrashBreadcrumbs.RAW_WRITE,
                    texture, this.host.frame.frameId);
        }
        // The mirror already holds this level's current content, so the upload would return at its own serial check -
        // and that check is not free. Measured on leg r34b-census (`facet-world-accept`, 188 mods, AMD RX 6400):
        // 62,564 calls that uploaded nothing (`mirrorUploads[count=62564 bytes=0 skips=0]`) at 7.2 us each, 0.107 ms
        // of a 2.59 ms world frame - 4% of the frame spent proving there was nothing to do. Every one of them was a
        // GL name past Lane2ImmediateRecorder.RAW_WRITE_TRACKED_IDS, which has no per-name memo and therefore asks on every offer that binds
        // it; GregTech's bloom allocates a texture a frame and lands there. Asking the mirror first is the same
        // question the upload asks, one call earlier, and it is the only place that knows the answer for a name the
        // arrays do not cover.
        if (mirror.facet$holdsSerial(
                VulkanTextureRegistry.captureStore().textureUploadSerial(texture, 0))) {
            this.host.rawWriteAlreadyCurrent++;
            return true;
        }
        if (VulkanTextureRegistry.captureStore().facet$levelHasNothingToRead(texture, 0)) {
            // The write moved the serial but left nothing the stub can read - a re-allocation with no data, or a fill
            // through a path that carries no pixels. The upload would throw the capture-miss on every write; the
            // mirror keeps the content it already holds, which is the same picture without the exception. True
            // because there is nothing left to apply: the caller then marks the serial, so the same write is not
            // asked about again until the content moves.
            this.host.lazyMirrorEmptyDeferrals++;
            return true;
        }
        // Draws queued before the write sampled the old content in GL: submit them before the mirror changes, or they
        // would be recorded later against the new image. Only when one of them does sample this texture: a write that
        // lands before its own draw has nothing queued to order against, and the flush that used to run anyway was
        // measured at twenty-nine windows a frame on a world scene whose writes are mostly a mod copying a framebuffer
        // into a texture it samples later.
        if (this.host.facet$queuedWorkSamples(texture)) {
            this.host.facet$noteFlushSite(5);
            if (Lane2ImmediateRecorder.COALESCE_RAW_WRITES) {
                // Ordered against queued work: record the write and let the next point that records those groups copy
                // it after them. The serial is marked applied by the caller; a later write replaces this entry, and the
                // upload reads the texture's newest captured content either way.
                this.host.pendingRawWrites.put(texture, new PendingRawWrite(mirror));
                return true;
            }
            this.host.facet$flushPendingForGlDrawCause(GlDrawWindowCensus.CAUSE_RAW_WRITE_GATE);
        }
        try {
            mirror.uploadFromGlTexture(texture, org.lwjgl.opengl.GL11C.GL_TEXTURE_2D);
            this.host.rawWriteRefreshes++;
            return true;
        } catch (RuntimeException | LinkageError error) {
            this.host.lazyMirrorFailures++;
            this.host.rawWriteFailures++;
            this.host.lastLazyMirrorFailure = texture + " (raw write): " + error;
            return false;
        }
    }

    /**
     * {@return the identity of one drawing state: a 64-bit hash of the format and the captured state array}.
     * <p>
     * The hash never sets {@link #Lane2ImmediateRecorder.TOPOLOGY_KEY_BITS}. Those bits are flags the accept path adds ({@code stateKey |=
     * Lane2ImmediateRecorder.LINE_KEY_BIT} for a line batch, {@code Lane2ImmediateRecorder.POINT_KEY_BIT} for a point batch) and the prepare path reads to pick the
     * line-list or point-list pipeline, so a hash that happened to set one turned
     * a triangle batch into three line segments - and half of all states do, because the bit is as likely as any other.
     * Measured on the creative inventory (leg r24d): the hovered slot's half-white highlight ({@code POSITION_COLOR},
     * colour {@code 0x80FFFFFF}, state key {@code 0x364d31f191fb43aa}, bit 61 set) was drawn with
     * {@code VK_PRIMITIVE_TOPOLOGY_LINE_LIST}, so the quad reached the image as three one-pixel lines - its top edge,
     * its bottom edge and its diagonal - and the slot looked unhighlighted. Poisoning the same quad's vertices to opaque
     * magenta made exactly those three lines visible, which is how the pipeline was identified.
     * <p>
     * Masking the bit costs one collision between two states that differ only in it, which a 64-bit hash already permits;
     * leaving it set costs a silently misdrawn batch whenever it happens.
     */
    static long facet$stateKey(int formatId, int[] state) {
        long key = formatId;
        for (int value : state) {
            key = (key * 31) + value;
        }
        return key & ~Lane2ImmediateRecorder.TOPOLOGY_KEY_BITS;
    }

    /**
     * Stops the pipeline prewarm pair and drops it, at the head of the pipeline release: its
     * background compiler creates pipelines into the caches the release empties, against the
     * render pass the release gives up. The generation bump is what stale creation actions
     * (registered for the world that is ending) check before they run. Only a compile already
     * in flight is waited for - keys still queued after {@code close()} will never run.
     */
    void facet$closePipelinePrewarm() {
        PipelinePrewarm prewarm = this.host.pipelinePrewarm;
        this.host.pipelinePrewarm = null;
        this.host.pipelinePrewarmCompiler = null;
        this.host.pipelinePrewarmWarmed = false;
        this.host.pipelinePrewarmGeneration++;
        if (prewarm == null) {
            return;
        }
        prewarm.close();
        try {
            if (!prewarm.awaitCompilesIdle(5000L)) {
                this.host.reports.record("pipeline prewarm did not go idle within 5 s at pipeline release;"
                        + " a compile may still be in flight against the released pass");
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    /**
     * Issues the viewport and scissor of a {@link #facet$viewportScissorRect} result, each only when it
     * differs from what the pass trackers say is set (the OPT-10 dedup: identical state is a no-op command
     * and is skipped, which is not the BH-13 early-return bug - that bug kept a <em>different</em> rectangle;
     * this skips only a <em>same</em> one). Marks the pass rectangle as narrowed, so the window tail restores
     * the target's own rectangle after the flush.
     */
    void facet$issueViewportScissor(int[] rect) {
        int x0 = rect[0];
        int y = rect[1];
        int width = rect[2];
        int height = rect[3];
        int scissorX = rect[4];
        int scissorY = rect[5];
        int scissorWidth = rect[6];
        int scissorHeight = rect[7];
        if (this.host.facet$currentTargetFlipped()) {
            // P21: the rectangle is GL order (facet$viewportScissorRect) and the borrowed image
            // is display order: the issued viewport flips to a negative height at the converted
            // origin, and the scissor converts to display rows. The trackers below hold the
            // issued values, so a flipped rectangle never dedups against its owned twin.
            int frameHeight = this.host.passAreaHeight;
            y = PresentFlip.flipY(frameHeight, y, height);
            height = -height;
            scissorY = PresentFlip.flipY(frameHeight, scissorY, scissorHeight);
        }
        if (x0 != this.host.passVpX || y != this.host.passVpY || width != this.host.passVpW || height != this.host.passVpH) {
            org.lwjgl.vulkan.VkViewport.Buffer vkViewport = this.groupViewportScratch;
            if (vkViewport == null) {
                vkViewport = org.lwjgl.vulkan.VkViewport.calloc(1);
                this.groupViewportScratch = vkViewport;
            }
            vkViewport.get(0).x((float) x0).y((float) y)
                    .width((float) width).height((float) height)
                    .minDepth(0.0f).maxDepth(1.0f);
            vkCmdSetViewport(this.host.frame.commandBuffer, 0, vkViewport);
            this.host.passVpX = x0;
            this.host.passVpY = y;
            this.host.passVpW = width;
            this.host.passVpH = height;
            this.host.immediateStatistics.noteGroupViewportSets();
        } else {
            this.host.immediateStatistics.noteStateSkipsViewport();
        }
        if (scissorX != this.host.passScX || scissorY != this.host.passScY
                || scissorWidth != this.host.passScW || scissorHeight != this.host.passScH) {
            org.lwjgl.vulkan.VkRect2D.Buffer scissor = this.groupScissorScratch;
            if (scissor == null) {
                scissor = org.lwjgl.vulkan.VkRect2D.calloc(1);
                this.groupScissorScratch = scissor;
            }
            scissor.get(0).offset().set(scissorX, scissorY);
            scissor.get(0).extent().set(scissorWidth, scissorHeight);
            vkCmdSetScissor(this.host.frame.commandBuffer, 0, scissor);
            this.host.passScX = scissorX;
            this.host.passScY = scissorY;
            this.host.passScW = scissorWidth;
            this.host.passScH = scissorHeight;
        } else {
            this.host.immediateStatistics.noteStateSkipsScissor();
        }
        this.host.groupViewportNarrowed = true;
    }

    void facet$setGroupViewport(MemoryStack stack, ImmediateGroup group, int areaWidth, int areaHeight) {
        int[] viewport = group.viewportValues;
        if (viewport == null || viewport.length < 4) {
            return;
        }
        // BH-13: the viewport is dynamic command state, so it is set for *every* group - and this is exactly where
        // the old code went wrong twice. It returned early when the group's rectangle was the full target, on the
        // assumption that "the pass already set exactly this rectangle": true at the pass's first group, false after
        // any narrower group has run, which left the narrow rectangle in place for everything that followed. It also
        // returned without setting anything when the rectangle was entirely off the drawable, so that group inherited
        // whichever rectangle the previous one had set instead of drawing nothing. The rules Vulkan actually needs:
        // a full rectangle is re-issued (it is one command), and an empty intersection becomes a zero-extent viewport,
        // which is legal and rasterizes nothing.
        int[] clip = group.scissorBox;
        boolean clipEnabled = group.scissorEnabled;
        if (!Lane2ImmediateRecorder.GROUP_SCISSOR) {
            // The measurement control: the pre-fix shape read the live record here, so a group that spanned a
            // rectangle change was clipped by whatever the game had set by the time the group was flushed.
            clip = this.host.rasterState.scissorBox();
            clipEnabled = clip != null && this.host.rasterState.scissorTest();
        }
        int[] rect = Lane2ImmediateRecorder.facet$viewportScissorRect(viewport, clip, clipEnabled, areaWidth, areaHeight);
        int x0 = rect[0];
        int y = rect[1];
        int width = rect[2];
        int height = rect[3];
        int scissorX = rect[4];
        int scissorY = rect[5];
        int scissorWidth = rect[6];
        int scissorHeight = rect[7];
        boolean empty = width <= 0 || height <= 0;
        if (empty) {
            // Nothing of the rectangle is on the drawable; GL would draw nothing either. Counted so an entirely
            // off-target viewport is visible rather than silently empty.
            this.host.immediateOffTargetViewports++;
        }
        // BH-09: the game's own clip rectangle. Celeritas' UI calls GL11.glScissor directly (VintageDrawContext),
        // which the stub now records instead of dropping, and this is the one place a group's rectangle becomes the
        // Vulkan scissor - so the clip is applied here as the intersection of the target rectangle and the game's box.
        // An empty intersection becomes a zero extent, which is what clips everything. The scissor is command state,
        // not pipeline state: it belongs in this rectangle and deliberately not in the group key. The intersection
        // itself is facet$viewportScissorRect's, shared with the deferred model-run flush so both draw paths
        // arrive at the same rectangle for the same group state.
        if (clip != null && clipEnabled) {
            // The group carried a clip of its own: counted separately from the intersection, so a run says
            // whether the rectangle reached the group at all before it says how the intersection came out.
            this.host.immediateStatistics.noteScissorCapturedGroups();
            this.host.immediateScissoredGroups++;
            if (this.host.immediateScissoredGroups <= 4) {
                // The four numbers on both sides of the conversion, because the first version of the controlled clip
                // probe produced groups whose clip was applied and whose quads were invisible: the box, the group's
                // rectangle and the intersection have to be readable together to tell a wrong conversion from a wrong
                // rectangle. Bounded to four lines like FACET_GROUP_VIEWPORT next door.
                System.out.println("[Facet] FACET_GROUP_SCISSOR glBox=" + clip[0] + "," + clip[1] + " "
                        + clip[2] + "x" + clip[3] + " groupRect=" + x0 + "," + y + " "
                        + width + "x" + height + " applied=" + scissorX + "," + scissorY + " "
                        + scissorWidth + "x" + scissorHeight + " target=" + this.host.targetWidth + "x"
                        + this.host.targetHeight
                        // Which group carried it: the first version of this line named the rectangles and not the
                        // batches, so "the clip is right and the quad is gone" could not be told from "the clip is
                        // right and the batch it clipped was a different one".
                        + " fmt=" + group.formatId + " batches=" + group.batches + " texture=" + group.texture);
            }
        }
        facet$issueViewportScissor(rect);
        this.host.immediateNarrowViewports++;
        // The bounded four lines the first three narrow groups get never reach the group that matters on the main menu:
        // its panorama renders into a 256x256 window and the composite quad that stretches that texture over the frame
        // is drawn after several hundred other groups, so the line that would say whether the rectangle came back to
        // the full target was never printed (round 218: the panorama covers 1486x934 of a 1920x1080 frame). So the
        // *transition* back to the full target is printed too, bounded, as is every 256th narrow group.
        boolean restoredToFull = width == areaWidth && height == areaHeight;
        if (this.host.immediateNarrowViewports <= 3
                || (restoredToFull && this.host.immediateNarrowViewportLogs < 8)
                || (PeriodicLog.enabled() && this.host.immediateNarrowViewports % 256 == 0)) {
            if (restoredToFull) {
                this.host.immediateNarrowViewportLogs++;
            }
            System.out.println("[Facet] FACET_GROUP_VIEWPORT gl=" + viewport[0] + "," + viewport[1] + " "
                    + viewport[2] + "x" + viewport[3] + " clipped=" + x0 + "," + y + " " + width + "x" + height
                    + " target=" + this.host.targetWidth + "x" + this.host.targetHeight
                    + " area=" + areaWidth + "x" + areaHeight
                    + " narrowCount=" + this.host.immediateNarrowViewports
                    + " full=" + restoredToFull);
        }
        this.host.facet$reportDrawnCommandState(group, viewport, scissorX, scissorY, scissorWidth, scissorHeight,
                clip, clipEnabled, empty);
    }
}
