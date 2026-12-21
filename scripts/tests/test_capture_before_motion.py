#!/usr/bin/env python3
"""Contract tests for capture-before-motion ordering in ValidationClient."""
from pathlib import Path
import unittest

ROOT = Path(__file__).resolve().parents[2]
CLIENT = ROOT / "validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java"


def method_body(text: str, signature: str) -> str:
    start = text.find(signature)
    if start < 0:
        raise AssertionError(f"Method not found: {signature}")
    brace = text.find("{", start)
    depth = 0
    for idx in range(brace, len(text)):
        if text[idx] == "{":
            depth += 1
        elif text[idx] == "}":
            depth -= 1
            if depth == 0:
                return text[brace : idx + 1]
    raise AssertionError(f"Unbalanced braces for {signature}")


class CaptureBeforeMotionContractTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls) -> None:
        cls.source = CLIENT.read_text(encoding="utf-8")

    def test_capture_due_uses_effective_deadline(self) -> None:
        body = method_body(self.source, "private boolean facet$captureDue()")
        self.assertIn("int captureDeadlineTick = facet$effectiveCaptureDeadlineTick();", body)
        self.assertNotIn("worldTicks >= CAPTURE_DEADLINE_TICK", body)
        self.assertGreaterEqual(body.count("worldTicks >= captureDeadlineTick"), 6)

    def test_effective_deadline_helper_caps_before_motion(self) -> None:
        body = method_body(
            self.source,
            "static int facet$effectiveCaptureDeadlineTick(int configuredDeadline, double flightSpeed, int flightFromTick,",
        )
        self.assertIn("flightSpeed != 0.0D", body)
        self.assertIn("Math.min(deadline, Math.max(200, flightFromTick - 20))", body)
        self.assertIn("cameraSweepRate != 0.0F", body)
        self.assertIn("Math.min(deadline, Math.max(200, cameraSweepFromTick - 20))", body)

    def test_motion_overrides_wait_for_picture_verdict(self) -> None:
        body = method_body(self.source, "private void facet$applyClientPoseOverride(Minecraft mc)")
        self.assertIn(
            "facet$cameraSweepRate != 0.0F && facet$pictureVerdictTaken",
            body,
        )
        self.assertIn(
            "facet$flightSpeed != 0.0D && facet$pictureVerdictTaken",
            body,
        )

    def test_pose_assertion_remains_intact(self) -> None:
        judge_body = method_body(self.source, "private void facet$judgePictures(Minecraft mc, String when)")
        self.assertIn("facet$gateCamera(failures);", judge_body)
        gate_body = method_body(self.source, "private void facet$gateCamera(java.util.List<String> failures)")
        self.assertIn('report.addProperty("cameraHeld", Boolean.valueOf(held));', gate_body)
        self.assertIn("the camera at the capture is not the pose", gate_body)


if __name__ == "__main__":
    unittest.main()
