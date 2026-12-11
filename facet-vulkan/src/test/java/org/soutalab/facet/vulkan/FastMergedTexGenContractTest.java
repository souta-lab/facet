package org.soutalab.facet.vulkan;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The fast-merge predicate compares the texgen eye rows, as the slow predicate always
 * did (BUG-HUNT-12 finding BH12-1). Pinned by source reading in the house style (see
 * {@link FastMergedDrawModeContractTest}), plus the behavioural premise that makes the
 * term necessary.
 *
 * <p>The defect: the group-open (slow) predicate splits on
 * {@code formatId == POSITION_COLOR_TEXGEN && groupChange.facet$texGenMoved()}, but
 * the fast-merge gate compared every other term and not this one, despite its own
 * comment claiming every term the open predicate compares is compared there. The
 * texgen rows are captured once when a group opens ({@code currentGroupTexGen}) and
 * pushed once per group as its {@code texMatrix}; the vertices carry no texgen input.
 * So two consecutive texgen batches of one format, texture and state key whose rows
 * differ - the end portal's parallax layers are the population the code itself names,
 * {@code GroupChange.facet$texGenMoved}'s own javadoc - fast-merged, and every layer
 * after the first drew with the first layer's generated coordinates.
 */
class FastMergedTexGenContractTest {

    private static final String RECORDER =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java";
    private static final String GROUP_CHANGE =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/GroupChange.java";

    private static final String TEXGEN_TERM =
            "formatId == VulkanImmediateFormats.POSITION_COLOR_TEXGEN && this.groupChange.facet$texGenMoved()";

    private static String read(String repoRelative) throws IOException {
        return Files.readString(findRepoFile(repoRelative)).replace("\r\n", "\n");
    }

    private static Path findRepoFile(String repoRelative) {
        Path direct = Paths.get(repoRelative);
        if (Files.exists(direct)) {
            return direct;
        }
        Path fromModule = Paths.get("..").resolve(repoRelative);
        if (Files.exists(fromModule)) {
            return fromModule;
        }
        return direct;
    }

    /** The {@code facet$groupMaterialMatches} body: the fast gate's state-term mirror. */
    private static String materialMatchesWindow(String recorder) {
        int start = recorder.indexOf("boolean facet$groupMaterialMatches(int formatId) {");
        assertTrue(start >= 0, "the fast gate's material mirror is present");
        String lastTerm = "java.util.Arrays.equals(this.currentGroupModelView, this.glModelView);";
        int end = recorder.indexOf(lastTerm, start);
        assertTrue(end > start, "the material mirror ends with the model-view comparison");
        return recorder.substring(start, end + lastTerm.length());
    }

    @Test
    void theFastGateComparesTheTexGenRows() throws IOException {
        String mirror = materialMatchesWindow(read(RECORDER));
        assertTrue(mirror.contains("if (" + TEXGEN_TERM + ")"),
                "a texgen batch whose eye rows moved must not fast-merge into the open group");
        // The fix adds the term; it must not displace the terms that were already there.
        assertTrue(mirror.contains("facet$sameScissor("), "the BH-09 scissor term survives");
        assertTrue(mirror.contains("facet$colourDiffers()"), "the BH-04 colour term survives");
        assertTrue(mirror.contains("facet$textureAffineMoved()"), "the BH-04 affine term survives");
        assertTrue(mirror.contains("facet$fogMoved()"), "the fog term survives");
    }

    @Test
    void theFastGateRoutesThroughTheMaterialMirror() throws IOException {
        String recorder = read(RECORDER);
        int start = recorder.indexOf("boolean fastMerged =");
        assertTrue(start >= 0, "the fast-merge predicate is present");
        String lastTerm = "facet$groupTextureUnchanged(boundTexture);";
        int end = recorder.indexOf(lastTerm, start);
        assertTrue(end > start, "the fast-merge predicate ends with the texture-freshness term");
        String fast = recorder.substring(start, end + lastTerm.length());
        assertTrue(fast.contains("facet$groupMaterialMatches(formatId)"),
                "the fast gate asks the material mirror, which is where the texgen term now lives");
        assertTrue(fast.contains("this.currentGroupFormatId == formatId"),
                "the format term survives - it is what scopes the texgen term to texgen groups");
    }

    @Test
    void theFastTermMirrorsTheSlowPredicate() throws IOException {
        String recorder = read(RECORDER);
        int slow = recorder.indexOf("if (NO_MERGE || retained != null");
        assertTrue(slow >= 0, "the slow group-open predicate is present");
        String slowWindow = recorder.substring(slow, Math.min(recorder.length(), slow + 2600));
        assertTrue(slowWindow.contains("|| (" + TEXGEN_TERM + ")"),
                "the slow predicate still splits on the texgen rows - the fast term is its mirror");
    }

    @Test
    void theComparedRowsAreTheOpeningBatchsRows() throws IOException {
        // The comparison only means what the slow predicate means if the rows are the
        // opening batch's, captured at open and carried onto the group at close.
        String recorder = read(RECORDER);
        assertTrue(recorder.contains("this.currentGroupTexGen = formatId == VulkanImmediateFormats.POSITION_COLOR_TEXGEN"),
                "the group opens with its first batch's texgen eye rows");
        assertTrue(recorder.contains(
                        "group.texMatrix = this.currentGroupTexGen != null ? this.currentGroupTexGen : this.currentGroupTexMatrix;"),
                "the closed group is stamped with those rows for the per-group push");
        String groupChange = read(GROUP_CHANGE);
        assertTrue(groupChange.contains("float[] captured = b.currentGroupTexGen;"),
                "texGenMoved compares the live rows against the opening capture");
    }

    /** Column-major rotation about Y by {@code degrees} followed by a translation. */
    private static float[] affine(double degrees, float tx, float ty, float tz) {
        float c = (float) Math.cos(Math.toRadians(degrees));
        float s = (float) Math.sin(Math.toRadians(degrees));
        return new float[] {c, 0, -s, 0, 0, 1, 0, 0, s, 0, c, 0, tx, ty, tz, 1};
    }

    /** The end portal's texgen setup (as in {@link NativeTexGenTest}) under one model view. */
    private static float[] portalEyeRows(float[] modelView) {
        NativeTexGen texGen = new NativeTexGen();
        texGen.setMode(NativeTexGen.S, NativeTexGen.GL_EYE_LINEAR);
        texGen.setMode(NativeTexGen.T, NativeTexGen.GL_EYE_LINEAR);
        texGen.setMode(NativeTexGen.R, NativeTexGen.GL_EYE_LINEAR);
        texGen.setPlane(NativeTexGen.S, NativeTexGen.GL_EYE_PLANE, 1, 0, 0, 0, modelView);
        texGen.setPlane(NativeTexGen.T, NativeTexGen.GL_EYE_PLANE, 0, 1, 0, 0, modelView);
        texGen.setPlane(NativeTexGen.R, NativeTexGen.GL_EYE_PLANE, 0, 0, 1, 0, modelView);
        texGen.setEnabled(NativeTexGen.S, true);
        texGen.setEnabled(NativeTexGen.T, true);
        texGen.setEnabled(NativeTexGen.R, true);
        float[] rows = new float[12];
        texGen.eyeRows(null, rows);
        return rows;
    }

    @Test
    void texgenRowsMoveBetweenLayersAndStayPutWithinOne() {
        // The premise, behaviourally: consecutive portal layers share the format, the
        // texture and the state key - everything the fast gate compared before this
        // fix - and differ only in the eye rows, because the eye planes are fixed by
        // the model view in force when glTexGen is called. Dropping the term merges
        // them; the comparison is exact equality, so an unmoved batch still merges.
        float[] layerOne = portalEyeRows(affine(37.0, 3.5f, -2.0f, 11.0f));
        float[] layerTwo = portalEyeRows(affine(37.0 + 180.0 / 7.0, 3.5f, -2.0f, 11.0f));
        assertFalse(Arrays.equals(layerOne, layerTwo),
                "two portal layers' eye rows differ - the term is load-bearing");
        float[] layerOneAgain = portalEyeRows(affine(37.0, 3.5f, -2.0f, 11.0f));
        assertTrue(Arrays.equals(layerOne, layerOneAgain),
                "the same rows compare equal - no over-splitting of unmoved texgen batches");
    }

    @Test
    void aPureTranslationAlsoMovesTheRows() {
        // Rotation is not the only mover: the eye plane is fixed under the model view at
        // the glTexGen call, so a layer drawn from a translated viewpoint carries
        // different rows even at the same angle - the fast gate must split there too.
        float[] here = portalEyeRows(affine(37.0, 3.5f, -2.0f, 11.0f));
        float[] shifted = portalEyeRows(affine(37.0, 4.5f, -2.0f, 11.0f));
        assertFalse(Arrays.equals(here, shifted),
                "a one-unit translation moves the eye rows");
    }

    @Test
    void togglingACoordinateChangesTheRows() {
        // The compared rows encode which coordinates generate: disabling S zeroes its
        // row, so an enable toggle between batches is a row change the term catches,
        // not a state the merge may silently carry across.
        NativeTexGen texGen = new NativeTexGen();
        float[] modelView = affine(0.0, 0.0f, 0.0f, 0.0f);
        texGen.setPlane(NativeTexGen.S, NativeTexGen.GL_EYE_PLANE, 1, 0, 0, 0, modelView);
        texGen.setPlane(NativeTexGen.T, NativeTexGen.GL_EYE_PLANE, 0, 1, 0, 0, modelView);
        texGen.setEnabled(NativeTexGen.S, true);
        texGen.setEnabled(NativeTexGen.T, true);
        float[] both = new float[12];
        texGen.eyeRows(null, both);
        texGen.setEnabled(NativeTexGen.S, false);
        float[] sOff = new float[12];
        texGen.eyeRows(null, sOff);
        assertFalse(Arrays.equals(both, sOff), "disabling S changes the compared rows");
        assertTrue(sOff[0] == 0.0f && sOff[1] == 0.0f && sOff[2] == 0.0f && sOff[3] == 0.0f,
                "the disabled coordinate's row is zero, not its last plane");
        assertTrue(Arrays.equals(Arrays.copyOfRange(both, 4, 12), Arrays.copyOfRange(sOff, 4, 12)),
                "the still-enabled rows are untouched by the toggle");
    }
}
