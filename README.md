<p align="center">
  <img alt="Facet" src="forge122/src/main/resources/icon.png" width="128">
</p>

<h1 align="center">Facet</h1>

<p align="center">A full Vulkan renderer for Minecraft 1.12.2 on CleanroomMC.</p>

<p align="center">
  <a href="https://github.com/souta-lab/facet/releases"><img alt="Release" src="https://img.shields.io/github/v/release/souta-lab/facet?include_prereleases&style=for-the-badge&logo=github&label=release&color=24292f"></a>
  <a href="#requirements"><img alt="Minecraft 1.12.2" src="https://img.shields.io/badge/Minecraft-1.12.2-3C8527?style=for-the-badge&logo=minecraft&logoColor=white"></a>
  <a href="#requirements"><img alt="CleanroomMC 0.7+" src="https://img.shields.io/badge/CleanroomMC-0.7%2B-7B42BC?style=for-the-badge"></a>
  <a href="#requirements"><img alt="Vulkan 1.3" src="https://img.shields.io/badge/Vulkan-1.3-AC162C?style=for-the-badge&logo=vulkan&logoColor=white"></a>
  <a href="#requirements"><img alt="Java 25" src="https://img.shields.io/badge/Java-25-ED8B00?style=for-the-badge&logo=openjdk&logoColor=white"></a>
  <a href="#license"><img alt="License LGPL-3.0" src="https://img.shields.io/badge/license-LGPL--3.0-0F6CBD?style=for-the-badge"></a>
</p>

## Overview

Facet replaces Minecraft 1.12.2's renderer on CleanroomMC with a native Vulkan 1.3 engine. It creates the game window without an OpenGL context and renders terrain, entities, items, particles, sky, clouds, and the GUI directly through Vulkan.

Facet is a full rewrite from the former `celtium` codebase. It is not based on Celeritas and contains zero Celeritas code.

Key design choices:

- **Client-side only.** Facet does not touch server-side logic or game ticks.
- **No GPU vendor-specific features.** Facet avoids extensions such as mesh shaders and instead uses GPU culling and indirect drawing to keep rendering GPU-driven. The same build is designed to run on integrated Intel GPUs (such as Intel UHD Graphics 630 and HD Graphics 620) as well as discrete GPUs. Outperforming Celeritas on integrated GPUs is a design goal.
- **Native shader pack support.** Iris-format shader packs are parsed in-house and translated directly into Facet's own Vulkan pipeline, rather than bolting on an Iris fork or an external addon.
- **Direct-GL converter for mods only.** Mods that issue raw OpenGL calls are served by a general-purpose GL-to-Vulkan converter. Vanilla rendering (Tessellator), Forge baked models (`ModelReplay`), terrain, and the built-in shader-pack pipeline all run on native Vulkan paths and never go through the GL converter. No external addons are required.
- **Built-in video settings.** Facet ships its own video settings and shader-pack configuration UI, localized in English and Japanese.

## Requirements

| Component | Requirement |
| --- | --- |
| Minecraft | 1.12.2 |
| Mod loader | CleanroomMC 0.7 line (`0.7.12-alpha` or later; SDL 3 and LWJGL 3.4.3). Stock Forge (Java 8 / LWJGL 2) and Cleanroom 0.6.x (GLFW) are not supported. |
| Java | Java 25 or newer (both runtime and build floor). |
| GPU / Driver | Vulkan 1.3 loader and device with standard graphics and presentation support. No vendor-specific extensions (such as mesh shaders) are required. |

## Installation

1. Prepare a CleanroomMC 0.7+ instance (Cleanroom Relauncher) configured to run on Java 25 or newer.
2. Download `facet-forge-mc1.12.2-<version>.jar` from [Releases](https://github.com/souta-lab/facet/releases) and place it in `mods/`. Use the plain distribution jar, not `-dev` or `-reobf`.
3. Remove any other renderer or shader-pipeline mods (Celeritas, OptiFine, Demonica, Actinium, and Celeritas addons). See [Compatibility](#compatibility).
4. If you use a lighting engine mod, use [Pulsar Lighting Engine](https://modrinth.com/mod/pulsar-lighting-engine). Alfheim and Phosphor are not supported.
5. Launch the game. Video settings and shader packs can be configured from **Options → Video Settings**.

## Shader Packs

Facet supports Iris-format shader packs natively without any addon mod. Pack programs and options are interpreted directly by Facet and compiled into its Vulkan rendering pipeline.

- **Reference packs:** BSL and Complementary are the primary compatibility benchmarks.
- **Installing a pack:** Place shader pack `.zip` archives or extracted folders into `<gameDir>/shaderpacks/`.
- **Configuring in-game:** Open **Options → Video Settings → Shader Packs**, choose a pack, adjust profiles or pack options as needed, and click **Apply**.

## Compatibility

- **Dedicated servers:** Facet is client-side only (`clientSideOnly = true`) and does not need to be installed on servers.
- **Direct-GL mods:** Mods that call OpenGL directly are routed through Facet's general-purpose GL-to-Vulkan converter automatically, with no per-mod addons needed.
- **Incompatible mods:** Because Facet owns the entire rendering pipeline, competing renderer and shader mods cannot coexist with it and are refused at startup:
  - **Other renderer mods:** Celeritas, OptiFine, Vintagium, Relictium, Nothirium (and Naughthirium), Actinium.
  - **Shader pipeline mods:** Demonica (cannot be used alongside Facet; shader pack support is built in).
  - **Celeritas addons:** Celeritas Dynamic Lights, Celeritas Leaf Culling, Celeritas Extra (external addon hooks are removed; equivalent features are built into Facet).
  - **Conflicting screen / HUD / font mods:** Custom Loading Screen, SmoothFont, Gnetum.
  - **Lighting engines:** Phosphor (refused at startup) and Alfheim (unsupported; warns at startup). Use [Pulsar Lighting Engine](https://modrinth.com/mod/pulsar-lighting-engine) instead.

For detailed compatibility notes, see [docs/mod-compatibility.md](docs/mod-compatibility.md).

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
python3 scripts/check_agent_docs.py
python3 scripts/instrument-index.py --check
```

For development setup and GPU verification procedures, see [docs/development.md](docs/development.md).

## License

Facet is licensed under the **GNU Lesser General Public License v3.0 (LGPL-3.0)**.

Because Facet incorporates converted code derived from Actinium (LGPL-3.0), the license texts ([COPYING](COPYING) and [COPYING.LESSER](COPYING.LESSER)) are kept in the repository root and bundled inside every distribution jar, together with third-party notices in [facet-vulkan/THIRD_PARTY_NOTICES.md](facet-vulkan/THIRD_PARTY_NOTICES.md) and `licenses/`.

## Credits

- **Actinium** (`Actinium-Dev/Actinium`, LGPL-3.0) — the GL state machine and Iris-format shader-pack interpreter (originating from GTNewHorizons/Angelica, Iris, and a minimal subset of GTNHLib and mitchej123's LWJGL2 compatibility utilities) were converted natively into Facet's Vulkan architecture. See [facet-vulkan/THIRD_PARTY_NOTICES.md](facet-vulkan/THIRD_PARTY_NOTICES.md) for file-level attribution.
- **Neon (Gemini)** — architectural and design assistance.
