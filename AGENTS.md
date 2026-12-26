# AGENTS.md

Facet is a native Vulkan 1.3 renderer for Minecraft 1.12.2 on CleanroomMC.
This file is the only standing instruction document in the repository; it
holds basic rules only. Product facts live in [README.md](README.md),
contribution rules in [CONTRIBUTING.md](CONTRIBUTING.md). Historical design
notes and evidence were removed from the tree and remain in git history -
do not treat them as current instructions.

## Build and test

- Building requires **JDK 25** to run Gradle (the build also uses JDK 21
  for mod compilation and JDK 8 for Minecraft preparation):

  ```sh
  JAVA_HOME=/path/to/jdk-25 scripts/build.sh
  ```

  The distribution jar is written to
  `build-1122/build/libs/<version>/facet-forge-mc1.12.2-<version>.jar`.

- CPU-side checks (no GPU required):

  ```sh
  python3 -m unittest discover -s scripts/tests -p 'test_*.py'
  python3 scripts/check_celeritas_zero.py
  python3 scripts/check_competitors.py
  ```

- New contract tests execute the production code path (mocks/fakes or a
  device-free pure extraction) and judge by return values, state, or
  exceptions. Source-string grep tests are allowed only when the code's
  shape itself is the contract (patch/route table coverage, banned
  identifiers, shipped-artifact contamination), and must say so in a
  header comment.

## Commits and pull requests

- Code changes land through pull requests; merge only with CI fully green
  and review. Documentation-only changes go directly to `main` without a
  PR.
- One change per commit, with a message that states what changed and why.
- **English is the repository language.** Commit messages, pull request
  titles and bodies, issues, discussions, code comments, and documentation
  are written in English, so contributors worldwide can follow and join in.
  (Localized in-game strings are the exception; Japanese UI text stays.)
- Never force-push or rewrite `main` history.
- CI skips the heavy build and the Windows job on docs-only
  changes; the Ubuntu probe job always runs.

## License

- Facet is **LGPL-3.0** (see [COPYING](COPYING) and
  [COPYING.LESSER](COPYING.LESSER)). Contributions must be compatible.
- Before referencing any external project's code or design, verify its
  license. Converted or vendored code keeps its attribution; see
  `facet-vulkan/THIRD_PARTY_NOTICES.md` and `facet-vulkan/PROVENANCE.md`.
- Facet contains zero Celeritas code and must stay that way
  (`scripts/check_celeritas_zero.py` enforces this).

## Measurement honesty

- Every performance or compatibility number names its **build** (commit
  or release), **GPU**, **scene**, and **measurement conditions**.
  Anything not measured is stated as unverified, never implied.
- Performance is written as **FPS** (higher is better), never as frame
  time, in user-facing text. Percentiles: p50 is the typical frame,
  p95/p99 the slowest 5% / 1% of frames.
- Name the modpack, its version, and its mod count (for example
  "Supersymmetry 0.2.0.2, 188 mods"). Never call a measurement "the
  modpack", and never use an instance directory name as a pack name.
- Landed, measured, and accepted are three different states; do not
  report one as another.
