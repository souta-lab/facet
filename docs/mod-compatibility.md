# Mod compatibility scope

What Facet does with a mod's drawing, which mods are covered, and which are not. It is filled in as mods are tested;
nothing here is a prediction, and nothing here is a claim that "all mods work".

> **Corrected 2026-10-11.** Three rows below described instruments and defects that have since been replaced; they are
> corrected in place and the correction is named, because a stale "not yet usable" reads exactly like a current one.
> The verified mod set is now stated explicitly in "What is actually verified today".

**Direction (2026-10-09):** Facet is a Minecraft 1.12.2 / Cleanroom-specific native Vulkan renderer. The Forge and
Minecraft public APIs are kept as the **compatibility entry point**, not as an architecture to generalise: what sits behind
them is replaced by Vulkan rendering that understands what the call means in Minecraft. There is no plan to translate all of
GL so that all mods work, and no general GL-emulation layer is being built. See [the plan](plan.md), section 0.

## Current HEI presented-frame evidence (2026-10-13, after PRs #70 and #71)

**The old claim that in-world GUIs fail to reach the Vulkan presented image was false.**
[Issue #69](https://github.com/souta-lab/facet/issues/69) documents the correction: the allegedly
"identical world and GUI" screenshots were both captured **while the GUI was open**. The original
Resource Packs and Language frames visibly display their controls. Their equality says nothing
about whether the GUI rendered; comparison against a pre-GUI frame instead changes over 99.99% of pixels.

**New acceptance legs from the same rebuilt 0.0.4-alpha JAR**, sha256
`69496a109f1e3490b04ea51c3c51b815a2a8efc4be614b444c6d0fe6a07a8a75`, on
source commit `6f9663f1f` (the change merged as [PR #71](https://github.com/souta-lab/facet/pull/71),
rebased on [PR #70](https://github.com/souta-lab/facet/pull/70)):

| Physical GPU | Actual mod/screen | Exit / Vulkan validation | GUI screenshot | Picture gate |
|---|---|---|---|---|
| AMD Radeon RX 6400 (RADV) | HEI 4.31.2 loaded, `GuiContainerCreative` open since world tick 31 | 0 / **0 messages** | [Native Vulkan presented PNG](evidence/hei-current-amd-2026-10-13.png) | **UNCALIBRATED_PRESENTED_IMAGE** |
| Intel UHD Graphics 630 (ANV) | HEI 4.31.2 loaded, `GuiContainerCreative` open since world tick 35 | 0 / **0 messages** | [Native Vulkan presented PNG](evidence/hei-current-intel-2026-10-13.png) | **UNCALIBRATED_PRESENTED_IMAGE** |

Both screenshots visibly contain HEI's right-hand item grid, its search field, the creative inventory and
"Gold Ore" tooltip. In the same tooltip crop `(675,318,809,351)`, both GPUs have **828 white main-pass pixels**
and **693 gray shadow pixels**; the previously measured 73.4% missing-main-ink defect is addressed by PR #70,
with a same-JAR AMD ON/OFF control documented on that PR. The per-device validation report records
`gpuRequirementMet=true`, `jeiScreenOpenedAtTick`, `screenshotAtTickScreen=GuiContainerCreative`, and
`validationMessageCount=0`. The actual HEI jar is named in each game's log.

**Precise scope:** HEI loading, visible native presented item list/search box (not a typed search test),
creative inventory and vanilla tooltip are now *directly observed on both GPUs*. The scene has **no
calibrated GL-reference picture floor**, so the image verdict is **UNCALIBRATED**, not `PASSED` or `FAILED`.
These runs do not newly verify filtered-search interactions, recipe cycling, per-frame parity against GL,
or arbitrary third-party modpacks. The 2026-10-12 historical reference/candidate findings below remain as
historical evidence and are superseded for the particular tooltip bug by PR #70's controlled test.

**HEI API tests require an opt-in validation plugin, separate from the HEI mod itself.**
The normal renderer jar and default validation jar omit `FacetJeiPlugin` by design. On a clean worktree,
passing `-Dfacet.validation.jeiFilterText=diamond` or `-Dfacet.validation.jeiRecipe=true` without
compiling that plugin yields `ClassNotFoundException`/`jeiRecipeOpened=false`; this is a **fixture packaging
precondition**, not evidence that HEI's renderer or input failed. Rebuild the validation-only jar against the
same exact HEI jar installed in the test Prism instance:

```sh
HEI_JAR=/absolute/path/to/HadEnoughItems_1.12.2-4.31.2.jar
scripts/build.sh :forge122:validationRemapJar -Pfacet_validation_jei_jar="$HEI_JAR"
jar tf forge122/build/libs/facet-validation-client-0.0.4-alpha.jar | grep FacetJeiPlugin
```

The optional plugin is never included in the published Facet renderer JAR. The legacy work-directory
`jei_*.jar` opt-in still works for older scripts. Verify the plugin class in the **actual fixture JAR**
and the mod jar in the **actual game log** before making API-interaction claims.

**After enabling the exact HEI 4.31.2 plugin, both physical GPUs passed the four API-interaction legs
(2026-10-14 JST).** The renderer JAR stayed identical (`69496a109f1e3490...` SHA256); the
opt-in fixture JAR had SHA256 `79a05c2284a0bced49956ec7dd0908b1d16175ef00143a3e2cc4af7b961d8382`.
The same validation flags were exercised against AMD RX 6400 RADV and Intel UHD 630 ANV.

| HEI interaction / native displayed scene | RX 6400 | UHD 630 | Result observed from HEI's API |
|---|---|---|---|
| `jeiFilterText=diamond` | [filtered list PNG](evidence/hei-filter-api-amd-2026-10-14.png) | [filtered list PNG](evidence/hei-filter-api-intel-2026-10-14.png) | Before `visible=60 filtered=908 filterText=""`; after `visible=13 filtered=13 filterText="diamond"` on **both** |
| `jeiRecipe=true` | [Crafting GUI PNG](evidence/hei-recipe-api-amd-2026-10-14.png) | [Crafting GUI PNG](evidence/hei-recipe-api-intel-2026-10-14.png) | `jeiRecipeOpened=true`, displayed `mezz.jei.gui.recipes.RecipesGui` on **both** |

All four legs have `exitCode=0`, `gpuRequirementMet=true`, and `validationMessageCount=0`. The
HEI items, filtered-search results, Crafting GUI and category controls can be observed in the
actual **native Vulkan presented** PNGs. The filter was set through `IIngredientFilter.setFilterText`
(HEI's public API), **not by synthesising a keyboard event**. `jeiRecipe=true` opens the first
available recipe category through `IRecipesGui.showCategories`; it does not prove clicking every recipe.
All four screens are `UNCALIBRATED_PRESENTED_IMAGE` because the scene lacks a fixed GL comparison
floor: native visibility and functional HEI API state are verified, but full GL pixel parity remains
open. These opt-in results supersede the old `ClassNotFoundException` / recipe `false` fixture runs.

## Planned cohort (2026-10-12): the item/recipe mod is HEI, not JEI

Cleanroom's own modpack guide names **HadEnoughItems (HEI)** as the current choice for 1.12.2 and marks JEI
outdated for this loader ("JustEnoughItems (JEI) | Outdated | ✅ Use HadEnoughItems (HEI)"), and HEI is
Cleanroom's own fork with load-time, memory and render optimizations
([the guide](https://cleanroommc.com/wiki/end-user-guide/preparing-your-modpack),
[HEI](https://www.curseforge.com/minecraft/mc-mods/had-enough-items)). Its maven coordinate is
`mezz:jei:4.29.11` on `maven.cleanroommc.com`, so it is a drop-in for the JEI API that mods already target.

**What this changes for the plan**: the objective names JEI as the first representative mod, and on this
loader the honest target is HEI - the same API, the same GUI shape (item list, search bar, tooltips, recipe
pages, scroll, animation) and the same rendering paths, but the build Cleanroom itself recommends. A JEI jar
was fetched for a first look (`jei_1.12.2-4.16.5.1026.jar` from `maven.blamejared.com`), and JEI's own 1.12.2
issue tracker is dominated by OptiFine conflicts rather than by anything a renderer can fix.

**Status (2026-10-12)**: **HEI 4.31.2 is installed** in the Prism instance
(`HadEnoughItems_1.12.2-4.31.2.jar`, 890,976 bytes, `mcmod.info` modid `jei`, name "Had Enough Items", authors
mezz and Rongmario), fetched from `maven.cleanroommc.com/mezz/jei/4.31.2/jei-4.31.2.jar` — the coordinate the
project's own README gives for developers. The JEI jar fetched earlier was removed rather than kept beside it,
because two mods with modid `jei` in one instance is a conflict, not a comparison.

**The first leg that ran** (`r148-hei`): **6 mods locked** (the cohort was 3 before HEI was added), and
`worldTicksAtEnd=241` - **the game reached the world with HEI loaded**, which is the first of the four
conditions and the only one this leg establishes. It reported `presentedImageVerdict=FAILED_PRESENTED_IMAGE`,
which is **not** read here as a HEI defect: that gate is calibrated per scene and this leg did not run the
calibrated scene, so the verdict is evidence that the leg was not a picture leg, not evidence about HEI. A
scene-calibrated leg is still needed for the picture, the item list, the search bar and the tooltips.

**The earlier attempt did not run** (`r142-hei`): it reported `Waiting for the game slot (held by pid 2997923)`,
`endedBy=process-exit`, `elapsedSeconds=31.4` - a slot timeout, not a result, which is the same shape of
non-answer this project has already recorded once. What it does show is that the cohort was assembled with
HEI in it: the run's own debug log names `HadEnoughItems_1.12.2-4.31.2.jar` and the `jei` modid, so the
harness picked the jar up rather than ignoring it.

**What HEI's item list actually exercises, read from its own rendering path** (so the leg is judged against a
named expectation rather than "it looked fine"): the ingredient list is a **batched renderer**
(`IngredientListBatchRenderer` feeding `ItemStackFastRenderer`), and its `render` splits the ingredients into
**3d items with `GlStateManager.enableLighting()` and 2d items with `disableLighting()`**, drawing the 3d group
first, then the 2d group, then the overlays (stack counts) after `disableAlpha`. That is **the same
light-state contract the hotbar-item darkening was fixed on**, so this leg is a direct test of it: a wrong
lighting state shows up as 3d blocks too dark or 2d items wrongly lit, and the user's separate report of GUI
text darkening is plausibly the same family. The stack-count overlay is a second contract - it is drawn with
the font path after `disableAlpha`, so it also exercises the font work in flight.

What the leg has to show before this row can be called verified is unchanged: the game reaches the world with
HEI loaded, the item list, search bar and tooltips draw natively, and the run is `validationMessageCount=0`
with the picture gate's own verdict quoted. A leg that merely starts is not acceptance - and neither is one
that never got the slot.

**Measured 2026-10-12 (reference half first, candidate half below; owner gui-text, archived 2026-10-12 HEI acceptance record removed from `docs/` on 2026-11-06 — git history only).**
The reference says what the mod's screens should look like; the candidate half (further down) says what Facet
draws, and it is the candidate half that decides this row.
Four reference legs were taken with upstream Celeritas `d12425eaaf184e79` (jar sha256
`d12425ea…`), the same HEI 4.31.2 jar and fixture `c39840d62e3695e9`, scene `jeiScreen`+`keepInventoryScreen`
with `pinSections=64` at tick 200, all `validationClean=true` and `validationMessageCount=0`, all
`UNCALIBRATED_PRESENTED_IMAGE` (correct: the JEI/HEI screen variant has no calibration key - the fixture says
so with `fixtureUncalibrated`). What they establish on the reference side:

* **the item list draws with isometric icons**: the cell fill fraction (pixels differing from the icon
  square's modal colour) reads `min=0.234 median=0.781 max=0.848` over the detected 9x7 slot grid
  (`origin=(378,213) pitch=54`, i.e. 18 GUI px at scale 3) - the ~0.7-0.85 band an isometric icon occupies,
  against the ~1.0 a flat texture would give;
* **the search box filters and the picture shows it**: with `jeiFilterText=diamond` through the mod's public
  API `IIngredientFilter.setFilterText`, the mod reports `visible=13 filtered=13 filterText="diamond"`
  (from `visible=60 filtered=908 filterText=""`), the search field carries 801 pure-white text pixels against
  0 without the filter, and the item-list strip drops from 8988 to 1042 distinct colours;
* **the tooltip is drawn** (the grid's own "Gold Ore" at `(660,315)-(820,355)`, the region
  `compare_jei_pair.py` uses);
* **the screen transitions run**: `jeiScreenOpenedAtTick=31`, `jeiRecipeOpened=true` at 41 through the mod's
  own API (`IRecipesGui.showCategories`), `screenshotAtTickScreen=mezz.jei.gui.recipes.RecipesGui` on the
  recipe leg and `none` on the cycle leg, i.e. inventory -> HEI -> back.

Two corrections the measurements force on this file and on the fixture's own description: **`jeiScreen` opens
`net.minecraft.client.gui.inventory.GuiContainerCreative`, not `GuiInventory`** (the fixture's world is
CREATIVE), and **a keystroke cannot be delivered to HEI's search field from a fixture** - characters sent
through the screen's own `keyTyped` leave the mod's filter at `keyboardFocus=false filterText=""`, because the
mod reads the LWJGL keyboard event rather than the method's arguments. The filter is therefore driven through
the mod's API and the artifact names that path (`jeiFilterTextPath`) rather than presenting it as a keystroke.

**The candidate half is now taken** (`hei-cand`, `hei-cand2`, `hei-cand-cycle`; same fixture and flags as
`hei-ref-list`, facet jars `543745fbe076f15d…` = the content of HEAD `cc103738f` and `7bd467145b0d28e4…` =
that plus perf-ring's F3-panel WIP, `glless`/`presentReadback`/`validation`, RX 6400, all
`validationClean=true`, `validationMessageCount=0`, `errors=0`, `UNCALIBRATED_PRESENTED_IMAGE`, counter read from
the last `FACET_VERIFY` line, `via=fixture end`). Measured against the reference frame:

* the grid, the icons and the filter **match**: the same detected `origin=(378,213) pitch=54 cols=9 rows=7`,
  cell fill `median=0.781 mean=0.682` against the reference's `0.681`, the search box's 801 pure-white text
  pixels identical to the reference's 801, and the mod's own `60/908 "" -> 13/13 "diamond"` unchanged;
* the transitions **match**: `jeiScreenOpenedAtTick` 30/33 against 31, `jeiRecipeOpenedAtTick` 43 against 41,
  `screenshotAtTickScreen=none` on the cycle leg exactly as on the reference's, i.e. inventory -> HEI -> back;
* **the tooltip does not match**, and this is the finding of the leg: the vanilla item tooltip loses **most of
  its main text pass** under GL-less - 585 of 797 shadow-coloured pixels have no main-pass pixel (reference
  `0 / 693`), the white ink drops 828 px -> 238 px, and the candidate's white pixels are a strict subset of the
  reference's (same glyphs, same positions, cells simply not drawn). It is scoped to the **vanilla** GUI text of
  that screen: HEI's own search-box text is pixel-identical to the reference (0 / 675), and the item-count and
  hotbar regions match at `mean|d|=0.000`. Two candidate builds give the same numbers, so it is not a capture
  race. It is the user's dark-text complaint on a real mod screen, reported to the renderer owners rather than
  fixed here (archived 2026-10-12 HEI acceptance record removed from `docs/` on 2026-11-06 — git history only;
  instrument `scripts/cpu-contract/font-shadow-main-check.py`).

**At the historical 2026-10-12 build**, the row was **"HEI loads; the reference is established; the candidate's item list, icons, filter and screen
transitions match it, and the tooltip text does not"** - the mod's own screens are accepted except for that
defect, and the defect is in the shared font path, not in HEI's rendering. It is **not** an unqualified
"HEI verified" and must not be read as one: the acceptance gate for this row is the tooltip crop, and the
tooltip crop is the thing that fails.

**Round 168 additions, kept separate from the measurement above:**
* **The user reports HEI works in their own session** ("HEI動作確認済み"). That is a user observation on a
  different build and a different scene from the legs below, so it is recorded as such: it does not close this
  row, and it does not contradict the tooltip measurement either - a tooltip that loses part of its main pass is
  still a working mod screen to a player who is not looking for it.
* **Re-measured on the merged build** (jar `7e7a16597d1d73a0`, which includes the font-batching PR #12, fixture
  `5eb174f084d525c7`): the tooltip reads **`shadow_px=797 shadow_without_main=585 (73.4%)`** - pixel-identical
  to the candidate measured before #12 - and the search box stays at `675 / 0`. So #12 neither fixed nor
  regressed this defect; the instrument needs the tooltip's own colours to reproduce the numbers
  (`--main 255,255,255 --shadow 63,63,63 --scale 3`), which are recorded here because the earlier entry did not
  name them and a reader cannot reproduce the row without them.

## Historical baseline cohort (2026-10-11; not the latest HEI acceptance)

This section records the older terrain-only cohort. The 2026-10-13 **current HEI
GUI evidence is above**; "no content mods" below applies only to that older cohort, not the new AMD/Intel
HEI acceptance legs.

Measured on the runs cited in `docs/plan.md` and the archived `scope-and-limits` record (removed from `docs/` on 2026-11-06; git history only); the mod set is what the harness puts in the
run's own game directory, read from that directory and from the run log, not from the Prism instance:

| Component | Version | Role | Verified |
|---|---|---|---|
| Cleanroom | 0.6.13-alpha | the runtime | AMD RX 6400 and Intel UHD 630, JDK 25, LWJGL 3.4.1 |
| Fugue | 0.24.4 | Cleanroom library mod | loads and the game reaches the world in every cited run |
| Scalar (+ scala-library 3.9.0, scala-parser-combinators 2.4.0) | 3.9.0 | Cleanroom library mod | same |
| `facet-validation-client` | 2.5.12-facet.0.1.0-dev.1 | the fixture, **not shipped** | drives the scene, camera, screen and capture |
| Facet | 2.5.12-facet.0.1.0-dev.1 | the renderer under test | same |

**No third-party content mod was in this earlier terrain-only cohort's set** - the table above records
what those older Intel/AMD terrain runs loaded. That historical cohort is separate from the current HEI legs.

**Correction, 2026-10-11 (audit B12).** An earlier version of this file went further and said no JEI jar was ever loaded,
reading the run names as a misnomer. That was wrong, and it turned real past runs into a fabrication. Both things are
true and they are different claims:

- The **earlier terrain-only cohort** in these historical runs had no JEI/HEI jar; `jeiScreen` is a validation
  **screen-opening knob**, not proof that JEI/HEI loaded. In a CREATIVE world the knob opens
  `net.minecraft.client.gui.inventory.GuiContainerCreative` (the Minecraft client chooses the inventory
  screen), and the mods directory and log are required to prove the mod was actually present.
  The 2026-10-13 acceptance above independently verified the installed **HEI** jar in both runs.
- **Earlier runs on 2026-10-11 did load JEI and two other mods**, and their evidence is below. They are **past
  evidence**, not current acceptance: none of them passed the picture gate, and the current cohort has not re-run them.

## Past evidence: runs that did load content mods (2026-10-11, before this cohort)

Read from each run's own lock file and log in `.facet-work/`, not from memory. Every hash is the one the run recorded
for the jar it loaded.

| Run | 2026-10-11 | Leg | Mods (jar sha256 prefix) | Verdict | What it is evidence of |
|---|---|---|---|---|---|
| `mod3-glless-jei` | 01:10:56 | GL-less | **JEI `jei_1.12.2-4.22.0.1035.jar` `e592b0019aa0cd32`**, facet `9b0913a314fe7bd4`, fixture `9ea72bc9df85d94c`, Fugue `438248925eb38d16`, Scalar `9fa05d84b72f31df` | `FAILED_PRESENTED_IMAGE` | JEI loaded and initialised (`latest.log`: 43 JEI lines, JEI startup present), the fixture opened its inventory screen at tick 30, and the run reached tick 202 under GL-less |
| `mod5-bridge-jei` | 01:20 | GL bridge | the same JEI `e592b0019aa0cd32`, facet `6dcfba123f51ee43`, fixture `99cf2e432e59774b` | `FAILED_PRESENTED_IMAGE`, `presentedNonBackgroundFraction=0.777045` | the same JEI jar under the bridge leg, with a picture |
| `mod6-bridge-hudmods` | 01:24 | GL bridge | the same JEI jar, **AppleSkin `AppleSkin-mc1.12-1.0.14.jar` `4bbd37edecff0b42`**, **MapWriter `mapwriter-2.8.15.jar` `e9a0551013ab785e`**, facet `6dcfba123f51ee43`, fixture `99cf2e432e59774b` | `FAILED_PRESENTED_IMAGE`, `presentedNonBackgroundFraction=0.791715` | three content/HUD mods loaded together in one run; their HUD and map drawing were in the frame |

**What these runs do not show**, and must not be read as: a passing picture acceptance with JEI, AppleSkin or MapWriter
(each verdict is `FAILED_PRESENTED_IMAGE`), correctness of JEI's recipe rendering, or anything about the current jar. The
runs are from git heads `967ea5a8`, `ee397a6e` and `04a0ca8e` with dirty trees, hours before the current cohort, and
**the current cohort has not been re-run with any of these mods**. Re-running them is the way to turn this table into a
current claim; until then it stays a record of what was measured then.

## Covered: Forge API mods

Mods that draw through Minecraft's own entry points - `Tessellator`, `BufferBuilder`, `WorldVertexBufferUploader`,
`GlStateManager`, `RenderItem`, `TESR`, the Forge render events - are the ones the swap can see. Capturing them is what
"no changes required from the mod" means, and it is a claim about the *entry point*, not about every call a mod can make.

| Mod / caller | What it does | Status | Evidence |
|---|---|---|---|
| Vanilla renderers (entities, particles, sky, GUI, text) | The same entry points | Captured where a pipeline exists; refused with a reason and drawn by GL where not | per-format histogram and `FACET_GROUP_BOUNDS` in the 2026-10-11 GL-less runs; GUI/HUD regions compared against the stored GL reference (archived `scope-and-limits` §1 in git history) |
| Validation fixture (`org.soutalab.facet.validation`) | Forge render event drawing `POSITION_COLOR` quads with `Tessellator`/`BufferBuilder`/`GlStateManager` | **Corrected:** it is the primary instrument now, not "not yet usable". Its batches are accepted and counted per format, and its presented-frame dumps are the picture evidence for every GL-less acceptance | `docs/plan.md` §0.114-§0.147; `facet offer decisions: offers=5000 accepted=4892 glBodyCompleted=154` in a 2026-10-11 GL-less run |
| ITEM-format callers (`RenderItem` path) | 28-byte `POSITION_TEX_COLOR` batches | **Corrected:** the layout is mapped to id 4 and accepted (`id4=3752/3752` in a 2026-10-11 GL-less run); a sprite-scale difference against the reference is open and is **not** the GUI model-view - all 1344 measured groups carry model-view scale `(16,-16,16)` | run `gs-item2`, jar `c42e3eebe6d0858f`; reported to the pipelines/texture owners |

### The entry-point inventory (what the swap can and cannot see)

Grounded in the real 1.12.2 sources (SRG names are what mods link against). Restored from the pre-0.3
`docs/forge-api-vulkan-inventory.md`; the bridge-era translation design in that document is superseded, the
inventory and the boundary are not.

- **The single immediate-mode draw entry** is `WorldVertexBufferUploader.func_181679_a(BufferBuilder)`.
  `Tessellator.func_78381_a()` ends there, and so does every `BufferBuilder`-based renderer (entities, TESRs,
  items, particles, GUI, sky, clouds, weather). Intercepting it covers the whole immediate path.
- **Vertex transformers and model data are not entry points — do not touch them.**
  `IVertexConsumer` / `VertexBufferConsumer` / `LightMap` / `QuadGatheringTransformer` write into a
  `BufferBuilder`, so their output is already covered by the uploader interception; `BakedQuad`, `IModel`,
  `IModelState`, `TRSRTransformation` are pure data and transforms.
- **Event dispatch is not rerouted.** `RenderWorldLastEvent`, `RenderGameOverlayEvent`,
  `DrawBlockHighlightEvent` and their kin keep their order and signatures exactly; the mod then draws through
  the covered entry points, or through raw GL (below).
- **What the entry points cannot capture:** mods that call LWJGL directly (`GL11`, `GL20`,
  `GL.createCapabilities`), compile their own GLSL, or use GL-only features (raw-GL FBOs, `glReadPixels`,
  display lists through `GL11.glNewList`) bypass the classes above. Those need GL-entry interception or
  per-mod work; per-mod results are the "Investigated individually" section below.

## Investigated individually: direct GL, GLSL and native-GL mods

These call LWJGL themselves or ship shaders that they bind through GL. The Forge entry points never see those calls, so the
swap cannot capture them, and there is **no general translation layer** to fall back on. Each one is investigated where it
draws, and the outcome is recorded per mod rather than promised in advance.

| Pattern | Where it was found | What happens now |
|---|---|---|
| `org.lwjgl.util.glu.Project.gluPerspective` for the world projection | `EntityRenderer`, four call sites | **Corrected 2026-10-11:** a `GluProjectionMixin` exists and the projection channel is being reconciled (`docs/plan.md`, task-1); the old "compiles and applies but never fires (`matrixChannels=persp:0`)" note is superseded. The matrix mirror, not a GL read, is what the immediate path draws from (`VulkanTerrainGpuBackend` `MIRRORED_MATRICES`) |
| `GL11.glMatrixMode` / `glLoadIdentity` / `glFrustum` around the projection | `EntityRenderer` | Mixing into LWJGL's own `GL11` is ruled out by measurement: the client exits 255 about 5.7 s in, before the mod list finishes |
| Anything else that bypasses `GlStateManager` | — | Not enumerated. The state counters show what does come through, so gaps are visible rather than assumed. One gap is measured: the GL enable record behind `glIsEnabled` and the `GlStateManager` mirror can disagree, and `FACET_GROUP_BOUNDS` now prints both (`state=` and `glBlend=`/`glDepthTest=`) so a mod that calls `glEnable`/`glDisable` directly is visible |

## Not supported, and why

One boundary first: **"a Forge API swap makes every mod work" is not claimed anywhere, and it will not be.**
What is supported is the entry-point surface below, measured per mod.

| Item | Reason |
|---|---|
| Normal Forge (Java 8 / LWJGL 2) and Forge + lwjgl3ify / RFB configurations | Cleanroom is the only supported runtime; their startup paths are out of scope. This is a decision, not a limitation discovered later |
| Direct LWJGL / GLSL mods, emulated call-by-call | Not emulated. The project does not translate GL call by call and will not; such mods are investigated individually and their drawing sites either get a specific equivalent or are listed as unsupported |
| Zink (Mesa's GL-on-Vulkan translation driver) | Not adopted: Facet is a native renderer, not a translation layer. If Zink is ever tried for a specific environment, that environment is verified first and only then added to the compatibility tables |
| Kirino as a co-owner of terrain | Never two terrain owners: Kirino's own terrain drawing and Facet's terrain path do not run as simultaneous owners of the same terrain |
| Mesh shaders as a requirement | Never required, by policy (the reference-implementation decision is recorded in [rejected-approaches.md](<rejected-approaches.md>)) |
| Windows, macOS, NVIDIA, and any GPU not yet run here | Untested. The renderer is capability-checked rather than name-checked, but untested is untested |
| Framebuffers other than the verified RGBA8 + D24 contract (MSAA, other formats, custom blit chains) | The hybrid copies through a fixed contract; a mod using something else needs explicit support or a real fallback (audit S14) |
| Shader packs, OptiFine-style pipelines, and mods that bind their own GL programs | They replace the GL pipeline the swap sits in; no support is planned without a per-mod answer |
| Mods that call GL directly for drawing | Captured only if they happen to route through the entry points; otherwise a per-mod investigation, not a layer |
| Gnetum (gnetum) | Refused at startup (`FacetCompetitors`): it draws the HUD into its own framebuffer and composites it later, while Facet draws the HUD natively every frame. Measured on legs e2ee-amd14/15, the presented frame lost the hotbar, the hand and the minimap and was darkened or washed out around them |
| Custom Loading Screen (customloadingscreen) | Refused at startup (`FacetCompetitors`): replaces the Forge loading screen, which Facet draws natively |
| SmoothFont (smoothfont) | Refused at startup (`FacetCompetitors`): replaces the font renderer's glyph drawing, which Facet batches natively (a VerifyError against Facet's text path was observed on leg e2ee-amd3) |
| Nothirium (nothirium) | Refused at startup (`FacetCompetitors`): replaces the terrain renderer |
| Naughthirium (naughthirium) | Refused at startup (`FacetCompetitors`): not itself a terrain renderer but a mixin patch layer over Nothirium (which Facet refuses at startup), un-freezing what Nothirium's static terrain bake freezes. Facet audited the seam catalogue (item 436) and found no code gap to patch — facet ticks animated textures separately from terrain meshes (item 330), and third-party block rendering goes through Forge's `BlockRendererDispatcher` — so the refusal rests on the Nothirium requirement. Wording corrected per item 436: the earlier shared "replaces the terrain renderer" was stronger than the fact (ARR; no code read) |
| OptiFine (optifine) | Refused at startup (`FacetCompetitors`): a competing whole-renderer overhaul — it replaces the terrain renderer, the GL/shader pipeline and the font renderer, all paths Facet owns |
| Vintagium (vintagium) | Refused at startup (`FacetCompetitors`): Sodium's chunk engine ported to 1.12.2 — a second terrain renderer, which cannot coexist with Facet's |
| Relictium (relictium) | Refused at startup (`FacetCompetitors`): a fork of Vintagium; the same terrain-renderer replacement |
| Phosphor (phosphorlighting) | Refused at startup (`FacetCompetitors`): its sliced `@ModifyVariable` search on `Chunk.setBlockState` finds no target whenever Facet is present, and the launch aborts with an `InjectionError` (leg 439a, 2026-11-20). A diagnostic build with Facet's only Chunk mixin removed entirely crashed identically (E1), so the trigger is Facet's presence at config/plugin level, not a mixin sharing the Chunk target; the exact point is unconfirmed. Phosphor is unmaintained (upstream frozen since 2020); the recommended replacement is Pulsar Lighting Engine, as the README's Install section already directs. Its maintained successor fork Hesperus 0.2.9.3-SNAPSHOT also passed the same leg (439b, presented frame matching the Facet-only control), so it coexists, but it is not the recommended target |
| Celeritas Dynamic Lights (celeritasdynamiclights) | Refused at startup (`FacetCompetitors`): targets the retired Celeritas addon surface (Ledger I/II). Facet includes its own GPU-shader Dynamic Lights (`-Dfacet.dynamicLights=true`, zero chunk remeshing); remove this addon |
| Celeritas Leaf Culling (celeritasleafculling) | Refused at startup (`FacetCompetitors`): targets the retired Celeritas internal renderer surface (Ledger III-1). Leaf culling is already built into Facet natively (`leafCullingMode`, default `SOLID`); remove this addon |
| Celeritas Extra (celeritasextra) | Refused at startup (`FacetCompetitors`): targets retired Celeritas internal GUI/renderer hooks (Ledger I/III). Its main performance features (visible-only animated textures, idle/unfocused frame cap) are built into Facet natively; remove this addon |
| Actinium (actinium) | Refused at startup (`FacetCompetitors`): a competing whole-renderer overhaul — it replaces the terrain renderer, the GL/shader pipeline and shader pack support, all of which Facet now provides itself; the two cannot run together, remove Actinium |
| Demonica (demonica) | Refused at startup (`FacetCompetitors`): replaces the shader pipeline. Facet now interprets shader packs itself, and the Facet + Demonica combination is no longer supported; remove Demonica |
| EntityCulling (entityculling, tr7zw) | Refused at startup (`FacetCompetitors`): runs its own CPU-ray occlusion culling over entities and block entities — the culling Facet now performs itself with the per-AABB Hi-Z test (issue #429 section 1), so the two would double-cull the same subjects with independent verdicts. Facet's implementation is the superset (policy decided 2026-11-30; the refusal was enabled when Facet's implementation landed, PR #469); remove EntityCulling |
| Entity Culling (entityculling, meldexun) | Refused at startup (`FacetCompetitors`): the meldexun build of the same CPU-ray entity / block-entity occlusion culling, refused on the same terms as the tr7zw build above (both jars carry the modid `entityculling`; the startup check tells the builds apart by their marker classes); remove Entity Culling |

The startup refusal keys on a marker class only the mod's own jar carries. `-Dfacet.allowCompetitors=true` lifts the
refusal at the user's own risk; the measured failures in the rows above are what it re-admits.
Actinium has a second seat: its jar carries a class with the same name as Facet's loading plugin, and in the load
order where that class wins, the loader skips Facet's coremod before the refusal can run — so the check runs again
at mod construction, and that order is refused with the shadowing named. In that order the
`-Dfacet.allowCompetitors=true` hatch no longer admits two renderers; it admits Actinium plus Facet's unloaded shell.

## Not verified together

These mods overlap a path Facet owns or feeds, but the conflict is partial, feature-specific or unmeasured, so
they are **not** refused at startup. They have not been run with Facet; the notes say what the overlap is, read
from each mod's own source or documentation during the 2026-11-17 rendering-mod survey. A measured failure is
what would move a row from here into the refusal table above.

| Mod | Overlap |
|---|---|
| VanillaFix | Coexists, measured 2026-11-21: VanillaFix 1.0.10-150's `MixinTextureMap` `@Overwrite` of `TextureMap.updateAnimations` used to kill Facet's required texture mixin at startup — the visible-only animation gate aimed inside that method, and no expression target survives the overwritten body (the `List.iterator()` call is ambiguous there; the sprite-list field read is owned by VanillaFix's shadow). The gate now sits at the method boundary, and leg run-compat445f (RX 6400, 2026-11-21) boots with both mods and produced a healthy validation report, with the Facet-only control (run-compat445g) equally healthy. Its visible-texture feature overlaps the same pass Facet's gate replaces while that option is on; its crash-report and profiler parts do not touch the renderer. Chibi is the modern successor — CleanroomMC's modpack guide recommends it in VanillaFix's place — but VanillaFix itself is not refused |
| BetterFps | Replaces fog setup and the beacon-beam renderer and rewrites `MathHelper` globally — all places Facet's own code also passes through; its logic-only parts are unaffected. Adjudicated 2026-12-10 (q-facet-v040-0851, record `BETTERFPS-0851-VERDICT-2026-12-10.md` in the night-queue): **not** added to the startup-refusal table. Its 1.12-branch source (Guichaguri/BetterFps) confirms the overlap is narrow and mostly config-gated — `FogPatch` is a `@Copy(REPLACE)` of `EntityRenderer.setupFog` gated on its fast-fog option being disabled, `FastBeaconRender` replaces the beacon beam renderer, and `MathTransformer` rewrites `MathHelper` sin/cos with a selectable approximation. Facet hooks `setupFog` itself (`EntityRendererMixin`), so the fog overlap is real, but no failure has been measured with the two together, and this table's own rule is that a measured failure is what moves a row into the refusal table above |
| Alfheim Lighting Engine | Replaces Minecraft's lighting engine wholesale, which changes the light values Facet bakes at meshing time. It replaces the data producer, not a drawing path Facet owns, so it is documented here rather than refused (decision recorded 2026-11-17, item 311). The ground is the data-producer one, not an absence of measured failure — a failure has been measured: Alfheim's client light pass re-marks the same sections for rebuild every tick (Enigmatica 2 Expert: ~80,000 marks a second over ~440 sections, with LittleTiles' light listener feeding it back), so distant terrain never settles (recorded 2026-10-26 in `CeleritasVintage`, which logs a startup warning naming Alfheim unsupported and pointing at Pulsar). An earlier version of this row said no failure had been measured; that was wrong against the project's own record and is corrected here. Its successor Pulsar is covered by the same decision — next row |
| Pulsar | The current successor in the Alfheim/Hesperus line: a Starlight-based lighting-engine replacement for Cleanroom (LGPL-3.0). Same decision as Alfheim — documented here rather than refused — and the same data-producer reason, but the measurement state is Pulsar's own: no failure has been measured for Pulsar itself (the re-marking failure in the Alfheim row above is Alfheim's measurement, not Pulsar's). Its README claims support for Celeritas's rendering pipeline — the mod's own claim, unverified for Facet. Its RGB mode changes the light data model itself (per-channel light, not just different values); supporting that is a later item's question, not a refusal ground |
| Hesperus | The maintained Phosphor fork: it rewrites light propagation internals behind unchanged interfaces, the same data-path family as Alfheim, one step further from the renderer. It drops Phosphor's sliced injection, and on leg 439b (2026-11-20) it loaded with Facet and the presented frame matched the Facet-only control, so it coexists; the recommended replacement for Phosphor is Pulsar (see the refusal table above and the README's Install section) |
| FoamFix | Model/texture memory surgery; its texture-animation path and dynamic item models intersect Facet's texture layer and would need per-feature checks |
| VintageFix | Dynamic resources change *when* models bake, which intersects Facet's model-to-mesh timing; no path is replaced |
| TexFix | Frees CPU-side sprite data after upload; only a conflict if Facet ever re-reads sprite data after upload. Facet now carries the mechanism itself, clean-room and off by default (item 387, see "Built into Facet" below), with a census that prints what would be freed before freeing it — the behaviour this row describes has a native answer, and the mod itself stays here, unverified together rather than refused |
| LoliASM / CensoredASM | Its on-demand animated textures and baked-quad rewrites sit in Facet's model/texture layer; no renderer replacement |
| Particle Culling | Filters which particles are submitted rather than replacing a renderer; under Facet the submission path it hooks is itself replaced, so the mechanism belongs inside Facet |
| FPS Reducer | No renderer conflict: it throttles the frame rate from outside the paths Facet owns. Facet now has its own idle/unfocused cap (item 388, see "Built into Facet" below); if both are used, the two caps compose — each sleeps toward its own target, so the effective rate is the lower of the two rather than either one alone |

## Built into Facet

Mechanisms Facet has taken in from the field, reimplemented in its own shape. Each entry names its origin;
the full accounting (license route, proving measurement) is in the absorption ledger the project keeps.

| Origin | What Facet took in |
|---|---|
| VulkanMod-Next (vertex packing, D23) | The packed-terrain-vertex direction, as of 2026-11-18 (item 351): Facet's compact 24-byte chunk vertex — the honest floor for its full attribute set, since the draw/light word is fully allocated and `a_RdhFactor` carries a measured bilinear colour correction that cannot fold — is now the default terrain vertex format, where the 32-byte float format was the default before. The vanilla-like 32-byte format remains selectable for content that needs full float position/UV precision. VulkanMod-Next's own 16-byte stride was audited and not transcribed: it presupposes dropping the correction term and part of the draw/light word, which are named semantic losses in Facet's attribute set, not folds |
| Vulcanizator (survival layer) | The failure-isolation discipline, as of 2026-11-17 (item 327): every native stage that can fail independently has a kill switch (`-Dfacet.vulkan.stage.terrainPipelines=off`, `-Dfacet.vulkan.stage.postChain=off`) consulted *before* any native work, so on a hostile driver the dangerous call is never made; a stage that fails at runtime quarantines itself for the session instead of being retried every frame (a failed post-chain creation trips immediately, three consecutive submission failures trip the threshold), while its fallback — a skipped pass, the caller's GL chain — carries the frame. Hardware profiles that measurement has shown dangerous are gated before start in a recorded table (`HardwareProfileGates`; first entry: the async presenter defaults off on Windows, where external testing twice lost the Vulkan device), and the options loader migrates stale config values this build mishandles back to their safe values at load, logged (first rule: a stored non-zero chunk fade-in duration, BH-33). The isolation policy is pinned by an offline fault-injection test suite in the test tree |
| Vulcanizator (terrain budget, V-03) | The per-frame visible-terrain budget discipline, as of 2026-11-18 (item 328; defaults updated 2026-11-22 for issue #422): the terrain passes support an opt-in per-frame vertex and draw cap (`-Dfacet.vulkan.terrainMaxVertices` / `-Dfacet.vulkan.terrainMaxDraws`, both default to `0` = unlimited so large vanilla render distances such as RD 32 do not drop `CUTOUT_MIPPED` leaves or `TRANSLUCENT` water); when enabled, a batch that would cross the budget is dropped whole and counted (`FACET_TERRAIN_BUDGET` instrument, cumulative counters in the backend diagnostics), cached-batch rebuilds are rate-limited against an adaptive per-frame time target, and while a rebuild is deferred the last-good cached batch is drawn as-is — safe because the storage deletes a cached batch the moment its sections' meshes change, so a stored batch always references live arena ranges. Measured on the Demonica fixture: a 16-draw cap held every frame at the cap with 5,516 dropped batches counted and a clean exit; at the defaults the same scene dropped nothing |
| Vulcanizator (handle generations, V-04) | The generation discipline for recyclable GL names, as of 2026-11-18 (item 328): facet's records keyed by a texture, framebuffer, program or shader name are forgotten on every deletion route, not only the vanilla one, so a recycled name starts empty instead of inheriting its predecessor's state. The shared depth store and the publication depth record (whose forgets previously had no production callers), the texture mirror on the raw `glDeleteTextures` route, the program/shader registry through the stub's own delete dispatch (a shader deleted while attached keeps its source for that program, as GL defers the deletion, and for no other), and the main-framebuffer name set all forget at the same funnels now; a unit test that deletes and recreates names through the registry and the stub dispatch pins the behaviour. **Named remainder (2026-11-18, item 367):** two groups were audited and kept as accepted risk rather than converted — the chain-pair bookkeeping (`RenderTargetRegistry` aliases and framebuffer names, `GllessFrameTarget.chainPairs` + `chainPairOwners`, `FramebufferCache` generations) and the stub's FBO attachment maps (`framebufferColorTextures` and the reverse/depth maps, which are not scrubbed on texture delete). Both can only mis-handle a name that is *re-issued*, and the GL-less stub never re-issues one (one monotonic counter, no free list, shared by the dispatch and the transformer window; exhaustion throws). What remains is bounded: a chain pair parked for a deleted framebuffer survives until its colour texture is deleted or teardown, per-name tuple records stay after their framebuffer is gone, and a texture deleted while its framebuffer lives leaves a stale attachment record whose only effect is that a later bind publishes a retired name — which resolves to a counted refusal, not to another object's image. The vanilla `System.identityHashCode` key is a separate case (JVM reuse is only ruled out among live objects) and is unmeasured; its state is forgotten at the `deleteFramebuffer` hook. Re-entry: introducing any name re-issue (a free list, a second allocator, a driver-supplied name) voids this disposition and requires re-auditing the four groups. The invariant and the per-group residuals with their re-entry conditions are recorded in [glstub-strategy.md](glstub-strategy.md) |
| VulkanMod-Next (draw-list retention, D25) | Frame-to-frame retention of the terrain draw list, as of 2026-11-18 (item 350): each assembled multi-draw batch keeps its encoded indirect packet block and its offset verdict, and the renderer copies the retained block into the frame's recording page instead of re-encoding it per offer; the index-buffer bind an offer would repeat is skipped while the renderer can prove from its own bind funnel that the buffer is already bound (the belief is forgotten at every pass head and recording begin, so a wrong skip cannot outlive a pass). Measured on the RX 6400 validation fixture under item 325's protocol: terrain batch CPU 0.312 → 0.228 ms/frame static and 0.497 → 0.213 ms/frame with the camera flying into fresh chunks, with the retained bytes verified equal to the direct enumeration over 55,092 draws. Kill switches: `-Dfacet.vulkan.indirectPacketRetention=false`, `-Dfacet.vulkan.indirectBindSkip=false` |
| VulkanMod-Next (dynamic light, D13) | Shading-time dynamic light, as of 2026-11-18 (item 326): light carried or emitted by entities — held and dropped emissive items, burning mobs — reaches the terrain shading without remeshing. Once per frame the sources around the camera (radius 32, nearest 32) are gathered into a small uniform block at binding 3 of the terrain pipelines' descriptor set, and the terrain vertex shader raises each vertex's baked block-light coordinate by the strongest source's `level − distance`, sampled through the game's own lightmap so the colour and the one-level-per-block falloff are vanilla's. Level rules follow VulkanMod-Next's (burning 15, ignited creeper 10, held/dropped stack light with the lava bucket at 15 and the blaze rod at 10). Since PR #426 (2026-11-21) the feature is off by default and `-Dfacet.dynamicLights=true` is the opt-in, so Facet's own dynamic light does not compete with a mod running over the Ledger II surface; the property key itself is unchanged. Proved on the validation fixture by A/B against the feature's own kill switch (`-Dfacet.dynamicLights=false`) — a proof measured while the feature was still on by default: the presented frame gains a brightened pool of 6,651 pixels (mean +8.86 luminance) exactly over the darkened test chunk around a dropped torch, with control bands unchanged. Scope: sources light the terrain; the entity/particle brightness mirror is a named follow-up, and static emissive blocks are not re-added (vanilla already bakes them) |
| LoliASM / VanillaFix (visible-only animated textures) | Only animated atlas sprites that are actually used are ticked and re-uploaded each tick: the sprites of sections in the current render lists, plus any sprite drawn through the immediate path (entities, block entities, particles) or rendered as an item. The option is `animate_only_visible_textures`, on by default; with it off the vanilla all-sprites path runs untouched. Verified by tick count on 2026-11-18 (item 330): in the validation instance's 22-sprite atlas, about 3 sprites per tick update with the gate on against all 22 with it off, and the visible set (water, lava, fire) keeps advancing |
| FPS Reducer (idle/unfocused frame cap) | The idle throttle, as of 2026-11-18 (item 388): when the player enables it (`idle_frame_cap` in the video settings, **off by default** — the headless fixture has neither focus nor input, so a default-on cap would silently cap every measured leg), `FacetFramePacing` lowers its target to `min(player frame limit, cap)` while the SDL window lacks input focus or is minimized (cap: `unfocused_frame_limit`, default 30 fps), or after `idle_delay_seconds` (default 300) without keyboard/mouse input, watched through an SDL event watch (cap: `idle_frame_limit`, default 30 fps). Input restores the full rate on the next frame, the 20/s tick is untouched (the cap spaces frames, it does not skip ticks), and under FIFO present the pacing class still does not sleep, so the cap adds nothing there. An enabled cap announces itself once in the log (`FACET_IDLE_CAP`) and in the validation report (`idleCap` property), so a leg always names whether it ran capped. Acceptance legs (unfocused interval matches the cap, focus regain restores the interval, off-state frame times unchanged) are the recorded remainder for the fixture slot; no measurement is claimed yet |
| TexFix (settled CPU texture data release) | The settled-texture release, as of 2026-11-18 (item 387): after load settles, Facet can release the CPU-side copies it no longer needs — its own per-texture capture buffers and settled static-sprite pixel data, the font atlas image (~69 MB) included — instead of holding every texture's CPU copy for the session. The mechanism is census-first: `FACET_FRAME_CENSUS` prints what would be released (static vs single-frame-static split, capture bytes) on every resource reload **with the release off**, so the numbers are on record before anything is freed. The release itself is **off by default** (`-Dfacet.releaseTextureCpuData=true` enables; `-Dfacet.releaseTextureCpuData.exclude=<icon-name substrings>` is the exclusion list); animated sprites are always excluded, and eligibility is "no animation metadata", so the release's safety does not rest on the single-element inference that remains unmeasured. TexFix's license is UNVERIFIED (item 437's primary check: the CurseForge license field is empty), so this is a clean-room implementation of the behaviour, no code read in. Acceptance legs (a same-scene leg presented PASSED with the census lines captured; a release-ON leg checking the font atlas and animated sprites after F3+T and a resource-pack change) are the recorded remainder for the fixture slot (item 410); no memory-saving figure is claimed yet |

| VulkanMod-Next (patch groups and quarantine, D19) | The per-group patch toggles and the cross-launch quarantine, as of 2026-11-18 (items 389/400/401; design ITEM356-DESIGN-2026-11-18): Facet's mixin patches are registered in one string-only table (`PatchGroups`, ten groups) and gated before application — a group the player has switched off, or that an earlier launch recorded as failed, is not applied, and the skip is announced by name (`FACET_PATCH_SKIPPED`, with the remedy in the same line). A patch that fails to apply still fails that launch — the rest of its group may already be mixed into the same classes, so the launch is not carried on a part-group — but the failure is written to the persistent ledger (`config/facet-patches.cfg`) and the *next* launch skips the whole group and reaches the menu; deleting the `quarantine.<group>` line retries the group, and nothing clears a quarantine automatically. Four groups are essential (mechanism, terrain geometry, entities, textures): they can never be switched off or quarantined, their failure stays fatal, and the log says so (`FACET_PATCH_ESSENTIAL`). Deliberate opt-outs use the per-launch kill switch `-Dfacet.patch.<group>=off` or `off.<group>=true` in the same file, and the gate fails open: an error inside the gate applies every patch rather than silently applying none. The original design's permanent broken latch and vanilla buffer refill were not taken — Facet has no fallback renderer to refill for. The ledger, gate and recorder decisions are pinned by offline unit tests (`PatchGroupsTest`, `PatchLedgerTest`, `PatchGateTest`, `PatchErrorRecorderTest`); the four-launch fault-injection proof on the fixture is still owed (item 402), so no in-game proof is claimed yet |

## Addon connection surface

**Celeritas addons are not supported (abolished 2026-11-27, decision D-87).** Facet no longer maintains the external
Celeritas addon connection surface (the former Ledger I / II / III contracts and `scripts/check_addon_surface.py`).
The three existing Celeritas addons — **Celeritas Dynamic Lights**, **Celeritas Leaf Culling**, and **Celeritas Extra**
— are explicitly refused at startup in `FacetCompetitors` so users see a clear message instead of a `MixinApplyError`.

Their core features are integrated natively instead:

- **Leaf Culling**: built into Facet natively (`leafCullingMode`, default `SOLID`, with `NONE` / `HOLLOW` /
  `SOLID_AGGRESSIVE` / `SOLID` modes).
- **Dynamic Lights**: built into Facet natively as a GPU-shader implementation (32-light uniform block at binding 3,
  zero chunk remeshing; currently opt-in via `-Dfacet.dynamicLights=true`, with Tier-A host migration and default-on
  enablement scheduled in the next integration stage — see "Built into Facet" above).
- **Celeritas Extra**: its main optimization features (visible-only animated textures, idle/unfocused frame cap, sign
  and item optimizations) are already covered natively in Facet.

This abolition applies **only** to the Celeritas addon surface; normal Forge/Minecraft content mods (TESR, baked models,
standard rendering entry points) remain supported as documented above.

**The general rule that survives the abolition (former Ledger II).** One part of Ledger II was never
Celeritas-specific, and it remains a standing rule for Facet's own mixin seats because it protects ordinary
Forge content mods, not addons: **never place a Facet fast path in front of a vanilla instruction point that
other mods inject on.** A HEAD cancel or a call-site wrap at such a point makes the other mod's injection
apply cleanly and then never run — nothing logs, nothing crashes, the feature is simply absent, which is the
worst failure shape there is. Two rules follow. **R2:** where a Facet mechanism would have to sit on such a
point, it descends to the inner query instead; the worked example is the light cache, which moved from the
caller-side entry points (entity / particle / block-entity dispatcher) into the body of
`World.getCombinedLight` itself, so injections on that method — at its head, on its returns, on its call
sites in other methods — apply as written. **R1:** an injection Facet does land on such a point declares its
`require` explicitly, so a renamed target is a deliberate decision rather than a default's silent no-op or
startup crash. The machine check that used to pin this (the former `scripts/check_addon_surface.py`) is
being restored separately; until it lands, R1/R2 are a review point for every new mixin seat.

## What is measured, and how

Two separate things, never merged into one claim: **(a) binary/API compatibility** - the mod loads and its calls arrive,
observed through the offer/accept counters and the absence of Mixin transformation failures - and **(b) actual Vulkan
drawing** - images compared against GL with a per-configuration noise floor, with validation messages counted as failures.
A mod that loads and whose calls are accepted is not reported as a mod whose drawing is correct, and the current state of
both columns is in the second audit.

## Cohort attempt: Storage Drawers 1.12.2-5.5.2 (2026-10-12) — **does not load on this runtime**

The cohort's TESR / custom block-and-item-model coverage is still zero (HEI is the only mod with an acceptance), so
the next member was chosen to fill exactly that: **Storage Drawers**, whose drawers are drawn by a
`TileEntitySpecialRenderer` and whose items carry custom models, and whose in-world block can be exercised by an
existing instrument - the fixture's `-Dfacet.validation.blockSweep=<n>` walks `Block.REGISTRY` (modded blocks
included) and places a bounded slice of it in the flat world.

| | |
|---|---|
| Storage Drawers | `StorageDrawers-1.12.2-5.5.2.jar`, 621,835 bytes, sha1 `512979dd3ecfe70cffc4d1c59630855474837fd1` - **matches Modrinth's published hash**; `mcmod.info` modid `storagedrawers`, version 5.5.2, `requiredMods: [forge, chameleon]`; licence **MIT** (Modrinth project `guitPqEi`) |
| Chameleon (its required dependency) | `Chameleon-1.12.2-4.1.3.jar`, 94,972 bytes, sha1 `77c74d2311db380ba8251617b131f2f7fe5a7b44` - **matches Modrinth's published hash** |
| Source | both from Modrinth's CDN, project ids `guitPqEi` / `rZrAKGe1` |

**Result: the game crashes during startup, before any fixture report.** Two legs (one with the sweep, one without)
both ended `exitCode 255`, `fixtureStatus=MISSING_REPORT`, ~10 s in, with

```
[FML]: Exception caught during firing event net.minecraftforge.client.event.ModelRegistryEvent@…:
java.lang.NoSuchMethodError: 'net.minecraft.item.Item net.minecraft.item.Item.getItemFromBlock(net.minecraft.block.Block)'
```

**What that is and is not.** The decompiled, patched source this project builds against *has* that method
(`.facet-work/mc-sources/net/minecraft/item/Item.java:125`, and vanilla uses it at `:1990`/`:1994`), so the mod's
call is legitimate against the source - the failure is between the mod's compiled references and Cleanroom
0.6.13-alpha's runtime.

Two checks narrowed it, and one hypothesis was **ruled out**: the jar is the **reobfuscated release**, not a
development build, so "Modrinth served a deobf jar that calls MCP names" is false - all 251 classes were scanned and
**zero** of them reference `getItemFromBlock` by its MCP name, while `func_150898_a` (its SRG name) appears in
`BlockController`, `BlockDrawers`, `BlockFramingTable` and others. So the mod asks for the right name and the runtime
does not resolve it; the MCP name in the crash text is Cleanroom's own deobfuscation of the trace, not the caller's
reference. The remaining candidates - Cleanroom's patched `Item` not carrying that static, or the call being
transformed by a coremod on the way in (Fugue is installed and exists to patch incompatible mods) - were **not**
separated, and this row does not claim one.

What it does establish is the practical fact for the cohort: **a third-party 1.12.2 mod cannot be assumed to load
here**, so every candidate needs a load check before it is used as an acceptance vehicle. Cleanroom's own
[incompatibility list](https://github.com/CleanroomMC/Cleanroom/issues/15) and the
[modpack preparation wiki](https://github.com/CleanroomMC/cleanroom-website/blob/main/docs/wiki/end-user-guide/preparing-your-modpack.md)
list the known cases (Scala/javax/ASM classes, and mods superseded by Fugue-patched forks); this one is not among
them, so it is either a Fugue gap or a genuinely incompatible mod.

**Action taken**: both jars were removed from the shared Prism instance immediately (a crashing mod breaks every
leg), and the instance was re-verified: 6 mods locked, `fixtureStatus=PASSED`, `presentedImageVerdict=PASSED`,
`worldFrames=153` (leg `cohort-healthcheck`, jar `239b59cf5071c371`). The jars are kept in `.facet-work/cohort/`
with their hashes above so a future attempt does not have to re-download them.

**Next for this coverage**: either a mod published for Cleanroom (the instance's own set - HEI, Fugue, flare,
scalar, LagSpikeProfiler - is the known-good cohort), or an in-repo test mod built against the same Forge, which
would give TESR/custom-model/particle coverage under our control. The choice is recorded here before it is acted on.
