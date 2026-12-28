<p align="center">
  <img alt="Facet" src="forge122/src/main/resources/icon.png" width="128">
</p>

<h1 align="center">Facet</h1>

<p align="center">A full Vulkan renderer for Minecraft 1.12.2 on CleanroomMC.</p>

<p align="center">
  <a href="https://github.com/souta-lab/facet/releases"><img alt="Status: pre-release (no supported release yet)" src="https://img.shields.io/badge/status-pre--release%20(no%20supported%20release%20yet)-B45309?style=for-the-badge&logo=github"></a>
  <a href="https://jitpack.io/#souta-lab/facet"><img alt="JitPack" src="https://img.shields.io/jitpack/version/com.github.souta-lab/facet?style=for-the-badge&logo=jitpack&logoColor=white"></a>
  <a href="#requirements"><img alt="Minecraft 1.12.2" src="https://img.shields.io/badge/Minecraft-1.12.2-3C8527?style=for-the-badge&logo=minecraft&logoColor=white"></a>
  <a href="#requirements"><img alt="CleanroomMC 0.7+" src="https://img.shields.io/badge/CleanroomMC-0.7%2B-7B42BC?style=for-the-badge"></a>
  <a href="#requirements"><img alt="Vulkan 1.3" src="https://img.shields.io/badge/Vulkan-1.3-AC162C?style=for-the-badge&logo=vulkan&logoColor=white"></a>
  <a href="#requirements"><img alt="Java 25" src="https://img.shields.io/badge/Java-25-ED8B00?style=for-the-badge&logo=openjdk&logoColor=white"></a>
  <a href="#license"><img alt="License LGPL-3.0" src="https://img.shields.io/badge/license-LGPL--3.0-0F6CBD?style=for-the-badge"></a>
</p>

## Overview

> **Project status: pre-release.** Facet has not shipped a supported release
> yet. The first public release will be **0.4.0**, and it ships only when the
> reported rendering defects are fixed and Facet beats Celeritas on the
> project's benchmark scenes. Every existing release on the
> [Releases page](https://github.com/souta-lab/facet/releases) is an old
> pre-release marked **DO NOT USE**; please do not install them. If you want
> to test the current state, use a CI build artifact instead (see
> [Trying a CI build](#trying-a-ci-build-experimental)) or build from source.
> Questions and show-and-tell belong in
> [Discussions](https://github.com/souta-lab/facet/discussions); reproducible
> bugs belong in [Issues](https://github.com/souta-lab/facet/issues).

Facet replaces Minecraft 1.12.2's renderer on CleanroomMC with a native Vulkan 1.3 engine. It creates the game window without an OpenGL context and renders terrain, entities, items, particles, sky, clouds, and the GUI directly through Vulkan.

Facet is a full rewrite from the former `celtium` codebase. It is not based on Celeritas and contains zero Celeritas code.

Key design choices:

- **Client-side only.** Facet does not touch server-side logic or game ticks.
- **No GPU vendor-specific features.** Facet avoids extensions such as mesh shaders and instead uses GPU culling and indirect drawing to keep rendering GPU-driven. The same build is designed to run on integrated Intel GPUs (such as Intel UHD Graphics 630 and HD Graphics 620) as well as discrete GPUs. Outperforming Celeritas on integrated GPUs is a design goal.
- **Native shader pack support.** Iris-format shader packs are parsed in-house and translated directly into Facet's own Vulkan pipeline, rather than bolting on an Iris fork or an external addon.
- **Direct-GL converter for mods only.** Mods that issue raw OpenGL calls are served by a general-purpose GL-to-Vulkan converter. Vanilla rendering (Tessellator), Forge baked models (`ModelReplay`), terrain, and the built-in shader-pack pipeline all run on native Vulkan paths and never go through the GL converter. No external addons are required.
- **Built-in video settings.** Facet ships its own video settings and shader-pack configuration UI, localized in English and Japanese.

> **Background & design notes:** the architecture behind Facet (why a full Vulkan
> replacement for the 1.12.2 renderer, and how the pipelined render thread works) is
> written up on my site: [Facet architecture notes](https://s0u7a.net/blog/facet-architecture).
> Other tools and projects: [s0u7a.net/tools](https://s0u7a.net/tools)

## What Facet Replaces

Facet owns the entire rendering pipeline, so the renderer and shader mods in its space cannot coexist with it; they are refused at startup (see [Compatibility](#compatibility)). What they provided is built in instead:

- **OptiFine**: the renderer, shader packs, and video settings. Facet renders everything itself, interprets Iris-format shader packs natively, and ships its own video settings UI (including an OptiFine-style FOV zoom). The OptiFine / MCPatcher resource-pack features are built in as well: packs in either the `mcpatcher/` or the `optifine/` layout are read, and Facet interprets natively:
  - **CTM**: connected textures: `.properties` tile rules, tile selection, and overlays, applied while terrain is meshed.
  - **CIT**: custom armor textures (`type=armor`). The other CIT types (`item`, `enchantment`, `elytra`) are not implemented: those rules are refused with a warning in the log. A CIT rule using something Facet cannot match exactly (a damage list, `enchantments=`, `nbt` forms other than plain, `pattern:` and `regex:`) is refused whole, never applied loosely.
  - **CEM**: custom entity models: `.jem` models with the OptiFine expression and animation system.
  - **Custom skies**: layered sky definitions, including replacement sun and moon textures.
  - **Custom colors**: `color.properties` definitions and colormap palettes: fixed grass/foliage/water colours, per-biome overrides, the `lilypad` fixed colour, each channel's declared colormap PNG, the fixed-name `colormap/{grass,foliage,water}.png` as a channel's default palette when nothing is declared (no `color.properties` needed), and `palette.format=grid` palettes sampled by biome id and world height. The rest of the OptiFine grammar (`particle.*`, `potion.*`, other `colormap/*.png`, `sky`/`fog`) is not honoured; those keys are ignored and warned about once per resource reload.
  - **Better Grass** is not implemented: a pack's `bettergrass.properties` is ignored and warned about once per resource reload, so grass/mycelium/podzol sides stay vanilla.
  - **Random entities**: per-entity texture variants chosen by pack rules (`skins`/`weights`, `biomes`, `heights`, `baby`, villager professions, custom `name`).
- **Demonica**: the OpenGL shader-pack pipeline. Shader packs are interpreted by Facet itself (see [Shader Packs](#shader-packs)).
- **Celeritas**: the chunk renderer. Terrain is rendered by Facet's own GPU-driven Vulkan pipeline, with zero Celeritas code. The other terrain renderers (Nothirium, Vintagium, Relictium) are refused at startup for the same reason.
- **Celeritas addons** (Dynamic Lights, Leaf Culling, Extra): these hook into Celeritas through external addon APIs, which Facet removes. Their features are built in instead; dynamic lights are native and on by default.
- **Custom Loading Screen (CLS)**: the mod cannot run alongside Facet, which draws the loading screen natively; CLS screen configurations are interpreted on Facet's own splash surface instead, so existing CLS setups still apply.
- **LOD mods**: LOD is a supported, built-in feature of Facet: its own LOD system (Lane 4) builds simplified terrain from live chunks and from region files on disk, and draws it beyond the loaded area in the same pipeline (in multiplayer, LOD supply is limited to chunks the client has received; see [Compatibility](#compatibility)). The video-settings toggle is off by default for now, while the final LOD acceptance gates complete.

- **Gnetum**: HUD caching. Facet caches the HUD into front/back targets: cached elements (including mod HUDs drawn through `RenderGameOverlayEvent.Post(ALL)`) are captured into the back face on invalidation or at a bounded refresh rate (20 Hz by default, configurable 10–60 Hz), skipped entirely on the frames in between, and the completed front face is composited each frame. It is built in and on by default (`useHudCache` in the video settings); crosshair, vignette, helmet, portal and debug elements always draw live, and any element can be forced live through `hudCacheLiveExclusions`.
- **SmoothFont**: font rendering quality. Facet already draws text on its own native batched glyph path, which is why SmoothFont cannot coexist with it. The glyph atlas is supersampled (bilinearly upscaled, cell-clamped) and linear-filtered while supersampled, so glyphs stay clean at fractional GUI scales instead of snapping to whole texels; an atlas too large to supersample samples unfiltered, exactly like vanilla.

One item is a goal rather than a finished replacement: the **Angelica** stack as a whole, a Vulkan-native counterpart to the 1.7.10 GL-backend mod. Facet's Direct-GL converter already serves the mods that issue raw OpenGL calls; full Angelica equivalence is the stated design target, not a claim.

## Built Into Facet

Facet also reimplements, clean-room and in its own shape, the mechanisms of several utility mods:

- **EntityCulling** / Entity Culling (both the tr7zw and meldexun builds): entity and block-entity occlusion culling. Facet tests each subject's AABB against its Hi-Z pyramid on the GPU instead of tracing CPU rays, and its implementation is the superset, so both builds are refused at startup.
- **TexFix**: releasing settled CPU-side texture data (sprite pixel data, the font atlas) after load settles. The release is census-first and opt-in (the `facet.releaseTextureCpuData` property); off by default.
- **FPS Reducer**: the idle/unfocused frame cap, as the `idle_frame_cap` video setting (off by default).
- **Visible-only animated textures** (the LoliASM / VanillaFix feature): only animated sprites actually in use are ticked and re-uploaded (`animate_only_visible_textures`, on by default).
- **VulkanMod-Next**: the packed 24-byte terrain vertex format (the default), frame-to-frame retention of the terrain draw list, and per-group patch toggles with a cross-launch quarantine for failed patch groups.
- **Vulcanizator**: failure isolation for native stages (kill switches, self-quarantine, hardware profile gates), opt-in per-frame terrain vertex/draw budget caps, and generation bookkeeping for recycled GL names.

## Requirements

| Component | Requirement |
| --- | --- |
| Minecraft | 1.12.2 |
| Mod loader | CleanroomMC 0.7 line (`0.7.12-alpha` or later; SDL 3 and LWJGL 3.4.3). Stock Forge (Java 8 / LWJGL 2) and Cleanroom 0.6.x (GLFW) are not supported. |
| Java | Java 25 or newer (both runtime and build floor). |
| GPU / Driver | Vulkan 1.3 loader and device with standard graphics and presentation support. No vendor-specific extensions (such as mesh shaders) are required. |

## Installation

1. Prepare a CleanroomMC 0.7+ instance (Cleanroom Relauncher) configured to run on Java 25 or newer.
2. Once 0.4.0 is released, download `facet-forge-mc1.12.2-<version>.jar` from [Releases](https://github.com/souta-lab/facet/releases) and place it in `mods/`. Use the plain distribution jar, not `-dev` or `-reobf`. Until then there is no supported download; see [Trying a CI build](#trying-a-ci-build-experimental) if you want to test anyway.
3. Remove any other renderer or shader-pipeline mods (Celeritas, OptiFine, Demonica, and Celeritas addons). See [Compatibility](#compatibility).
4. If you use a lighting engine mod, use [Pulsar Lighting Engine](https://modrinth.com/mod/pulsar-lighting-engine). Alfheim and Phosphor are not supported.
5. Launch the game. Video settings and shader packs can be configured from **Options → Video Settings**.

## Shader Packs

Facet supports Iris-format shader packs natively without any addon mod. Pack programs and options are interpreted directly by Facet and compiled into its Vulkan rendering pipeline.

- **Reference packs:** BSL and Complementary are the primary compatibility benchmarks.
- **Installing a pack:** Place shader pack `.zip` archives or extracted folders into `<gameDir>/shaderpacks/`.
- **Configuring in-game:** Open **Options → Video Settings → Shader Packs**, choose a pack, adjust profiles or pack options as needed, and click **Apply**.

## Compatibility

- **Dedicated servers:** Facet is client-side only (`clientSideOnly = true`) and does not need to be installed on servers.
- **LOD in multiplayer (known limitation):** On a multiplayer server, LOD can only be built from chunks the client has actually received from the server, plus Facet's own on-disk LOD cache accumulated from chunks received earlier. Terrain the server has never sent to this client cannot be supplied: the generation-request route runs on the integrated server and the region-file (`.mca`) route reads the local save, and neither exists for a multiplayer client. In singleplayer both routes are available, so LOD there can extend beyond the currently loaded area, including into terrain that still has to be generated.
- **Direct-GL mods:** Mods that call OpenGL directly are routed through Facet's general-purpose GL-to-Vulkan converter automatically, with no per-mod addons needed.
- **Incompatible mods:** Because Facet owns the entire rendering pipeline, competing renderer and shader mods cannot coexist with it and are refused at startup:
  - **Other renderer mods:** Celeritas, OptiFine, Vintagium, Relictium, Nothirium (and Naughthirium).
  - **Shader pipeline mods:** Demonica (cannot be used alongside Facet; shader pack support is built in).
  - **Celeritas addons:** Celeritas Dynamic Lights, Celeritas Leaf Culling, Celeritas Extra (external addon hooks are removed; equivalent features are built into Facet).
  - **Entity culling mods:** EntityCulling / Entity Culling (both the tr7zw and meldexun builds). Entity and block-entity occlusion culling is built into Facet (see [Built Into Facet](#built-into-facet)), so both builds are refused at startup.
  - **Conflicting screen / HUD / font mods:** Custom Loading Screen, SmoothFont, Gnetum.
  - **Lighting engines:** Phosphor (refused at startup) and Alfheim (unsupported; warns at startup). Use [Pulsar Lighting Engine](https://modrinth.com/mod/pulsar-lighting-engine) instead.


## Verified Modpacks

Facet is verified end-to-end (launch, world entry, and basic play) against these modpacks:

- **SevTech: Ages** 3.2.3
- **Project Ozone 3** 3.4.11F
- **Nomifactory CEu** 1.7.7
- **All the Mods 3** 6.1.1
- **Enigmatica 2: Expert - Extended** 1.93a
- **Sky Factory 4** 4.2.4

## Building from Source

Building requires **JDK 25** to run Gradle (the build also uses JDK 21 for mod compilation and JDK 8 for Minecraft preparation):

```sh
JAVA_HOME=/path/to/jdk-25 scripts/build.sh
```

The distribution jar is written to:

```text
build-1122/build/libs/<version>/facet-forge-mc1.12.2-<version>.jar
```

CPU-side checks (no GPU required):

```sh
python3 -m unittest discover -s scripts/tests -p 'test_*.py'
python3 scripts/check_celeritas_zero.py
```

## Trying a CI build (experimental)

Every green CI run on `main` uploads a `facet-forge-1122-<build number>`
artifact (the build number is the workflow run number) containing
the distribution jar built from that exact commit. These builds are
**experimental snapshots, not releases**: they can contain unfinished work,
break existing setups, and carry no support promise. They exist so testers
can verify fixes on hardware the maintainers do not have.

To try one: open the [Actions tab](https://github.com/souta-lab/facet/actions),
pick the latest successful `Facet` run on `main`, download the
`facet-forge-1122-<build number>` artifact, and put the jar in `mods/` as in
[Installation](#installation). Always note the commit hash of the run when
reporting anything about a CI build; "latest" is not a version. Back up your
world before testing, and do not redistribute CI jars as releases.

Versioning follows [Semantic Versioning](https://semver.org/) in its 0.x
form: while the major version is 0, the minor version (0.3 → 0.4) is the
breaking/feature boundary and the patch version carries fixes.


## JitPack

Add JitPack as a Maven repository and depend on a release tag (for example, `0.4.0`):

```kotlin
repositories {
    maven("https://jitpack.io")
}

dependencies {
    implementation("com.github.souta-lab.facet:forge122:0.4.0")
}
```

JitPack builds the `forge122` subproject with JDK 25. Its Maven publication uses the artifact ID `facet-forge-mc1.12.2`.

## Performance

Measured 2026-12-15 on an AMD Radeon RX 6400 (RADV NAVI24), validation layers
off, `bench-overworld` at render distance 4; Facet is PR #1775. In vanilla,
Facet beat Celeritas on p50 frame time in an interleaved A/B: 0.2831 ms
against 0.2963 ms. With shader packs, Facet beat Demonica 0.9.1 on p50 in both
packs: BSL v10.1.8 by 24.1% and ComplementaryReimagined r5.9.3 by 20.7%. BSL
in flight ran at static-scene frame times; the large spike in the
validation-on run of that scene was validation-layer overhead, absent with
validation off.

### Vanilla: vs Celeritas

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/img/benchmark-wave19-vanilla-dark.svg">
  <img alt="FPS of Facet (Wave 19) and Celeritas at p50, p95 and p99 in Vanilla Static on AMD RX 6400, 2-run averages" src="docs/img/benchmark-wave19-vanilla-light.svg">
</picture>

### Shader packs: vs Demonica 0.9.1

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="docs/img/benchmark-wave19-shaders-dark.svg">
  <img alt="FPS of Facet (Wave 19) and Demonica 0.9.1 at p50, p95 and p99 with BSL v10.1.8 and ComplementaryReimagined r5.9.3 on AMD RX 6400" src="docs/img/benchmark-wave19-shaders-light.svg">
</picture>

## Why It's Fast

Facet is not an OpenGL renderer with a Vulkan shim underneath. The game window is
created without an OpenGL context, and terrain, entities, items, particles, sky,
clouds, the GUI, and the shader-pack pipeline all run on native Vulkan 1.3 paths.
Only mods that issue raw OpenGL calls go through the general-purpose Direct-GL
converter; everything Facet owns bypasses it. That split is the foundation: the
hot paths are designed for Vulkan's explicit model instead of paying to emulate
OpenGL's implicit one.

The main mechanisms, roughly in order of where frame time goes:

- **GPU-driven terrain.** Chunk sections are meshed into a packed 24-byte vertex
  format and drawn with indirect drawing, so the CPU does not issue a draw call
  per section. Visibility is decided with a Hi-Z occlusion pyramid on the GPU,
  and the terrain draw list is retained frame to frame: a visibility graph with
  padded-frustum hysteresis means small camera movements reuse the previous
  frame's decisions instead of rebuilding them (in the benchmark legs, draw-list
  rebuilds dropped from 597/600 frames to 11/600). Translucent ordering and its
  staging buffers are cached the same way, keyed by epoch.
- **Culling before shading.** Entities and block entities are tested against the
  Hi-Z pyramid on the GPU rather than ray-traced on the CPU, and terrain cutout
  work is bucketed by distance. Work that cannot reach the screen is removed
  before it costs vertex or fragment time.
- **A native shader-pack pipeline.** Iris-format packs are parsed in-house and
  compiled into Facet's own Vulkan pass graph; there is no Iris fork and no GL
  state machine in the loop. The `perf/2x-mega-push` series (PR #961) added, among
  other things: shadow-map reuse across frames with camera-motion invalidation,
  a depth-only prepass for the main solid pass, half-resolution deferred/composite
  planning with a bilateral upsampler, dynamic fragment shading rate, and SPIR-V
  level pruning so pack shaders do not sample mip levels they never need.
- **CPU overhead removal.** The 1.12.2 frame is full of small fixed costs, and
  Facet caches or skips the ones that repeat unchanged: the 16×16 lightmap is
  only re-uploaded when its pixels actually change, glyph quads are coalesced
  into batched runs, baked models replay through a fast path, and only animated
  sprites actually in use are ticked and re-uploaded.
- **Designed for weak GPUs first.** Facet requires no vendor-specific extensions
  (no mesh shaders) and picks its trade-offs for integrated graphics: depth-format
  selection for iGPUs, nearest-mipmap atlas sampling where anisotropic filtering
  is expensive, and distance-based cutout bucketing tuned separately for iGPU and
  discrete parts. On a weak GPU the bottleneck is bandwidth and fill rate, so the
  wins that matter are the ones that remove pixels and vertices before shading
  (culling, half-resolution passes, shadow reuse), and those same removals scale
  up to stronger hardware instead of being tuned away. The [Performance](#performance)
  table shows the result on both an RX 6400 and a UHD 630 under identical conditions.

Numbers in this README come from Facet's own benchmark legs on real hardware,
with reference figures pinned from measurements under the same conditions. Where
a feature is unfinished (LOD's final acceptance gates above), the text says so
instead of rounding it up to done.

## License

Facet is developed in the open and in English. See
[CONTRIBUTING.md](CONTRIBUTING.md) for how to report bugs, propose changes,
and get a pull request reviewed, and
[CODE_OF_CONDUCT.md](CODE_OF_CONDUCT.md) for community expectations.
Security issues should be reported privately; see [SECURITY.md](SECURITY.md).


Facet is licensed under the **GNU Lesser General Public License v3.0 (LGPL-3.0)**.

Because Facet incorporates converted code derived from Angelica and GTNHLib (LGPL-3.0) and the Iris shader-pack machinery, the license texts ([COPYING](COPYING) and [COPYING.LESSER](COPYING.LESSER)) are kept in the repository root and bundled inside every distribution jar, together with third-party notices in [facet-vulkan/THIRD_PARTY_NOTICES.md](facet-vulkan/THIRD_PARTY_NOTICES.md) and `licenses/`.

## Credits

- **Angelica / GTNHLib** (GTNewHorizons, LGPL-3.0) and **Iris**: the GL state machine and Iris-format shader-pack interpreter (with a minimal subset of GTNHLib and mitchej123's LWJGL2 compatibility utilities) were converted natively into Facet's Vulkan architecture. See [facet-vulkan/THIRD_PARTY_NOTICES.md](facet-vulkan/THIRD_PARTY_NOTICES.md) for file-level attribution.
- **Neon (Gemini)**: architectural and design assistance.
