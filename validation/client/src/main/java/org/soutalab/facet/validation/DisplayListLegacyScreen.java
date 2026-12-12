package org.soutalab.facet.validation;

import net.minecraft.client.gui.GuiScreen;
import net.minecraft.client.renderer.GLAllocation;

import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL15;

/**
 * A screen that compiles {@code glBegin}/{@code glEnd} geometry into a display list and draws it with {@code glCallList},
 * which is the shape GregTech's tool overlays are drawn in.
 *
 * <p>Why this exists. The renderer used to refuse a {@code glBegin} run that arrived inside a {@code glNewList} compile
 * ("reason=a display list is being compiled"), so the list was stored empty and every {@code glCallList} of it drew
 * nothing. That is not a hypothetical path in this pack: {@code gregtech/common/ToolEventHandlers.drawRotationMarker}
 * compiles its rotation marker exactly this way - read from the class file, {@code glNewList(4864=GL_COMPILE)},
 * {@code glBegin(GL_LINE_LOOP)}, 121 {@code glVertex3d}, {@code glEnd}, {@code glEndList} - and calls
 * {@code glCallList} every frame while a wrench is held. The reported symptom is "some custom rendering is invisible";
 * this scene makes that one code path measurable without a wrench, a block or a player.
 *
 * <p>What the picture has to show, and why each part is drawn the way it is:
 * <ul>
 *   <li><b>The geometry appears at all.</b> Two lists are compiled on the first frame: a filled {@code GL_QUADS} square
 *       (robust ink to count) and a {@code GL_LINE_LOOP} triangle, the primitive GregTech uses (the renderer's line
 *       pipeline is a separate path, so a square alone would not answer it).</li>
 *   <li><b>It is drawn where {@code glCallList} puts it, not where it was compiled.</b> Both lists are compiled at the
 *       origin with no transform, and each frame draws them under a {@code glPushMatrix}/{@code glTranslatef}. A renderer
 *       that drew the run at compile time would put the geometry at the screen's top-left corner regardless of the
 *       translation, and one that baked the matrix in would not move it between frames.</li>
 *   <li><b>It moves between two positions on consecutive frames.</b> The square alternates between an upper and a lower
 *       slot, so two consecutive dumps have to disagree; a stale copy of the previous frame's list draw would show both
 *       slots carrying ink.</li>
 *   <li><b>An attribute the list never set comes from the caller, not from the compile.</b> This is the half the
 *       first version of this scene got wrong and made a fixture out of: a display list compiles the
 *       <em>commands</em>, so a {@code glVertex} written inside it takes the colour current at {@code glCallList}
 *       unless the list carries a {@code glColor} of its own. Two lists are drawn in opposite slots every frame, both
 *       under {@code glColor4f(red)}: the <b>outer</b> list was compiled after a green was set <em>outside</em> it, so
 *       GL draws it <b>red</b>, and the <b>inner</b> list sets green <em>inside</em> the compile, so GL draws it
 *       <b>green</b>. A renderer that bakes the compile-time colour puts green in both slots, which the checker counts
 *       as a failure and names. (That is what Facet did until now; the previous scene asserted the baked answer as
 *       if it were GL's, and its "0 red pixels" reading was the defect, not the control.)</li>
 *   <li><b>A same-frame control tells a list failure from an immediate-path failure.</b> A third quad is drawn directly
 *       with {@code glBegin}/{@code glEnd}, in yellow, under the same matrix and the same untextured state. If the
 *       yellow quad is in the picture and the compiled square is not, the list replay is at fault rather than the
 *       immediate path, the transform or the colour pipeline - and both are in one frame, so no cross-run comparison is
 *       needed to say so.</li>
 *   <li><b>The vertex layout comes from the state at {@code glCallList}, not from the compile.</b> Arm A is compiled
 *       with {@code GL_TEXTURE_2D} enabled and called with it disabled, so GL draws the stored <b>white</b> colour and
 *       samples nothing; arm B is compiled untextured and called textured, so GL samples the caller's <b>magenta</b>
 *       texture at the caller's coordinate. Both are called with that magenta bound, which makes the compile-time
 *       layout's answer the <em>other</em> arm's colour - the two count as each other's failure mode - and a small
 *       directly-drawn textured quad in the same state is the control that the texture and sampler work at all.</li>
 *   <li><b>A {@code glBufferData} recorded in a list runs at {@code glCallList}, not at the compile.</b> Arm H's
 *       list binds a buffer, records a {@code glBufferData} carrying a full quad's positions, and draws it through
 *       the vertex array. Every frame, before the call, the same buffer is overwritten outside any list with a
 *       degenerate payload (four copies of the origin, so it draws nothing). GL stores the recorded upload and runs
 *       it at the call, so the green quad appears; a renderer that executes {@code glBufferData} at compile time
 *       (the current shape: the upload goes straight to the live store and no command is recorded) leaves the
 *       degenerate payload in force and the quad leaves no ink. That is C-03 item 4: whether a payload recorded
 *       inside {@code GL_COMPILE} is carried by the replay.</li>
 *   <li><b>A compile does not change the caller's colour.</b> Arm C sets blue outside a {@code GL_COMPILE} compile,
 *       records red inside it, and then draws a quad with no colour call of its own: GL stores the recorded red and runs
 *       it at {@code glCallList}, so the quad is <b>blue</b>. A renderer whose colour mirror follows the recorded command
 *       draws it <b>red</b>, and the same frame reports the colour GL says is current right after the
 *       {@code glEndList} - the state answer and the picture answer to the same question, in one frame.</li>
 * </ul>
 *
 * <p>Two things about this scene were measured on earlier runs of it and are built in deliberately. <b>The quads are
 * wound the way vanilla's {@code Gui.drawRect} winds them.</b> The first version wound the other way, and the picture
 * showed the line loop with no square at all (leg {@code r26b}: 340 cyan pixels in the loop's band, 0 in either slot and
 * 0 in the direct control) - a back face under the overlay's y-down ortho, culled by GL, which is correct behaviour and
 * was the scene's mistake. <b>Texture is disabled around the geometry.</b> A list compiled with {@code GL_TEXTURE_2D}
 * enabled packs the runs as {@code POSITION_TEX_COLOR}; with no {@code glTexCoord} of its own the run then carries
 * whatever coordinate was current and samples whatever texture the GUI last bound, so "did the list replay" would be
 * entangled with which texel that is. Untextured, the vertex colour is the picture and the probe asks only its own
 * question.
 *
 * <p>Fixture-only: nothing here is part of the renderer. It is opened by
 * {@code -Dfacet.validation.screen=displaylist} and requests its own presented dumps through
 * {@link #setDumpRequester(DumpRequester)}, so the frames it draws are the frames saved.
 */
public final class DisplayListLegacyScreen extends GuiScreen {

    /** A callback into the fixture's presented-image dump request. */
    public interface DumpRequester {
        void requestPresentedDump(String stage);
    }

    /**
     * Which draw count the first dump is requested at: past the screen's first frames, and far enough from the end of
     * the leg that the second one is presented before the run stops.
     * <p>
     * The request lands on the presented frame two presents later, so at 40 the pair needed presented frames 42 and 43 -
     * which is where this scene's legs were ending (measured on leg r29a: the second stage's report line was serialized
     * before its completion, and the frame after it was the last one of the run). At 8 the pair is comfortably inside
     * even a run that draws forty frames, and the two frames are still consecutive, so the slot swap they measure is
     * unchanged.
     */
    private static final int FIRST_DUMP_FRAME = 8;
    /** Two alternating positions need at least two consecutive frames to cover both. */
    private static final int DUMP_FRAMES = 2;
    /** The compiled square's half extent, in GUI units, and the line loop's radius. */
    private static final int SQUARE_HALF = 30;
    private static final int TRIANGLE_RADIUS = 24;
    /**
     * The two layout arms' half extent, in GUI units.
     * <p>
     * Smaller than the squares because they sit between the direct control and the line loop: the four existing
     * elements already use the middle band, and a new arm that overlapped one would make the ink counts ambiguous.
     */
    private static final int ARM_HALF = 10;
    /** The magenta texture's edge: a power of two, so no mipmap or extent rule is being tested by accident. */
    private static final int TEXTURE_SIZE = 16;
    /** The green set outside the outer list, which GL ignores in favour of the call-time colour. */
    private static final float OUTSIDE_RED = 0.0f;
    private static final float OUTSIDE_GREEN = 1.0f;
    private static final float OUTSIDE_BLUE = 0.0f;
    /** The green the inner list sets itself, which the replay has to reproduce. */
    private static final float INSIDE_RED = 0.0f;
    private static final float INSIDE_GREEN = 1.0f;
    private static final float INSIDE_BLUE = 0.0f;
    /** The colour both lists are called under. GL draws the outer list in it and the inner list is unaffected. */
    private static final float CALL_RED = 1.0f;
    private static final float CALL_GREEN = 0.0f;
    private static final float CALL_BLUE = 0.0f;
    /** The line loop's colour, set inside its own list so the cyan survives the red call. */
    private static final float LOOP_RED = 0.0f;
    private static final float LOOP_GREEN = 1.0f;
    private static final float LOOP_BLUE = 1.0f;
    /**
     * Arm C's caller colour: blue, which no other element in the frame uses.
     * <p>
     * The arm answers the rule from the other side of the arms A and B: a {@code glColor} recorded inside a
     * {@code GL_COMPILE} list is <em>stored</em>, not executed, so after {@code glEndList} the colour in force is still
     * this one. The list's own red is the failure colour, and it is exactly what a capture that lets the hook write its
     * mirror straight through leaves behind.
     */
    private static final float COMPILE_OUTSIDE_RED = 0.0f;
    private static final float COMPILE_OUTSIDE_GREEN = 0.0f;
    private static final float COMPILE_OUTSIDE_BLUE = 1.0f;
    /** The colour arm C's list records, which must not escape the compile. */
    private static final float COMPILE_INSIDE_RED = 1.0f;
    private static final float COMPILE_INSIDE_GREEN = 0.0f;
    private static final float COMPILE_INSIDE_BLUE = 0.0f;

    /**
     * Arms D and E: what {@code glPopAttrib} puts back, and what it deliberately leaves alone.
     *
     * <p>GL's attribute stack is mask-selective. {@code GL_COLOR_BUFFER_BIT} saves the colour write mask, the blend
     * factors and the alpha test; {@code GL_ENABLE_BIT} saves only capabilities. So a {@code glColorMask} written inside
     * a push survives a pop that did not select the colour group, and the picture has to show that: arm D pushes a mask
     * that includes the group and its green quad appears after the pop, arm E pushes {@code GL_ENABLE_BIT} only and its
     * green quad must not appear. A renderer that restores everything it tracks (what this project did before the
     * attribute stack carried groups) draws both quads and the checker names it.
     *
     * <p>The mask deliberately contains nothing that changes the picture by itself: the scissor test stays disabled, the
     * pushed block draws nothing, and the depth/cull/polygon writes are unobservable in this scene. The colour mask is
     * the one variable the dump can count.
     * <p>{@code GL_VIEWPORT_BIT} is in the mask for the reason the group was added: three of the pack's own mods push
     * {@code 0xFFFFF} or {@code 0x40B71}, change the viewport inside the block and let the pop undo it. The arm sets a
     * rectangle no other element of this scene uses and reads it back with {@code glGetIntegerv(GL_VIEWPORT)}, so a pop
     * that restores every modelled field but not this one is a named value in the report rather than a guess. The second
     * arm sets a different one under {@code GL_ENABLE_BIT} only, which must survive the pop - that is GL's rule, and the
     * pair is what separates "the group is restored" from "every pop restores everything".
     */
    private static final int ATTRIB_PUSH_MASK = GL11.GL_ENABLE_BIT | GL11.GL_COLOR_BUFFER_BIT
            | GL11.GL_DEPTH_BUFFER_BIT | GL11.GL_POLYGON_BIT | GL11.GL_SCISSOR_BIT | GL11.GL_VIEWPORT_BIT
            | GL11.GL_LIGHTING_BIT;
    /**
     * The light the masked arm sets and the pop has to undo, in a direction and colour no element of this scene uses.
     *
     * <p>{@code GL_LIGHTING_BIT} is in the mask because the calibrated world scene measured 1038 pushes of that one
     * group and zero restores - GregTech's {@code RenderUtil.useLightMap} pushes it around every item it draws and calls
     * vanilla's {@code enableStandardItemLighting} inside the block. The arm writes all three terms the renderer's
     * payload carries (light 0's position and diffuse, the light-model ambient) and reads them back through
     * {@code glGetLightfv}/{@code glGetFloatv}, the queries a mod's own save/restore code uses.
     */
    private static final float ATTRIB_LIGHT_X = 0.37f;
    private static final float ATTRIB_LIGHT_Y = 0.11f;
    private static final float ATTRIB_LIGHT_Z = -0.92f;
    private static final float ATTRIB_LIGHT_R = 0.25f;
    private static final float ATTRIB_LIGHT_G = 0.5f;
    private static final float ATTRIB_LIGHT_B = 0.75f;
    private static final float ATTRIB_AMBIENT_R = 0.33f;
    private static final float ATTRIB_AMBIENT_G = 0.22f;
    private static final float ATTRIB_AMBIENT_B = 0.11f;
    /** The rectangle the masked arm sets and the pop must undo; deliberately not 0,0,0,0 and not the window's. */
    private static final int ATTRIB_VIEWPORT_MASKED_X = 11;
    private static final int ATTRIB_VIEWPORT_MASKED_Y = 13;
    private static final int ATTRIB_VIEWPORT_MASKED_W = 17;
    private static final int ATTRIB_VIEWPORT_MASKED_H = 19;
    /** The rectangle the unmasked arm sets, which a pop that selected only GL_ENABLE_BIT must leave in force. */
    private static final int ATTRIB_VIEWPORT_UNMASKED_X = 23;
    private static final int ATTRIB_VIEWPORT_UNMASKED_Y = 29;
    private static final int ATTRIB_VIEWPORT_UNMASKED_W = 31;
    private static final int ATTRIB_VIEWPORT_UNMASKED_H = 37;
    /** The colour both arms draw after their pop: green, which no other element of this scene uses there. */
    private static final float ATTRIB_RED = 0.0f;
    private static final float ATTRIB_GREEN = 1.0f;
    private static final float ATTRIB_BLUE = 0.0f;

    private DumpRequester dumps;
    private int frames;
    private int requested;
    private int laidOutWidth = -1;
    private int laidOutHeight = -1;

    /** The three display lists, 0 until the first frame compiles them. */
    private int outerList;
    private int innerList;
    private int triangleList;
    /** A list compiled with {@code GL_TEXTURE_2D} enabled, replayed with it disabled. */
    private int texturedList;
    /** A list compiled with {@code GL_TEXTURE_2D} disabled, replayed with it enabled. */
    private int plainList;
    /** The 1x1-equivalent magenta texture the layout arms sample, so the wrong layout is a measurable colour. */
    private int magentaTexture;
    /**
     * The list arm C recompiles every frame: a {@code GL_COMPILE} list whose only interesting command is a colour.
     * <p>
     * Recompiled per frame rather than once because the state it has to leave behind is the state <em>immediately
     * after</em> its own {@code glEndList}: the rest of the GUI sets colours of its own before the frame is dumped, so a
     * single compile on the first frame would have its evidence overwritten by the time the picture is taken. Four
     * vertices, once a frame, is the whole cost.
     */
    private int compileColourList;
    /** The colour GL reported as current right after arm C's {@code glEndList}. */
    private final float[] afterCompileColour = new float[4];
    /** How many frames arm C was drawn in, and how many of them left the compile-time colour current. */
    private int compileColourFrames;
    private int compileColourLeaks;
    private java.nio.FloatBuffer currentColour;
    /** The state read back around the attribute arms, for the report line (and the checker). */
    private String attribBefore = "none";
    /** The caller's own viewport rectangle, read before the arms change it and put back by hand after them. */
    private int[] attribCallerViewport;
    private String attribViewportCaller = "none";
    private String attribInside = "none";
    private String attribAfter = "none";
    private String attribOutsideAfter = "none";
    private int attribFrames;
    /**
     * Arms F and G: which of the two faces {@code glCullFace(GL_FRONT)} culls, measured as pixels.
     * <p>
     * The state model carried the cull <em>enable</em> but every pipeline baked GL's default pair, so a mod that asked
     * for {@code GL_FRONT} was culled the wrong way round: the mirror agreed with it and nothing read the face. The two
     * arms draw the same green quad in the two windings under {@code GL_FRONT}, in one frame and one draw state apart
     * from the winding itself, so the picture separates "the face is ignored" (both quads, or neither) from either
     * fixed answer.
     */
    private int cullArmFrames;
    /** The cull mode {@code glGetIntegerv(GL_CULL_FACE_MODE)} answered inside the arms; GL_FRONT is the expectation. */
    private int cullArmFace = -1;
    /** How many frames answered a face other than GL_FRONT after the arm set it. */
    private int cullArmMismatches;
    private java.nio.IntBuffer cullInts;
    private java.nio.IntBuffer attribInts;
    private java.nio.FloatBuffer attribFloats;
    private java.nio.ByteBuffer attribBooleans;
    /** The three float arrays the lighting arm writes: light 0's position and diffuse, and the light-model ambient. */
    private java.nio.FloatBuffer attribLightPosition;
    private java.nio.FloatBuffer attribLightDiffuse;
    private java.nio.FloatBuffer attribLightAmbient;
    /**
     * A texture whose only job is the filter readback, and the value {@code glGetTexParameteriv} answered for it.
     * <p>
     * The tex-parameter route lived behind a descriptor test that never matched a real native (see the transformer's
     * comment), so the query fell through to the zero-writer: a mod that saved a filter read {@code 0} and restored a
     * filter GL never had. The scene sets a filter that is neither GL's initial value ({@code GL_NEAREST_MIPMAP_LINEAR})
     * nor zero ({@code GL_LINEAR}), so both a dead route and a missing record are distinguishable from an answer. It is
     * a second texture on purpose: the layout arms sample {@code magentaTexture}, whose filtering a probe must not
     * change.
     */
    /**
     * Arm H: the list that records a {@code glBufferData}, the buffer it uploads into, and how many frames drew it.
     * <p>
     * The buffer is created outside the list (a {@code glGenBuffers} is an object creation, not the recorded command
     * under test) and the list records the bind, the upload, the vertex pointer and the draw. The per-frame overwrite
     * outside the list is what makes the two answers separable in one picture: the recorded payload is a full quad,
     * the overwriting one is degenerate, and only the payload in force at the draw can appear.
     */
    private int bufferDataList;
    private int bufferDataBuffer;
    private int bufferDataFrames;
    private java.nio.FloatBuffer bufferPayload;
    private int filterProbeTexture;
    private int textureFilter = -1;
    /** How many {@code glGetBooleanv} answers disagreed with the {@code glGetFloatv} answer for the same state. */
    private int booleanQueryMismatches;
    /** How many times each list was compiled, so a scene that silently recompiled is visible. */
    private int compiles;
    private final StringBuilder dumpStages = new StringBuilder();

    public void setDumpRequester(DumpRequester requester) {
        this.dumps = requester;
    }

    /** {@return the draw count so far}, so the report can say the screen was painted rather than opened. */
    public int framesDrawn() {
        return this.frames;
    }

    public int compiles() {
        return this.compiles;
    }

    /**
     * {@return the resolved layout in GUI units}, as
     * {@code gui=WxH square=H slots=A,B triangle=(x,y,r) direct=(x,y,h) even/odd=(outer slot,inner slot)}.
     * <p>
     * Reported rather than assumed: the checker turns these into picture pixels with the picture's own scale, and fails
     * when the ink it finds is not at these coordinates. An unreported constant is how a gate and the picture drift
     * apart without anyone noticing. {@code even} and {@code odd} name which slot each list is drawn in on a frame of
     * that parity, so the checker never has to guess which square it is looking at.
     */
    public String describeLayout() {
        int[] panel = facet$panel();
        return "gui=" + this.width + "x" + this.height
                + " panel=" + panel[0] + "," + panel[1] + "," + panel[2] + "," + panel[3]
                + " square=" + SQUARE_HALF
                + " slots=" + facet$slotA(panel) + "," + facet$slotB(panel)
                + " triangle=" + facet$triangleX(panel) + "," + (panel[1] + panel[3]) / 2 + ","
                + TRIANGLE_RADIUS
                + " direct=" + facet$directX(panel) + "," + (panel[1] + panel[3]) / 2 + "," + DIRECT_HALF
                + " even=" + facet$slotA(panel) + "," + facet$slotB(panel)
                + " odd=" + facet$slotB(panel) + "," + facet$slotA(panel)
                + " armA=" + facet$armAX(panel) + "," + (panel[1] + panel[3]) / 2 + "," + ARM_HALF
                + " armB=" + facet$armBX(panel) + "," + (panel[1] + panel[3]) / 2 + "," + ARM_HALF
                + " texControl=" + facet$centreX(panel) + "," + facet$textureControlY(panel) + "," + ARM_HALF
                + " armC=" + facet$armCX(panel) + "," + facet$armCY(panel) + "," + ARM_HALF
                + " armCOutside=" + (int) (COMPILE_OUTSIDE_RED * 255) + "," + (int) (COMPILE_OUTSIDE_GREEN * 255)
                + "," + (int) (COMPILE_OUTSIDE_BLUE * 255)
                + " armCInside=" + (int) (COMPILE_INSIDE_RED * 255) + "," + (int) (COMPILE_INSIDE_GREEN * 255)
                + "," + (int) (COMPILE_INSIDE_BLUE * 255)
                + " colourAfterCompile=" + Math.round(this.afterCompileColour[0] * 255.0f) + ","
                + Math.round(this.afterCompileColour[1] * 255.0f) + ","
                + Math.round(this.afterCompileColour[2] * 255.0f)
                + " compileColourLeaks=" + this.compileColourLeaks
                + " compileColourFrames=" + this.compileColourFrames
                + " attribMask=0x" + Integer.toHexString(ATTRIB_PUSH_MASK)
                + " attribViewportCaller=" + this.attribViewportCaller
                + " attribViewportMasked=" + ATTRIB_VIEWPORT_MASKED_X + "," + ATTRIB_VIEWPORT_MASKED_Y + ","
                + ATTRIB_VIEWPORT_MASKED_W + "," + ATTRIB_VIEWPORT_MASKED_H
                + " attribViewportUnmasked=" + ATTRIB_VIEWPORT_UNMASKED_X + "," + ATTRIB_VIEWPORT_UNMASKED_Y + ","
                + ATTRIB_VIEWPORT_UNMASKED_W + "," + ATTRIB_VIEWPORT_UNMASKED_H
                + " armD=" + facet$armDX(panel) + "," + facet$armCY(panel) + "," + ARM_HALF
                + " armE=" + facet$armEX(panel) + "," + facet$armCY(panel) + "," + ARM_HALF
                + " armF=" + facet$armFX(panel) + "," + facet$armFY(panel) + "," + ARM_HALF
                + " armG=" + facet$armGX(panel) + "," + facet$armFY(panel) + "," + ARM_HALF
                + " armH=" + facet$armHX(panel) + "," + facet$armHY(panel) + "," + ARM_HALF
                + " bufferDataColour=" + (int) (ATTRIB_RED * 255) + "," + (int) (ATTRIB_GREEN * 255) + ","
                + (int) (ATTRIB_BLUE * 255)
                + " bufferDataFrames=" + this.bufferDataFrames
                + " cullArms=" + this.cullArmFrames
                + " cullArmFace=" + this.cullArmFace
                + " cullArmMismatches=" + this.cullArmMismatches
                + " attribColour=" + (int) (ATTRIB_RED * 255) + "," + (int) (ATTRIB_GREEN * 255) + ","
                + (int) (ATTRIB_BLUE * 255)
                + " attribBefore=" + this.attribBefore
                + " attribInside=" + this.attribInside
                + " attribAfter=" + this.attribAfter
                + " attribOutsideAfter=" + this.attribOutsideAfter
                + " attribFrames=" + this.attribFrames
                + " booleanQueryMismatches=" + this.booleanQueryMismatches
                + " textureFilter=" + this.textureFilter
                + " textureFilterExpected=" + GL11.GL_LINEAR
                + " callColour=" + (int) (CALL_RED * 255) + "," + (int) (CALL_GREEN * 255) + ","
                + (int) (CALL_BLUE * 255)
                + " insideColour=" + (int) (INSIDE_RED * 255) + "," + (int) (INSIDE_GREEN * 255) + ","
                + (int) (INSIDE_BLUE * 255)
                + " frames=" + this.frames + " compiles=" + this.compiles + " dumps=" + this.requested
                + " stages=" + this.dumpStages;
    }

    /** The screen's panel: the whole screen, so nothing outside the scene can be mistaken for its geometry. */
    private int[] facet$panel() {
        return new int[] {0, 0, Math.max(1, this.width), Math.max(1, this.height)};
    }

    /** The square's centre in the upper slot: a quarter of the way down, clear of the corner markers. */
    private static int facet$slotA(int[] panel) {
        return panel[1] + (panel[3] - panel[1]) / 4;
    }

    /** The square's centre in the lower slot: three quarters of the way down. */
    private static int facet$slotB(int[] panel) {
        return panel[1] + 3 * (panel[3] - panel[1]) / 4;
    }

    /** The display-list square's horizontal centre: the middle of the screen. */
    private static int facet$centreX(int[] panel) {
        return (panel[0] + panel[2]) / 2;
    }

    /** The direct-immediate control's horizontal centre: a fifth of the way across, away from the lists. */
    private static int facet$directX(int[] panel) {
        return panel[0] + (panel[2] - panel[0]) / 5;
    }

    /** The line loop's horizontal centre: four fifths of the way across, the other side of the square. */
    private static int facet$triangleX(int[] panel) {
        return panel[0] + 4 * (panel[2] - panel[0]) / 5;
    }

    /**
     * The layout arms' horizontal centres: either side of the middle, clear of both the direct control (a fifth of the
     * way across, half extent 20) and the line loop (four fifths, radius 24).
     */
    private static int facet$armAX(int[] panel) {
        return facet$centreX(panel) - 90;
    }

    private static int facet$armBX(int[] panel) {
        return facet$centreX(panel) + 90;
    }

    /** The direct textured control's vertical centre: below the squares' lower slot, above the panel marker. */
    private static int facet$textureControlY(int[] panel) {
        return panel[3] - 15;
    }

    /**
     * Arm C's centre: the direct control's column, on the bottom row.
     * <p>
     * Below the direct quad (which spans the middle of that column) and clear of the direct textured control (which
     * sits on the same row but at the panel's centre), so the arm's ink cannot be mistaken for either.
     */
    private static int facet$armCX(int[] panel) {
        return facet$directX(panel);
    }

    private static int facet$armCY(int[] panel) {
        return facet$textureControlY(panel);
    }

    /**
     * Arms D and E's horizontal centres: the bottom row, either side of the direct textured control.
     *
     * <p>Arm C already owns the direct control's column on that row and the texture control owns the centre, so the two
     * new arms take the free columns at 150 and 340 GUI units - between arm C (85) and the texture control (213), and
     * on the far side of it. The row is clear of slot B, which ends at three quarters of the height.
     */
    private static int facet$armDX(int[] panel) {
        return panel[0] + (panel[2] - panel[0]) / 3;
    }

    private static int facet$armEX(int[] panel) {
        return panel[0] + 4 * (panel[2] - panel[0]) / 5;
    }

    /**
     * Arms F and G: the row above the bottom one, at three and seven tenths across.
     *
     * <p>That row is free where they sit: the slot B square occupies the middle third horizontally, the direct textured
     * control the centre of the row above, and the two arms D and E the bottom row. Twenty GUI units above the bottom
     * row puts them clear of both.
     */
    private static int facet$armFX(int[] panel) {
        return panel[0] + 3 * (panel[2] - panel[0]) / 10;
    }

    private static int facet$armGX(int[] panel) {
        return panel[0] + 7 * (panel[2] - panel[0]) / 10;
    }

    private static int facet$armFY(int[] panel) {
        return facet$textureControlY(panel) - 24;
    }

    /**
     * Arm H's centre: the direct control's column, on the cull arms' row.
     * <p>
     * That column is free on that row: the direct quad sits in the middle of it, arm C owns its bottom, and arm F is
     * three tenths across - 43 GUI units away at the calibrated width, clear of both arms' extents and margins.
     */
    private static int facet$armHX(int[] panel) {
        return facet$directX(panel);
    }

    private static int facet$armHY(int[] panel) {
        return facet$armFY(panel);
    }

    /** The direct immediate quad's half extent, in GUI units. */
    private static final int DIRECT_HALF = 20;
    /** The direct immediate quad's colour: yellow, which neither the list square nor the line loop uses. */
    private static final float DIRECT_RED = 1.0f;
    private static final float DIRECT_GREEN = 1.0f;

    @Override
    public boolean doesGuiPauseGame() {
        return false;
    }

    /**
     * Compiles the three lists once, at the origin, and only one of them gets its colour from outside the compile.
     * <p>
     * <b>The outer list</b> is compiled after green is set outside it, so the list carries no colour command at all: GL
     * draws its vertices in the colour current at {@code glCallList}, which is red. <b>The inner list</b> sets green
     * inside its compile, so that command is replayed first and the square is green whatever the caller set. Both are
     * called under the same red, in opposite slots of the same frame, so one picture separates the two rules.
     * <p>
     * The line loop sets cyan inside its own list for the same reason: it is drawn after the red call, and a list with
     * no colour of its own would otherwise be red too.
     * <p>
     * The compile is under {@code GL_COMPILE} and not {@code GL_COMPILE_AND_EXECUTE}: the point of the scene is that the
     * geometry is <em>not</em> drawn here, so a renderer that drew it now would paint the squares at the screen's
     * origin in this frame and the checker would see them there.
     */
    private void facet$compileLists() {
        this.compiles++;
        GL11.glColor4f(OUTSIDE_RED, OUTSIDE_GREEN, OUTSIDE_BLUE, 1.0f);
        this.outerList = GLAllocation.generateDisplayLists(1);
        GL11.glNewList(this.outerList, GL11.GL_COMPILE);
        GL11.glBegin(GL11.GL_QUADS);
        // Wound the way vanilla's Gui.drawRect winds a quad, which is the winding a GUI face is front-facing under
        // the overlay's y-down ortho. The other order is back-facing and is culled - measured on leg r26b, where a quad
        // in that order left no ink while the line loop in the same frame drew (lines are not culled), and the mistake
        // was the scene's, not the renderer's: GL culling back faces is the correct behaviour.
        GL11.glVertex2i(-SQUARE_HALF, -SQUARE_HALF);
        GL11.glVertex2i(-SQUARE_HALF, SQUARE_HALF);
        GL11.glVertex2i(SQUARE_HALF, SQUARE_HALF);
        GL11.glVertex2i(SQUARE_HALF, -SQUARE_HALF);
        GL11.glEnd();
        GL11.glEndList();

        this.innerList = GLAllocation.generateDisplayLists(1);
        GL11.glNewList(this.innerList, GL11.GL_COMPILE);
        GL11.glColor4f(INSIDE_RED, INSIDE_GREEN, INSIDE_BLUE, 1.0f);
        GL11.glBegin(GL11.GL_QUADS);
        GL11.glVertex2i(-SQUARE_HALF, -SQUARE_HALF);
        GL11.glVertex2i(-SQUARE_HALF, SQUARE_HALF);
        GL11.glVertex2i(SQUARE_HALF, SQUARE_HALF);
        GL11.glVertex2i(SQUARE_HALF, -SQUARE_HALF);
        GL11.glEnd();
        GL11.glEndList();

        this.triangleList = GLAllocation.generateDisplayLists(1);
        GL11.glNewList(this.triangleList, GL11.GL_COMPILE);
        GL11.glColor4f(LOOP_RED, LOOP_GREEN, LOOP_BLUE, 1.0f);
        GL11.glBegin(GL11.GL_LINE_LOOP);
        for (int corner = 0; corner < 3; corner++) {
            double angle = Math.PI / 2.0 + corner * 2.0 * Math.PI / 3.0;
            GL11.glVertex2d(Math.cos(angle) * TRIANGLE_RADIUS, Math.sin(angle) * TRIANGLE_RADIUS);
        }
        GL11.glEnd();
        GL11.glEndList();

        // The layout arms' lists. Arm A is compiled with texturing on and records a coordinate; its colour is set
        // *outside* the compile, so the run carries colour-from-call like the outer square and the replay has to take
        // the call-time white. Arm B is compiled with texturing off and sets white inside the compile, so its colour is
        // the list's own; the only thing the call can change is the layout.
        GL11.glEnable(GL11.GL_TEXTURE_2D);
        GL11.glColor4f(1.0f, 1.0f, 1.0f, 1.0f);
        this.texturedList = GLAllocation.generateDisplayLists(1);
        GL11.glNewList(this.texturedList, GL11.GL_COMPILE);
        GL11.glTexCoord2f(0.0f, 0.0f);
        GL11.glBegin(GL11.GL_QUADS);
        GL11.glVertex2i(-ARM_HALF, -ARM_HALF);
        GL11.glVertex2i(-ARM_HALF, ARM_HALF);
        GL11.glVertex2i(ARM_HALF, ARM_HALF);
        GL11.glVertex2i(ARM_HALF, -ARM_HALF);
        GL11.glEnd();
        GL11.glEndList();

        GL11.glDisable(GL11.GL_TEXTURE_2D);
        this.plainList = GLAllocation.generateDisplayLists(1);
        GL11.glNewList(this.plainList, GL11.GL_COMPILE);
        GL11.glColor4f(1.0f, 1.0f, 1.0f, 1.0f);
        GL11.glBegin(GL11.GL_QUADS);
        GL11.glVertex2i(-ARM_HALF, -ARM_HALF);
        GL11.glVertex2i(-ARM_HALF, ARM_HALF);
        GL11.glVertex2i(ARM_HALF, ARM_HALF);
        GL11.glVertex2i(ARM_HALF, -ARM_HALF);
        GL11.glEnd();
        GL11.glEndList();
        facet$compileBufferDataList();
        // Back to the state drawScreen's own geometry is drawn with.
        GL11.glDisable(GL11.GL_TEXTURE_2D);
        System.out.println("[Facet] FACET_DISPLAYLIST_COMPILED outer=" + this.outerList + " inner="
                + this.innerList + " triangle=" + this.triangleList + " textured=" + this.texturedList + " plain="
                + this.plainList
                + " (GL_COMPILE: nothing is drawn here; the outer list's green was set outside it and is not part of"
                + " the list, the inner list's green is, and both layout lists are drawn under the opposite texturing"
                + " state from the one they were compiled with)");
    }

    /**
     * Compiles arm H's list: a {@code glBufferData} recorded inside {@code GL_COMPILE}, then a draw through it.
     * <p>
     * The recorded commands are the bind, the upload of the full quad's positions, the vertex-array enable and
     * pointer, and the draw - in that order, because GL replays a list in the order it was recorded, so the draw at
     * the call reads the payload the same call's upload put there. The colour is set inside the list (green, like the
     * inner square) so the caller's colour cannot be mistaken for the payload's presence.
     */
    private void facet$compileBufferDataList() {
        if (this.bufferDataBuffer == 0) {
            this.bufferDataBuffer = GL15.glGenBuffers();
        }
        this.bufferDataList = GLAllocation.generateDisplayLists(1);
        GL11.glNewList(this.bufferDataList, GL11.GL_COMPILE);
        GL11.glColor4f(ATTRIB_RED, ATTRIB_GREEN, ATTRIB_BLUE, 1.0f);
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, this.bufferDataBuffer);
        GL15.glBufferData(GL15.GL_ARRAY_BUFFER, facet$payload(true), GL15.GL_STATIC_DRAW);
        GL11.glEnableClientState(GL11.GL_VERTEX_ARRAY);
        GL11.glVertexPointer(2, GL11.GL_FLOAT, 0, 0L);
        GL11.glDrawArrays(GL11.GL_QUADS, 0, 4);
        GL11.glDisableClientState(GL11.GL_VERTEX_ARRAY);
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, 0);
        GL11.glEndList();
    }

    /** {@return one payload for arm H's buffer: the full quad's positions, or four origins when {@code full} is false}. */
    private java.nio.FloatBuffer facet$payload(boolean full) {
        if (this.bufferPayload == null) {
            this.bufferPayload = GLAllocation.createDirectFloatBuffer(8);
        }
        this.bufferPayload.clear();
        if (full) {
            this.bufferPayload.put(-ARM_HALF).put(-ARM_HALF);
            this.bufferPayload.put(-ARM_HALF).put(ARM_HALF);
            this.bufferPayload.put(ARM_HALF).put(ARM_HALF);
            this.bufferPayload.put(ARM_HALF).put(-ARM_HALF);
        } else {
            for (int vertex = 0; vertex < 8; vertex++) {
                this.bufferPayload.put(0.0f);
            }
        }
        this.bufferPayload.flip();
        return this.bufferPayload;
    }

    /**
     * Arm H: overwrites the buffer with the degenerate payload, then calls the list that recorded the real one.
     * <p>
     * The overwrite is outside any list and runs every frame, immediately before the call, so a compile-time
     * execution of the recorded upload cannot survive into the picture: whatever the draw shows is the payload in
     * force at {@code glCallList}. GL replays the recorded {@code glBufferData} first, so the full quad is drawn;
     * a renderer that executed the upload at compile time and recorded nothing draws the degenerate payload - four
     * copies of the origin, no area, no ink.
     */
    private void facet$drawBufferDataArm(int[] panel) {
        if (this.bufferDataList == 0) {
            return;
        }
        this.bufferDataFrames++;
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, this.bufferDataBuffer);
        GL15.glBufferData(GL15.GL_ARRAY_BUFFER, facet$payload(false), GL15.GL_DYNAMIC_DRAW);
        GL15.glBindBuffer(GL15.GL_ARRAY_BUFFER, 0);
        GL11.glPushMatrix();
        GL11.glTranslatef(facet$armHX(panel), facet$armHY(panel), 0.0f);
        GL11.glCallList(this.bufferDataList);
        GL11.glPopMatrix();
    }

    /**
     * Creates the magenta texture the layout arms sample, once.
     * <p>
     * A solid colour rather than a real atlas corner on purpose: the question is which layout the replay submits, and
     * a sampled magenta is that question's answer in one count. Nearest filtering and a 16x16 extent keep the texture
     * complete without a mip chain, so a refused sample cannot be mistaken for the layout decision.
     */
    private void facet$ensureTexture() {
        if (this.magentaTexture != 0) {
            return;
        }
        this.magentaTexture = GL11.glGenTextures();
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, this.magentaTexture);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_NEAREST);
        GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_NEAREST);
        java.nio.ByteBuffer pixels = GLAllocation.createDirectByteBuffer(TEXTURE_SIZE * TEXTURE_SIZE * 4);
        for (int texel = 0; texel < TEXTURE_SIZE * TEXTURE_SIZE; texel++) {
            pixels.put((byte) 0xFF).put((byte) 0x00).put((byte) 0xFF).put((byte) 0xFF);
        }
        pixels.flip();
        GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA, TEXTURE_SIZE, TEXTURE_SIZE, 0,
                GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, pixels);
    }

    @Override
    public void drawScreen(int mouseX, int mouseY, float partialTicks) {
        int[] panel = facet$panel();
        // A dark gradient, not a flat fill. The scene's own frame is the one the leg's picture gate measures, and a
        // two-colour frame reads as a blank picture to that gate's smoke floor (measured on the first run of this
        // scene: `presentedDistinctColours=3 is not above the smoke floor of 16`, which is the gate doing its job on a
        // frame that was mostly empty). A graded backdrop is what a real screen has and it lets the probe's own picture
        // clear the floor without inventing ink - the checker counts the geometry's colours specifically, never "any
        // non-black pixel".
        drawGradientRect(panel[0], panel[1], panel[2], panel[3], 0xFF101020, 0xFF202848);
        // Corner markers, two colours, so a mispositioned or absent panel is a reported failure rather than "no ink".
        drawRect(panel[0], panel[1], panel[0] + 4, panel[1] + 4, 0xFF00FF00);
        drawRect(panel[2] - 4, panel[3] - 4, panel[2], panel[3], 0xFF00FFFF);
        // Texture off around everything this screen draws itself. The state is what selects the vertex layout at
        // glBegin: with GL_TEXTURE_2D enabled the run is packed as POSITION_TEX_COLOR and the sampled texel multiplies
        // the colour - and a list compiled with no glTexCoord captures the current coordinate, which here is whatever
        // the GUI last left it at. The first run of this scene measured exactly that: the lists replayed (106 replay
        // submissions, 0 refusals) and left no ink at all, because the sampled texel was transparent. Untextured, the
        // vertex colour is the picture and the probe asks only its own question.
        GL11.glDisable(GL11.GL_TEXTURE_2D);
        try {
            if (this.outerList == 0) {
                facet$ensureTexture();
                facet$compileLists();
            }
            int frame = this.frames++;
            this.laidOutWidth = this.width;
            this.laidOutHeight = this.height;
            if (this.dumps != null && frame >= FIRST_DUMP_FRAME && this.requested < DUMP_FRAMES) {
                this.requested++;
                this.dumpStages.append(this.dumpStages.length() == 0 ? "" : " ")
                        .append("displaylist-f").append(frame).append(frame % 2 == 0 ? "-a" : "-b");
                this.dumps.requestPresentedDump("displaylist-f" + frame + (frame % 2 == 0 ? "-a" : "-b"));
            }
            // The direct-immediate control: the same primitive, the same colour pipeline, the same matrix - drawn
            // without a display list. If this quad is in the picture and the compiled square is not, the fault is the
            // list replay rather than the immediate path or the transform, and the two are in one frame.
            GL11.glPushMatrix();
            GL11.glTranslatef(facet$directX(panel), (panel[1] + panel[3]) / 2, 0.0f);
            GL11.glColor4f(DIRECT_RED, DIRECT_GREEN, 0.0f, 1.0f);
            GL11.glBegin(GL11.GL_QUADS);
            GL11.glVertex2i(-DIRECT_HALF, -DIRECT_HALF);
            GL11.glVertex2i(-DIRECT_HALF, DIRECT_HALF);
            GL11.glVertex2i(DIRECT_HALF, DIRECT_HALF);
            GL11.glVertex2i(DIRECT_HALF, -DIRECT_HALF);
            GL11.glEnd();
            GL11.glPopMatrix();
            // Both squares are compiled at the origin and drawn under a translation that alternates every frame, in
            // opposite slots of the same frame. The call sets red for both.
            boolean even = frame % 2 == 0;
            int outerSlot = even ? facet$slotA(panel) : facet$slotB(panel);
            int innerSlot = even ? facet$slotB(panel) : facet$slotA(panel);
            // The outer list has no colour command of its own, so GL draws it in the red the call sets - a renderer that
            // kept the compile-time green draws the wrong colour here, and the checker counts exactly that.
            GL11.glPushMatrix();
            GL11.glTranslatef(facet$centreX(panel), outerSlot, 0.0f);
            GL11.glColor4f(CALL_RED, CALL_GREEN, CALL_BLUE, 1.0f);
            GL11.glCallList(this.outerList);
            GL11.glPopMatrix();
            // The inner list sets green inside its compile, so the replayed command wins over the caller's red.
            GL11.glPushMatrix();
            GL11.glTranslatef(facet$centreX(panel), innerSlot, 0.0f);
            GL11.glColor4f(CALL_RED, CALL_GREEN, CALL_BLUE, 1.0f);
            GL11.glCallList(this.innerList);
            GL11.glPopMatrix();
            // The line loop, GregTech's primitive, on the other side of the screen under its own translation. Its cyan
            // is set inside the list, like the inner square's green.
            GL11.glPushMatrix();
            GL11.glTranslatef(facet$triangleX(panel), (panel[1] + panel[3]) / 2, 0.0f);
            GL11.glCallList(this.triangleList);
            GL11.glPopMatrix();
            // The layout arms. GL chooses the vertex layout from the *enabled* state when the list runs, not from the
            // state at the compile, so these two lists are drawn under the opposite texturing state:
            //   arm A (white) - compiled with GL_TEXTURE_2D on, called with it off: the coordinate it recorded is not
            //       sampled and GL draws the colour the list carries (white). A renderer that keeps the compile-time
            //       layout samples the magenta bound below - the opposite colour.
            //   arm B (magenta) - compiled with GL_TEXTURE_2D off, called with it on: GL samples the caller's texture at
            //       the caller's coordinate, so every vertex reads magenta. A renderer that keeps the compile-time
            //       layout draws it untextured - white, again the opposite colour.
            // Both are called with the magenta texture bound on purpose: it makes the wrong answer a counted colour
            // instead of "whatever the GUI bound last", and the direct textured control below proves the texture and the
            // sampler work in this frame at all.
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, this.magentaTexture);
            GL11.glDisable(GL11.GL_TEXTURE_2D);
            GL11.glColor4f(1.0f, 1.0f, 1.0f, 1.0f);
            GL11.glPushMatrix();
            GL11.glTranslatef(facet$armAX(panel), (panel[1] + panel[3]) / 2, 0.0f);
            GL11.glCallList(this.texturedList);
            GL11.glPopMatrix();
            GL11.glEnable(GL11.GL_TEXTURE_2D);
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, this.magentaTexture);
            GL11.glTexCoord2f(0.5f, 0.5f);
            GL11.glColor4f(1.0f, 1.0f, 1.0f, 1.0f);
            GL11.glPushMatrix();
            GL11.glTranslatef(facet$armBX(panel), (panel[1] + panel[3]) / 2, 0.0f);
            GL11.glCallList(this.plainList);
            GL11.glPopMatrix();
            // The control: the same textured state, drawn directly, so a missing magenta square can be told from a
            // texture that never reached the sampler.
            GL11.glPushMatrix();
            GL11.glTranslatef(facet$centreX(panel), facet$textureControlY(panel), 0.0f);
            GL11.glColor4f(1.0f, 1.0f, 1.0f, 1.0f);
            GL11.glTexCoord2f(0.5f, 0.5f);
            GL11.glBegin(GL11.GL_QUADS);
            GL11.glVertex2i(-ARM_HALF, -ARM_HALF);
            GL11.glVertex2i(-ARM_HALF, ARM_HALF);
            GL11.glVertex2i(ARM_HALF, ARM_HALF);
            GL11.glVertex2i(ARM_HALF, -ARM_HALF);
            GL11.glEnd();
            GL11.glPopMatrix();
            GL11.glDisable(GL11.GL_TEXTURE_2D);
            facet$drawCompileColourArm(panel);
            facet$drawAttribArms(panel);
            facet$drawCullArms(panel);
            facet$drawBufferDataArm(panel);
        } finally {
            // Restored in a finally: the rest of the frame is the game's GUI, which draws text and icons with this
            // state on, and a scene that left it off would break every screen after it.
            GL11.glEnable(GL11.GL_TEXTURE_2D);
        }
    }

    /**
     * Arm C: compiles a list that sets a colour, then draws a quad <em>without</em> setting one.
     *
     * <p>GL's rule for a display list is that the recorded {@code glColor} runs at {@code glCallList}, not at
     * {@code glEndList}, so the colour current before the compile is the colour the next {@code glBegin} carries. The
     * probe does three things in one frame, all of them measured rather than assumed:
     * <ul>
     *   <li>sets the caller's colour (blue), compiles a {@code GL_COMPILE} list that records red, and closes it;</li>
     *   <li>asks GL, at that point, what the current colour is - so a renderer that let the recorded red through is
     *       named by the query as well as by the picture;</li>
     *   <li>draws the arm's quad with no colour call of its own, so its pixels are that answer.</li>
     * </ul>
     * The list is recompiled on every frame because the state it must leave behind is only observable right after its
     * own {@code glEndList}: the rest of the scene sets colours of its own before the frame is dumped.
     *
     * <p>Nothing here is called: the list exists to be compiled, and calling it would draw its red square on top of the
     * arm - the inner list already answers "does a replayed colour command draw".
     */
    private void facet$drawCompileColourArm(int[] panel) {
        if (this.compileColourList == 0) {
            this.compileColourList = GLAllocation.generateDisplayLists(1);
        }
        if (this.currentColour == null) {
            this.currentColour = GLAllocation.createDirectFloatBuffer(4);
        }
        GL11.glColor4f(COMPILE_OUTSIDE_RED, COMPILE_OUTSIDE_GREEN, COMPILE_OUTSIDE_BLUE, 1.0f);
        GL11.glNewList(this.compileColourList, GL11.GL_COMPILE);
        // The recorded command. Under GL_COMPILE this is stored; a renderer that executes it here has already lost.
        GL11.glColor4f(COMPILE_INSIDE_RED, COMPILE_INSIDE_GREEN, COMPILE_INSIDE_BLUE, 1.0f);
        GL11.glBegin(GL11.GL_QUADS);
        GL11.glVertex2i(-ARM_HALF, -ARM_HALF);
        GL11.glVertex2i(-ARM_HALF, ARM_HALF);
        GL11.glVertex2i(ARM_HALF, ARM_HALF);
        GL11.glVertex2i(ARM_HALF, -ARM_HALF);
        GL11.glEnd();
        GL11.glEndList();
        this.currentColour.clear();
        GL11.glGetFloatv(GL11.GL_CURRENT_COLOR, this.currentColour);
        for (int channel = 0; channel < this.afterCompileColour.length; channel++) {
            this.afterCompileColour[channel] = this.currentColour.get(channel);
        }
        this.compileColourFrames++;
        // A leak is "the list's colour is current", not "the caller's is not": a renderer could leave some third value,
        // and that would be a different defect. The threshold is half a byte of the recorded red.
        if (this.afterCompileColour[0] * 255.0f > 127.0f && this.afterCompileColour[1] * 255.0f < 128.0f
                && this.afterCompileColour[2] * 255.0f < 128.0f) {
            this.compileColourLeaks++;
        }
        // No glColor4f here, deliberately: the quad has to be drawn in whatever colour the compile left current.
        GL11.glPushMatrix();
        GL11.glTranslatef(facet$armCX(panel), facet$armCY(panel), 0.0f);
        GL11.glBegin(GL11.GL_QUADS);
        GL11.glVertex2i(-ARM_HALF, -ARM_HALF);
        GL11.glVertex2i(-ARM_HALF, ARM_HALF);
        GL11.glVertex2i(ARM_HALF, ARM_HALF);
        GL11.glVertex2i(ARM_HALF, -ARM_HALF);
        GL11.glEnd();
        GL11.glPopMatrix();
    }

    /**
     * Arms D and E: the mask rule of {@code glPopAttrib}, measured as state and as pixels in the same frame.
     *
     * <p>Arm D pushes a mask that selects {@code GL_COLOR_BUFFER_BIT} and writes a colour mask that keeps no channel
     * inside it; after the pop the write mask must be back, so the green quad it draws appears. Arm E pushes
     * {@code GL_ENABLE_BIT} only and writes the same colour mask; GL leaves it in force, so its green quad must not
     * appear. Both arms report the state they read back, so a renderer whose pop restored the value but whose pipeline
     * ignored the mask is separated from one that never applied the write in the first place.
     *
     * <p>The colour mask is put back by hand after arm E. That is the caller's own restore - the same one a mod has to
     * make - and without it the rest of the frame (and every later frame) would be drawn with three channels masked.
     *
     * <p>The viewport is set inside both arms and read back with the query a mod's save/restore uses. The caller's own
     * rectangle is put back by hand at the end as well: if the pop did not restore it, the rest of this frame would be
     * clipped to a 31x37 corner, and the dump would measure the probe's failure instead of the scene's arms. The picture
     * is the second witness: arm D's quad is drawn after the masked pop, well outside either rectangle, so a viewport
     * that stayed at the block's 17x19 loses that quad as well as reporting the wrong `vw`.
     */
    private void facet$drawAttribArms(int[] panel) {
        if (this.attribInts == null) {
            this.attribInts = GLAllocation.createDirectIntBuffer(16);
            this.attribFloats = GLAllocation.createDirectFloatBuffer(16);
            this.attribBooleans = GLAllocation.createDirectByteBuffer(16);
            this.attribLightPosition = GLAllocation.createDirectFloatBuffer(4);
            this.attribLightDiffuse = GLAllocation.createDirectFloatBuffer(4);
            this.attribLightAmbient = GLAllocation.createDirectFloatBuffer(4);
        }
        this.attribFrames++;
        facet$readTextureFilter();
        if (this.attribCallerViewport == null) {
            this.attribCallerViewport = new int[4];
        }
        this.attribInts.clear();
        GL11.glGetIntegerv(GL11.GL_VIEWPORT, this.attribInts);
        this.attribInts.get(this.attribCallerViewport);
        this.attribViewportCaller = this.attribCallerViewport[0] + "," + this.attribCallerViewport[1] + ","
                + this.attribCallerViewport[2] + "," + this.attribCallerViewport[3];
        this.attribBefore = facet$attribState();
        // The caller's own lighting is saved by an outer push and put back by the matching pop at the end of the arms.
        // The unmasked arm below deliberately leaves the light at the value the masked arm set (that is the claim: an
        // ENABLE-only push does not restore GL_LIGHTING_BIT state), so without this pair the rest of the frame would be
        // lit by the probe's light. It is also a second, independent exercise of the group.
        GL11.glPushAttrib(GL11.GL_LIGHTING_BIT);
        GL11.glPushAttrib(ATTRIB_PUSH_MASK);
        GL11.glColorMask(false, false, false, false);
        GL11.glDepthMask(false);
        GL11.glBlendFunc(GL11.GL_ONE, GL11.GL_ZERO);
        GL11.glDisable(GL11.GL_DEPTH_TEST);
        GL11.glCullFace(GL11.GL_FRONT);
        GL11.glScissor(1, 2, 3, 4);
        GL11.glPolygonOffset(7.0f, 8.0f);
        GL11.glViewport(ATTRIB_VIEWPORT_MASKED_X, ATTRIB_VIEWPORT_MASKED_Y,
                ATTRIB_VIEWPORT_MASKED_W, ATTRIB_VIEWPORT_MASKED_H);
        facet$setAttribLight();
        this.attribInside = facet$attribState();
        GL11.glPopAttrib();
        this.attribAfter = facet$attribState();
        facet$drawAttribQuad(facet$armDX(panel));
        GL11.glPushAttrib(GL11.GL_ENABLE_BIT);
        GL11.glColorMask(false, false, false, false);
        GL11.glViewport(ATTRIB_VIEWPORT_UNMASKED_X, ATTRIB_VIEWPORT_UNMASKED_Y,
                ATTRIB_VIEWPORT_UNMASKED_W, ATTRIB_VIEWPORT_UNMASKED_H);
        facet$setAttribLight();
        GL11.glPopAttrib();
        this.attribOutsideAfter = facet$attribState();
        facet$drawAttribQuad(facet$armEX(panel));
        GL11.glPopAttrib();
        GL11.glColorMask(true, true, true, true);
        GL11.glViewport(this.attribCallerViewport[0], this.attribCallerViewport[1], this.attribCallerViewport[2],
                this.attribCallerViewport[3]);
    }

    /**
     * Arms F and G: {@code glCullFace(GL_FRONT)} against the two windings, in one frame and one green.
     *
     * <p>Both quads are the same size and colour as the attribute arms, so a missing one is a count of zero in its own
     * region and never "some other element is missing". The winding is the only difference between them:
     * <ul>
     *   <li><b>arm F</b> - the back-facing winding (the reverse of every other quad in this scene): {@code GL_FRONT}
     *       culls the other face, so this one must stay.</li>
     *   <li><b>arm G</b> - the front-facing winding: {@code GL_FRONT} culls it, so it must leave no ink.</li>
     * </ul>
     * A renderer that bakes cull-back (what every pipeline did before the face reached them) draws exactly the
     * opposite pair: arm F empty and arm G green.
     *
     * <p>The caller's own cull state is read first and put back afterwards, because the rest of the frame is the game's
     * GUI. The readback of {@code GL_CULL_FACE_MODE} inside the arm is reported beside the pixels: a state query that
     * agrees while the picture is inverted is the one combination that says "the face is captured and not read".
     */
    private void facet$drawCullArms(int[] panel) {
        if (this.cullInts == null) {
            this.cullInts = GLAllocation.createDirectIntBuffer(4);
        }
        this.cullArmFrames++;
        GL11.glGetIntegerv(GL11.GL_CULL_FACE_MODE, this.cullInts);
        int previousFace = this.cullInts.get(0);
        boolean cullWasEnabled = GL11.glIsEnabled(GL11.GL_CULL_FACE);
        GL11.glEnable(GL11.GL_CULL_FACE);
        GL11.glCullFace(GL11.GL_FRONT);
        GL11.glGetIntegerv(GL11.GL_CULL_FACE_MODE, this.cullInts);
        if (this.cullArmFace < 0) {
            this.cullArmFace = this.cullInts.get(0);
        }
        if (this.cullInts.get(0) != GL11.GL_FRONT) {
            this.cullArmMismatches++;
        }
        GL11.glColor4f(ATTRIB_RED, ATTRIB_GREEN, ATTRIB_BLUE, 1.0f);
        // Arm F: back-facing, so a front-face cull leaves it in place.
        GL11.glPushMatrix();
        GL11.glTranslatef(facet$armFX(panel), facet$armFY(panel), 0.0f);
        GL11.glBegin(GL11.GL_QUADS);
        GL11.glVertex2i(-ARM_HALF, -ARM_HALF);
        GL11.glVertex2i(ARM_HALF, -ARM_HALF);
        GL11.glVertex2i(ARM_HALF, ARM_HALF);
        GL11.glVertex2i(-ARM_HALF, ARM_HALF);
        GL11.glEnd();
        GL11.glPopMatrix();
        // Arm G: the winding every other quad here uses (front-facing), which GL_FRONT culls.
        GL11.glPushMatrix();
        GL11.glTranslatef(facet$armGX(panel), facet$armFY(panel), 0.0f);
        GL11.glBegin(GL11.GL_QUADS);
        GL11.glVertex2i(-ARM_HALF, -ARM_HALF);
        GL11.glVertex2i(-ARM_HALF, ARM_HALF);
        GL11.glVertex2i(ARM_HALF, ARM_HALF);
        GL11.glVertex2i(ARM_HALF, -ARM_HALF);
        GL11.glEnd();
        GL11.glPopMatrix();
        GL11.glCullFace(previousFace);
        if (!cullWasEnabled) {
            GL11.glDisable(GL11.GL_CULL_FACE);
        }
    }

    /**
     * Reads the min filter back from a texture the scene set a known filter on, and leaves the layout arms' texture
     * bound.
     *
     * <p>The tex-parameter query is reported by the same frame as the other state readbacks because it went through the
     * same class of hole: {@code nglGetTexParameteriv} was routed to a descriptor test that could never match, so the
     * caller's buffer got one zero int - {@code GL_LINEAR} read back as 0. A mod's save/restore then puts back a filter
     * GL never had. {@code GL_LINEAR} is not GL's initial value and not zero, so a dead route, a missing record and a
     * wrong constant are three different numbers here.
     */
    private void facet$readTextureFilter() {
        if (this.filterProbeTexture == 0) {
            this.filterProbeTexture = GL11.glGenTextures();
            GL11.glBindTexture(GL11.GL_TEXTURE_2D, this.filterProbeTexture);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, GL11.GL_LINEAR);
            GL11.glTexParameteri(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MAG_FILTER, GL11.GL_LINEAR);
            java.nio.ByteBuffer pixels = GLAllocation.createDirectByteBuffer(TEXTURE_SIZE * TEXTURE_SIZE * 4);
            for (int texel = 0; texel < TEXTURE_SIZE * TEXTURE_SIZE; texel++) {
                pixels.put((byte) 0xFF).put((byte) 0x40).put((byte) 0x20).put((byte) 0xFF);
            }
            pixels.flip();
            GL11.glTexImage2D(GL11.GL_TEXTURE_2D, 0, GL11.GL_RGBA, TEXTURE_SIZE, TEXTURE_SIZE, 0,
                    GL11.GL_RGBA, GL11.GL_UNSIGNED_BYTE, pixels);
        }
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, this.filterProbeTexture);
        this.attribInts.clear();
        GL11.glGetTexParameteriv(GL11.GL_TEXTURE_2D, GL11.GL_TEXTURE_MIN_FILTER, this.attribInts);
        this.textureFilter = this.attribInts.get(0);
        GL11.glBindTexture(GL11.GL_TEXTURE_2D, this.magentaTexture);
    }

    /** One green quad at {@code centreX} on the attribute arms' row. */
    private void facet$drawAttribQuad(int centreX) {        GL11.glPushMatrix();
        GL11.glTranslatef(centreX, facet$armCY(facet$panel()), 0.0f);
        GL11.glColor4f(ATTRIB_RED, ATTRIB_GREEN, ATTRIB_BLUE, 1.0f);
        GL11.glBegin(GL11.GL_QUADS);
        GL11.glVertex2i(-ARM_HALF, -ARM_HALF);
        GL11.glVertex2i(-ARM_HALF, ARM_HALF);
        GL11.glVertex2i(ARM_HALF, ARM_HALF);
        GL11.glVertex2i(ARM_HALF, -ARM_HALF);
        GL11.glEnd();
        GL11.glPopMatrix();
    }

    /**
     * Writes the three lighting terms the renderer's payload carries, through the raw GL entry points a mod uses.
     *
     * <p>Raw {@code glLightfv}/{@code glLightModelfv} rather than {@code GlStateManager}: the route is the one the
     * transformer installs for a mod that sets its lights straight through GL, and it is a different path from the
     * {@code GlStateManager} mixin the game itself uses. Both end in the same mirror, which is what the pop restores.
     */
    private void facet$setAttribLight() {
        this.attribLightPosition.clear();
        this.attribLightPosition.put(ATTRIB_LIGHT_X).put(ATTRIB_LIGHT_Y).put(ATTRIB_LIGHT_Z).put(0.0f);
        this.attribLightPosition.flip();
        GL11.glLightfv(GL11.GL_LIGHT0, GL11.GL_POSITION, this.attribLightPosition);
        this.attribLightDiffuse.clear();
        this.attribLightDiffuse.put(ATTRIB_LIGHT_R).put(ATTRIB_LIGHT_G).put(ATTRIB_LIGHT_B).put(1.0f);
        this.attribLightDiffuse.flip();
        GL11.glLightfv(GL11.GL_LIGHT0, GL11.GL_DIFFUSE, this.attribLightDiffuse);
        this.attribLightAmbient.clear();
        this.attribLightAmbient.put(ATTRIB_AMBIENT_R).put(ATTRIB_AMBIENT_G).put(ATTRIB_AMBIENT_B).put(1.0f);
        this.attribLightAmbient.flip();
        GL11.glLightModelfv(GL11.GL_LIGHT_MODEL_AMBIENT, this.attribLightAmbient);
    }

    /** {@return three floats of {@code buffer} as {@code a,b,c}}, the form the report and the checker compare. */
    private static String facet$triple(java.nio.FloatBuffer buffer) {
        return String.format(java.util.Locale.ROOT, "%.2f,%.2f,%.2f",
                buffer.get(0), buffer.get(1), buffer.get(2));
    }

    /**
     * {@return the state the attribute arms read around their push and pop}, as the GL queries a mod's own
     * save/restore code would use.
     *
     * <p>Read back rather than assumed: the renderer's mirror is what the pop wrote, and a restore that updated a field
     * the queries do not read would be invisible here. The fields are the ones whose groups the two arms differ in:
     * {@code cm} (colour write mask), {@code dm} (depth write mask), {@code bs}/{@code bd} (blend factors), {@code dt}
     * (depth-test enable), {@code cf} (cull mode), {@code sb} (scissor box), {@code po} (polygon offset factor),
     * {@code vw} (viewport) and {@code lp}/{@code ld}/{@code la} (light 0's position and diffuse, the light-model
     * ambient).
     */
    private String facet$attribState() {
        StringBuilder state = new StringBuilder("cm=");
        // Read through glGetFloatv: GL answers a boolean-state parameter through every glGet* width, and the float
        // form is the one this scene already reads elsewhere (GL_CURRENT_COLOR, GL_POLYGON_OFFSET_FACTOR). The
        // boolean form is reported beside it as `cmB`: the arms' first run measured cmB=0000 while the float form
        // answered 1111 in the same frame, which was the native query reaching the zero-writer instead of the stub
        // (the transformer's descriptor test never matched). The two widths must agree - GL's rule - so a disagreement
        // is counted as well as reported, and the checker claims the equality.
        this.attribFloats.clear();
        GL11.glGetFloatv(GL11.GL_COLOR_WRITEMASK, this.attribFloats);
        String maskBits = "";
        for (int channel = 0; channel < 4; channel++) {
            state.append(this.attribFloats.get(channel) != 0.0f ? '1' : '0');
            maskBits += this.attribFloats.get(channel) != 0.0f ? "1" : "0";
        }
        this.attribBooleans.clear();
        GL11.glGetBooleanv(GL11.GL_COLOR_WRITEMASK, this.attribBooleans);
        state.append(",cmB=");
        String booleanBits = "";
        for (int channel = 0; channel < 4; channel++) {
            state.append(this.attribBooleans.get(channel) != 0 ? '1' : '0');
            booleanBits += this.attribBooleans.get(channel) != 0 ? "1" : "0";
        }
        if (!maskBits.equals(booleanBits)) {
            this.booleanQueryMismatches++;
        }
        this.attribFloats.clear();
        GL11.glGetFloatv(GL11.GL_DEPTH_WRITEMASK, this.attribFloats);
        state.append(",dm=").append(this.attribFloats.get(0) != 0.0f ? '1' : '0');
        this.attribInts.clear();
        GL11.glGetIntegerv(GL11.GL_BLEND_SRC, this.attribInts);
        int blendSource = this.attribInts.get(0);
        this.attribInts.clear();
        GL11.glGetIntegerv(GL11.GL_BLEND_DST, this.attribInts);
        state.append(",bs=").append(blendSource).append(",bd=").append(this.attribInts.get(0));
        state.append(",dt=").append(GL11.glIsEnabled(GL11.GL_DEPTH_TEST) ? '1' : '0');
        this.attribInts.clear();
        GL11.glGetIntegerv(GL11.GL_CULL_FACE_MODE, this.attribInts);
        state.append(",cf=").append(this.attribInts.get(0));
        this.attribInts.clear();
        GL11.glGetIntegerv(GL11.GL_SCISSOR_BOX, this.attribInts);
        state.append(",sb=").append(this.attribInts.get(0)).append(",").append(this.attribInts.get(1))
                .append(",").append(this.attribInts.get(2)).append(",").append(this.attribInts.get(3));
        this.attribFloats.clear();
        GL11.glGetFloatv(GL11.GL_POLYGON_OFFSET_FACTOR, this.attribFloats);
        state.append(",po=").append(String.format(java.util.Locale.ROOT, "%.1f", this.attribFloats.get(0)));
        // GL_VIEWPORT through the same query a mod's save/restore uses: the renderer reads the packed rectangle per
        // offer, so a pop that only wrote the stub's fields would leave this answer right and the capture wrong.
        this.attribInts.clear();
        GL11.glGetIntegerv(GL11.GL_VIEWPORT, this.attribInts);
        state.append(",vw=").append(this.attribInts.get(0)).append(",").append(this.attribInts.get(1))
                .append(",").append(this.attribInts.get(2)).append(",").append(this.attribInts.get(3));
        // GL_LIGHTING_BIT through the queries a mod's save/restore uses. glGetLightfv answers the eye-space value the
        // driver stored, which is what the mirror holds and what the pop has to put back; the ambient is a
        // glGetFloatv parameter, not a per-light one.
        this.attribFloats.clear();
        GL11.glGetLightfv(GL11.GL_LIGHT0, GL11.GL_POSITION, this.attribFloats);
        state.append(",lp=").append(facet$triple(this.attribFloats));
        this.attribFloats.clear();
        GL11.glGetLightfv(GL11.GL_LIGHT0, GL11.GL_DIFFUSE, this.attribFloats);
        state.append(",ld=").append(facet$triple(this.attribFloats));
        this.attribFloats.clear();
        GL11.glGetFloatv(GL11.GL_LIGHT_MODEL_AMBIENT, this.attribFloats);
        state.append(",la=").append(facet$triple(this.attribFloats));
        return state.toString();
    }

    /** {@return the GUI size this screen was last laid out at, or -1} - what the dumps were scaled from. */
    public int laidOutWidth() {
        return this.laidOutWidth;
    }

    public int laidOutHeight() {
        return this.laidOutHeight;
    }
}
