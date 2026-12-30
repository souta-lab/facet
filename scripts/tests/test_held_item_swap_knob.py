"""Contract for the ValidationClient heldItem dynamic-swap knob (heldItemSwap / heldItemSwapTick).

Shape-is-the-contract test (see AGENTS.md): the knob is a harness staging control inside the
Minecraft client, so it cannot be executed device-free; what a leg relies on is the source-level
contract pinned here - the keys are read through HarnessConfig (so the gv_leg prefix rule
converts them), the swap fires one-shot at the named tick, "none"/"empty"/"clear" clear the
main hand, any other value goes through the same facet$applyHeldItem path as the initial
heldItem set, and the initial heldItem one-shot at tick>=30 is unchanged.
"""
import re
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
SRC = (ROOT / "validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java").read_text(errors="replace")


class HeldItemSwapKnobContract(unittest.TestCase):
    def test_swap_keys_are_harness_config_readers(self):
        self.assertIn('HarnessConfig.integer("heldItemSwapTick", 0)', SRC)
        self.assertIn('HarnessConfig.string("heldItemSwap", null)', SRC)

    def test_swap_is_one_shot_at_named_tick(self):
        self.assertIn("private boolean facet$heldItemSwapDone;", SRC)
        self.assertRegex(SRC, re.compile(
            r"heldSwapTick > 0 && worldTicks >= heldSwapTick && !facet\$heldItemSwapDone"))
        self.assertIn("facet$heldItemSwapDone = true;", SRC)

    def test_clear_values_empty_the_main_hand(self):
        for value in ('"none"', '"empty"', '"clear"'):
            self.assertIn(f"{value}.equals(heldSwap)", SRC)
        self.assertRegex(SRC, re.compile(
            r"setHeldItem\(net\.minecraft\.util\.EnumHand\.MAIN_HAND,\s*net\.minecraft\.item\.ItemStack\.EMPTY\)"))

    def test_swap_value_uses_the_initial_apply_path(self):
        self.assertIn('facet$applyHeldItem(mc, heldSwap, "heldItemSwap");', SRC)
        self.assertIn('facet$applyHeldItem(mc, held, "heldItem");', SRC)
        self.assertIn("private void facet$applyHeldItem(Minecraft mc, String held, String reportPrefix)", SRC)

    def test_swap_is_reported_and_printed(self):
        self.assertIn('report.addProperty("heldItemSwapAtTick", worldTicks);', SRC)
        self.assertIn("FACET_HELD_ITEM_SWAP", SRC)

    def test_initial_held_item_contract_unchanged(self):
        self.assertRegex(SRC, re.compile(
            r"worldTicks >= 30 && !facet\$heldItemSet && held != null"))


if __name__ == "__main__":
    unittest.main()
