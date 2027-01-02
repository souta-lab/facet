#!/usr/bin/env python3
"""Run a fresh GPU leg; zero means the requested renderer's calibrated scene gates passed.

CLI: gv-leg.sh LEG JAR_DIR {cohort,plain,e2e,recipe,world} {amd,intel} [SECONDS] [-D...|-X...]
Native Vulkan is the default. FACET_LEG_REFERENCE_RENDERER explicitly selects a GL reference,
whose GPU and screenshot evidence are checked as GL, never as native acceptance.
The tracked Prism harness owns the only game-slot lock. This wrapper never deletes
old artifacts, never changes the source instance, and never resumes a paused goal.
"""
from __future__ import annotations

import argparse
import binascii
from contextlib import contextmanager
import ctypes
from dataclasses import dataclass
import fnmatch
import hashlib
import json
import os
from pathlib import Path
import re
import shlex
import signal
import socket
import struct
import subprocess
import sys
import time
import zlib

import loss_counter_gate

RENDERER = "facet-forge-mc1.12.2-*.jar"
FIXTURE = "facet-validation-client-*.jar"
UNCALIBRATED = "UNCALIBRATED_PRESENTED_IMAGE"
SLOT_WAIT = 120
STARTUP_BUDGET = 120
# HeadlessWayland can spend up to nine seconds stopping its separate Sway session.
TERMINATE_GRACE = 12
NATIVE_DEVICE = re.compile(r'FACET_NATIVE_DEVICE name="([^"]+)" uuid=([0-9a-fA-F-]+) matchedOpenGl=(?:true|false)')
#: Pack content directories a leg may ask the harness to carry into the isolated copy. The harness owns the same
#: list; the tests compare the two rather than importing the harness here, because this wrapper has to run - and
#: refuse a bad request - without the launcher module being importable.
COPYABLE_PACK_DIRS = ("scripts", "schematics", "structures", "resources")

#: The Intel iGPU a leg requires is a per-fixture registered value, not a constant of the runner
#: (PREREG qp-facet2622-1604 section D2): this one runner drives both the PC fixture, whose iGPU is a
#: UHD Graphics 630, and agera, whose iGPU is an HD Graphics 620. A single hardcoded name makes
#: gpuRequirementMet structurally false on the other fixture no matter what the run itself does.
#: A launch site may register its fixture's value explicitly with FACET_LEG_REQUIRED_GPU; that wins
#: over the hostname registry. An unregistered host keeps the historical PC-fixture value.
INTEL_REQUIRED_GPU_BY_HOST = {
    "koenigsegg-agera": "HD Graphics 620",
    "s0u7a-optiplex3060": "UHD Graphics 630",
}
DEFAULT_INTEL_REQUIRED_GPU = "UHD Graphics 630"


def intel_required_gpu() -> str:
    registered = os.environ.get("FACET_LEG_REQUIRED_GPU", "").strip()
    if registered:
        return registered
    return INTEL_REQUIRED_GPU_BY_HOST.get(socket.gethostname().strip().lower(),
                                          DEFAULT_INTEL_REQUIRED_GPU)


# The packs the `e2e` mode can run (FACET_E2E_PACK). E2E-E's exclusions are the ones its passing legs used:
# competitors Facet refuses, a patch that needs the excluded Nothirium, the pack's older relauncher (the instance
# carries 1.3.0), and FermiumBooter, which Cleanroom 0.7.14 bundles - its jar name starts with a backtick.
E2E_PACKS = {
    "e2e": {
        "instance": lambda root: root / ".facet-work/modpack-p0/prism-e2e-private/instances/e2e-1.93a",
        "staged": lambda root: root / ".facet-work/modpack-p0/e2e-staged/mods",
        "exclude": [],
    },
    "e2ee": {
        "instance": lambda root: Path.home() / ".local/share/PrismLauncher/instances/facet-e2ee-1.87.3",
        "staged": lambda root: root / ".facet-work/modpack-e2ee/staged/mods",
        "exclude": ["SmoothFont-*", "gnetum-*", "NothiriumLittleTilesPatch-*", "CustomLoadingScreen-*",
                    "!cleanroom-relauncher-1.1.4*", "`FermiumBooter-*"],
    },
    # SkyFactory 4 4.2.4 (CurseForge 296062 / 3565683): Rongmario's gist's removals and replacements are applied in the
    # staged directory itself (.facet-work/modpack-sf4/SUBSTITUTIONS.md), so nothing is excluded at leg time.
    "sf4": {
        "instance": lambda root: Path.home() / ".local/share/PrismLauncher/instances/facet-sf4-4.2.4",
        "staged": lambda root: root / ".facet-work/modpack-sf4/staged/mods",
        "exclude": [],
    },
    # All the Mods 3 6.1.1 (CurseForge 269708 / 3615258): the gist's removals and additions are applied in the staged
    # directory (.facet-work/modpack-atm3/SUBSTITUTIONS.md).
    "atm3": {
        "instance": lambda root: Path.home() / ".local/share/PrismLauncher/instances/facet-atm3-6.1.1",
        "staged": lambda root: root / ".facet-work/modpack-atm3/staged/mods",
        "exclude": [],
    },
    # RLCraft 2.9.3 (CurseForge 285109 / 4612979): the gist's removals, additions and updates are applied in the
    # staged directory (.facet-work/modpack-rlcraft/SUBSTITUTIONS.md).
    "rlcraft": {
        "instance": lambda root: Path.home() / ".local/share/PrismLauncher/instances/facet-rlcraft-2.9.3",
        "staged": lambda root: root / ".facet-work/modpack-rlcraft/staged/mods",
        "exclude": [],
    },
    # SevTech: Ages 3.2.3 (CurseForge 268208 / 3569915): the gist's removals, additions and updates are applied in the
    # staged directory (.facet-work/modpack-sevtech/SUBSTITUTIONS.md).
    "sevtech": {
        "instance": lambda root: Path.home() / ".local/share/PrismLauncher/instances/facet-sevtech-3.2.3",
        "staged": lambda root: root / ".facet-work/modpack-sevtech/staged/mods",
        "exclude": [],
    },
    # Nomifactory CEu 1.7.7 (GitHub release Nomi-CEu/Nomi-CEu 1.7.7): the gist's changes are applied in the staged
    # directory (.facet-work/modpack-nomi/SUBSTITUTIONS.md).
    "nomi": {
        "instance": lambda root: Path.home() / ".local/share/PrismLauncher/instances/facet-nomi-1.7.7",
        "staged": lambda root: root / ".facet-work/modpack-nomi/staged/mods",
        "exclude": [],
    },
    # Project Ozone 3 3.4.11F (CurseForge 256289 / 4345063): the gist's changes are applied in the staged directory
    # (.facet-work/modpack-po3/SUBSTITUTIONS.md).
    "po3": {
        "instance": lambda root: Path.home() / ".local/share/PrismLauncher/instances/facet-po3-3.4.11F",
        "staged": lambda root: root / ".facet-work/modpack-po3/staged/mods",
        "exclude": [],
    },
    # Supersymmetry 0.2.0.2 (Cleanroom 0.7.14 + relauncher, 188 mods): the Cleanroom 0.7 migration changes are
    # applied in the staged directory (.facet-work/modpack-susy/SUBSTITUTIONS.md). The instance is a dedicated
    # clone with an empty minecraft/mods: the pack jars arrive from `staged` at leg time, exactly as e2ee does it,
    # and modpack-reverify.sh writes saves/facet-gen into this instance - so it must never be the instance the
    # KPI world legs run on (ITEM362-PLAN-2026-11-18.md §5.2). The staged pack still ships Custom Loading Screen
    # 1.5.9, which Facet refuses at startup, so it is excluded at leg time like e2ee's copy (item 634).
    "susy": {
        "instance": lambda root: Path.home() / ".local/share/PrismLauncher/instances/facet-susy-0.2.0.2",
        "staged": lambda root: root / ".facet-work/modpack-susy/staged/mods",
        "exclude": ["CustomLoadingScreen-*"],
    },
}


class LegError(Exception):
    pass


@dataclass
class Plan:
    root: Path
    leg: str
    mode: str
    gpu: str
    duration: int
    paths: dict[str, Path]
    renderer: Path
    fixture: Path
    required_gpu: str
    command: list[str]
    environment: dict[str, str]
    manifest: dict
    reference_renderer: bool = False
    jfr: dict | None = None
    harness_file: Path | None = None
    harness_properties: str = ""


# The harness keys whose -D form the 2026-11-20 flag consolidation retired: the validation client's
# whole namespace, the renderer's harness switches, and the two debug traces the gate legs use. A leg
# names them in the harness file instead (HarnessConfig reads facet-harness.properties from the game
# directory). Every other -D - the renderer's diagnostic long tail, the patch switches, the bench
# harness's own namespace - still goes to the JVM as an argument, unchanged.
# scripts/tests/test_gv_leg_harness_keys.py pins this table's completeness against the Java readers:
# a renderer-side HarnessConfig key with no row here keeps its -D as a plain JVM argument that its
# reader never sees, so the leg's control silently does nothing (bughunt 09-06).
HARNESS_KEYS = {
    "facet.vulkan.validation": "vulkanValidation",
    "facet.vulkan.presentReadback": "presentReadback",
    "facet.vulkan.presentedDumpEvery": "presentedDumpEvery",
    "facet.vulkan.frameBudget": "frameBudget",
    "facet.vulkan.frameBudgetFrames": "frameBudgetFrames",
    "facet.vulkan.frameBudgetLines": "frameBudgetLines",
    "facet.vulkan.frameStats": "frameStats",
    "facet.vulkan.batchTimings": "batchTimings",
    "facet.vulkan.appendCensus": "appendCensus",
    "facet.vulkan.gpuPassTimings": "gpuPassTimings",
    "facet.vulkan.memoryBudget": "memoryBudget",
    "facet.vulkan.scene": "scene",
    "facet.vulkan.loopSpan": "loopSpan",
    "facet.vulkan.otherSplit": "otherSplit",
    "facet.vulkan.presentInterval": "presentInterval",
    "facet.vulkan.frameDumpDir": "frameDumpDir",
    "facet.vulkan.frameDumpEvery": "frameDumpEvery",
    "facet.vulkan.frameDumpCount": "frameDumpCount",
    "facet.vulkan.tickTimings": "tickTimings",
    "facet.vulkan.tickTimingsFrom": "tickTimingsFrom",
    "facet.vulkan.tickTimingsTo": "tickTimingsTo",
    "facet.vulkan.tickSplit2": "tickSplit2",
    "facet.vulkan.tickTimingsCpu": "tickTimingsCpu",
    "facet.vulkan.serverTickTimings": "serverTickTimings",
    "facet.vulkan.serverTickTimingsCpu": "serverTickTimingsCpu",
    "facet.vulkan.serverTickTimingsFrom": "serverTickTimingsFrom",
    "facet.vulkan.serverTickTimingsTo": "serverTickTimingsTo",
    "facet.vulkan.passSplit": "passSplit",
    "facet.vulkan.acceptFlush": "acceptFlush",
    "facet.vulkan.passSplitCpu": "passSplitCpu",
    "facet.vulkan.passSplitMicros": "passSplitMicros",
    "facet.vulkan.brackets": "brackets",
    "facet.vulkan.passCounts": "passCounts",
    "facet.vulkan.tickSplitFrames": "tickSplitFrames",
    "facet.vulkan.tickPercentiles": "tickPercentiles",
    "facet.vulkan.tickPercentileFrames": "tickPercentileFrames",
    "facet.vulkan.warmFromTick": "warmFromTick",
    "facet.vulkan.warmToTick": "warmToTick",
    "facet.vulkan.dumpTextures": "dumpTextures",
    "facet.vulkan.dumpTexturesEvery": "dumpTexturesEvery",
    "facet.vulkan.dumpLoadingProgress": "dumpLoadingProgress",
    "facet.vulkan.commandBufferTargets": "commandBufferTargets",
    "facet.vulkan.failImmediateSubmits": "failImmediateSubmits",
    "facet.vulkan.legacyProbeBool": "legacyProbeBool",
    "facet.vulkan.legacyProbeCount": "legacyProbeCount",
    "facet.vulkan.legacyProbeDir": "legacyProbeDir",
    "facet.vulkan.legacyProbeLong": "legacyProbeLong",
    "facet.vulkan.legacyProbeText": "legacyProbeText",
    "facet.vulkan.controlProbeBool": "controlProbeBool",
    "facet.vulkan.controlProbeCount": "controlProbeCount",
    "facet.vulkan.controlProbeDir": "controlProbeDir",
    "facet.vulkan.controlProbeLong": "controlProbeLong",
    "facet.vulkan.oneProbeBool": "oneProbeBool",
    "facet.debug.markTrace": "markTrace",
}


def harness_short_key(key: str) -> str | None:
    """The harness-file key for a -D argument name, or None if the argument is not a harness key."""
    name = key[2:] if key.startswith("-D") else key
    if name == "facet.validation":
        return None  # The master switch itself stays a JVM argument.
    if name.startswith("facet.validation."):
        return name[len("facet.validation."):]
    return HARNESS_KEYS.get(name)


def sha256(path: Path) -> str:
    result = hashlib.sha256()
    with path.open("rb") as stream:
        for block in iter(lambda: stream.read(1024 * 1024), b""):
            result.update(block)
    return result.hexdigest()


def require_dir(path: Path) -> Path:
    if not path.is_dir():
        raise LegError(f"missing directory: {path}")
    return path.resolve()


def require_file(path: Path) -> Path:
    if not path.is_file():
        raise LegError(f"missing file: {path}")
    return path.resolve()


def jars_in(path: Path) -> list[Path]:
    require_dir(path)
    jars = sorted(p for p in path.glob("*.jar") if p.is_file())
    if not jars:
        raise LegError(f"no JARs in {path}")
    return jars


def one_jar(directory: Path, pattern: str) -> Path:
    matches = sorted(p for p in directory.glob(pattern) if p.is_file())
    if len(matches) != 1:
        raise LegError(f"expected exactly one {pattern} in {directory}, found {len(matches)}")
    return matches[0]


def git_state(root: Path) -> dict:
    def git(*args):
        try:
            done = subprocess.run(["git", "-C", str(root), *args], capture_output=True,
                                  text=True, timeout=5)
            return done.stdout.strip() if done.returncode == 0 else None
        except (OSError, subprocess.TimeoutExpired):
            return None
    dirty = git("status", "--porcelain")
    return {"head": git("rev-parse", "HEAD"), "dirty": bool(dirty) if dirty is not None else None,
            "dirtyFiles": dirty.splitlines() if dirty is not None else None}


def foundation_pids() -> list[int]:
    """Fail fast for an unmanaged client; the harness still arbitrates tracked clients."""
    pids = []
    for process in Path("/proc").glob("[0-9]*"):
        try:
            if b"foundation.boot.Foundation" in (process / "cmdline").read_bytes().split(b"\0"):
                pids.append(int(process.name))
        except (OSError, ValueError):
            pass  # A process can exit between directory enumeration and reading cmdline.
    return pids


def jfr_spec() -> dict | None:
    """Parse ``FACET_LEG_JFR=delay=SECONDS,duration=SECONDS,path=FILE``, or ``None`` when unset.

    Why this exists rather than ``-XX:StartFlightRecording``: that option reaches both the Java 8 launcher and the
    Cleanroom relauncher, and both write the same file. The launcher exits last, so its recording - two idle threads
    and no Java samples - overwrites the game's. Measured on leg ``r45a-accept``: the file held 1031 samples, all of
    them ``AWT-XAWT`` and ``process reaper``, and ``jdk.ExecutionSample`` was 0 while the client thread was rendering
    a world. Attaching with ``jcmd`` to the process that owns the run directory records the thread the profile is
    about; the same leg re-run that way (``r45b-accept``) gave 1824 client-thread samples in 45 s.
    """
    raw = os.environ.get("FACET_LEG_JFR", "").strip()
    if not raw:
        return None
    fields = {}
    for part in raw.split(","):
        key, separator, value = part.partition("=")
        key = key.strip()
        if not separator or key not in ("delay", "duration", "path"):
            raise LegError("FACET_LEG_JFR must be delay=SECONDS,duration=SECONDS,path=FILE")
        if key in fields:
            raise LegError(f"FACET_LEG_JFR names {key} twice")
        fields[key] = value.strip()
    if set(fields) != {"delay", "duration", "path"}:
        raise LegError("FACET_LEG_JFR needs delay, duration and path")
    try:
        delay = int(fields["delay"])
        duration = int(fields["duration"])
    except ValueError:
        raise LegError("FACET_LEG_JFR delay and duration must be whole seconds")
    if delay < 1 or duration < 1:
        raise LegError("FACET_LEG_JFR delay and duration must be at least one second")
    path = Path(fields["path"])
    if not path.is_absolute():
        raise LegError("FACET_LEG_JFR path must be absolute")
    if os.path.lexists(path):
        raise LegError(f"JFR output already exists; preserve it and choose a fresh path: {path}")
    return {"delay": delay, "duration": duration, "path": str(path)}


def game_pid(plan: Plan) -> int | None:
    """The JVM whose command line names this leg's run directory, preferring the one that renders.

    The launcher and the relauncher both carry the run directory. The relauncher is the process that loads
    Foundation and renders (it has no child JVM of its own), so it is the one a recording belongs in.
    """
    marker = str(plan.paths["game"])
    found = []
    for process in Path("/proc").glob("[0-9]*"):
        try:
            cmdline = (process / "cmdline").read_bytes().replace(b"\0", b" ").decode("utf-8", "replace")
        except OSError:
            continue
        if marker in cmdline and "bin/java" in cmdline:
            found.append((b"RelaunchMainWrapper" in cmdline.encode("utf-8", "replace"), int(process.name)))
    return max(found)[1] if found else None


def jfr_attach(plan: Plan) -> dict:
    """Start the recording in the game JVM; returns what happened and never raises.

    A profile that cannot start is a fact about the leg's evidence, not a reason to fail an acceptance run: the
    caller records this dict in the result so a leg whose recording is missing says so instead of leaving an empty
    file to be read as "nothing was running".
    """
    spec = plan.jfr
    if spec is None:
        return {"started": False, "reason": "no FACET_LEG_JFR"}
    pid = game_pid(plan)
    if pid is None:
        return {"started": False, "reason": "no process owns the run directory yet"}
    try:
        java = Path(f"/proc/{pid}/exe").resolve()
    except OSError as error:
        return {"started": False, "pid": pid, "reason": f"cannot resolve the game JVM's own java: {error}"}
    jcmd = java.parent / "jcmd"
    if not jcmd.is_file():
        return {"started": False, "pid": pid, "reason": f"no jcmd beside the game JVM: {jcmd}"}
    command = [str(jcmd), str(pid), "JFR.start", f"name={plan.leg}", "settings=profile",
               f"duration={spec['duration']}s", f"filename={spec['path']}"]
    try:
        done = subprocess.run(command, capture_output=True, text=True, timeout=60)
    except (OSError, subprocess.SubprocessError) as error:
        return {"started": False, "pid": pid, "reason": f"jcmd failed: {error}"}
    return {"started": done.returncode == 0, "pid": pid, "command": command,
            "output": (done.stdout + done.stderr).strip()[:400]}


# The gate leg tick-attribution bundle (q-facet-v040-2570, brief: facet-tickseat-0415 RESULT S4).
# A leg whose name carries "gate" is a release-gate measurement: its warm-window tick-frame
# residual (gate2rem7: TickFrame P95 - PlainFrame P95 = +15.462 ms, of which ~+10.2 ms was
# unattributable) can only be attributed when the tick instruments are on. They were not in
# gate2rem7's bundle, so the residual stayed unmeasured rather than zero. Gate legs therefore
# get the tick instruments by default here - the instruments themselves (TickTimings,
# FrameTailTimings) are unchanged; this only arms and transcribes them. A key the caller named
# explicitly always wins over the bundle default.
GATE_TICK_HARNESS_DEFAULTS = {
    "tickTimings": "true",
    "tickSplit2": "true",
    "tickTimingsCpu": "true",
    # TickTimings' own default window is [400,600); the gate warm window is worldTicks 400-650.
    "tickTimingsFrom": "400",
    "tickTimingsTo": "650",
    # FrameTailTimings only measures on a run that already pays for the frame budget.
    "frameBudget": "true",
    # FramePassTimings prints FACET_FRAME_TICK_PERCENTILES only when its percentile buffer
    # fills, and the buffer size defaults to 4 096 frames (tickPercentileFrames). A gate leg
    # presents fewer frames than that - gateleg-0430 (tip def570940f, 2026-12-24) presented
    # 2 329 - so with the shipping default the report can never print and the gate postcheck
    # fails the leg for a missing line the run was never able to produce. The bundle therefore
    # arms the report itself and sizes the buffer to a population a gate leg actually files:
    # the percentile computation is untouched, only the population it runs over is the
    # harness's own tickPercentileFrames parameter set to a reachable size.
    "tickPercentiles": "true",
    "tickPercentileFrames": "1024",
}
# FrameTailTimings is armed by a probe token, not a harness key; its warm-tick is aligned to
# the gate window's first tick so warm rows draw on the dedicated warm line budget.
GATE_FRAME_TAIL_PROBES = "facet.vulkan.frameTail,facet.vulkan.frameTailWarmTick=400"
# Evidence lines a gate leg's console must carry for its RESULT/extract transcription to be
# complete. gate2rem7's extract missed FACET_FRAME_TICK_PERCENTILES entirely and, with the
# tick instruments off, had no SPLIT2 / FRAME_TAIL rows at all.
GATE_EVIDENCE_TAGS = ("FACET_TICK_SPLIT", "FACET_TICK_SPLIT2", "FACET_FRAME_TAIL",
                      "FACET_FRAME_TICK_PERCENTILES")


def is_gate_leg(leg: str) -> bool:
    return "gate" in leg


def apply_gate_instruments(leg: str, harness_entries: dict, kept_extras: list) -> bool:
    """Arm the gate tick-attribution bundle in place; True when the leg is a gate leg."""
    if not is_gate_leg(leg):
        return False
    for key, value in GATE_TICK_HARNESS_DEFAULTS.items():
        harness_entries.setdefault(key, value)
    for i, arg in enumerate(kept_extras):
        if arg.startswith("-Dfacet.debug.probes="):
            tokens = arg.partition("=")[2]
            if "facet.vulkan.frameTail" not in tokens:
                kept_extras[i] = arg + "," + GATE_FRAME_TAIL_PROBES
            return True
    kept_extras.append("-Dfacet.debug.probes=" + GATE_FRAME_TAIL_PROBES)
    return True


def missing_gate_evidence(console: str) -> list[str]:
    """Gate evidence tags absent from a run's console text (empty list = transcription complete)."""
    return [tag for tag in GATE_EVIDENCE_TAGS
            if not re.search(re.escape(tag) + r"(?![A-Z0-9_])", console)]


def make_plan(leg: str, jar_dir: Path, mode: str, gpu: str, duration: int,
              extras: list[str], *, root: Path | None = None) -> Plan:
    if sys.platform != "linux":
        raise LegError("the native validation launcher and owned-child supervision require Linux")
    if not re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9_-]{0,63}", leg):
        raise LegError("LEG must be 1-64 ASCII letters/digits/_/-, starting with a letter or digit")
    if type(duration) is not int or duration <= 0:
        raise LegError("duration must be a positive integer number of seconds")
    if mode not in ("cohort", "plain", "e2e", "recipe", "world") or gpu not in ("amd", "intel"):
        raise LegError("unknown mode or GPU")
    # Parsed before any artifact is reserved, so a malformed profile request fails the leg before it costs a run.
    jfr = jfr_spec()
    harness_entries: dict[str, str] = {}
    kept_extras: list[str] = []
    for arg in extras:
        # -XX: is part of the allowlist because profiling needs it: a JFR recording is started with
        # -XX:StartFlightRecording=..., and attributing sub-microsecond work with homemade brackets stopped working
        # once the brackets' own cost was the size of the thing being measured. The shape is still checked - a complete
        # option with a value, never a bare flag - so a typo cannot silently be passed to the JVM as something else.
        if "\0" in arg or not (re.fullmatch(r"-D[A-Za-z0-9_.-]+(?:=.*)?", arg, re.DOTALL)
                                 or (arg.startswith("-X") and len(arg) > 2 and not arg.startswith("-XX:"))
                                 or re.fullmatch(r"-XX:(?:[+-][A-Za-z][A-Za-z0-9_]+|[A-Za-z][A-Za-z0-9_]+=.+)", arg, re.DOTALL)):
            raise LegError(f"extra JVM argument must be a complete -Dname[=value], -X... or -XX:Name=value "
                           f"argument: {arg!r}")
        key, _, value = arg.partition("=")
        if key == "-Dfacet.validation.presentedDumpEvery":
            raise LegError("unknown facet.validation.presentedDumpEvery; use presentedDumpEvery=0 in the harness "
                           "file (the cadence is the renderer-side key, formerly -Dfacet.vulkan.presentedDumpEvery)")
        if key == "-Dfacet.validation" and value.lower() != "true":
            raise LegError("this native acceptance runner requires -Dfacet.validation=true")
        short = harness_short_key(key)
        if short is not None:
            # A harness key named the old way is translated into the harness file the runner seeds, and
            # is not passed to the JVM: since the consolidation the -D form is inert, and keeping it in
            # the argument list would record a control the run never felt. The two measurement opt-outs
            # live here too, as file entries: vulkanValidation=false (the correctness arms keep the layer
            # on - that is where the VUID evidence comes from - while the shipping configuration has it
            # off; measured on the standard scene it costs 6.6 ms of an 11.0 ms frame) and
            # presentReadback=false (the profile's readback is a GPU sync and a full 1280x720 readback
            # per present, 16% of the client thread's samples in JFR). A performance arm turns both off
            # and checks its picture through the requested dump instead; the numbers from such a leg have
            # to be labelled as the shipping arm.
            if short == "dumpPresentedImage" and value.lower() != "true":
                raise LegError("this native acceptance runner requires the presented dump "
                               "(dumpPresentedImage=true in the harness profile)")
            harness_entries[short] = value
            continue
        kept_extras.append(arg)
    root = require_dir(root or Path(os.environ.get("FACET_ROOT", Path(__file__).resolve().parent.parent)))
    gv = root / ".gv-verify"
    if gv.is_symlink():
        raise LegError(f"artifact directory must not be a symlink: {gv}")
    require_dir(gv)
    harness = require_file(root / "scripts/prism_validation.py")
    headless = require_file(root / "scripts/headless_wayland.py")
    # The Vulkan bindings jar must be the LWJGL version the instance actually runs: Cleanroom 0.7 ships 3.4.3 and
    # exposes no GL, while 0.6 ships 3.4.1. The default is 3.4.3: Facet refuses 0.6 hosts, and with a 3.4.1 binding a
    # 0.7 instance that does not ship its own (cleanroom-0.7.11-alpha, leg r71-light-amd) never created the renderer -
    # validation needs VkDebugUtilsMessengerCallbackEXTI - and timed out with MISSING_REPORT.
    library = require_file(Path(os.environ.get("FACET_LEG_LWJGL_VULKAN", str(gv / "lib/lwjgl-vulkan-3.4.3.jar"))))
    # Extra classpath jars for one leg, for features whose bindings the validated installation does not ship yet (the
    # in-process GLSL compiler is the first): `FACET_LEG_EXTRA_LIBS` is a colon-separated list, kept out of the
    # standard set so a normal leg's classpath stays exactly what the product would have.
    extra_libraries = [Path(p) for p in os.environ.get("FACET_LEG_EXTRA_LIBS", "").split(":") if p.strip()]
    for extra in extra_libraries:
        require_file(extra)
    jar_dir = require_dir(jar_dir)
    # The renderer can be replaced by an external jar for a reference arm: the same pack, scene, camera and fixture, with
    # Celeritas in place of this renderer, so a gate for a modpack world is calibrated from the reference that actually
    # draws it rather than from the flat fixture scene. The jar is named as it is - the harness only stages it - and the
    # leg is labelled by the caller (a "glref" prefix), which is what keeps the two arms apart in the evidence.
    reference_renderer = os.environ.get("FACET_LEG_REFERENCE_RENDERER", "").strip()
    if reference_renderer:
        renderer = require_file(Path(reference_renderer))
    else:
        renderer = one_jar(jar_dir, RENDERER)
        # A broader family match catches stale/renamed renderer builds, not only the chosen version family.
        if len(list(jar_dir.glob("facet-forge-*.jar"))) != 1:
            raise LegError(f"multiple or non-packaged renderer JARs in {jar_dir}")
    fixture = one_jar(jar_dir, FIXTURE)
    defaults = {
        "cohort": Path.home() / ".local/share/PrismLauncher/instances/cleanroom-0.6.13-alpha",
        # The instance the passing E2E legs used (e2e-amd-r3, e2e-intel-r1); the old "-no-stellar-parallel" copy is gone.
        "e2e": root / ".facet-work/modpack-p0/prism-e2e-private/instances/e2e-1.93a",
        "recipe": root / ".facet-work/modpack-p0/recipe-profile/instances/rlcraft-2.9.3-recipe",
        # The standard real-world profile: the clone of the cohort instance that carries the distributed map
        # (QMAGNET's Test Map) as the save "qmagnet". Clone it and install the map as that save to reproduce.
        "world": Path.home() / ".local/share/PrismLauncher/instances/facet-world-accept",
    }
    # E2E-E (a superset of E2E) runs as the `e2e` mode with its own instance, staged jars and exclusions. One switch
    # selects all three, so a leg cannot pair E2E-E's instance with E2E's jars; each variable still overrides its part.
    e2e_pack = os.environ.get("FACET_E2E_PACK", "e2e").strip() or "e2e"
    if e2e_pack not in E2E_PACKS:
        raise LegError(f"FACET_E2E_PACK must be one of {sorted(E2E_PACKS)}, not {e2e_pack!r}")
    if mode == "e2e":
        defaults["e2e"] = E2E_PACKS[e2e_pack]["instance"](root)
    profile = "cohort" if mode == "plain" else mode
    instance = require_dir(Path(os.environ.get(f"FACET_INSTANCE_{profile.upper()}", defaults[profile])))
    require_file(instance / "mmc-pack.json")
    require_file(instance / "instance.cfg")
    require_dir(instance / "minecraft/mods")
    supplemental = ["resources", "structures", "scripts"] if mode == "recipe" else []
    # The pack's own content directories (`resources` carries its GUI/menu textures, sounds and lang files, and a
    # ResourceLoader-style mod serves the folder as a resource pack). Only `recipe` carried them before, so a scene
    # opened on a pack instance saw a directory the game reads but the leg had left behind: measured 2026-11-02, the
    # videoSettings frame on the Supersymmetry clone drew the missing-texture checker for the whole background because
    # `supersymmetry:menu_background/gui.png` (in `resources/`) was absent, and the run logged the failed load. A
    # requested directory that the source profile does not have is refused before anything is created, so the leg
    # cannot silently run without the content it says it needs.
    for name in shlex.split(os.environ.get("FACET_LEG_COPY_PACK_DIRS", "")):
        if name not in COPYABLE_PACK_DIRS:
            raise LegError("FACET_LEG_COPY_PACK_DIRS accepts only " + ", ".join(COPYABLE_PACK_DIRS)
                           + f"; refused: {name}")
        if name not in supplemental:
            supplemental.append(name)
    for name in supplemental:
        require_dir(instance / "minecraft" / name)
    mods = [renderer, fixture]
    instance_exclusions = ["facet-*pre-stub-changes.jar"]
    # A pack mod can make an otherwise valid scene unjudgeable by replacing the screen it drives: measured 2026-11-02,
    # the Supersymmetry clone's TipTheScales answers the Video Settings button with its own screen, so the videoSettings
    # scene's precondition ("the screen has to be a GuiVideoSettings") fails before its capture. Excluding the replacement
    # is what makes the scene measurable on the pack instance the symptom was reported on. Patterns are shell-quoted so a
    # list stays one variable, and they apply to the isolated copy only - the source instance is never modified.
    for pattern in shlex.split(os.environ.get("FACET_LEG_EXCLUDE_INSTANCE_MODS", "")):
        if pattern:
            instance_exclusions.append(pattern)
    if mode == "cohort":
        mods.extend(jars_in(root / ".facet-work/modcohort"))
        if os.environ.get("CLASH_DIR"):
            mods.extend(jars_in(Path(os.environ["CLASH_DIR"])))
    if mode == "e2e":
        # E2E_STAGED_MODS selects another pack's jars (E2E-E) for the same mode and checks.
        pack = E2E_PACKS[e2e_pack]
        staged = jars_in(Path(os.environ.get("E2E_STAGED_MODS", pack["staged"](root))))
        exclusions = ["[Nn]othirium-*", "[Nn]aughthirium-*", *pack["exclude"],
                      *shlex.split(os.environ.get("E2E_EXCLUDE", ""))]
        # Filtering supplied mods alone is insufficient: the harness also copies
        # source-instance mods. Exclude the replaced renderers from BOTH inputs.
        instance_exclusions.extend(exclusions)
        staged = [p for p in staged if not any(fnmatch.fnmatchcase(p.name, pattern) for pattern in exclusions)]
        if not staged:
            raise LegError("e2e exclusions left no staged pack JARs")
        mods.extend(staged)
    if len({p.name for p in mods}) != len(mods):
        raise LegError("supplied JARs have colliding filenames")
    if any(fnmatch.fnmatchcase(p.name, "facet-forge-*.jar") or fnmatch.fnmatchcase(p.name, FIXTURE)
           for p in mods[2:]):
        raise LegError("pack inputs contain another renderer or validation fixture")
    paths = {"game": gv / f"run-{leg}", "output": gv / f"{leg}.out",
             "runtimeLock": gv / f"{leg}-lock.json", "manifest": gv / f"{leg}-manifest.json",
             "result": gv / f"{leg}-result.json"}
    for path in paths.values():
        if os.path.lexists(path):
            raise LegError(f"artifact already exists; preserve it and choose a fresh LEG: {path}")
    busy = foundation_pids()
    if busy:
        raise LegError(f"another Foundation client is running (pids {busy}); no client was launched")
    environment = os.environ.copy()
    window_system = os.environ.get("FACET_LEG_WINDOW_SYSTEM", "x11").strip().lower() or "x11"
    if window_system not in ("x11", "wayland"):
        raise LegError("FACET_LEG_WINDOW_SYSTEM must be x11 or wayland")
    environment["SDL_VIDEODRIVER"] = window_system
    # The canonical script imports its sibling helper. Never prepend a stale .gv-verify module copy.
    environment.pop("PYTHONPATH", None)
    environment.pop("MESA_VK_DEVICE_SELECT", None)
    if gpu == "intel":
        environment["DRI_PRIME"] = "pci-0000_00_02_0!"
        render_node, required_gpu = "/dev/dri/by-path/pci-0000:00:02.0-render", intel_required_gpu()
    else:
        environment.pop("DRI_PRIME", None)
        render_node, required_gpu = "/dev/dri/by-path/pci-0000:03:00.0-render", "RX 6400"
    # The real-world mode drives the fixture's own world scene, which names its map, its spawn pose and its render
    # distance; every other mode keeps the flat acceptance scene.
    scene = "world" if mode == "world" else "terrain"
    # The standard leg's harness settings are the HarnessConfig profile; the file this runner seeds
    # names only what is this leg's own - the scene it drives and where its frame dumps land - plus any
    # harness keys its extra arguments named (an extra naming one wins over the mode's own scene). The
    # launch surface is the one master switch.
    apply_gate_instruments(leg, harness_entries, kept_extras)
    harness_entries = {"scene": scene, "frameDumpDir": str(paths["game"] / "framedump"), **harness_entries}
    harness_properties = "".join(f"{name}={value}\n" for name, value in harness_entries.items())
    harness_file = gv / f"{leg}-harness.properties"
    jvm_args = (["-Xmx5g"] if mode in ("e2e", "recipe") else []) + [
        "-Dfml.readTimeout=120",
        "-Dfacet.validation=true",
        *kept_extras,
    ]
    command = [sys.executable, "-B", "-E", str(harness), str(instance), "--output", str(paths["runtimeLock"]),
               "--game-dir", str(paths["game"]), "--library", str(library), "--slot-wait", str(SLOT_WAIT),
               "--harness-file", str(harness_file)]
    # A different drawable size, for asking whether a frame is bound by the GPU or by the render thread: the calibration
    # is 1280x720, so this is for legs that measure rather than accept, and unset keeps the calibrated size.
    window_size = os.environ.get("FACET_LEG_WINDOW_SIZE", "").strip()
    if window_size:
        if not re.fullmatch(r"[0-9]{3,4}x[0-9]{3,4}", window_size):
            raise LegError("FACET_LEG_WINDOW_SIZE must look like 1280x720")
        command.extend(["--window-size", window_size])
    options_file = os.environ.get("FACET_LEG_SEED_OPTIONS", "").strip()
    seeded_options = require_file(Path(options_file)) if options_file else None
    if seeded_options is not None:
        command.extend(["--seed-options", str(seeded_options)])
    for extra in extra_libraries:
        command.extend(["--library", str(extra)])
    for pattern in instance_exclusions:
        command.extend(["--exclude-instance-mod", pattern])
    for mod in mods:
        command.extend(["--mod", str(mod)])
    for name in supplemental:
        command.extend(["--copy-pack-dir", name])
    command.extend(f"--jvm-arg={arg}" for arg in jvm_args)
    if window_system == "x11":
        command.append("--force-x11")
    # --fetch-missing-libraries: the cohort and world profiles are clones whose minecraft/libraries is not complete
    # (the sources stage libraries through the launcher, not through the instance directory). Without it the run dies in
    # ForgeHooksClient.<clinit> with NoClassDefFoundError: org/lwjgl/BufferUtils before any renderer code runs, which was
    # measured on 0.7.11 with the plain and world modes on 2026-10-31 - a launch failure, not a gate failure.
    command.extend(["--run", "--validate", "--fetch-missing-libraries", "--duration", str(duration), "--headless",
                    "--render-node", render_node, "--require-gpu", required_gpu])
    if reference_renderer:
        command.append("--reference-renderer")
    artifacts = {name: {"source": str(path), "sha256": sha256(path)} for name, path in
                 (("renderer", renderer), ("fixture", fixture), ("harness", harness), ("headless", headless))}
    if seeded_options is not None:
        artifacts["seedOptions"] = {"source": str(seeded_options), "sha256": sha256(seeded_options)}
    dependencies = [{"path": f"mods/{p.name}", "source": str(p.resolve()), "sha256": sha256(p)} for p in mods]
    dependencies.append({"path": f"test-libraries/{library.name}", "source": str(library), "sha256": sha256(library)})
    manifest = {"schemaVersion": 1, "scope": "renderer input provenance; not an acceptance verdict",
                "rendererKind": "opengl-reference" if reference_renderer else "native-vulkan",
                "leg": leg, "mode": mode, "gpu": gpu, "windowSystemRequested": window_system,
                "durationSeconds": duration, "slotWaitSeconds": SLOT_WAIT,
                "sourceInstance": str(instance), "isolatedGameDirectory": str(paths["game"]),
                "artifacts": artifacts, "dependencies": dependencies, "git": git_state(root),
                "instanceModExclusions": instance_exclusions, "copyPackDirs": supplemental,
                "jvmArgs": jvm_args, "harnessProperties": harness_entries, "command": command, "jfrAttach": jfr,
                "deviceEnvironment": {key: environment.get(key) for key in
                                      ("DRI_PRIME", "MESA_VK_DEVICE_SELECT", "SDL_VIDEODRIVER")}}
    return Plan(root, leg, mode, gpu, duration, paths, renderer, fixture, required_gpu, command, environment, manifest,
                bool(reference_renderer), jfr, harness_file, harness_properties)


def json_object(path: Path) -> dict:
    with path.open(encoding="utf-8") as stream:
        value = json.load(stream)
    if not isinstance(value, dict):
        raise LegError(f"JSON is not an object: {path}")
    return value


def write_json_new(path: Path, value: dict) -> None:
    with path.open("x", encoding="utf-8") as stream:
        stream.write(json.dumps(value, indent=2) + "\n")


def copied_artifacts(plan: Plan) -> list[dict]:
    mods = plan.paths["game"] / "mods"
    result = []
    renderer_pattern = plan.renderer.name if plan.reference_renderer else "facet-forge-*.jar"
    for role, source, pattern in (("renderer", plan.renderer, renderer_pattern),
                                  ("fixture", plan.fixture, FIXTURE)):
        matches = list(mods.rglob(pattern)) if mods.is_dir() else []
        if len(matches) != 1 or matches[0].name != source.name:
            raise LegError(f"run-directory {role} count/name mismatch: {[p.name for p in matches]}")
        path = matches[0]
        if path.is_symlink() or not path.resolve().is_relative_to(plan.paths["game"]):
            raise LegError(f"run-directory {role} is not a contained copied file")
        measured = sha256(path)
        if measured != plan.manifest["artifacts"][role]["sha256"]:
            raise LegError(f"run-directory {role} SHA-256 mismatch")
        result.append({"role": role, "path": str(path.relative_to(plan.paths["game"])), "sha256": measured})
    return result


def png_dimensions(path: Path) -> tuple[int, int]:
    """Check PNG chunks/CRC and the complete deflate stream, not just its signature."""
    if path.stat().st_size > 64 * 1024 * 1024:
        raise LegError("picture PNG exceeds the 64 MiB evidence limit")
    data = path.read_bytes()
    if data[:8] != b"\x89PNG\r\n\x1a\n":
        raise LegError("picture is not a PNG")
    offset, header, compressed, ended = 8, None, bytearray(), False
    while offset + 12 <= len(data):
        length, kind = struct.unpack_from(">I4s", data, offset)
        end = offset + 12 + length
        if end > len(data):
            raise LegError("truncated PNG chunk")
        payload = data[offset + 8:end - 4]
        if binascii.crc32(kind + payload) & 0xffffffff != struct.unpack_from(">I", data, end - 4)[0]:
            raise LegError("PNG chunk CRC mismatch")
        if header is None and kind != b"IHDR":
            raise LegError("PNG has no initial IHDR")
        if kind == b"IHDR":
            if header is not None or length != 13:
                raise LegError("invalid PNG IHDR")
            header = struct.unpack(">IIBBBBB", payload)
        elif kind == b"IDAT":
            compressed.extend(payload)
        elif kind == b"IEND":
            ended = length == 0 and end == len(data)
            break
        offset = end
    if not header or not ended or not compressed:
        raise LegError("incomplete PNG")
    width, height, depth, colour, compression, filtering, interlace = header
    depths = {0: (1, 2, 4, 8, 16), 2: (8, 16), 3: (1, 2, 4, 8), 4: (8, 16), 6: (8, 16)}
    if (not 0 < width <= 16384 or not 0 < height <= 16384 or depth not in depths.get(colour, ())
            or compression != 0 or filtering != 0 or interlace not in (0, 1)):
        raise LegError("unsupported/invalid PNG header")
    channels = {0: 1, 2: 3, 3: 1, 4: 2, 6: 4}[colour]
    passes = ((0, 0, 1, 1),) if not interlace else (
        (0, 0, 8, 8), (4, 0, 8, 8), (0, 4, 4, 8), (2, 0, 4, 4),
        (0, 2, 2, 4), (1, 0, 2, 2), (0, 1, 1, 2))
    rows = []
    for x, y, step_x, step_y in passes:
        columns, count = max(0, (width - x + step_x - 1) // step_x), max(0, (height - y + step_y - 1) // step_y)
        if columns:
            rows.extend([(columns * channels * depth + 7) // 8 + 1] * count)
    expected = sum(rows)
    if expected > 128 * 1024 * 1024:
        raise LegError("PNG decompressed evidence exceeds 128 MiB")
    inflater = zlib.decompressobj()
    raw = inflater.decompress(compressed, expected + 1)
    if len(raw) != expected or not inflater.eof or inflater.unused_data or inflater.unconsumed_tail:
        raise LegError("incomplete or oversized PNG pixel stream")
    position = 0
    for row in rows:
        if raw[position] > 4:
            raise LegError("invalid PNG row filter")
        position += row
    return width, height


def postcheck(plan: Plan, harness_code: int) -> dict:
    result = {"accepted": False, "exitCode": 1, "verdict": "FAILED", "harnessExitCode": harness_code, "problems": []}
    problems = result["problems"]
    try:
        result["copiedArtifacts"] = copied_artifacts(plan)
        if plan.mode == "e2e":
            remaining = [p.name for p in (plan.paths["game"] / "mods").rglob("*.jar")
                         if p.name.lower().startswith(("nothirium-", "naughthirium-"))]
            if remaining:
                problems.append(f"E2E replaced renderer(s) remain in the run: {remaining}")
        runtime = json_object(plan.paths["runtimeLock"])
        process = json_object(plan.paths["game"] / "validation-process.json")
        fixture = json_object(plan.paths["game"] / "logs/facet-validation.json")
        if runtime.get("isolatedGameDirectory") != str(plan.paths["game"]):
            problems.append("runtime-lock game directory does not identify this leg")
        if runtime.get("sourceInstance") != plan.manifest["sourceInstance"]:
            problems.append("runtime-lock source instance differs from the requested instance")
        if runtime.get("effectiveConfig", {}).get("runnerJvmArgs") != plan.manifest["jvmArgs"]:
            problems.append("runtime-lock JVM arguments differ from the requested arguments")
        # What the leg asked the harness to carry, checked against what the run says it carried. A requested
        # directory the run does not report is the ambiguity that produced the missing-texture GUI background: the
        # package's content was named in the request and simply absent from the isolated copy.
        carried = {item.get("name"): item for item in runtime.get("supplementalPackDirs") or []}
        result["copyPackDirs"] = [{"name": name, "files": (carried.get(name) or {}).get("files")}
                                  for name in plan.manifest.get("copyPackDirs") or []]
        for item in result["copyPackDirs"]:
            record = carried.get(item["name"])
            if (record is None or record.get("copied") is not True
                    or not isinstance(record.get("files"), int) or record["files"] <= 0):
                problems.append(f"pack content directory {item['name']} was requested but the run did not carry it")
        for artifact in result["copiedArtifacts"]:
            named = [item for item in runtime.get("testMods", []) if item.get("file") == Path(artifact["path"]).name]
            if len(named) != 1 or named[0].get("sha256") != artifact["sha256"]:
                problems.append(f"runtime-lock {artifact['role']} hash/count mismatch")
        status = fixture.get("status")
        uncalibrated = status == UNCALIBRATED and process.get("fixtureStatus") == status
        result["fixtureStatus"] = status
        allowed_codes = (0, 2) if uncalibrated else (0,)
        if harness_code not in allowed_codes:
            problems.append(f"harness exited {harness_code}")
        if (type(process.get("exitCode")) is not int or process["exitCode"] != 0
                or process.get("endedBy") != "process-exit"
                or type(process.get("validationExitCode")) is not int
                or process["validationExitCode"] not in allowed_codes):
            problems.append("process did not finish with the required validation exit status")
        if (process.get("validationClean") is not True or type(process.get("validationMessageCount")) is not int
                or process["validationMessageCount"] != 0):
            problems.append("validation is dirty or its clean result is missing")
        if process.get("fixtureStatus") != status:
            problems.append("process and fixture statuses disagree")
        if status not in ("PASSED", UNCALIBRATED):
            problems.append("fixture did not produce a passing/calibrated verdict")
        if fixture.get("presentedImageVerdict") != status:
            problems.append("picture verdict does not match the fixture status")
        if not uncalibrated:
            for field in ("sceneGateCalibrated", "sceneGateFloorsEnforced", "sceneCalibrationKeyMatches"):
                if fixture.get(field) is not True:
                    problems.append(f"fixture gate is not established: {field}")
        console = (plan.paths["game"] / "validation-console.log").read_text(errors="replace")
        game_log = plan.paths["game"] / "logs" / "latest.log"
        if game_log.is_file():
            # FML folds System.out into the log4j game log after bootstrap, so the renderer
            # evidence lines (FACET_NATIVE_DEVICE / FACET_VERIFY) live in logs/latest.log,
            # not in the relauncher console. Same isolated run directory, same provenance.
            console += "\n" + game_log.read_text(errors="replace")
        devices = NATIVE_DEVICE.findall(console)
        name, device_uuid = devices[-1] if devices else (None, None)
        if plan.reference_renderer:
            gl_name = fixture.get("glRenderer")
            if (devices or not isinstance(gl_name, str) or plan.required_gpu.lower() not in gl_name.lower()
                    or process.get("glRendererPreflight") != gl_name
                    or process.get("gpuRequirementMet") is not True
                    or process.get("gpuRequirementSource") != "glRendererPreflight"):
                problems.append("reference GL evidence does not establish the requested GPU")
            result["referenceGlRenderer"] = gl_name
        elif (not devices or any(plan.required_gpu.lower() not in item[0].lower() for item in devices)
              or process.get("nativeDeviceName") != name or process.get("nativeDeviceUuid") != device_uuid
              or process.get("gpuRequirementMet") is not True
              or process.get("gpuRequirementSource") != "nativeDeviceName"):
            problems.append("native device evidence does not establish the requested GPU")
        result["nativeDeviceName"] = name
        result["rendererKind"] = "opengl-reference" if plan.reference_renderer else "native-vulkan"
        if not plan.reference_renderer:
            # The loss-counter gate (drawpath audit X-1): the losses this run counted and no gate
            # read - dropped groups, stalled submissions, present failures, native-pass refusals.
            # A reference leg renders with GL, so the renderer's lines are not its evidence.
            loss_problems, loss_breakdown = loss_counter_gate.check(console)
            result["lossCounters"] = loss_breakdown
            problems.extend(loss_problems)
        if is_gate_leg(plan.leg):
            missing = missing_gate_evidence(console)
            if missing:
                problems.append("gate leg tick-attribution evidence is incomplete; "
                                "missing console lines: " + ", ".join(missing))
        if not (plan.paths["game"] / "logs/latest.log").is_file():
            problems.append("the game validation log is missing")
        if type(fixture.get("sceneGuiStage")) is not bool:
            problems.append("fixture does not identify whether the judged scene has a GUI stage")
        stage = "gui" if fixture.get("sceneGuiStage") else "world"
        picture_file = fixture.get(f"pictureFile_{stage}")
        expected_source = "gl-screenshot" if plan.reference_renderer else "presented-dump"
        if (fixture.get("pictureEvidenceSource") != expected_source
                or process.get("pictureEvidenceSource") != expected_source
                or process.get("pictureStage") != stage or process.get("pictureFile") != picture_file
                or process.get("picturePresent") is not True or not isinstance(picture_file, str)):
            raise LegError(f"missing/inconsistent {expected_source} picture evidence")
        relative = Path(picture_file)
        picture = plan.paths["game"] / relative
        if (relative.is_absolute() or ".." in relative.parts or picture.is_symlink()
                or not picture.resolve().is_relative_to(plan.paths["game"])):
            raise LegError("picture path escapes this run")
        result["picture"] = {"path": picture_file, "size": png_dimensions(picture)}
        for role in ("harness", "headless"):
            artifact = plan.manifest["artifacts"][role]
            if sha256(Path(artifact["source"])) != artifact["sha256"]:
                problems.append(f"{role} changed during the leg")
        if not problems:
            result.update(accepted=not uncalibrated, exitCode=2 if uncalibrated else 0,
                          verdict="INCONCLUSIVE" if uncalibrated else "PASSED")
    except (LegError, OSError, ValueError, TypeError, KeyError, AttributeError, zlib.error) as error:
        problems.append(str(error))
    return result


@contextmanager
def child_subreaper():
    """Linux launcher contract: reap orphaned children in our group, never unrelated processes."""
    libc = ctypes.CDLL(None, use_errno=True)
    previous = ctypes.c_int()
    if libc.prctl(37, ctypes.byref(previous), 0, 0, 0) != 0 or libc.prctl(36, 1, 0, 0, 0) != 0:
        raise LegError("cannot enable owned-child reaping on this Linux host")
    try:
        yield
    finally:
        libc.prctl(36, previous.value, 0, 0, 0)


def group_exists(pgid: int) -> bool:
    try:
        os.killpg(pgid, 0)
        return True
    except ProcessLookupError:
        return False


def live_member_states(states: list[str]) -> bool:
    """Whether any of these ``ps`` STAT values is a process that still runs - a zombie (``Z``) has exited."""
    return any(state and not state.startswith("Z") for state in states)


def group_running(pgid: int) -> bool:
    """Whether the group still has a member that has not exited.

    ``killpg(pgid, 0)`` also succeeds for a group whose only members are zombies: exited processes their parent has not
    reaped yet. A defunct Java of the pack's helper was reported as a leftover that way (leg e2ee-n2, after the fixture
    passed), so the group is judged by its members' states.
    """
    if not group_exists(pgid):
        return False
    try:
        listing = subprocess.run(["ps", "-o", "stat=", "-g", str(pgid)], capture_output=True, text=True,
                                 timeout=5).stdout
    except (OSError, subprocess.SubprocessError):
        return True
    return live_member_states([line.strip() for line in listing.splitlines()])


# A pack's own helper process may outlive the game by a few seconds: E2E-E's Crash Assistant starts a separate JVM that
# watches the game and exits after it (measured: still present when the harness returned, gone moments later, under
# both renderers). The group is given this long to empty before a leftover is reported.
CHILD_EXIT_GRACE = float(os.environ.get("FACET_LEG_CHILD_EXIT_GRACE", "60"))


def wait_group_empty(pgid: int, grace: float, exists=None, sleep=time.sleep, clock=time.monotonic) -> float:
    """Wait up to ``grace`` seconds for the group to empty; return the seconds waited (``grace`` or more if it did not)."""
    exists = exists or group_running
    started = clock()
    while exists(pgid) and clock() - started < grace:
        sleep(0.5)
    return clock() - started


def group_members(pgid: int) -> list[str]:
    """The processes still in a group, as 'pid command' lines, so a leftover is named rather than only counted."""
    try:
        listing = subprocess.run(["ps", "-o", "pid=,args=", "-g", str(pgid)], capture_output=True, text=True,
                                 timeout=5).stdout
    except (OSError, subprocess.SubprocessError):
        return []
    return [" ".join(line.split())[:160] for line in listing.splitlines() if line.strip()]


def stop_owned_group(process: subprocess.Popen, grace: float = TERMINATE_GRACE) -> None:
    # SIGINT lets Python execute the harness's finally blocks (game slot, Java, compositor).
    # An uncooperative Java/test child is then terminated/killed in this *own* new session.
    for signum, wait in ((signal.SIGINT, grace), (signal.SIGTERM, 1), (signal.SIGKILL, 1)):
        try:
            os.killpg(process.pid, signum)
        except ProcessLookupError:
            break
        deadline = time.monotonic() + wait
        while time.monotonic() < deadline:
            leader_exited = process.poll() is not None
            if leader_exited:
                while True:
                    try:
                        child, _ = os.waitpid(-process.pid, os.WNOHANG)
                    except ChildProcessError:
                        break
                    if child == 0:
                        break
            if not group_exists(process.pid):
                process.wait()
                return
            if leader_exited and signum == signal.SIGINT:
                break  # No finally block is still running; do not burn the graceful budget on an orphan.
            time.sleep(0.02)
    process.wait(timeout=2)
    if group_exists(process.pid):
        raise LegError("owned process group did not exit after SIGKILL")


def execute(plan: Plan, *, timeout: float | None = None, terminate_grace: float = TERMINATE_GRACE) -> dict:
    """Reserve outputs exclusively and supervise only the process group started here."""
    started = time.monotonic()
    deadline = started + (timeout if timeout is not None else plan.duration + SLOT_WAIT + STARTUP_BUDGET)
    result = None
    requested_signal = None
    old_handlers = {}
    process = None
    jfr_state = None

    def cancel(signum, _frame):
        nonlocal requested_signal
        requested_signal = requested_signal or signum

    with plan.paths["output"].open("xb") as output:
        # This exclusive reservation serializes users of one LEG, not GPU access. No old file is removed.
        for key, path in plan.paths.items():
            if key != "output" and os.path.lexists(path):
                raise LegError(f"artifact appeared while reserving the leg: {path}")
        write_json_new(plan.paths["manifest"], plan.manifest)
        if plan.harness_file is not None:
            with plan.harness_file.open("x", encoding="utf-8") as stream:
                stream.write(plan.harness_properties)
        try:
            for signum in (signal.SIGINT, signal.SIGTERM):
                old_handlers[signum] = signal.signal(signum, cancel)
            with child_subreaper():
                try:
                    process = subprocess.Popen(plan.command, cwd=plan.root, env=plan.environment,
                                               stdout=output, stderr=subprocess.STDOUT, start_new_session=True)
                    checked_copy = False
                    while process.poll() is None:
                        if requested_signal:
                            result = {"accepted": False, "verdict": "CANCELLED", "exitCode": 128 + requested_signal,
                                      "problems": [f"received signal {requested_signal}"]}
                            break
                        if time.monotonic() >= deadline:
                            result = {"accepted": False, "verdict": "TIME_LIMIT", "exitCode": 124,
                                      "problems": ["wrapper time limit expired (including startup and slot wait)"]}
                            break
                        if not checked_copy:
                            try:
                                runtime = json_object(plan.paths["runtimeLock"])
                            except (OSError, ValueError, LegError):
                                runtime = {}  # Canonical harness publishes JSON in stages; a partial write is not final.
                            if runtime.get("isolatedGameDirectory") == str(plan.paths["game"]):
                                copied_artifacts(plan)  # Fatal early rather than wasting the whole leg on the wrong jars.
                                checked_copy = True
                        if plan.jfr is not None and jfr_state is None \
                                and time.monotonic() - started >= plan.jfr["delay"]:
                            # Attached once, at the requested offset from the leg's start: the recording belongs to the
                            # game JVM, not to the launcher whose own -XX:StartFlightRecording overwrites the file.
                            jfr_state = jfr_attach(plan)
                        try:
                            process.wait(timeout=min(0.2, max(0.001, deadline - time.monotonic())))
                        except subprocess.TimeoutExpired:
                            pass
                    if result is None:
                        result = postcheck(plan, process.returncode)
                        if group_running(process.pid):
                            result["childExitWaitSeconds"] = round(wait_group_empty(process.pid, CHILD_EXIT_GRACE), 1)
                        if group_running(process.pid):
                            result.update(accepted=False, verdict="FAILED", exitCode=1)
                            result["problems"].append("harness left owned child processes running")
                            result["leftoverProcesses"] = group_members(process.pid)
                finally:
                    if process is not None:
                        stop_owned_group(process, terminate_grace)
        except (LegError, OSError, ValueError, subprocess.SubprocessError) as error:
            result = {"accepted": False, "verdict": "FAILED", "exitCode": 1, "problems": [str(error)]}
        finally:
            for signum, handler in old_handlers.items():
                signal.signal(signum, handler)
        if requested_signal:
            result.update(accepted=False, verdict="CANCELLED", exitCode=128 + requested_signal)
        result["harnessExitCode"] = process.returncode if process is not None else None
        result["elapsedSeconds"] = time.monotonic() - started
        result["leg"] = plan.leg
        if plan.jfr is not None:
            # Recorded even when the attach failed: a leg whose profile is missing says so, rather than leaving a
            # zero-byte file that reads as "nothing was running".
            result["jfrAttach"] = jfr_state if jfr_state is not None else {
                "started": False, "reason": "the leg ended before the attach offset"}
        write_json_new(plan.paths["result"], result)
    return result


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("leg")
    parser.add_argument("jar_dir", type=Path)
    parser.add_argument("mode", choices=("cohort", "plain", "e2e", "recipe", "world"))
    parser.add_argument("gpu", choices=("amd", "intel"))
    parser.add_argument("duration", nargs="?", type=int, default=900)
    parser.add_argument("jvm_args", nargs=argparse.REMAINDER)
    args = parser.parse_args(argv)
    try:
        plan = make_plan(args.leg, args.jar_dir, args.mode, args.gpu, args.duration, args.jvm_args)
        result = execute(plan)
    except (LegError, OSError, ValueError) as error:
        print(f"FATAL: {error}", file=sys.stderr)
        return 3
    print(json.dumps(result))
    return result["exitCode"]


if __name__ == "__main__":
    sys.exit(main())
