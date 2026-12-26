import importlib.util
from pathlib import Path
import tempfile
import unittest

SCRIPT = Path(__file__).resolve().parents[1] / "check_competitors.py"
spec = importlib.util.spec_from_file_location("check_competitors", SCRIPT)
competitors = importlib.util.module_from_spec(spec)
spec.loader.exec_module(competitors)


class CompetitorRefusalCheckTests(unittest.TestCase):
    def test_refusal_drift_is_reported(self):
        self.assertEqual(competitors.check_refusals(), [])
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            comp = root / competitors.COMPETITORS
            comp.parent.mkdir(parents=True, exist_ok=True)
            comp.write_text('List.of("foo/Bar.class", "FakeMod (fakemod)", "renderer")\n', encoding="utf-8")
            (root / "README.md").write_text("# None\n", encoding="utf-8")
            problems = competitors.check_refusals(root)
            self.assertEqual(len(problems), 1, problems)
            self.assertTrue(all("FakeMod" in p for p in problems), problems)

    def test_reverse_drift_is_reported(self):
        # A mod the README lists as refused but KNOWN does not carry must fail,
        # while the warn-only exception (Alfheim) must not (issue #5927).
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            comp = root / competitors.COMPETITORS
            comp.parent.mkdir(parents=True, exist_ok=True)
            comp.write_text('List.of("foo/Bar.class", "FakeMod (fakemod)", "renderer")\n', encoding="utf-8")
            (root / "README.md").write_text(
                "# T\n\n- **Incompatible mods:** refused at startup:\n"
                "  - **Other renderer mods:** FakeMod, MissingMod.\n"
                "  - **Lighting engines:** Alfheim (unsupported; warns at startup).\n",
                encoding="utf-8")
            problems = competitors.check_refusals(root)
            self.assertEqual(len(problems), 1, problems)
            self.assertIn("MissingMod", problems[0])


if __name__ == "__main__":
    unittest.main()
