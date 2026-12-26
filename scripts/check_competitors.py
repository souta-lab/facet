#!/usr/bin/env python3
"""Check that the startup-refusal list and the README agree in both directions.

Forward: every startup refusal in FacetCompetitors.KNOWN is documented in the README.
Reverse: every mod the README's Compatibility section lists as incompatible (refused
at startup) has a FacetCompetitors.KNOWN entry, so a missing entry cannot drift
invisible the way Celeritas itself did (issue #5927). Alfheim is the one named
exception: the README lists it as unsupported / warns-at-startup, and the warning
lives in FacetMod.onConstruct, not in the refusal table.

Extracted from the retired `scripts/check_addon_surface.py` (stage 0 addon-surface abolition,
decision D-87): Ledger II/III addon-surface checks were removed, while startup-refusal drift
checking against `README.md` stays active.

Exit status is 0 when clean and 1 when a problem is reported.
"""
from __future__ import annotations

from pathlib import Path
import re
import sys

ROOT = Path(__file__).resolve().parent.parent
COMPETITORS = Path("forge122/src/main/java/org/soutalab/facet/core/FacetCompetitors.java")
REFUSAL_DOCS = (Path("README.md"),)

# README-named mods that are deliberately not in KNOWN: they warn at startup
# instead of being refused (see FacetMod.onConstruct). Keyed by lowercased name.
WARN_ONLY_EXCEPTIONS = {"alfheim"}


def _known_names(source_text):
    return [entry.split(" (")[0].strip() for entry in re.findall(
        r'List\.of\(\s*"[^"]+\.class"\s*,\s*"([^"]+)"', source_text)]


def _readme_refused_names(text):
    """Names the README's 'Incompatible mods' list presents as refused at startup.

    Parses the bullet list under the Incompatible mods heading in Compatibility:
    each bullet's category label (up to the first colon) is dropped, parenthetical
    asides are removed except an '(and X)' tail, which names one more mod, and any
    trailing explanation after an em dash or a sentence break is cut.
    """
    match = re.search(r"-\s*\*\*Incompatible mods:\*\*.*?(?=\n## |\Z)", text, re.S)
    if not match:
        return []
    names = []
    for bullet in re.findall(r"^  - (.+)$", match.group(0), re.M):
        bullet = re.sub(r"\[([^\]]+)\]\([^)]*\)", r"\1", bullet)
        bullet = bullet.split(":", 1)[1] if ":" in bullet else bullet
        for extra in re.findall(r"\(and ([^)]+)\)", bullet):
            names.append(extra.strip().rstrip("."))
        bullet = re.sub(r"\([^)]*\)", "", bullet)
        bullet = bullet.split("—")[0].split(". ")[0]
        for part in re.split(r",|/| and ", bullet):
            name = part.strip(" *.").strip()
            if name:
                names.append(name)
    return names


def check_refusals(root=ROOT):
    """Return the problems with the startup-refusal list (code list against the README)."""
    root = Path(root)
    problems = []
    source = root / COMPETITORS
    if not source.is_file():
        return [f"{COMPETITORS}: missing; the refusal list lives there"]
    names = _known_names(source.read_text(encoding="utf-8", errors="replace"))
    if not names:
        return [f"{COMPETITORS}: no KNOWN entries parsed (the checker's pattern no longer matches the table)"]
    known_lower = {name.lower() for name in names}
    for relative in REFUSAL_DOCS:
        path = root / relative
        if not path.is_file():
            problems.append(f"{relative}: missing; it must list the startup refusals")
            continue
        text = path.read_text(encoding="utf-8", errors="replace")
        lowered = text.lower()
        for name in names:
            if name.lower() not in lowered:
                problems.append(f"{relative}: does not name {name}, which {COMPETITORS.name} refuses at startup")
        for name in _readme_refused_names(text):
            if name.lower() in WARN_ONLY_EXCEPTIONS:
                continue
            if name.lower() not in known_lower:
                problems.append(
                    f"{relative}: names {name} as refused at startup, but {COMPETITORS.name} "
                    f"has no KNOWN entry for it (add the entry, or fix the README if the "
                    f"refusal is not intended; warn-only mods belong in WARN_ONLY_EXCEPTIONS)")
    return problems


def main():
    problems = check_refusals()
    for problem in problems:
        print(f"FAIL: {problem}", file=sys.stderr)
    if problems:
        return 1
    print("Competitor refusals: the startup-refusal list in FacetCompetitors.KNOWN matches the README.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
