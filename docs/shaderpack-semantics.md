# Shader pack semantics rules

The canonical statement of two pack-executor semantics that code
comments otherwise restate piecemeal: fullscreen flip parity and the
depth textures. The audit behind this page is issue #429 section 8
(2026-12-01). Where a comment elsewhere disagrees with this page, the
page is the statement and the comment is stale.

## Flip parity

- F1: A fullscreen pass's flip set is decided exactly once, when the
  plan is built, by `FacetPackCompiler.fullscreenFlips`, and is
  carried on the plan as the pass's `flipTargets`. No other seat -
  executor, texture layer, presentation - adds, removes, or
  re-interprets a flip. The executor applies the list mechanically:
  a flipped output renders into its alternate (write) image and is
  published by the flip after the pass; an unflipped output renders
  into the image later passes read.
- F2: The set starts as the pass's DRAWBUFFERS outputs (the implicit
  flip). The pack's explicit `flip.<pass>.<buffer>` directives are
  absolute, not toggles (Iris semantics): `true` puts the target in
  the set even if the draw buffers already put it there, `false`
  removes it even if they did. Target names carry their own
  namespace (`colortex` / `shadowcolor`); no prefix is reconstructed.
- F3: Shadow composite passes carry the implicit draw-buffer flips
  only. Resolving explicit flip directives against the shadow colour
  namespace is the flip seat's own work, not the call site's.
- F4: Presentation adds no flip of its own. The presented dump is a
  row-for-row non-flipped read of the swapchain image and is by
  contract identical to the real display, so a divergence between
  the dump and the display is itself the anomaly signal. A dump-side
  cosmetic flip is forbidden, and so is strengthening the readback
  bypass (Neon ruling, 2026-12-01).
- F5: Compute passes (`OrderedPass.ComputePass`, including `setup`,
  `begin`, `shadowcomp`, `prepare`, `deferred`, `composite`, and
  `final` compute companions) never participate in flip parity
  (R-343 / issue #429 §8-1): they read and write storage images
  in place on the read-side view, carry no `flipTargets` field, and
  never flip ping-pong pairs.

## Depth textures

| Texture | Content |
|---|---|
| `depthtex0` | The live depth: the frame's depth attachment itself. A sample reads the depth of everything drawn into it so far in the frame - by the post chain, the whole scene including the hand. |
| `depthtex1` | Opaque + hand snapshot (no translucent): a copy of `depthtex0` taken after the opaque G-buffer half (solid/cutout terrain, sky, entities) and ahead of the deferred passes. When a pack consumes both `depthtex1` and `depthtex2` and hand inputs are present in the frame, `HandPass` echoes hand geometry depth-only into `depthtex1` (R-333 Plan D) so `depthtex1` carries opaque + hand while excluding translucent geometry. |
| `depthtex2` | Opaque-boundary snapshot (no translucent, no hand): when a pack consumes only one of `depthtex1` / `depthtex2`, `depthtex2` aliases `depthtex1`'s image at zero cost (P0-2). When a pack consumes both `depthtex1` and `depthtex2`, `depthtex2` keeps its own opaque-only image snapshotted at the opaque boundary ahead of deferred, translucent, and hand passes, so neither translucent draws nor hand draws ever enter `depthtex2`. |

- D1: Depth values are the Vulkan depth verbatim (`D32_SFLOAT`,
  copied without transform): 0.0 is the near plane, 1.0 is the far
  plane and the clear value; larger is farther. There is no
  reversed-Z and no value remapping between `depthtex0` and its
  snapshots.
- D2: The snapshot is a structural plan record: for a pack whose
  programs sample either snapshot name, the one copy into
  `depthtex1` is emitted at the opaque boundary regardless of which
  pass kinds the pack declares - a pack with no deferred programs
  still gets the copy, and the hand pass is seated whether or not
  the pack declares a hand program. A pack whose programs sample
  neither `depthtex1` nor `depthtex2` gets no copy and no snapshot
  targets at all (P0-2): nothing can read them, so nothing is
  allocated or copied. Pinned by
  `FacetPackCompilerTest.planKeepsTheDepthCopyWithoutDeferredPrograms`,
  `FacetPackCompilerTest.handPassSitsBetweenDepthtex2SnapshotAndThePostChain`
  and `FacetPackCompilerTest.planOmitsTheDepthSnapshotWhenNoProgramSamplesIt`.
- D3: `depthtex2` is translucent-free and hand-free in every frame:
  the one snapshot both names share is taken at the opaque boundary
  unconditionally, ahead of the deferred passes, the translucent
  half and the hand pass, so neither translucent draws nor hand
  draws ever change what `depthtex2` holds. The two names are one
  image by construction (D2), never two snapshots that could drift
  apart.
