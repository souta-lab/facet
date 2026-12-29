package org.soutalab.facet.vulkan;

import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import org.junit.jupiter.api.Test;

/**
 * #1545 stage 2: the held item's light payload inside the renderHand bracket.
 *
 * <p>Structural-pin label (AGENTS.md): the payload route is a source shape here because the
 * group-open seat only runs inside the game. The evidence the shape rests on is the payload leg
 * q-facet-v040-1634 (agera HD 620, CI run 49024869732 of {@code e3958b020}): the held group's
 * direction pair rotated rigidly with camera yaw (dot product preserved, the pair swapped at
 * yaw 180/270) while its lightmap pair and the hand seed stayed yaw-invariant, and the control
 * group outside the bracket was yaw-invariant. The pins hold: (1) the eye-space payload builder
 * exists in {@link GroupLighting} and builds from the identity rotation, (2) both payload seats
 * in the recorder - the group-open seat and the fast-path snapshot - route an ITEM group inside
 * the hand bracket to it, and (3) the general modelview route remains for every other group.
 */
final class HandLightPayloadContractTest {

    private static final String RECORDER =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java";
    private static final String LIGHTING =
            "facet-vulkan/src/main/java/org/soutalab/facet/vulkan/GroupLighting.java";

    private static Path findRepoFile(String relative) {
        Path path = Paths.get(relative);
        while (!Files.isRegularFile(path) && path.getParent() != null) {
            path = Paths.get("..").resolve(path);
        }
        return path;
    }

    private static String read(String relative) throws IOException {
        return Files.readString(findRepoFile(relative)).replace("\r\n", "\n");
    }

    @Test
    void theEyeSpaceBuilderBuildsFromTheIdentityRotation() throws IOException {
        String lighting = read(LIGHTING);
        assertTrue(lighting.contains("float[] facet$lightParamsEyeSpace(int[] state)"),
                "GroupLighting carries the eye-space payload builder");
        assertTrue(lighting.contains(
                "facet$lightParamsFromRotation(state, IDENTITY_ROTATION, this.lightParamsScratch)"),
                "the eye-space builder passes the stored directions through the identity rotation");
    }

    @Test
    void bothRecorderSeatsRouteHandBracketItemsToTheEyeSpacePayload() throws IOException {
        String recorder = read(RECORDER);
        assertTrue(recorder.contains("this.lighting.facet$lightParamsEyeSpace(this.currentGroupState)"),
                "the group-open seat routes hand-bracket ITEM groups to the eye-space payload");
        assertTrue(recorder.contains("this.lighting.facet$lightParamsEyeSpace(state)"),
                "the fast-path snapshot seat routes hand-bracket ITEM groups to the eye-space payload");
        assertTrue(recorder.contains("FramePassTimings.handSectionActive()"),
                "the route is gated on the renderHand bracket");
    }

    @Test
    void theGeneralModelviewRouteRemains() throws IOException {
        String recorder = read(RECORDER);
        assertTrue(recorder.contains(
                "this.lighting.facet$lightParams(this.currentGroupState, this.currentGroupModelView)"),
                "non-hand groups keep the modelview payload");
        assertTrue(recorder.contains("this.lighting.facet$lightParams(state, modelView)"),
                "the fast-path snapshot keeps the modelview payload outside the hand bracket");
    }

    @Test
    void handLightDirectivesAreReadFromThePayloadSeatOnly() throws IOException {
        // #2761 structural pin: GroupLighting (the payload seat) is the sole
        // reader of the two hand-light directive getters; the recorder must
        // not grow a second consumer.
        String lighting = read(LIGHTING);
        assertTrue(lighting.contains("directives.isDynamicHandLight()"),
                "the payload seat reads dynamicHandLight from PackDirectives");
        assertTrue(lighting.contains("directives.isOldHandLight()"),
                "the payload seat reads oldHandLight from PackDirectives");
        String recorder = read(RECORDER);
        assertTrue(!recorder.contains("isDynamicHandLight") && !recorder.contains("isOldHandLight"),
                "no second hand-light directive consumer in the recorder");
    }
}
