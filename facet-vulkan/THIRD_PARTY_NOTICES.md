# Third-party notices — facet glcompat layer

For the 2026-12-03 file-level provenance audit of these trees and the
clean-room replacement of the non-LGPL slice it identified, see
`PROVENANCE.md` in this directory.

The `org.soutalab.facet.glcompat` tree is facet's direct-GL converter,
converted natively into facet during Stage S4 of the v0.4.0 overhaul. It is
not a verbatim transplant: the supplier backend SPI (`RenderBackend` /
`BackendManager`, 276-method abstraction) was not carried over, and execution
bottoms out on facet's own `DirectGlVulkanSink` through the single internal
`DirectGlExecutor`.

## Angelica GLSM (LGPL-3.0)

The state machine, FFP emulation, display-list/immediate-mode recording and
quad conversion derive from the GLSM of Angelica (GTNewHorizons/Angelica).
License: LGPL-3.0. Individual files that carry a Mesa origin note in the
upstream tree remain under the MIT license stated there; the conversion
headers in each file point here.

Not carried over: the backend SPI and its window backends (GLFW/SDL window
machinery), the LWJGL2 drawable/context machinery (replaced by facet's
single virtual context and `GlCapabilities`), the Angelica event-bus surface
(no consumer exists in facet), the Angelica configuration classes, and the
LWJGL2 GLU quadrics (no users).

## Iris shader-pack interpreter (LGPL-3.0)

The `org.soutalab.facet.shader` tree — facet's built-in shader-pack
interpreter and compiler (pack parsing, the option and profile machinery,
GLSL preprocessing and the program model) — derives from the Iris
shader-pack machinery (IrisShaders/Iris, as carried to 1.12.2 by the
Angelica line). License: LGPL-3.0. As with the GLSM above, the code was
converted natively into facet's own form rather than transplanted:
execution bottoms out on facet's own Vulkan pack pipeline, and no upstream
interface shapes are retained.

## GTNHLib minimal subset (LGPL-3.0)

`org.soutalab.facet.glcompat.gtnh` contains a file-by-file minimal subset of
GTNHLib (GTNewHorizons/GTNHLib): the bytebuf/memory fork, vertex format
types, tessellators, VAO/VBO managers and the CEL model-quad types that the
converted GLSM references. The library as a whole is NOT imported; every
file present has a proven consumer in the tree. License: LGPL-3.0.

## mitchej123 LWJGL compatibility pieces

`gtnh/lwjgl2/memory/MemoryUtilities` was replaced on 2026-12-03 (see
`PROVENANCE.md`): it is now a Facet-written surface that delegates to LWJGL 3
(`org.lwjgl.system.MemoryUtil`), exposing only the members its bytebuf
consumers call. The LWJGL copyright notice is retained in the file; LWJGL
itself is BSD-3-Clause (see `licenses/`). `PointerBufferCompat` was removed.
`gtnh/lwjgl2/GLExtension` is a Facet-written enum of GL extension-name
constants. `gtnh/lwjgl2/LWJGLServiceProvider` is a facet-native replacement
written for this conversion (the service indirection does not exist in
facet's GL-less runtime; probes answer from the emulated GL 3.3 core
profile).

## GLSL transformation library (embedded dependency)

FFP shader transformation parses GLSL with `org.taumc:glsl-transformation-lib`
(the Embeddium GLSL tooling by embeddedt, LGPL-3.0) and its ANTLR 4 runtime
(`org.antlr:antlr4-runtime`, BSD-3-Clause). Both are embedded into the
distribution jar by the forge122 build; they are not source files of this
tree.

## Meshelium-derived optimizations (LGPL-3.0)

Four lossless terrain optimizations adopted in PR #1572 were derived from
Meshelium (ajz811/Meshelium, LGPL-3.0-only): exact integer affine light/AO
greedy merging and plane-pure flat-water greedy merging in the forge122
`SectionMesher`, the static-camera per-slot GPU cull reuse gate
(`StaticCullReuseGate`), and the translucent sort permutation
content-equality dedupe in `TerrainDrawStage`. The implementations are
facet-native implementations of those designs; provenance is also noted
in the affected source files.
## Celeritas-derived optimizations (LGPL-3.0)

The lossless culling, sorting and batching optimizations adopted in
PRs #1540 and #1554 originate from Celeritas (the `stonecutter` branch,
LGPL-3.0): receiver-driven shadow visibility and the SWAR angular
aperture frustum clamping (`SectionVisibilityGraph` /
`FastFrustumClamping`), the per-section translucent sort plan cache and
tight per-section Y bounds (`TerrainDrawStage` / `SectionDesc` /
`SectionVisibilityBaker`), the CUTOUT-to-SOLID pass promotion
(`AtlasSpriteIndex` / `SectionMesher`), and entity drop-shadow batching
(`EntityShadowBatch`). The implementations are facet-native; provenance
is also noted in the affected source files.
## VulkanMod-derived optimizations (LGPL-3.0)

Four lossless optimizations adopted in PR #1574 were derived from
VulkanMod (xCollateral/VulkanMod, LGPL-3.0): small DynamicTexture
pixel-content deduplication (`Lane2ImmediateRecorder` /
`VulkanTextureRegistry`), the 3-state region frustum classification
(`FrustumPlanes` / `TerrainCullStage`), the column-cached liquid biome
tint in `ForgeSectionScanner`, and the merge-sort insertion cutoff /
already-sorted short-circuit in `TerrainDrawStage`. The implementations
are facet-native implementations of those designs; provenance is also
noted in the affected source files.
