# Facet 計器索引（自動生成）

生成: `python3 scripts/instrument-index.py`。手で編集しない。

システムプロパティの読み取りキー **356 個**／文字列内マーカー **575 個**。
機能設定・故障注入も含む。すべてが計測用スイッチという意味ではない。

名前を検索してリンク先の実装を読む。既定値・有効条件・出力上限は推測で掲載しない。
索引は `System.getProperty` / `Boolean.getBoolean` / `Integer.getInteger` / `Long.getLong` / `DebugProps.bool` の
リテラルまたは単純な static String 定数引数だけを収録する。計算されたキー・別API・テストは対象外。
マーカーは接頭辞つきの文字列も収録するが、ログ出力以外の参照も含む。`--check` は鮮度検査であり網羅性の証明ではない。

手順と測定用途は [開発・検証手順](<development.md>)。全文を毎回ロードせず、用途から探す。

## 名前空間

| 名前空間 | 読み取りキー数 |
|---|---|
| [facet.allowCompetitors](#group-facet-allowCompetitors) | 1 |
| [facet.backendCounters](#group-facet-backendCounters) | 1 |
| [facet.clearlatch](#group-facet-clearlatch) | 1 |
| [facet.debug](#group-facet-debug) | 66 |
| [facet.droppedItemRange](#group-facet-droppedItemRange) | 1 |
| [facet.droppedItemRangeBlocks](#group-facet-droppedItemRangeBlocks) | 1 |
| [facet.droppedItemRangeSoftCap](#group-facet-droppedItemRangeSoftCap) | 1 |
| [facet.dynamicLights](#group-facet-dynamicLights) | 1 |
| [facet.entityLightCache](#group-facet-entityLightCache) | 1 |
| [facet.f3](#group-facet-f3) | 2 |
| [facet.font](#group-facet-font) | 8 |
| [facet.fontAppend](#group-facet-fontAppend) | 1 |
| [facet.fontAtlas](#group-facet-fontAtlas) | 3 |
| [facet.fontGlyph](#group-facet-fontGlyph) | 1 |
| [facet.forceIdentityTexmat](#group-facet-forceIdentityTexmat) | 1 |
| [facet.glcompat](#group-facet-glcompat) | 1 |
| [facet.glless](#group-facet-glless) | 3 |
| [facet.glstub](#group-facet-glstub) | 2 |
| [facet.gpuPassTimings](#group-facet-gpuPassTimings) | 1 |
| [facet.itemMeshCache](#group-facet-itemMeshCache) | 1 |
| [facet.lane1](#group-facet-lane1) | 2 |
| [facet.mirrorDump](#group-facet-mirrorDump) | 1 |
| [facet.modelPhaseReport](#group-facet-modelPhaseReport) | 1 |
| [facet.native](#group-facet-native) | 3 |
| [facet.parallelAtlas](#group-facet-parallelAtlas) | 1 |
| [facet.particleCache](#group-facet-particleCache) | 1 |
| [facet.patch](#group-facet-patch) | 2 |
| [facet.probe](#group-facet-probe) | 3 |
| [facet.releaseTextureCpuData](#group-facet-releaseTextureCpuData) | 2 |
| [facet.shader](#group-facet-shader) | 2 |
| [facet.shaderc](#group-facet-shaderc) | 2 |
| [facet.spirvCache](#group-facet-spirvCache) | 2 |
| [facet.terrain](#group-facet-terrain) | 1 |
| [facet.validation](#group-facet-validation) | 1 |
| [facet.vulkan](#group-facet-vulkan) | 233 |
| [facet.vulkanTerrain](#group-facet-vulkanTerrain) | 1 |

<a id="group-facet-allowCompetitors"></a>
## `facet.allowCompetitors.*`

| キー | 読み取りAPI | 位置 |
|---|---|---|
| `facet.allowCompetitors` | `DebugProps.bool` | [FacetCompetitors.java:133](<../forge122/src/main/java/org/soutalab/facet/core/FacetCompetitors.java#L133>) |

<a id="group-facet-backendCounters"></a>
## `facet.backendCounters.*`

| キー | 読み取りAPI | 位置 |
|---|---|---|
| `facet.backendCounters` | `DebugProps.bool` | [BackendCallCounters.java:44](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendCallCounters.java#L44>) |

<a id="group-facet-clearlatch"></a>
## `facet.clearlatch.*`

| キー | 読み取りAPI | 位置 |
|---|---|---|
| `facet.clearlatch.lines` | `Integer.getInteger` | [Lane2ImmediateRecorder.java:583](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L583>) |

<a id="group-facet-debug"></a>
## `facet.debug.*`

| キー | 読み取りAPI | 位置 |
|---|---|---|
| `facet.debug.abParity` | `System.getProperty` | [Lane2ImmediateRecorder.java:13737](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L13737>) |
| `facet.debug.announceGrowth` | `System.getProperty` | [Lane2ImmediateRecorder.java:17615](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L17615>) |
| `facet.debug.announceLarge` | `System.getProperty` | [Lane2ImmediateRecorder.java:17617](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L17617>) |
| `facet.debug.announceRepeat` | `System.getProperty` | [Lane2ImmediateRecorder.java:17613](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L17613>) |
| `facet.debug.atlasPoisonCells` | `System.getProperty` | [AtlasWriteJournal.java:224](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/AtlasWriteJournal.java#L224>) |
| `facet.debug.atlasPoisonRepeat` | `Boolean.getBoolean` | [AtlasWriteJournal.java:202](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/AtlasWriteJournal.java#L202>) |
| `facet.debug.bindlessSlotDump` | `System.getProperty` | [Lane2ImmediateRecorder.java:18431](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L18431>), [VulkanTextureRegistry.java:453](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L453>), [BindlessTextureBinding.java:60](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/bindless/BindlessTextureBinding.java#L60>) |
| `facet.debug.bufferCensus` | `DebugProps.bool` | [Lane2ImmediateRecorder.java:17020](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L17020>) |
| `facet.debug.copyOrderProbe` | `DebugProps.bool` | [TextureCopyService.java:199](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TextureCopyService.java#L199>) |
| `facet.debug.displayListCensus` | `DebugProps.bool` | [VulkanDisplayListCensus.java:392](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanDisplayListCensus.java#L392>) |
| `facet.debug.drawAtlasQuad` | `DebugProps.bool` | [Lane2ImmediateRecorder.java:17622](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L17622>) |
| `facet.debug.drawBench` | `Integer.getInteger` | [Lane2ImmediateRecorder.java:17594](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L17594>) |
| `facet.debug.drawKeyCensus` | `DebugProps.bool` | [Lane2ImmediateRecorder.java:17009](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L17009>) |
| `facet.debug.dumpPairsAtPresent` | `Integer.getInteger` | [Lane2ImmediateRecorder.java:4208](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L4208>) |
| `facet.debug.dumpTextureIds` | `System.getProperty` | [Lane2ImmediateRecorder.java:4244](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L4244>) |
| `facet.debug.extraAllocations` | `Integer.getInteger` | [VulkanContext.java:3678](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L3678>) |
| `facet.debug.faceTableWatch` | `System.getProperty` | [FaceTableCensus.java:66](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FaceTableCensus.java#L66>) |
| `facet.debug.fboBind` | `DebugProps.bool` | [FramebufferMixin.java:39](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/FramebufferMixin.java#L39>) |
| `facet.debug.ffpMatrixDump` | `DebugProps.bool` | [FfpMatrixDump.java:56](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/ffp/FfpMatrixDump.java#L56>) |
| `facet.debug.ffpMatrixDumpFrame` | `Integer.getInteger` | [FfpMatrixDump.java:58](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/ffp/FfpMatrixDump.java#L58>) |
| `facet.debug.ffpMatrixDumpFrames` | `Integer.getInteger` | [FfpMatrixDump.java:60](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/ffp/FfpMatrixDump.java#L60>) |
| `facet.debug.ffpMatrixDumpLimit` | `Integer.getInteger` | [FfpMatrixDump.java:53](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/ffp/FfpMatrixDump.java#L53>) |
| `facet.debug.flickerArm` | `DebugProps.bool`, `System.getProperty` | [VulkanSwapchain.java:578](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L578>), [VulkanSwapchain.java:2364](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L2364>) |
| `facet.debug.flickerDump` | `DebugProps.bool` | [VulkanSwapchain.java:514](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L514>) |
| `facet.debug.flickerEvery` | `Integer.getInteger` | [VulkanSwapchain.java:520](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L520>) |
| `facet.debug.flickerFrom` | `Integer.getInteger` | [VulkanSwapchain.java:516](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L516>) |
| `facet.debug.flickerPairs` | `Integer.getInteger` | [VulkanSwapchain.java:518](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L518>) |
| `facet.debug.flickerSample` | `DebugProps.bool` | [VulkanSwapchain.java:510](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L510>) |
| `facet.debug.fnCensus` | `DebugProps.bool` | [DirectGlCaptureEntry.java:487](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java#L487>) |
| `facet.debug.frameTail` | `DebugProps.bool` | [GameLoopTiming.java:107](<../forge122/src/main/java/org/soutalab/facet/impl/profile/GameLoopTiming.java#L107>) |
| `facet.debug.glprobeDiscriminator` | `DebugProps.bool` | [GlProbeDiscriminatorLog.java:52](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/backend/GlProbeDiscriminatorLog.java#L52>) |
| `facet.debug.glprobeDiscriminatorCompileLimit` | `Integer.getInteger` | [GlProbeDiscriminatorLog.java:46](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/backend/GlProbeDiscriminatorLog.java#L46>) |
| `facet.debug.glprobeDiscriminatorPlaybackLimit` | `Integer.getInteger` | [GlProbeDiscriminatorLog.java:49](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/backend/GlProbeDiscriminatorLog.java#L49>) |
| `facet.debug.glprobeDrawUv` | `DebugProps.bool` | [GlProbeDrawUvLog.java:40](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/backend/GlProbeDrawUvLog.java#L40>) |
| `facet.debug.glprobeDrawUvLimit` | `Integer.getInteger` | [GlProbeDrawUvLog.java:38](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/backend/GlProbeDrawUvLog.java#L38>) |
| `facet.debug.groupCensus` | `DebugProps.bool` | [Lane2ImmediateRecorder.java:17012](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L17012>) |
| `facet.debug.guiDrawCensus` | `DebugProps.bool` | [GuiDrawCensus.java:76](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/GuiDrawCensus.java#L76>) |
| `facet.debug.guiDrawCensusMaxPerFrame` | `Integer.getInteger` | [GuiDrawCensus.java:83](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/GuiDrawCensus.java#L83>) |
| `facet.debug.guiDrawCensusRect` | `System.getProperty` | [GuiDrawCensus.java:79](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/GuiDrawCensus.java#L79>) |
| `facet.debug.itemCensus` | `DebugProps.bool` | [Lane2ImmediateRecorder.java:17067](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L17067>) |
| `facet.debug.itemCensusLimit` | `Integer.getInteger` | [Lane2ImmediateRecorder.java:17069](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L17069>) |
| `facet.debug.lane1SinkTrace` | `System.getProperty` | [Lane1SinkTrace.java:59](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/Lane1SinkTrace.java#L59>), [Lane1SinkTrace.java:384](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/Lane1SinkTrace.java#L384>) |
| `facet.debug.lineNoDepth` | `DebugProps.bool` | [Lane2ImmediateRecorder.java:697](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L697>) |
| `facet.debug.lineStreamDump` | `DebugProps.bool` | [LineStreamDump.java:39](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/LineStreamDump.java#L39>) |
| `facet.debug.logLinesPerTag` | `Integer.getInteger`, `System.getProperty` | [FacetLogLimiter.java:32](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FacetLogLimiter.java#L32>), [FacetLogLimiter.java:48](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FacetLogLimiter.java#L48>), [FacetLogLimiter.java:58](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FacetLogLimiter.java#L58>) |
| `facet.debug.ltCacheProbe` | `System.getProperty` | [LittleTilesTerrainAdapter.java:60](<../forge122/src/main/java/org/soutalab/facet/impl/compat/littletiles/LittleTilesTerrainAdapter.java#L60>) |
| `facet.debug.mirrorFontAtlas` | `DebugProps.bool` | [FacetFontAtlas.java:52](<../forge122/src/main/java/org/soutalab/facet/impl/font/FacetFontAtlas.java#L52>) |
| `facet.debug.mirrorSourceLogLimit` | `Integer.getInteger` | [VulkanTextureRegistry.java:362](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L362>) |
| `facet.debug.mirrorSourceWatch` | `System.getProperty` | [VulkanTextureRegistry.java:372](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L372>) |
| `facet.debug.modelLightFrame` | `Long.getLong` | [ModelReplay.java:587](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ModelReplay.java#L587>) |
| `facet.debug.modelPerCommandDraw` | `DebugProps.bool` | [VulkanModelInstances.java:114](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanModelInstances.java#L114>) |
| `facet.debug.modelRecords` | `Integer.getInteger` | [VulkanModelInstances.java:100](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanModelInstances.java#L100>), [VulkanModelInstances.java:208](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanModelInstances.java#L208>) |
| `facet.debug.noAffineBake` | `DebugProps.bool` | [Lane2ImmediateRecorder.java:10674](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L10674>) |
| `facet.debug.periodicLogs` | `DebugProps.bool`, `System.getProperty` | [PeriodicLog.java:14](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PeriodicLog.java#L14>), [PeriodicLog.java:34](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PeriodicLog.java#L34>) |
| `facet.debug.portalRing` | `DebugProps.bool` | [PortalRingTrace.java:64](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PortalRingTrace.java#L64>) |
| `facet.debug.pushComponentCensus` | `DebugProps.bool` | [Lane2ImmediateRecorder.java:17116](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L17116>) |
| `facet.debug.quadCensusSections` | `System.getProperty` | [SectionQuadCensus.java:88](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/SectionQuadCensus.java#L88>), [SectionQuadCensus.java:102](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/SectionQuadCensus.java#L102>) |
| `facet.debug.replaceTextures` | `System.getProperty` | [Lane2ImmediateRecorder.java:4268](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L4268>) |
| `facet.debug.retainedCensus` | `DebugProps.bool` | [Lane2ImmediateRecorder.java:17006](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L17006>) |
| `facet.debug.sampleWindowImages` | `DebugProps.bool` | [Lane2ImmediateRecorder.java:4225](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L4225>) |
| `facet.debug.sampledTexelCapture` | `System.getProperty` | [SampledTexelCapture.java:69](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/SampledTexelCapture.java#L69>) |
| `facet.debug.selectionMatrixDump` | `DebugProps.bool` | [SelectionMatrixDump.java:13](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/SelectionMatrixDump.java#L13>) |
| `facet.debug.skipDrawCalls` | `DebugProps.bool` | [VulkanDynamicMesh.java:861](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanDynamicMesh.java#L861>) |
| `facet.debug.skipTextures` | `System.getProperty` | [Lane2ImmediateRecorder.java:4301](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L4301>) |
| `facet.debug.vertexDumpTexture` | `Integer.getInteger` | [Lane2ImmediateRecorder.java:4233](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L4233>) |
| `facet.debug.windowCensus` | `DebugProps.bool` | [Lane2ImmediateRecorder.java:4292](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L4292>) |

<a id="group-facet-droppedItemRange"></a>
## `facet.droppedItemRange.*`

| キー | 読み取りAPI | 位置 |
|---|---|---|
| `facet.droppedItemRange` | `System.getProperty` | [EntityItemRangeMixin.java:33](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/EntityItemRangeMixin.java#L33>) |

<a id="group-facet-droppedItemRangeBlocks"></a>
## `facet.droppedItemRangeBlocks.*`

| キー | 読み取りAPI | 位置 |
|---|---|---|
| `facet.droppedItemRangeBlocks` | `System.getProperty` | [EntityItemRangeMixin.java:36](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/EntityItemRangeMixin.java#L36>) |

<a id="group-facet-droppedItemRangeSoftCap"></a>
## `facet.droppedItemRangeSoftCap.*`

| キー | 読み取りAPI | 位置 |
|---|---|---|
| `facet.droppedItemRangeSoftCap` | `System.getProperty` | [EntityItemRangeMixin.java:39](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/EntityItemRangeMixin.java#L39>) |

<a id="group-facet-dynamicLights"></a>
## `facet.dynamicLights.*`

| キー | 読み取りAPI | 位置 |
|---|---|---|
| `facet.dynamicLights` | `System.getProperty` | [MinecraftDynamicLightService.java:48](<../forge122/src/main/java/org/soutalab/facet/forge/light/MinecraftDynamicLightService.java#L48>) |

<a id="group-facet-entityLightCache"></a>
## `facet.entityLightCache.*`

| キー | 読み取りAPI | 位置 |
|---|---|---|
| `facet.entityLightCache` | `System.getProperty` | [FacetLightCache.java:67](<../forge122/src/main/java/org/soutalab/facet/impl/FacetLightCache.java#L67>) |

<a id="group-facet-f3"></a>
## `facet.f3.*`

| キー | 読み取りAPI | 位置 |
|---|---|---|
| `facet.f3.fullSummary` | `DebugProps.bool`, `System.getProperty` | [FacetF3Overlay.java:37](<../forge122/src/main/java/org/soutalab/facet/forge/ui/FacetF3Overlay.java#L37>), [FacetF3Overlay.java:72](<../forge122/src/main/java/org/soutalab/facet/forge/ui/FacetF3Overlay.java#L72>) |
| `facet.f3.sectionRefreshFrames` | `Integer.getInteger`, `System.getProperty` | [FacetF3Overlay.java:41](<../forge122/src/main/java/org/soutalab/facet/forge/ui/FacetF3Overlay.java#L41>), [FacetF3Overlay.java:80](<../forge122/src/main/java/org/soutalab/facet/forge/ui/FacetF3Overlay.java#L80>) |

<a id="group-facet-font"></a>
## `facet.font.*`

| キー | 読み取りAPI | 位置 |
|---|---|---|
| `facet.font.debugRgb` | `Integer.getInteger` | [FacetFontGlyphCapture.java:207](<../forge122/src/main/java/org/soutalab/facet/impl/font/FacetFontGlyphCapture.java#L207>) |
| `facet.font.isolation` | `System.getProperty` | [FacetFontGlyphCapture.java:219](<../forge122/src/main/java/org/soutalab/facet/impl/font/FacetFontGlyphCapture.java#L219>) |
| `facet.font.matrixProbe` | `DebugProps.bool` | [FacetFontGlyphCapture.java:260](<../forge122/src/main/java/org/soutalab/facet/impl/font/FacetFontGlyphCapture.java#L260>) |
| `facet.font.mode` | `System.getProperty` | [FacetFontGlyphCapture.java:229](<../forge122/src/main/java/org/soutalab/facet/impl/font/FacetFontGlyphCapture.java#L229>) |
| `facet.font.screenFill` | `DebugProps.bool` | [FacetFontGlyphCapture.java:250](<../forge122/src/main/java/org/soutalab/facet/impl/font/FacetFontGlyphCapture.java#L250>) |
| `facet.font.stateProbe` | `DebugProps.bool` | [FacetFontGlyphCapture.java:274](<../forge122/src/main/java/org/soutalab/facet/impl/font/FacetFontGlyphCapture.java#L274>) |
| `facet.font.timings` | `DebugProps.bool` | [FacetFontGlyphCapture.java:368](<../forge122/src/main/java/org/soutalab/facet/impl/font/FacetFontGlyphCapture.java#L368>) |
| `facet.font.winding` | `System.getProperty` | [FacetFontGlyphCapture.java:241](<../forge122/src/main/java/org/soutalab/facet/impl/font/FacetFontGlyphCapture.java#L241>) |

<a id="group-facet-fontAppend"></a>
## `facet.fontAppend.*`

| キー | 読み取りAPI | 位置 |
|---|---|---|
| `facet.fontAppend.debug` | `DebugProps.bool` | [FontBatch.java:349](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FontBatch.java#L349>) |

<a id="group-facet-fontAtlas"></a>
## `facet.fontAtlas.*`

| キー | 読み取りAPI | 位置 |
|---|---|---|
| `facet.fontAtlas` | `DebugProps.bool` | [FacetFontAtlas.java:55](<../forge122/src/main/java/org/soutalab/facet/impl/font/FacetFontAtlas.java#L55>) |
| `facet.fontAtlas.dump` | `System.getProperty` | [FacetFontAtlas.java:53](<../forge122/src/main/java/org/soutalab/facet/impl/font/FacetFontAtlas.java#L53>) |
| `facet.fontAtlas.gray` | `DebugProps.bool` | [FacetFontAtlas.java:58](<../forge122/src/main/java/org/soutalab/facet/impl/font/FacetFontAtlas.java#L58>) |

<a id="group-facet-fontGlyph"></a>
## `facet.fontGlyph.*`

| キー | 読み取りAPI | 位置 |
|---|---|---|
| `facet.fontGlyph.debug` | `DebugProps.bool` | [FacetFontGlyphCapture.java:51](<../forge122/src/main/java/org/soutalab/facet/impl/font/FacetFontGlyphCapture.java#L51>) |

<a id="group-facet-forceIdentityTexmat"></a>
## `facet.forceIdentityTexmat.*`

| キー | 読み取りAPI | 位置 |
|---|---|---|
| `facet.forceIdentityTexmat` | `DebugProps.bool` | [GroupChange.java:94](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/GroupChange.java#L94>) |

<a id="group-facet-glcompat"></a>
## `facet.glcompat.*`

| キー | 読み取りAPI | 位置 |
|---|---|---|
| `facet.glcompat.forceOrphanStreaming` | `DebugProps.bool` | [PersistentStreamingBuffer.java:34](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/streaming/PersistentStreamingBuffer.java#L34>), [PersistentStreamingBuffer.java:43](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/streaming/PersistentStreamingBuffer.java#L43>) |

<a id="group-facet-glless"></a>
## `facet.glless.*`

| キー | 読み取りAPI | 位置 |
|---|---|---|
| `facet.glless.callerCensus` | `DebugProps.bool` | [FacetGllessNativeTransformer.java:697](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessNativeTransformer.java#L697>) |
| `facet.glless.census` | `DebugProps.bool` | [FacetGllessNativeTransformer.java:691](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessNativeTransformer.java#L691>) |
| `facet.glless.modMatrixRoutes` | `DebugProps.bool` | [FacetGllessHint.java:2331](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java#L2331>), [FacetGllessNativeTransformer.java:514](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessNativeTransformer.java#L514>) |

<a id="group-facet-glstub"></a>
## `facet.glstub.*`

| キー | 読み取りAPI | 位置 |
|---|---|---|
| `facet.glstub.alphaFuncOverride` | `Integer.getInteger` | [NativeRasterState.java:24](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/NativeRasterState.java#L24>) |
| `facet.glstub.ffm` | `System.getProperty` | [GlTrampolines.java:116](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/GlTrampolines.java#L116>) |

<a id="group-facet-gpuPassTimings"></a>
## `facet.gpuPassTimings.*`

| キー | 読み取りAPI | 位置 |
|---|---|---|
| `facet.gpuPassTimings` | `DebugProps.bool` | [GpuPassTimingReport.java:31](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/GpuPassTimingReport.java#L31>) |

<a id="group-facet-itemMeshCache"></a>
## `facet.itemMeshCache.*`

| キー | 読み取りAPI | 位置 |
|---|---|---|
| `facet.itemMeshCache` | `System.getProperty` | [RenderItemMixin.java:77](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/RenderItemMixin.java#L77>) |

<a id="group-facet-lane1"></a>
## `facet.lane1.*`

| キー | 読み取りAPI | 位置 |
|---|---|---|
| `facet.lane1.gpuCull` | `System.getProperty` | [Lane1TerrainFrontend.java:319](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/Lane1TerrainFrontend.java#L319>) |
| `facet.lane1.hiZ` | `System.getProperty` | [Lane1TerrainFrontend.java:321](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/Lane1TerrainFrontend.java#L321>) |

<a id="group-facet-mirrorDump"></a>
## `facet.mirrorDump.*`

| キー | 読み取りAPI | 位置 |
|---|---|---|
| `facet.mirrorDump` | `System.getProperty` | [CopyReadSide.java:942](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/CopyReadSide.java#L942>) |

<a id="group-facet-modelPhaseReport"></a>
## `facet.modelPhaseReport.*`

| キー | 読み取りAPI | 位置 |
|---|---|---|
| `facet.modelPhaseReport` | `DebugProps.bool` | [ModelPhaseTrace.java:35](<../forge122/src/main/java/org/soutalab/facet/impl/model/ModelPhaseTrace.java#L35>) |

<a id="group-facet-native"></a>
## `facet.native.*`

| キー | 読み取りAPI | 位置 |
|---|---|---|
| `facet.native.cloudCells` | `System.getProperty` | [ForgeCloudCellsMixin.java:46](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/ForgeCloudCellsMixin.java#L46>) |
| `facet.native.cloudCellsFastBuild` | `DebugProps.bool` | [ForgeCloudCellsMixin.java:54](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/ForgeCloudCellsMixin.java#L54>) |
| `facet.native.modelInstances` | `System.getProperty` | [Lane2ImmediateRecorder.java:3966](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L3966>) |

<a id="group-facet-parallelAtlas"></a>
## `facet.parallelAtlas.*`

| キー | 読み取りAPI | 位置 |
|---|---|---|
| `facet.parallelAtlas` | `System.getProperty` | [FacetAtlasLoader.java:49](<../forge122/src/main/java/org/soutalab/facet/impl/FacetAtlasLoader.java#L49>) |

<a id="group-facet-particleCache"></a>
## `facet.particleCache.*`

| キー | 読み取りAPI | 位置 |
|---|---|---|
| `facet.particleCache` | `System.getProperty` | [ParticleMixin.java:53](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/ParticleMixin.java#L53>) |

<a id="group-facet-patch"></a>
## `facet.patch.*`

| キー | 読み取りAPI | 位置 |
|---|---|---|
| `facet.patch.census` | `DebugProps.bool` | [PatchLedger.java:134](<../facet-vulkan/src/main/java/org/soutalab/facet/patch/PatchLedger.java#L134>) |
| `facet.patch.file` | `System.getProperty` | [PatchLedger.java:130](<../facet-vulkan/src/main/java/org/soutalab/facet/patch/PatchLedger.java#L130>) |

<a id="group-facet-probe"></a>
## `facet.probe.*`

| キー | 読み取りAPI | 位置 |
|---|---|---|
| `facet.probe.format` | `Integer.getInteger` | [WorldVertexBufferUploaderMixin.java:897](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/WorldVertexBufferUploaderMixin.java#L897>) |
| `facet.probe.texture` | `Integer.getInteger` | [WorldVertexBufferUploaderMixin.java:885](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/WorldVertexBufferUploaderMixin.java#L885>) |
| `facet.probe.textureLines` | `Integer.getInteger` | [WorldVertexBufferUploaderMixin.java:904](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/WorldVertexBufferUploaderMixin.java#L904>) |

<a id="group-facet-releaseTextureCpuData"></a>
## `facet.releaseTextureCpuData.*`

| キー | 読み取りAPI | 位置 |
|---|---|---|
| `facet.releaseTextureCpuData` | `DebugProps.bool` | [FacetFrameRelease.java:43](<../forge122/src/main/java/org/soutalab/facet/impl/FacetFrameRelease.java#L43>) |
| `facet.releaseTextureCpuData.exclude` | `System.getProperty` | [FacetFrameRelease.java:63](<../forge122/src/main/java/org/soutalab/facet/impl/FacetFrameRelease.java#L63>) |

<a id="group-facet-shader"></a>
## `facet.shader.*`

| キー | 読み取りAPI | 位置 |
|---|---|---|
| `facet.shader.debug` | `DebugProps.bool` | [ShaderLogger.java:15](<../facet-vulkan/src/main/java/org/soutalab/facet/shader/ShaderLogger.java#L15>) |
| `facet.shader.dumpPropertiesDir` | `System.getProperty` | [ShaderProperties.java:132](<../facet-vulkan/src/main/java/org/soutalab/facet/shader/shaderpack/ShaderProperties.java#L132>) |

<a id="group-facet-shaderc"></a>
## `facet.shaderc.*`

| キー | 読み取りAPI | 位置 |
|---|---|---|
| `facet.shaderc.maxConcurrent` | `Integer.getInteger` | [ModShaderCompiler.java:39](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/shader/ModShaderCompiler.java#L39>) |
| `facet.shaderc.timeoutMs` | `Long.getLong` | [ModShaderCompiler.java:31](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/shader/ModShaderCompiler.java#L31>) |

<a id="group-facet-spirvCache"></a>
## `facet.spirvCache.*`

| キー | 読み取りAPI | 位置 |
|---|---|---|
| `facet.spirvCache.dir` | `System.getProperty` | [SpirvDiskCache.java:67](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/shader/SpirvDiskCache.java#L67>) |
| `facet.spirvCache.enabled` | `System.getProperty` | [SpirvDiskCache.java:62](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/shader/SpirvDiskCache.java#L62>) |

<a id="group-facet-terrain"></a>
## `facet.terrain.*`

| キー | 読み取りAPI | 位置 |
|---|---|---|
| `facet.terrain.greedy` | `System.getProperty` | [FacetTerrainDriver.java:143](<../forge122/src/main/java/org/soutalab/facet/forge/terrain/FacetTerrainDriver.java#L143>), [MesherOptions.java:44](<../forge122/src/main/java/org/soutalab/facet/forge/terrain/MesherOptions.java#L44>) |

<a id="group-facet-validation"></a>
## `facet.validation.*`

| キー | 読み取りAPI | 位置 |
|---|---|---|
| `facet.validation` | `Boolean.getBoolean` | [HarnessConfig.java:70](<../facet-core/src/harness/java/org/soutalab/facet/harness/HarnessConfig.java#L70>) |

<a id="group-facet-vulkan"></a>
## `facet.vulkan.*`

| キー | 読み取りAPI | 位置 |
|---|---|---|
| `facet.vulkan.adoptGameFramebuffer` | `System.getProperty` | [CopyReadSide.java:847](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/CopyReadSide.java#L847>) |
| `facet.vulkan.allowCpuDevice` | `DebugProps.bool` | [VulkanContext.java:137](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L137>) |
| `facet.vulkan.alphaFuncOverride` | `Integer.getInteger` | [Lane2ImmediateRecorder.java:3637](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L3637>) |
| `facet.vulkan.alphaTest` | `System.getProperty` | [Lane2ImmediateRecorder.java:3576](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L3576>) |
| `facet.vulkan.arenaCensus` | `DebugProps.bool` | [VulkanArena.java:76](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanArena.java#L76>) |
| `facet.vulkan.arenaVerify` | `DebugProps.bool` | [VulkanArena.java:78](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanArena.java#L78>) |
| `facet.vulkan.arenaVerifyBytes` | `Integer.getInteger` | [VulkanArena.java:80](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanArena.java#L80>) |
| `facet.vulkan.arenaVerifyOkReports` | `Integer.getInteger` | [VulkanArena.java:83](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanArena.java#L83>) |
| `facet.vulkan.assumeNoPresentSupport` | `DebugProps.bool` | [VulkanSwapchain.java:63](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L63>) |
| `facet.vulkan.atlasReadback` | `System.getProperty` | [AtlasEstablishmentReadback.java:37](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/AtlasEstablishmentReadback.java#L37>) |
| `facet.vulkan.atlasWriteJournal` | `System.getProperty` | [AtlasWriteJournal.java:81](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/AtlasWriteJournal.java#L81>) |
| `facet.vulkan.batchReuseCensus` | `DebugProps.bool` | [Lane2ImmediateRecorder.java:17161](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L17161>) |
| `facet.vulkan.chainClearLog` | `Integer.getInteger` | [Lane2ImmediateRecorder.java:4626](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L4626>) |
| `facet.vulkan.chainFrameDump` | `DebugProps.bool` | [Lane2ImmediateRecorder.java:4201](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L4201>) |
| `facet.vulkan.chainFrameDumps` | `Integer.getInteger` | [Lane2ImmediateRecorder.java:4210](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L4210>) |
| `facet.vulkan.chainInputFlush` | `System.getProperty` | [ShaderGroupMixin.java:61](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/ShaderGroupMixin.java#L61>) |
| `facet.vulkan.chainPreflightAdoption` | `System.getProperty` | [Lane2ImmediateRecorder.java:1466](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L1466>) |
| `facet.vulkan.clearSkipFlush` | `DebugProps.bool` | [Lane2ImmediateRecorder.java:5923](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L5923>) |
| `facet.vulkan.coalesceRawWrites` | `System.getProperty` | [Lane2ImmediateRecorder.java:11245](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L11245>) |
| `facet.vulkan.compareBoundTexture` | `DebugProps.bool` | [Lane2ImmediateRecorder.java:2104](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L2104>) |
| `facet.vulkan.copyOrderWithoutIdle` | `System.getProperty` | [TextureCopyService.java:183](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TextureCopyService.java#L183>) |
| `facet.vulkan.cpuSplit` | `DebugProps.bool` | [Lane2ImmediateRecorder.java:4423](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L4423>) |
| `facet.vulkan.crashBreadcrumbs` | `System.getProperty` | [CrashBreadcrumbs.java:17](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/CrashBreadcrumbs.java#L17>) |
| `facet.vulkan.debugFullscreenAfterFrames` | `Integer.getInteger` | [Lane2ImmediateRecorder.java:3398](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L3398>) |
| `facet.vulkan.debugResizeAfterFrames` | `Integer.getInteger` | [Lane2ImmediateRecorder.java:3411](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L3411>) |
| `facet.vulkan.debugResizeTo` | `System.getProperty` | [Lane2ImmediateRecorder.java:3413](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L3413>) |
| `facet.vulkan.depthFormat` | `System.getProperty` | [VulkanDepthFormat.java:246](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanDepthFormat.java#L246>) |
| `facet.vulkan.descWriteCensus` | `DebugProps.bool` | [VulkanDescriptorWrites.java:22](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanDescriptorWrites.java#L22>) |
| `facet.vulkan.descriptorPoolSets` | `Integer.getInteger` | [VulkanImmediateTextureRecordsPipeline.java:1155](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanImmediateTextureRecordsPipeline.java#L1155>) |
| `facet.vulkan.diagnostics` | `DebugProps.bool`, `System.getProperty` | [VulkanDiagnostics.java:35](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanDiagnostics.java#L35>), [VulkanDiagnostics.java:59](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanDiagnostics.java#L59>) |
| `facet.vulkan.disableGameClearStandalone` | `DebugProps.bool` | [Lane2ImmediateRecorder.java:17988](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L17988>) |
| `facet.vulkan.displaySync` | `DebugProps.bool` | [MinecraftMixin.java:21](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/MinecraftMixin.java#L21>) |
| `facet.vulkan.drawSite` | `DebugProps.bool` | [Lane2ImmediateRecorder.java:2832](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L2832>) |
| `facet.vulkan.drawSiteCensus` | `DebugProps.bool` | [Lane2ImmediateRecorder.java:17349](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L17349>) |
| `facet.vulkan.drawSiteFormat` | `Integer.getInteger` | [Lane2ImmediateRecorder.java:2836](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L2836>) |
| `facet.vulkan.drawSiteLines` | `Integer.getInteger` | [Lane2ImmediateRecorder.java:2816](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L2816>) |
| `facet.vulkan.drawSiteMinFrame` | `Long.getLong` | [Lane2ImmediateRecorder.java:2820](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L2820>) |
| `facet.vulkan.drawStateCensus` | `DebugProps.bool` | [Lane2ImmediateRecorder.java:3100](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L3100>) |
| `facet.vulkan.drawStateMinFrame` | `Long.getLong` | [Lane2ImmediateRecorder.java:3103](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L3103>) |
| `facet.vulkan.enqAll` | `DebugProps.bool` | [Lane2ImmediateRecorder.java:2809](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L2809>) |
| `facet.vulkan.enqFormat` | `Integer.getInteger` | [Lane2ImmediateRecorder.java:2812](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L2812>) |
| `facet.vulkan.entityCacheAudit` | `DebugProps.bool` | [EntityGatherCensus.java:25](<../forge122/src/main/java/org/soutalab/facet/impl/render/entity/EntityGatherCensus.java#L25>) |
| `facet.vulkan.entityGatherCensus` | `DebugProps.bool` | [EntityGatherCensus.java:24](<../forge122/src/main/java/org/soutalab/facet/impl/render/entity/EntityGatherCensus.java#L24>) |
| `facet.vulkan.entityGatherCensusEvery` | `Integer.getInteger` | [EntityGatherCensus.java:27](<../forge122/src/main/java/org/soutalab/facet/impl/render/entity/EntityGatherCensus.java#L27>) |
| `facet.vulkan.eventTrace` | `DebugProps.bool` | [FacetSdlEventTrace.java:16](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FacetSdlEventTrace.java#L16>) |
| `facet.vulkan.failAllocationAt` | `Integer.getInteger` | [VulkanAllocationFault.java:14](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanAllocationFault.java#L14>) |
| `facet.vulkan.failAllocationSite` | `System.getProperty` | [VulkanAllocationFault.java:24](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanAllocationFault.java#L24>) |
| `facet.vulkan.failDescriptorSetAt` | `Long.getLong` | [VulkanDescriptorFault.java:16](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanDescriptorFault.java#L16>) |
| `facet.vulkan.failDescriptorSetSite` | `System.getProperty` | [VulkanDescriptorFault.java:17](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanDescriptorFault.java#L17>) |
| `facet.vulkan.failDeviceLost` | `DebugProps.bool` | [FrameCoordinator.java:2494](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameCoordinator.java#L2494>) |
| `facet.vulkan.failFenceWait` | `DebugProps.bool` | [FrameCoordinator.java:2487](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameCoordinator.java#L2487>) |
| `facet.vulkan.failIdleAfter` | `Integer.getInteger` | [Lane2ImmediateRecorder.java:2518](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L2518>) |
| `facet.vulkan.failSubmitAt` | `Long.getLong` | [VulkanSubmitFault.java:15](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSubmitFault.java#L15>) |
| `facet.vulkan.failSubmitSite` | `System.getProperty` | [VulkanSubmitFault.java:16](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSubmitFault.java#L16>) |
| `facet.vulkan.failSubmits` | `Integer.getInteger` | [FrameCoordinator.java:81](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameCoordinator.java#L81>) |
| `facet.vulkan.failTextureUploadAt` | `Long.getLong` | [VulkanTextureFault.java:15](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureFault.java#L15>) |
| `facet.vulkan.failTextureUploadSite` | `System.getProperty` | [VulkanTextureFault.java:16](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureFault.java#L16>) |
| `facet.vulkan.flushEntryCensus` | `DebugProps.bool` | [Lane2ImmediateRecorder.java:4459](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L4459>) |
| `facet.vulkan.flushReasonCensus` | `DebugProps.bool` | [Lane2ImmediateRecorder.java:11149](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L11149>) |
| `facet.vulkan.fogCaptureLog` | `Integer.getInteger` | [Lane2ImmediateRecorder.java:5174](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L5174>) |
| `facet.vulkan.fontAtlasAggregation` | `DebugProps.bool` | [FontBatch.java:420](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FontBatch.java#L420>) |
| `facet.vulkan.fontDrawStateBoundary` | `System.getProperty` | [Lane2ImmediateRecorder.java:4778](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L4778>) |
| `facet.vulkan.forceAcquireOutOfDate` | `DebugProps.bool` | [VulkanSwapchain.java:472](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L472>) |
| `facet.vulkan.forceNoTerrainCulling` | `DebugProps.bool` | [TerrainStatisticsReport.java:90](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TerrainStatisticsReport.java#L90>) |
| `facet.vulkan.forceNoTerrainStatistics` | `DebugProps.bool` | [TerrainStatisticsReport.java:89](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TerrainStatisticsReport.java#L89>) |
| `facet.vulkan.forceNoTimestamps` | `DebugProps.bool` | [FrameCoordinator.java:1653](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameCoordinator.java#L1653>) |
| `facet.vulkan.forceOutOfDate` | `DebugProps.bool` | [VulkanSwapchain.java:467](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L467>) |
| `facet.vulkan.fractionalPowGuard` | `System.getProperty` | [ModGlslTranslator.java:3799](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/shader/ModGlslTranslator.java#L3799>) |
| `facet.vulkan.fractionalPowGuard.census` | `DebugProps.bool` | [ModGlslTranslator.java:3809](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/shader/ModGlslTranslator.java#L3809>) |
| `facet.vulkan.fractionalPowGuard.fastSqrt` | `DebugProps.bool` | [ModGlslTranslator.java:3804](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/shader/ModGlslTranslator.java#L3804>) |
| `facet.vulkan.frameArenaInitialIndexBytes` | `Long.getLong` | [VulkanFrameArena.java:58](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanFrameArena.java#L58>) |
| `facet.vulkan.frameArenaInitialVertexBytes` | `Long.getLong` | [VulkanFrameArena.java:56](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanFrameArena.java#L56>) |
| `facet.vulkan.frameAtWindowFrame` | `Long.getLong` | [Lane2ImmediateRecorder.java:15198](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L15198>) |
| `facet.vulkan.frameAtWindowLines` | `Integer.getInteger` | [Lane2ImmediateRecorder.java:15202](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L15202>) |
| `facet.vulkan.frameClearMark` | `DebugProps.bool` | [Lane2ImmediateRecorder.java:15177](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L15177>) |
| `facet.vulkan.frameRingSlotMiB` | `Integer.getInteger` | [FrameLinearRing.java:83](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/hal/FrameLinearRing.java#L83>) |
| `facet.vulkan.frameSignature` | `DebugProps.bool` | [Lane2ImmediateRecorder.java:16812](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L16812>) |
| `facet.vulkan.frameSlots` | `Integer.getInteger` | [FrameSubmissionScheduler.java:43](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameSubmissionScheduler.java#L43>) |
| `facet.vulkan.freshPresentSemaphores` | `DebugProps.bool` | [VulkanSwapchain.java:611](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L611>) |
| `facet.vulkan.gameClearLatch` | `System.getProperty` | [Lane2ImmediateRecorder.java:4196](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L4196>) |
| `facet.vulkan.glDrawExempt` | `System.getProperty` | [Lane2ImmediateRecorder.java:11892](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L11892>) |
| `facet.vulkan.glDrawWindowCensus` | `DebugProps.bool` | [GlDrawWindowCensus.java:57](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/GlDrawWindowCensus.java#L57>) |
| `facet.vulkan.glessKeepsInvalidations` | `System.getProperty` | [Lane2ImmediateRecorder.java:1300](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L1300>) |
| `facet.vulkan.glsmPackState` | `System.getProperty` | [GlsmPackState.java:51](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/shader/GlsmPackState.java#L51>) |
| `facet.vulkan.groupBounds` | `DebugProps.bool` | [Lane2ImmediateRecorder.java:2643](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L2643>) |
| `facet.vulkan.groupBoundsCount` | `Integer.getInteger` | [Lane2ImmediateRecorder.java:2686](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L2686>) |
| `facet.vulkan.groupBoundsFormat` | `Integer.getInteger`, `System.getProperty` | [Lane2ImmediateRecorder.java:2646](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L2646>), [Lane2ImmediateRecorder.java:2663](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L2663>) |
| `facet.vulkan.groupBoundsGuiOnly` | `DebugProps.bool` | [Lane2ImmediateRecorder.java:2704](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L2704>) |
| `facet.vulkan.groupBoundsMinFrame` | `Long.getLong` | [Lane2ImmediateRecorder.java:2697](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L2697>) |
| `facet.vulkan.groupColour` | `System.getProperty` | [Lane2ImmediateRecorder.java:3616](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L3616>) |
| `facet.vulkan.groupDecayCensus` | `DebugProps.bool` | [GroupDecayCensus.java:26](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/GroupDecayCensus.java#L26>) |
| `facet.vulkan.groupDecayCensusFrames` | `Integer.getInteger` | [GroupDecayCensus.java:28](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/GroupDecayCensus.java#L28>) |
| `facet.vulkan.groupPool` | `DebugProps.bool` | [ImmediateGroup.java:309](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ImmediateGroup.java#L309>) |
| `facet.vulkan.groupScissor` | `System.getProperty` | [Lane2ImmediateRecorder.java:3607](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L3607>) |
| `facet.vulkan.handleLog` | `DebugProps.bool` | [VulkanGlTexture.java:1619](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L1619>) |
| `facet.vulkan.handoffTimings` | `DebugProps.bool` | [Lane2ImmediateRecorder.java:3456](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L3456>) |
| `facet.vulkan.hideExternalFdExtensions` | `DebugProps.bool` | [VulkanContext.java:121](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L121>) |
| `facet.vulkan.hudCaptureFrames` | `Integer.getInteger` | [Lane2ImmediateRecorder.java:2722](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L2722>) |
| `facet.vulkan.hudCaptureMinFrame` | `Long.getLong` | [Lane2ImmediateRecorder.java:2733](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L2733>) |
| `facet.vulkan.hudCensusFrames` | `Integer.getInteger` | [HudCensus.java:32](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/HudCensus.java#L32>) |
| `facet.vulkan.hudCensusMinFrame` | `Long.getLong` | [HudCensus.java:33](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/HudCensus.java#L33>) |
| `facet.vulkan.hudP0Frames` | `Integer.getInteger` | [Lane2ImmediateRecorder.java:2752](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L2752>) |
| `facet.vulkan.hudP0MinFrame` | `Long.getLong` | [Lane2ImmediateRecorder.java:2756](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L2756>) |
| `facet.vulkan.immediate` | `DebugProps.bool` | [Lane2ImmediateRecorder.java:1151](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L1151>) |
| `facet.vulkan.immediateBlendAlpha` | `System.getProperty` | [Lane2ImmediateRecorder.java:3593](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L3593>) |
| `facet.vulkan.immediateBlendEquation` | `System.getProperty` | [Lane2ImmediateRecorder.java:3596](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L3596>) |
| `facet.vulkan.immediateColorMask` | `System.getProperty` | [Lane2ImmediateRecorder.java:3599](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L3599>) |
| `facet.vulkan.immediateFog` | `System.getProperty` | [ImmediateFogState.java:74](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ImmediateFogState.java#L74>) |
| `facet.vulkan.immediateFogDistance` | `System.getProperty` | [ImmediateFogState.java:85](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ImmediateFogState.java#L85>) |
| `facet.vulkan.immediateFogLog` | `Integer.getInteger` | [ImmediateFogState.java:91](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ImmediateFogState.java#L91>) |
| `facet.vulkan.immediateFormats` | `System.getProperty` | [Lane2ImmediateRecorder.java:4047](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L4047>) |
| `facet.vulkan.immediateStateCalls` | `DebugProps.bool` | [ImmediateStatistics.java:646](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ImmediateStatistics.java#L646>) |
| `facet.vulkan.immediateWindows` | `DebugProps.bool` | [Lane2ImmediateRecorder.java:4129](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L4129>) |
| `facet.vulkan.indirectTerrain` | `System.getProperty` | [Lane2ImmediateRecorder.java:2329](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L2329>) |
| `facet.vulkan.layoutTrace` | `DebugProps.bool` | [VulkanGlTexture.java:4806](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L4806>) |
| `facet.vulkan.lightDiagnostics` | `DebugProps.bool` | [Lane2ImmediateRecorder.java:2540](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L2540>) |
| `facet.vulkan.lightmapFullBrightGui` | `System.getProperty` | [CopyReadSide.java:782](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/CopyReadSide.java#L782>) |
| `facet.vulkan.mainClearInQueue` | `DebugProps.bool` | [Lane2ImmediateRecorder.java:6027](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L6027>) |
| `facet.vulkan.matrixDiagnostics` | `DebugProps.bool` | [Lane2ImmediateRecorder.java:2628](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L2628>) |
| `facet.vulkan.matrixTrace` | `DebugProps.bool` | [Lane2GlStateForwarder.java:26](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2GlStateForwarder.java#L26>), [Lane2ImmediateRecorder.java:5740](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L5740>), [FacetGllessHint.java:2310](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java#L2310>) |
| `facet.vulkan.memoPerName` | `System.getProperty` | [VulkanTextureRegistry.java:128](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L128>) |
| `facet.vulkan.mergeCensus` | `DebugProps.bool` | [Lane2ImmediateRecorder.java:16993](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L16993>) |
| `facet.vulkan.mergeCensusPipelines` | `DebugProps.bool` | [Lane2ImmediateRecorder.java:17074](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L17074>) |
| `facet.vulkan.mirrorCapturedLevels` | `System.getProperty` | [VulkanTextureRegistry.java:313](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L313>) |
| `facet.vulkan.mirrorDrawLog` | `Integer.getInteger` | [Lane2ImmediateRecorder.java:4619](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L4619>) |
| `facet.vulkan.mirrorDump` | `System.getProperty` | [VulkanGlTexture.java:140](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L140>) |
| `facet.vulkan.mirrorDumpIds` | `System.getProperty` | [VulkanGlTexture.java:145](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L145>) |
| `facet.vulkan.mirrorEncode` | `System.getProperty` | [VulkanGlTexture.java:225](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L225>) |
| `facet.vulkan.mirrorGluPerspective` | `System.getProperty` | [GluProjectionMixin.java:48](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/GluProjectionMixin.java#L48>) |
| `facet.vulkan.mirrorPoison` | `System.getProperty` | [VulkanGlTexture.java:169](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L169>) |
| `facet.vulkan.mirrorPoisonFlat` | `System.getProperty` | [VulkanGlTexture.java:181](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L181>) |
| `facet.vulkan.mirrorReachOverride` | `Integer.getInteger` | [VulkanTextureRegistry.java:311](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L311>) |
| `facet.vulkan.mirrorRefreshFrames` | `Integer.getInteger` | [FrameCoordinator.java:1864](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameCoordinator.java#L1864>) |
| `facet.vulkan.mirrorUploadLog` | `Integer.getInteger` | [VulkanGlTexture.java:109](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L109>) |
| `facet.vulkan.mirroredMatrices` | `System.getProperty` | [Lane2ImmediateRecorder.java:1204](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L1204>) |
| `facet.vulkan.modelDraw` | `DebugProps.bool` | [Lane2ImmediateRecorder.java:17945](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L17945>) |
| `facet.vulkan.modelDrawOnlyList` | `Integer.getInteger` | [Lane2ImmediateRecorder.java:17932](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L17932>) |
| `facet.vulkan.modelMatrixLines` | `Integer.getInteger` | [Lane2ImmediateRecorder.java:17249](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L17249>) |
| `facet.vulkan.modelMeshBuild` | `DebugProps.bool` | [ModelGeometryCache.java:33](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ModelGeometryCache.java#L33>) |
| `facet.vulkan.modelQuadLimit` | `Integer.getInteger` | [ModelGeometryCache.java:35](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ModelGeometryCache.java#L35>) |
| `facet.vulkan.modelSegmentRecords` | `System.getProperty` | [VulkanModelInstances.java:93](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanModelInstances.java#L93>) |
| `facet.vulkan.noMerge` | `DebugProps.bool` | [Lane2ImmediateRecorder.java:17103](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L17103>) |
| `facet.vulkan.nullRenderer` | `DebugProps.bool` | [NullRenderer.java:29](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/NullRenderer.java#L29>) |
| `facet.vulkan.paceToRefresh` | `System.getProperty` | [FacetFramePacing.java:48](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FacetFramePacing.java#L48>), [FacetFramePacing.java:63](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FacetFramePacing.java#L63>) |
| `facet.vulkan.packFaultInject` | `Integer.getInteger` | [ShaderPackRuntime.java:240](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/ShaderPackRuntime.java#L240>) |
| `facet.vulkan.packFinalPoison` | `System.getProperty` | [PackFinalPoison.java:83](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackFinalPoison.java#L83>) |
| `facet.vulkan.packFrameCorrespondence` | `DebugProps.bool` | [PackFrameCorrespondence.java:32](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackFrameCorrespondence.java#L32>) |
| `facet.vulkan.packPipelineRecord` | `DebugProps.bool` | [PackPipelineCreationLog.java:40](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackPipelineCreationLog.java#L40>) |
| `facet.vulkan.packShadowCache` | `DebugProps.bool` | [Lane2ImmediateRecorder.java:280](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L280>) |
| `facet.vulkan.packShadowRebuildBudget` | `DebugProps.bool` | [Lane2ImmediateRecorder.java:259](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L259>) |
| `facet.vulkan.packTerrainPrograms` | `System.getProperty` | [Lane2ImmediateRecorder.java:249](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L249>) |
| `facet.vulkan.packetTimings` | `DebugProps.bool` | [PacketCost.java:29](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PacketCost.java#L29>) |
| `facet.vulkan.pairProbeClear` | `DebugProps.bool` | [Lane2ImmediateRecorder.java:15274](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L15274>) |
| `facet.vulkan.patchMipLevels` | `System.getProperty` | [VulkanTextureRegistry.java:324](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L324>) |
| `facet.vulkan.pipelineCache` | `System.getProperty` | [VulkanContext.java:123](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L123>) |
| `facet.vulkan.pipelineCacheFile` | `System.getProperty` | [VulkanContext.java:3724](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L3724>) |
| `facet.vulkan.pipelineCreateCensus` | `DebugProps.bool` | [PipelineCreateCensus.java:52](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PipelineCreateCensus.java#L52>) |
| `facet.vulkan.pipelineCreateCensusSlowMs` | `Long.getLong` | [PipelineCreateCensus.java:55](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PipelineCreateCensus.java#L55>) |
| `facet.vulkan.pollUploadsAlways` | `DebugProps.bool` | [VulkanContext.java:493](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L493>) |
| `facet.vulkan.positionNormalDepthTest` | `System.getProperty` | [Lane2ImmediateRecorder.java:3583](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L3583>) |
| `facet.vulkan.prepareCacheBits` | `Integer.getInteger` | [Lane2ImmediateRecorder.java:13308](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L13308>) |
| `facet.vulkan.presentDrainFinishGuard` | `DebugProps.bool` | [Lane2ImmediateRecorder.java:11924](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L11924>) |
| `facet.vulkan.presentFlushPending` | `System.getProperty` | [Lane2ImmediateRecorder.java:15257](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L15257>) |
| `facet.vulkan.presentFromComposite` | `System.getProperty` | [Lane2ImmediateRecorder.java:4158](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L4158>), [VulkanContext.java:119](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L119>), [VulkanSwapchain.java:52](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L52>) |
| `facet.vulkan.presentMarker` | `DebugProps.bool` | [VulkanSwapchain.java:465](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L465>) |
| `facet.vulkan.presentNoRecord` | `DebugProps.bool` | [VulkanSwapchain.java:609](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L609>) |
| `facet.vulkan.presentPatch` | `DebugProps.bool` | [Lane2ImmediateRecorder.java:15249](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L15249>) |
| `facet.vulkan.presentPatchLines` | `Integer.getInteger` | [Lane2ImmediateRecorder.java:15261](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L15261>) |
| `facet.vulkan.presentPatchMinPresent` | `Integer.getInteger` | [Lane2ImmediateRecorder.java:15265](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L15265>) |
| `facet.vulkan.presentUnbindFlushGuard` | `System.getProperty` | [Lane2ImmediateRecorder.java:11906](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L11906>) |
| `facet.vulkan.probeHighlight` | `DebugProps.bool` | [HighlightProbe.java:36](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/HighlightProbe.java#L36>) |
| `facet.vulkan.probeHighlightBorrow` | `DebugProps.bool` | [HighlightProbe.java:41](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/HighlightProbe.java#L41>) |
| `facet.vulkan.probeHighlightMinFrame` | `Long.getLong` | [HighlightProbe.java:38](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/HighlightProbe.java#L38>) |
| `facet.vulkan.probeOldShape` | `DebugProps.bool` | [VulkanSwapchain.java:613](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L613>) |
| `facet.vulkan.pumpBeforePresent` | `DebugProps.bool` | [Lane2ImmediateRecorder.java:3391](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L3391>) |
| `facet.vulkan.pumpInRedirect` | `System.getProperty` | [MinecraftMixin.java:32](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/MinecraftMixin.java#L32>) |
| `facet.vulkan.pushBlockCache` | `DebugProps.bool` | [Lane2ImmediateRecorder.java:16806](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L16806>) |
| `facet.vulkan.rawFboTextureIdentity` | `DebugProps.bool` | [RenderTargetRegistry.java:64](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/RenderTargetRegistry.java#L64>) |
| `facet.vulkan.rawWriteSampleGate` | `System.getProperty` | [Lane2ImmediateRecorder.java:11259](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L11259>) |
| `facet.vulkan.readResolveLog` | `Integer.getInteger` | [TextureCopyService.java:203](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TextureCopyService.java#L203>) |
| `facet.vulkan.rebuildDescriptors` | `DebugProps.bool` | [Lane2ImmediateRecorder.java:15237](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L15237>) |
| `facet.vulkan.recordsDedicatedPool` | `DebugProps.bool` | [InstanceDataStore.java:374](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/InstanceDataStore.java#L374>) |
| `facet.vulkan.recordsRingSlotMiB` | `Integer.getInteger`, `System.getProperty` | [RecordsRing.java:71](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/hal/RecordsRing.java#L71>), [RecordsRing.java:92](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/hal/RecordsRing.java#L92>) |
| `facet.vulkan.referenceRender` | `DebugProps.bool` | [Lane2ImmediateRecorder.java:2545](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L2545>) |
| `facet.vulkan.refuseImmediateFormat` | `Integer.getInteger` | [Lane2ImmediateRecorder.java:4191](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L4191>) |
| `facet.vulkan.refuseTerrainPass` | `DebugProps.bool` | [Lane2ImmediateRecorder.java:4193](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L4193>) |
| `facet.vulkan.replayValueVersions` | `System.getProperty` | [ModelReplayFastPath.java:47](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ModelReplayFastPath.java#L47>) |
| `facet.vulkan.retainedIndexFlushExempt` | `DebugProps.bool` | [Lane2ImmediateRecorder.java:4183](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L4183>) |
| `facet.vulkan.retireRecordingGuard` | `DebugProps.bool` | [Lane2ImmediateRecorder.java:13902](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L13902>) |
| `facet.vulkan.samplerConfirmEarly` | `System.getProperty` | [VulkanTextureRegistry.java:2807](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L2807>) |
| `facet.vulkan.scratchZero` | `System.getProperty` | [Lane2ImmediateRecorder.java:4763](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L4763>) |
| `facet.vulkan.shaderModules` | `DebugProps.bool` | [SpirvShaders.java:34](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/SpirvShaders.java#L34>) |
| `facet.vulkan.skipAnimatedUploads` | `System.getProperty` | [Lane2ImmediateRecorder.java:5390](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L5390>) |
| `facet.vulkan.skipGlComposite` | `DebugProps.bool` | [Lane2ImmediateRecorder.java:4140](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L4140>) |
| `facet.vulkan.skipPresent` | `DebugProps.bool` | [FrameCoordinator.java:1834](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameCoordinator.java#L1834>) |
| `facet.vulkan.skipSelfComposite` | `System.getProperty` | [Lane2ImmediateRecorder.java:15230](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L15230>) |
| `facet.vulkan.skyCensus` | `DebugProps.bool` | [Lane2ImmediateRecorder.java:653](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L653>) |
| `facet.vulkan.skyCensusLines` | `Integer.getInteger` | [Lane2ImmediateRecorder.java:710](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L710>) |
| `facet.vulkan.skyFrameProbe` | `Long.getLong` | [Lane2ImmediateRecorder.java:768](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L768>) |
| `facet.vulkan.skyFrameProbeLimit` | `Integer.getInteger` | [Lane2ImmediateRecorder.java:771](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L771>) |
| `facet.vulkan.skyGroupLines` | `Integer.getInteger` | [Lane2ImmediateRecorder.java:735](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L735>) |
| `facet.vulkan.skyNoDepth` | `DebugProps.bool` | [Lane2ImmediateRecorder.java:682](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L682>) |
| `facet.vulkan.skyNoFog` | `DebugProps.bool` | [Lane2ImmediateRecorder.java:672](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L672>) |
| `facet.vulkan.skyPoison` | `DebugProps.bool` | [Lane2ImmediateRecorder.java:663](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L663>) |
| `facet.vulkan.splashCensus` | `DebugProps.bool` | [Lane2ImmediateRecorder.java:17003](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L17003>) |
| `facet.vulkan.suppressReadbackIds` | `System.getProperty` | [VulkanGlTexture.java:266](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L266>) |
| `facet.vulkan.swapchainImages` | `Integer.getInteger`, `System.getProperty` | [VulkanSwapchain.java:323](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L323>), [VulkanSwapchain.java:324](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L324>) |
| `facet.vulkan.swapchainProbe` | `DebugProps.bool` | [FrameCoordinator.java:1836](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameCoordinator.java#L1836>), [VulkanContext.java:117](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L117>), [VulkanSwapchain.java:50](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L50>) |
| `facet.vulkan.targetCensus` | `DebugProps.bool` | [Lane2ImmediateRecorder.java:7100](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L7100>) |
| `facet.vulkan.targetFormatCensus` | `DebugProps.bool` | [CaptureUploadContext.java:27](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/CaptureUploadContext.java#L27>), [TargetFormatCensus.java:58](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TargetFormatCensus.java#L58>) |
| `facet.vulkan.targetFormatClass` | `System.getProperty` | [Lane2ImmediateRecorder.java:224](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L224>) |
| `facet.vulkan.targetImageLines` | `Integer.getInteger` | [Lane2ImmediateRecorder.java:7090](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L7090>) |
| `facet.vulkan.terrainShadow` | `System.getProperty` | [Lane2ImmediateRecorder.java:3757](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L3757>) |
| `facet.vulkan.terrainShadowDarkness` | `System.getProperty` | [Lane2ImmediateRecorder.java:3761](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L3761>) |
| `facet.vulkan.terrainStatistics` | `DebugProps.bool` | [TerrainStatisticsReport.java:88](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TerrainStatisticsReport.java#L88>) |
| `facet.vulkan.terrainToBoundTarget` | `System.getProperty` | [Lane2ImmediateRecorder.java:3654](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L3654>) |
| `facet.vulkan.terrainToDepthTarget` | `DebugProps.bool` | [Lane2ImmediateRecorder.java:3743](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L3743>) |
| `facet.vulkan.textureDiagnostics` | `DebugProps.bool` | [Lane2ImmediateRecorder.java:2548](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L2548>), [VulkanGlTexture.java:131](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L131>) |
| `facet.vulkan.uiTest` | `DebugProps.bool` | [Lane2ImmediateRecorder.java:15167](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L15167>) |
| `facet.vulkan.unflushedTargetLog` | `Integer.getInteger` | [Lane2ImmediateRecorder.java:2294](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L2294>) |
| `facet.vulkan.uploadBudgetMiB` | `Long.getLong` | [VulkanContext.java:1103](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L1103>) |
| `facet.vulkan.uploadCallerId` | `Integer.getInteger` | [Lane2ImmediateRecorder.java:17217](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L17217>) |
| `facet.vulkan.uploadTrace` | `DebugProps.bool` | [VulkanContext.java:619](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L619>) |
| `facet.vulkan.upstreamArrivalCensus` | `DebugProps.bool` | [UpstreamArrivalCensus.java:30](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/UpstreamArrivalCensus.java#L30>) |
| `facet.vulkan.upstreamArrivalCensusFrames` | `Integer.getInteger` | [UpstreamArrivalCensus.java:32](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/UpstreamArrivalCensus.java#L32>) |
| `facet.vulkan.vertexDiagnostics` | `DebugProps.bool` | [FrameCoordinator.java:2417](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameCoordinator.java#L2417>) |
| `facet.vulkan.vsync` | `System.getProperty` | [VulkanSwapchain.java:311](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L311>) |
| `facet.vulkan.windowCopyBlit` | `System.getProperty` | [TextureCopyService.java:193](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TextureCopyService.java#L193>) |
| `facet.vulkan.windowDiag` | `DebugProps.bool` | [Lane2ImmediateRecorder.java:3487](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L3487>) |
| `facet.vulkan.windowDrawLines` | `Integer.getInteger` | [Lane2ImmediateRecorder.java:2840](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L2840>) |
| `facet.vulkan.windowDrawMinFrame` | `Long.getLong` | [Lane2ImmediateRecorder.java:2844](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L2844>) |
| `facet.vulkan.windowSplit` | `DebugProps.bool` | [Lane2ImmediateRecorder.java:1652](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L1652>) |
| `facet.vulkan.worldMatrixCensus` | `DebugProps.bool` | [Lane2ImmediateRecorder.java:637](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L637>) |

<a id="group-facet-vulkanTerrain"></a>
## `facet.vulkanTerrain.*`

| キー | 読み取りAPI | 位置 |
|---|---|---|
| `facet.vulkanTerrain` | `System.getProperty` | [VulkanTerrainFactory.java:29](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTerrainFactory.java#L29>) |

## 文字列内マーカー

| マーカー | 位置 |
|---|---|
| `FACET_ACCEPTED` | [Lane2ImmediateRecorder.java:9921](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L9921>) |
| `FACET_ACCEPT_FLUSH` | [FramePassTimings.java:1141](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FramePassTimings.java#L1141>) |
| `FACET_ADOPT_PROBE` | [FramebufferMixin.java:237](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/FramebufferMixin.java#L237>) |
| `FACET_ALLOCATION_EXPERIMENT` | [VulkanContext.java:3695](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L3695>) |
| `FACET_ALLOCATION_FAULT` | [VulkanAllocationFault.java:46](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanAllocationFault.java#L46>), [VulkanAllocationFault.java:60](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanAllocationFault.java#L60>) |
| `FACET_ALL_BLOCKS` | [ValidationClient.java:4144](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L4144>) |
| `FACET_ANIM` | [Lane2TextureMirrorCoordinator.java:990](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2TextureMirrorCoordinator.java#L990>) |
| `FACET_ANIMATION_BATCH_FAILURE` | [TextureAtlasMixin.java:179](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/features/textures/TextureAtlasMixin.java#L179>) |
| `FACET_ANIM_ANNOUNCE` | [Lane2TextureMirrorCoordinator.java:263](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2TextureMirrorCoordinator.java#L263>) |
| `FACET_ANIM_TICK` | [TextureAtlasMixin.java:329](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/features/textures/TextureAtlasMixin.java#L329>) |
| `FACET_ANNOUNCE_EXTENT` | [VulkanTextureRegistry.java:1700](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L1700>) |
| `FACET_ARENA_FRAGMENTATION` | [VulkanArena.java:815](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanArena.java#L815>) |
| `FACET_ARENA_UPLOAD` | [VulkanArena.java:633](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanArena.java#L633>) |
| `FACET_ARENA_VERIFY` | [VulkanArena.java:848](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanArena.java#L848>), [VulkanArena.java:857](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanArena.java#L857>), [VulkanArena.java:868](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanArena.java#L868>) |
| `FACET_ARRIVALS` | [WorldVertexBufferUploaderMixin.java:350](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/WorldVertexBufferUploaderMixin.java#L350>) |
| `FACET_ATLAS_POISON` | [AtlasWriteJournal.java:261](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/AtlasWriteJournal.java#L261>), [AtlasWriteJournal.java:268](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/AtlasWriteJournal.java#L268>) |
| `FACET_ATLAS_READBACK` | [AtlasEstablishmentReadback.java:84](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/AtlasEstablishmentReadback.java#L84>), [AtlasEstablishmentReadback.java:92](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/AtlasEstablishmentReadback.java#L92>) |
| `FACET_ATLAS_READBACK_CELL` | [AtlasEstablishmentReadback.java:185](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/AtlasEstablishmentReadback.java#L185>) |
| `FACET_ATLAS_READBACK_CELLS` | [AtlasEstablishmentReadback.java:163](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/AtlasEstablishmentReadback.java#L163>) |
| `FACET_ATLAS_READBACK_LEVEL` | [AtlasEstablishmentReadback.java:132](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/AtlasEstablishmentReadback.java#L132>) |
| `FACET_AXIS_CELL_ESCAPE_CENSUS` | [ForgeBlockFaceData.java:567](<../forge122/src/main/java/org/soutalab/facet/forge/terrain/ForgeBlockFaceData.java#L567>) |
| `FACET_BACKEND_CALLS` | [BackendCallCounters.java:161](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendCallCounters.java#L161>) |
| `FACET_BACKEND_DELETE` | [VulkanBackendAdapter.java:1262](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanBackendAdapter.java#L1262>) |
| `FACET_BATCH_ROUTE` | [Lane2ImmediateRecorder.java:20203](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L20203>) |
| `FACET_BATCH_SITE` | [Lane2ImmediateRecorder.java:8543](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L8543>) |
| `FACET_BELT_RESCUE_CENSUS` | [ForgeBlockFaceData.java:626](<../forge122/src/main/java/org/soutalab/facet/forge/terrain/ForgeBlockFaceData.java#L626>) |
| `FACET_BIND_ENTRY` | [Lane2OffscreenFboRouter.java:850](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2OffscreenFboRouter.java#L850>) |
| `FACET_BIND_PENDING` | [Lane2OffscreenFboRouter.java:863](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2OffscreenFboRouter.java#L863>) |
| `FACET_BLIT_DEPTH` | [DirectGlCaptureEntry.java:1521](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java#L1521>) |
| `FACET_BLIT_UNSERVED` | [DirectGlCaptureEntry.java:1473](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java#L1473>) |
| `FACET_BLOCKLAYER` | [RenderGlobalMixin.java:221](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/terrain/RenderGlobalMixin.java#L221>) |
| `FACET_BORROW_BYPASS` | [PresentSwapchain.java:372](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PresentSwapchain.java#L372>) |
| `FACET_BOUNDARY_SLOW` | [FrameCoordinator.java:1927](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameCoordinator.java#L1927>) |
| `FACET_BOUNDARY_SPLIT` | [FrameCoordinator.java:1969](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameCoordinator.java#L1969>) |
| `FACET_BOUND_TARGET_CENSUS` | [Lane2ImmediateRecorder.java:3690](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L3690>) |
| `FACET_BOX_PRE` | [Lane2ImmediateRecorder.java:12683](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L12683>) |
| `FACET_BOX_PROBE` | [TextureCopyService.java:965](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TextureCopyService.java#L965>) |
| `FACET_BUFFER_CENSUS` | [FrameStatsReport.java:151](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameStatsReport.java#L151>) |
| `FACET_BUFFER_RETIRED` | [VulkanContext.java:6259](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L6259>), [VulkanContext.java:6662](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L6662>) |
| `FACET_CAMERA_EVENT_PROBE` | [CameraEventProbe.java:26](<../validation/client/src/main/java/org/soutalab/facet/validation/CameraEventProbe.java#L26>) |
| `FACET_CANCEL_NOT_CANCELLABLE` | [GlStateManagerMixin.java:86](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/GlStateManagerMixin.java#L86>) |
| `FACET_CANCEL_STATE` | [GlStateManagerMixin.java:74](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/GlStateManagerMixin.java#L74>) |
| `FACET_CAPS_PROBE` | [FacetGllessHint.java:61](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java#L61>), [FacetGllessHint.java:76](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java#L76>) |
| `FACET_CAPTURE` | [Lane2ImmediateRecorder.java:18445](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L18445>) |
| `FACET_CAPTURED_UPLOAD` | [VulkanGlTexture.java:1692](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L1692>) |
| `FACET_CAPTURE_ENTITY_HOLD` | [ValidationClient.java:7833](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L7833>) |
| `FACET_CAPTURE_MISS` | [VulkanGlTexture.java:1713](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L1713>) |
| `FACET_CAPTURE_TRACE` | [ValidationClient.java:6546](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L6546>) |
| `FACET_CHAIN_CLEAR` | [Lane2ImmediateRecorder.java:4558](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L4558>) |
| `FACET_CHAIN_FRAME_DUMP` | [CopyReadSide.java:602](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/CopyReadSide.java#L602>), [CopyReadSide.java:632](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/CopyReadSide.java#L632>) |
| `FACET_CHAIN_INPUT_FLUSH` | [VulkanBackendAdapter.java:824](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanBackendAdapter.java#L824>) |
| `FACET_CHAIN_INPUT_FLUSH_FAILED` | [VulkanBackendAdapter.java:800](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanBackendAdapter.java#L800>) |
| `FACET_CHAIN_PAIR_CLEAR` | [Lane2ImmediateRecorder.java:14289](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L14289>) |
| `FACET_CHAIN_PASS` | [Lane2RenderPassCache.java:83](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2RenderPassCache.java#L83>), [Lane2RenderPassCache.java:105](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2RenderPassCache.java#L105>), [Lane2RenderPassCache.java:157](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2RenderPassCache.java#L157>), [Lane2RenderPassCache.java:192](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2RenderPassCache.java#L192>) |
| `FACET_CHAIN_SKIP` | [ShaderGroupMixin.java:206](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/ShaderGroupMixin.java#L206>) |
| `FACET_CHANGE_DIM` | [EntityPlayerMPMixin.java:32](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/EntityPlayerMPMixin.java#L32>) |
| `FACET_CHURN` | [ValidationClient.java:13589](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L13589>) |
| `FACET_CLEANUP_RETIRED` | [VulkanContext.java:6092](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L6092>) |
| `FACET_CLEAR_LATCH` | [Lane2ImmediateRecorder.java:16374](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L16374>) |
| `FACET_CLIENT_CHUNKS` | [ValidationClient.java:5166](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L5166>) |
| `FACET_CLOUD_CELLS` | [ForgeCloudCellsMixin.java:192](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/ForgeCloudCellsMixin.java#L192>), [ForgeCloudCellsMixin.java:303](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/ForgeCloudCellsMixin.java#L303>) |
| `FACET_COMMAND_BUFFER_TARGETS` | [ValidationClient.java:3264](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L3264>) |
| `FACET_COMPACTED_BATCH` | [WorldVertexBufferUploaderMixin.java:429](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/WorldVertexBufferUploaderMixin.java#L429>) |
| `FACET_COMPOSITE_LAYOUT_REFUSED` | [WorldVertexBufferUploaderMixin.java:531](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/WorldVertexBufferUploaderMixin.java#L531>) |
| `FACET_COMPOSITE_REFUSED` | [NativeFramebufferCompositor.java:47](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/NativeFramebufferCompositor.java#L47>), [NativeFramebufferCompositor.java:97](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/NativeFramebufferCompositor.java#L97>), [WorldVertexBufferUploaderMixin.java:574](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/WorldVertexBufferUploaderMixin.java#L574>) |
| `FACET_COPY_CALLER` | [TextureCopyService.java:453](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TextureCopyService.java#L453>) |
| `FACET_COPY_IMAGE` | [CaptureUploadContext.java:338](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/CaptureUploadContext.java#L338>), [CaptureUploadContext.java:375](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/CaptureUploadContext.java#L375>) |
| `FACET_COPY_ORDER` | [TextureCopyService.java:605](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TextureCopyService.java#L605>) |
| `FACET_COPY_READ` | [TextureCopyService.java:1749](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TextureCopyService.java#L1749>) |
| `FACET_COPY_READ_FORMAT_REFUSED` | [TextureCopyService.java:1738](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TextureCopyService.java#L1738>) |
| `FACET_CRASH_BREADCRUMBS` | [CrashBreadcrumbs.java:277](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/CrashBreadcrumbs.java#L277>), [CrashBreadcrumbs.java:302](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/CrashBreadcrumbs.java#L302>), [FacetLogLimiter.java:76](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FacetLogLimiter.java#L76>) |
| `FACET_CRASH_CONTEXT` | [CrashBreadcrumbs.java:287](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/CrashBreadcrumbs.java#L287>) |
| `FACET_CRUMB` | [CrashBreadcrumbs.java:294](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/CrashBreadcrumbs.java#L294>), [FacetLogLimiter.java:76](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FacetLogLimiter.java#L76>) |
| `FACET_DEAD_TEXTURE_REFUSED` | [VulkanDescriptorWrites.java:50](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanDescriptorWrites.java#L50>) |
| `FACET_DEBUG_ANNOUNCE` | [Lane2TextureMirrorCoordinator.java:883](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2TextureMirrorCoordinator.java#L883>), [Lane2TextureMirrorCoordinator.java:885](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2TextureMirrorCoordinator.java#L885>), [Lane2TextureMirrorCoordinator.java:887](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2TextureMirrorCoordinator.java#L887>) |
| `FACET_DEBUG_ATLAS_QUAD` | [Lane2TextureMirrorCoordinator.java:912](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2TextureMirrorCoordinator.java#L912>), [Lane2TextureMirrorCoordinator.java:914](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2TextureMirrorCoordinator.java#L914>) |
| `FACET_DEBUG_FULLSCREEN` | [PresentSwapchain.java:689](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PresentSwapchain.java#L689>) |
| `FACET_DEBUG_GROWTH` | [Lane2TextureMirrorCoordinator.java:862](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2TextureMirrorCoordinator.java#L862>), [Lane2TextureMirrorCoordinator.java:865](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2TextureMirrorCoordinator.java#L865>), [Lane2TextureMirrorCoordinator.java:867](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2TextureMirrorCoordinator.java#L867>) |
| `FACET_DEBUG_MIRROR` | [Lane2TextureMirrorCoordinator.java:920](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2TextureMirrorCoordinator.java#L920>), [Lane2TextureMirrorCoordinator.java:923](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2TextureMirrorCoordinator.java#L923>), [Lane2TextureMirrorCoordinator.java:926](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2TextureMirrorCoordinator.java#L926>), [Lane2TextureMirrorCoordinator.java:928](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2TextureMirrorCoordinator.java#L928>) |
| `FACET_DEBUG_REPEAT` | [Lane2TextureMirrorCoordinator.java:840](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2TextureMirrorCoordinator.java#L840>), [Lane2TextureMirrorCoordinator.java:843](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2TextureMirrorCoordinator.java#L843>) |
| `FACET_DEBUG_RESIZE` | [Lane2ImmediateRecorder.java:3438](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L3438>) |
| `FACET_DELETE_SETTLED_SLOW` | [VulkanBackendAdapter.java:1224](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanBackendAdapter.java#L1224>) |
| `FACET_DEPTH_COPY` | [CopyReadSide.java:296](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/CopyReadSide.java#L296>) |
| `FACET_DEPTH_COPY_SKIPPED` | [FacetGllessHint.java:1702](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java#L1702>) |
| `FACET_DEPTH_END` | [TextureCopyService.java:702](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TextureCopyService.java#L702>) |
| `FACET_DEPTH_JUDGE` | [Lane2OffscreenFboRouter.java:1101](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2OffscreenFboRouter.java#L1101>) |
| `FACET_DEPTH_NOTE` | [Lane2ImmediateRecorder.java:6482](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L6482>) |
| `FACET_DEPTH_STAGE` | [TextureCopyService.java:933](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TextureCopyService.java#L933>) |
| `FACET_DESCRIPTOR_FAULT` | [VulkanDescriptorFault.java:56](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanDescriptorFault.java#L56>) |
| `FACET_DESCRIPTOR_VK_RESULT` | [VulkanImmediateTextureRecordsPipeline.java:886](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanImmediateTextureRecordsPipeline.java#L886>) |
| `FACET_DESC_LAYOUT_WRITE` | [VulkanDescriptorWrites.java:91](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanDescriptorWrites.java#L91>) |
| `FACET_DESC_POOL_DESTROYED_WHILE_RECORDING` | [VulkanContext.java:6021](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L6021>) |
| `FACET_DESC_WRITE` | [VulkanImmediateBlockRecordsPipeline.java:60](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanImmediateBlockRecordsPipeline.java#L60>), [VulkanImmediateItemRecordsPipeline.java:80](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanImmediateItemRecordsPipeline.java#L80>), [VulkanImmediateParticleRecordsPipeline.java:67](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanImmediateParticleRecordsPipeline.java#L67>), [VulkanImmediateTextureRecordsPipeline.java:68](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanImmediateTextureRecordsPipeline.java#L68>) |
| `FACET_DEVICE_CONTRACT` | [VulkanContext.java:4741](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L4741>) |
| `FACET_DEVICE_DESCRIPTOR_LIMITS` | [VulkanContext.java:5190](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L5190>) |
| `FACET_DEVICE_FEATURES` | [VulkanContext.java:5382](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L5382>) |
| `FACET_DEVICE_LOST` | [FrameCoordinator.java:2883](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameCoordinator.java#L2883>), [FrameCoordinator.java:2981](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameCoordinator.java#L2981>) |
| `FACET_DIM_ARRIVED` | [ValidationClient.java:4882](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L4882>) |
| `FACET_DIM_BACK_ARRIVED` | [ValidationClient.java:4899](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L4899>) |
| `FACET_DIM_CHANGE` | [ValidationClient.java:4979](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L4979>) |
| `FACET_DIM_GATE` | [ValidationClient.java:7713](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L7713>) |
| `FACET_DIM_GATE_WAIT` | [ValidationClient.java:7707](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L7707>) |
| `FACET_DIM_LEFT` | [ValidationClient.java:4990](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L4990>) |
| `FACET_DIM_PLACEMENT` | [ValidationClient.java:8926](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L8926>) |
| `FACET_DIM_PORTAL_ESCAPE` | [ValidationClient.java:5045](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L5045>) |
| `FACET_DIM_TRACE` | [ValidationClient.java:5001](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L5001>), [ValidationClient.java:8522](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L8522>) |
| `FACET_DIRECT_SUPPLY` | [Lane2ImmediateRecorder.java:5563](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L5563>) |
| `FACET_DISPLAYLIST_COMPILED` | [DisplayListLegacyScreen.java:540](<../validation/client/src/main/java/org/soutalab/facet/validation/DisplayListLegacyScreen.java#L540>) |
| `FACET_DISPLAY_LIST` | [VulkanDisplayListCensus.java:447](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanDisplayListCensus.java#L447>) |
| `FACET_DISPLAY_LIST_CANCELLED` | [VulkanDisplayListCensus.java:372](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanDisplayListCensus.java#L372>) |
| `FACET_DISPLAY_LIST_COMPILE_TEXTURE` | [VulkanDisplayListCensus.java:196](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanDisplayListCensus.java#L196>) |
| `FACET_DISPLAY_LIST_ORIGIN` | [VulkanDisplayListCensus.java:155](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanDisplayListCensus.java#L155>) |
| `FACET_DISPLAY_LIST_ORIGIN_UNKNOWN` | [VulkanDisplayListCensus.java:171](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanDisplayListCensus.java#L171>) |
| `FACET_DISPLAY_LIST_REPLAY` | [VulkanDisplayListCensus.java:503](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanDisplayListCensus.java#L503>) |
| `FACET_DISPLAY_LIST_TEXTURE_UNKNOWN` | [VulkanDisplayListCensus.java:475](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanDisplayListCensus.java#L475>) |
| `FACET_DISPLAY_LIST_UNKNOWN` | [VulkanDisplayListCensus.java:421](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanDisplayListCensus.java#L421>) |
| `FACET_DRAWS` | [DrawCounters.java:103](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/DrawCounters.java#L103>) |
| `FACET_DRAW_BENCH` | [Lane2ImmediateRecorder.java:17647](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L17647>) |
| `FACET_DRAW_KEY_CENSUS` | [FrameStatsReport.java:179](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameStatsReport.java#L179>) |
| `FACET_DRAW_SITE` | [Lane2ImmediateRecorder.java:20131](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L20131>) |
| `FACET_DRAW_STATE` | [Lane2ImmediateRecorder.java:20405](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L20405>) |
| `FACET_DRIVER_INFO` | [VulkanContext.java:4884](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L4884>) |
| `FACET_DUMP_WRITE` | [VulkanSwapchain.java:728](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L728>) |
| `FACET_DYNAMIC_LIGHT_ITEM_SPAWNED` | [ValidationClient.java:4050](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L4050>) |
| `FACET_EFFECT_PAIR_SPAWNED` | [ValidationClient.java:3973](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L3973>) |
| `FACET_EMPTY_UPLOAD` | [WorldVertexBufferUploaderMixin.java:174](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/WorldVertexBufferUploaderMixin.java#L174>) |
| `FACET_ENTITIES_SPAWNED` | [ValidationClient.java:3907](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L3907>) |
| `FACET_ENTITIES_SPAWNED_AFTER_TRANSFER` | [ValidationClient.java:4938](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L4938>) |
| `FACET_ENTITIES_SPAWN_DEFERRED` | [ValidationClient.java:4948](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L4948>), [ValidationClient.java:5634](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L5634>) |
| `FACET_ENTITY_CACHE_MISMATCH` | [EntityGatherCensus.java:93](<../forge122/src/main/java/org/soutalab/facet/impl/render/entity/EntityGatherCensus.java#L93>) |
| `FACET_ENTITY_GATHER` | [EntityGatherCensus.java:99](<../forge122/src/main/java/org/soutalab/facet/impl/render/entity/EntityGatherCensus.java#L99>) |
| `FACET_ENTITY_INDEX_MISMATCH` | [EntityGatherCensus.java:62](<../forge122/src/main/java/org/soutalab/facet/impl/render/entity/EntityGatherCensus.java#L62>) |
| `FACET_ENTITY_REFUSED` | [Lane2ImmediateRecorder.java:9943](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L9943>) |
| `FACET_ENTITY_REFUSED_SITE` | [Lane2ImmediateRecorder.java:9951](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L9951>) |
| `FACET_EXTERNAL_DEPTH_IMAGE` | [VulkanTextureRegistry.java:829](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L829>) |
| `FACET_EXTERNAL_IMAGE` | [VulkanTextureRegistry.java:715](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L715>), [VulkanTextureRegistry.java:900](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L900>) |
| `FACET_EXT_ANSWER` | [FacetGllessHint.java:241](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java#L241>), [FacetGllessHint.java:1084](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java#L1084>) |
| `FACET_F3_EVENT` | [FacetF3Overlay.java:135](<../forge122/src/main/java/org/soutalab/facet/forge/ui/FacetF3Overlay.java#L135>) |
| `FACET_F3_SECTION` | [FacetF3Overlay.java:167](<../forge122/src/main/java/org/soutalab/facet/forge/ui/FacetF3Overlay.java#L167>) |
| `FACET_F3_SECTION_REBUILD` | [FacetF3Overlay.java:123](<../forge122/src/main/java/org/soutalab/facet/forge/ui/FacetF3Overlay.java#L123>) |
| `FACET_FBO_BIND` | [FramebufferMixin.java:157](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/FramebufferMixin.java#L157>) |
| `FACET_FBO_CENSUS` | [Lane2OffscreenFboRouter.java:489](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2OffscreenFboRouter.java#L489>) |
| `FACET_FBO_DEPTH_PUBLISHED` | [Lane2OffscreenFboRouter.java:763](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2OffscreenFboRouter.java#L763>) |
| `FACET_FBO_PUBLISH_REFUSED` | [Lane2OffscreenFboRouter.java:470](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2OffscreenFboRouter.java#L470>), [Lane2OffscreenFboRouter.java:541](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2OffscreenFboRouter.java#L541>), [Lane2OffscreenFboRouter.java:551](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2OffscreenFboRouter.java#L551>), [Lane2OffscreenFboRouter.java:572](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2OffscreenFboRouter.java#L572>), [Lane2OffscreenFboRouter.java:597](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2OffscreenFboRouter.java#L597>), [Lane2OffscreenFboRouter.java:709](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2OffscreenFboRouter.java#L709>), [Lane2OffscreenFboRouter.java:730](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2OffscreenFboRouter.java#L730>), [Lane2OffscreenFboRouter.java:749](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2OffscreenFboRouter.java#L749>), [Lane2OffscreenFboRouter.java:788](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2OffscreenFboRouter.java#L788>), [Lane2OffscreenFboRouter.java:820](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2OffscreenFboRouter.java#L820>) |
| `FACET_FBO_TARGET_ENSURED` | [Lane2OffscreenFboRouter.java:514](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2OffscreenFboRouter.java#L514>) |
| `FACET_FBO_TEXTURE_PUBLISHED` | [Lane2OffscreenFboRouter.java:608](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2OffscreenFboRouter.java#L608>), [Lane2OffscreenFboRouter.java:832](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2OffscreenFboRouter.java#L832>) |
| `FACET_FENCE_TIMEOUT` | [FrameCoordinator.java:2874](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameCoordinator.java#L2874>), [FrameCoordinator.java:2910](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameCoordinator.java#L2910>), [FrameCoordinator.java:2973](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameCoordinator.java#L2973>), [FrameCoordinator.java:3005](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameCoordinator.java#L3005>) |
| `FACET_FIXTURE_FRAME` | [ValidationClient.java:7252](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L7252>), [ValidationClient.java:7266](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L7266>) |
| `FACET_FIXTURE_TICK` | [ValidationClient.java:4596](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L4596>) |
| `FACET_FLICKER` | [VulkanSwapchain.java:2413](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L2413>) |
| `FACET_FLICKER_ARMED` | [VulkanSwapchain.java:2373](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L2373>) |
| `FACET_FLUSH_REASONS` | [Lane2ImmediateRecorder.java:11228](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L11228>) |
| `FACET_FLUSH_SITES` | [Lane2ImmediateRecorder.java:15344](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L15344>) |
| `FACET_FLUSH_SOURCES` | [Lane2ImmediateRecorder.java:15356](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L15356>) |
| `FACET_FMT5_POS` | [Lane2ImmediateRecorder.java:8630](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L8630>) |
| `FACET_FMT5_SITE` | [Lane2ImmediateRecorder.java:8664](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L8664>) |
| `FACET_FMT5_VERTEX` | [Lane2ImmediateRecorder.java:8653](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L8653>) |
| `FACET_FN_CENSUS` | [DirectGlCaptureEntry.java:303](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java#L303>) |
| `FACET_FOG_CAPTURE` | [Lane2ImmediateRecorder.java:5189](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L5189>) |
| `FACET_FOG_FEED` | [ImmediateFogState.java:222](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ImmediateFogState.java#L222>) |
| `FACET_FOG_STATE` | [ImmediateFogState.java:362](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ImmediateFogState.java#L362>) |
| `FACET_FONTAPPEND` | [FontBatch.java:548](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FontBatch.java#L548>) |
| `FACET_FONT_FLUSH_REENTRY` | [FontBatch.java:864](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FontBatch.java#L864>) |
| `FACET_FONT_GLYPH` | [FacetFontGlyphCapture.java:1370](<../forge122/src/main/java/org/soutalab/facet/impl/font/FacetFontGlyphCapture.java#L1370>), [FacetFontGlyphCapture.java:1500](<../forge122/src/main/java/org/soutalab/facet/impl/font/FacetFontGlyphCapture.java#L1500>) |
| `FACET_FONT_GLYPH_CENSUS` | [Lane2FontBridge.java:216](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2FontBridge.java#L216>), [Lane2FontBridge.java:218](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2FontBridge.java#L218>) |
| `FACET_FONT_GLYPH_MATRIX` | [FacetFontGlyphCapture.java:1343](<../forge122/src/main/java/org/soutalab/facet/impl/font/FacetFontGlyphCapture.java#L1343>) |
| `FACET_FONT_GLYPH_REFUSED` | [FacetFontGlyphCapture.java:942](<../forge122/src/main/java/org/soutalab/facet/impl/font/FacetFontGlyphCapture.java#L942>), [FacetFontGlyphCapture.java:1482](<../forge122/src/main/java/org/soutalab/facet/impl/font/FacetFontGlyphCapture.java#L1482>) |
| `FACET_FONT_GLYPH_SUMMARY` | [FacetFontGlyphCapture.java:1582](<../forge122/src/main/java/org/soutalab/facet/impl/font/FacetFontGlyphCapture.java#L1582>) |
| `FACET_FONT_RETAINED_DROPPED` | [FontBatch.java:990](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FontBatch.java#L990>), [FontBatch.java:1030](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FontBatch.java#L1030>) |
| `FACET_FONT_RUN_CENSUS` | [Lane2FontBridge.java:188](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2FontBridge.java#L188>) |
| `FACET_FONT_RUN_REFUSED` | [Lane2FontBridge.java:105](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2FontBridge.java#L105>) |
| `FACET_FONT_STATE` | [FacetFontGlyphCapture.java:469](<../forge122/src/main/java/org/soutalab/facet/impl/font/FacetFontGlyphCapture.java#L469>), [FacetFontGlyphCapture.java:473](<../forge122/src/main/java/org/soutalab/facet/impl/font/FacetFontGlyphCapture.java#L473>) |
| `FACET_FONT_WITNESS_CENSUS` | [Lane2FontBridge.java:200](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2FontBridge.java#L200>) |
| `FACET_FORMAT_SITE` | [WorldVertexBufferUploaderMixin.java:920](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/WorldVertexBufferUploaderMixin.java#L920>) |
| `FACET_FRAMEBUFFER_HINT_FAILED` | [Lane2ImmediateRecorder.java:1087](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L1087>) |
| `FACET_FRAME_AT_WINDOW` | [Lane2ImmediateRecorder.java:12449](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L12449>) |
| `FACET_FRAME_BASE` | [Lane2ImmediateRecorder.java:7779](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L7779>) |
| `FACET_FRAME_BUDGET` | [FrameBudgetTimings.java:682](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameBudgetTimings.java#L682>) |
| `FACET_FRAME_BUDGET_SUMMARY` | [FrameBudgetTimings.java:735](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameBudgetTimings.java#L735>), [FrameBudgetTimings.java:739](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameBudgetTimings.java#L739>) |
| `FACET_FRAME_CENSUS` | [FacetFrameRelease.java:150](<../forge122/src/main/java/org/soutalab/facet/impl/FacetFrameRelease.java#L150>) |
| `FACET_FRAME_FORMAT_MOVED` | [VulkanContext.java:1369](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L1369>) |
| `FACET_FRAME_PASS_SPLIT` | [FramePassTimings.java:1137](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FramePassTimings.java#L1137>) |
| `FACET_FRAME_QUEUED` | [FrameCoordinator.java:1406](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameCoordinator.java#L1406>) |
| `FACET_FRAME_RELEASE` | [FacetFrameRelease.java:176](<../forge122/src/main/java/org/soutalab/facet/impl/FacetFrameRelease.java#L176>) |
| `FACET_FRAME_STATS` | [FrameStatsReport.java:215](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameStatsReport.java#L215>) |
| `FACET_FRAME_TAIL` | [GameLoopTiming.java:154](<../forge122/src/main/java/org/soutalab/facet/impl/profile/GameLoopTiming.java#L154>) |
| `FACET_FRAME_TARGET_DEFERRED` | [CopyReadSide.java:1111](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/CopyReadSide.java#L1111>) |
| `FACET_FRAME_TICK_CONSTANTS` | [FramePassTimings.java:549](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FramePassTimings.java#L549>) |
| `FACET_FRAME_TICK_PASSES` | [FramePassTimings.java:632](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FramePassTimings.java#L632>) |
| `FACET_FRAME_TICK_PERCENTILES` | [FramePassTimings.java:539](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FramePassTimings.java#L539>) |
| `FACET_FRAME_TICK_SPLIT` | [GameLoopTiming.java:190](<../forge122/src/main/java/org/soutalab/facet/impl/profile/GameLoopTiming.java#L190>) |
| `FACET_FRAME_TICK_TAIL` | [FramePassTimings.java:600](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FramePassTimings.java#L600>) |
| `FACET_FREE_MEMORY_SLOW` | [VulkanContext.java:3631](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L3631>) |
| `FACET_FUNNEL_FIRST_RAISE` | [FacetLightCache.java:342](<../forge122/src/main/java/org/soutalab/facet/impl/FacetLightCache.java#L342>) |
| `FACET_FUNNEL_FIRST_SOURCE_HIT` | [FacetLightCache.java:333](<../forge122/src/main/java/org/soutalab/facet/impl/FacetLightCache.java#L333>) |
| `FACET_FUNNEL_FIRST_SOURCE_QUERY` | [FacetLightCache.java:324](<../forge122/src/main/java/org/soutalab/facet/impl/FacetLightCache.java#L324>) |
| `FACET_FUNNEL_NO_RAISE_YET` | [FacetLightCache.java:351](<../forge122/src/main/java/org/soutalab/facet/impl/FacetLightCache.java#L351>) |
| `FACET_FUNNEL_SUMMARY` | [FacetLightCache.java:218](<../forge122/src/main/java/org/soutalab/facet/impl/FacetLightCache.java#L218>), [FacetLightCache.java:296](<../forge122/src/main/java/org/soutalab/facet/impl/FacetLightCache.java#L296>) |
| `FACET_GAME_CLEAR` | [Lane2ImmediateRecorder.java:16074](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L16074>) |
| `FACET_GAME_CLEAR_ROUTE` | [Lane2ImmediateRecorder.java:16203](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L16203>) |
| `FACET_GATHER_FIRST` | [MinecraftDynamicLightService.java:177](<../forge122/src/main/java/org/soutalab/facet/forge/light/MinecraftDynamicLightService.java#L177>) |
| `FACET_GET_TEX_IMAGE` | [TextureCopyService.java:1414](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TextureCopyService.java#L1414>) |
| `FACET_GLDRAW_WINDOW_CENSUS` | [GlDrawWindowCensus.java:153](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/GlDrawWindowCensus.java#L153>) |
| `FACET_GLESS_INVALIDATE` | [Lane2TextureMirrorCoordinator.java:441](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2TextureMirrorCoordinator.java#L441>) |
| `FACET_GLPROBE_DRAW_UV` | [GlProbeDrawUvLog.java:69](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/backend/GlProbeDrawUvLog.java#L69>) |
| `FACET_GLPROBE_DRAW_UV_CAP` | [GlProbeDrawUvLog.java:64](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/backend/GlProbeDrawUvLog.java#L64>) |
| `FACET_GLPROBE_FFP_MATRIX` | [FfpMatrixDump.java:225](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/ffp/FfpMatrixDump.java#L225>) |
| `FACET_GLPROBE_FFP_MATRIX_CAP` | [FfpMatrixDump.java:197](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/ffp/FfpMatrixDump.java#L197>) |
| `FACET_GLPROBE_LIST_COMPILE` | [GlProbeDiscriminatorLog.java:90](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/backend/GlProbeDiscriminatorLog.java#L90>) |
| `FACET_GLPROBE_LIST_COMPILE_CAP` | [GlProbeDiscriminatorLog.java:85](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/backend/GlProbeDiscriminatorLog.java#L85>) |
| `FACET_GLPROBE_LIST_PLAYBACK` | [GlProbeDiscriminatorLog.java:119](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/backend/GlProbeDiscriminatorLog.java#L119>) |
| `FACET_GLPROBE_LIST_PLAYBACK_CAP` | [GlProbeDiscriminatorLog.java:107](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/backend/GlProbeDiscriminatorLog.java#L107>) |
| `FACET_GLSTUB` | [DirectGlCaptureEntry.java:402](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java#L402>), [DirectGlCaptureEntry.java:405](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java#L405>), [FacetGllessHint.java:3703](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java#L3703>), [FacetGllessHint.java:3707](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java#L3707>), [FacetGllessNativeTransformer.java:152](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessNativeTransformer.java#L152>), [FacetGllessSdlSwapTransformer.java:49](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessSdlSwapTransformer.java#L49>), [FacetGllessSplashTransformer.java:81](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessSplashTransformer.java#L81>), [FacetGllessSplashTransformer.java:115](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessSplashTransformer.java#L115>), [FacetGllessWindowGlTransformer.java:125](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessWindowGlTransformer.java#L125>), [FacetGllessWindowTransformer.java:81](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessWindowTransformer.java#L81>), [FacetLoadingPlugin.java:63](<../forge122/src/main/java/org/soutalab/facet/core/FacetLoadingPlugin.java#L63>), [FacetMixinPlugin.java:53](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/FacetMixinPlugin.java#L53>), [FacetMixinPlugin.java:55](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/FacetMixinPlugin.java#L55>), [MinecraftMixin.java:447](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/MinecraftMixin.java#L447>), [MinecraftMixin.java:453](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/MinecraftMixin.java#L453>) |
| `FACET_GLUPERSPECTIVE` | [Lane2GlStateForwarder.java:367](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2GlStateForwarder.java#L367>) |
| `FACET_GLUPERSPECTIVE_SKIP` | [Lane2GlStateForwarder.java:385](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2GlStateForwarder.java#L385>) |
| `FACET_GLYPH` | [FacetFontGlyphCapture.java:674](<../forge122/src/main/java/org/soutalab/facet/impl/font/FacetFontGlyphCapture.java#L674>), [FacetFontGlyphCapture.java:762](<../forge122/src/main/java/org/soutalab/facet/impl/font/FacetFontGlyphCapture.java#L762>) |
| `FACET_GLYPHEND` | [FacetFontGlyphCapture.java:1163](<../forge122/src/main/java/org/soutalab/facet/impl/font/FacetFontGlyphCapture.java#L1163>) |
| `FACET_GL_CALLERS` | [FacetGllessHint.java:1633](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java#L1633>) |
| `FACET_GL_CONTEXT_TERMS` | [FacetGllessContextTermsTransformer.java:88](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessContextTermsTransformer.java#L88>), [FacetGllessHint.java:3666](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java#L3666>), [FacetGllessHint.java:3673](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java#L3673>), [FacetGllessHint.java:3679](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java#L3679>) |
| `FACET_GL_DISPATCH_FAILURE` | [DirectGlCaptureEntry.java:602](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java#L602>) |
| `FACET_GL_SURFACE` | [FacetGllessNativeTransformer.java:844](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessNativeTransformer.java#L844>) |
| `FACET_GL_SURFACE_DRAWING` | [FacetGllessNativeTransformer.java:874](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessNativeTransformer.java#L874>) |
| `FACET_GL_SURFACE_NOOP` | [FacetGllessNativeTransformer.java:913](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessNativeTransformer.java#L913>) |
| `FACET_GPU_VERTEX` | [FrameCoordinator.java:3359](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameCoordinator.java#L3359>) |
| `FACET_GREGTECH_STAGE` | [ValidationClient.java:15424](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L15424>) |
| `FACET_GROUPS` | [Lane2TextureMirrorCoordinator.java:938](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2TextureMirrorCoordinator.java#L938>) |
| `FACET_GROUP_BOUNDS` | [BackendDiagnostics.java:1765](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendDiagnostics.java#L1765>) |
| `FACET_GROUP_CLOSE` | [Lane2ImmediateRecorder.java:15025](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L15025>) |
| `FACET_GROUP_COMPOSITION` | [FrameStatsReport.java:174](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameStatsReport.java#L174>), [Lane2ImmediateRecorder.java:20196](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L20196>) |
| `FACET_GROUP_DECAY` | [GroupDecayCensus.java:84](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/GroupDecayCensus.java#L84>) |
| `FACET_GROUP_DETAIL` | [BackendDiagnostics.java:1260](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendDiagnostics.java#L1260>) |
| `FACET_GROUP_SCISSOR` | [Lane2GlStateForwarder.java:1138](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2GlStateForwarder.java#L1138>) |
| `FACET_GROUP_VIEWPORT` | [Lane2GlStateForwarder.java:1163](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2GlStateForwarder.java#L1163>) |
| `FACET_GUI_CLICK_FAILED` | [ValidationClient.java:10491](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L10491>) |
| `FACET_GUI_DRAW_CENSUS` | [GuiDrawCensus.java:168](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/GuiDrawCensus.java#L168>), [GuiDrawCensus.java:192](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/GuiDrawCensus.java#L192>), [GuiDrawCensus.java:211](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/GuiDrawCensus.java#L211>) |
| `FACET_GUI_DRAW_CENSUS_FRAME` | [GuiDrawCensus.java:300](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/GuiDrawCensus.java#L300>) |
| `FACET_GVC_A4_PROBE` | [GvcA4Probe.java:38](<../validation/client/src/main/java/org/soutalab/facet/validation/GvcA4Probe.java#L38>), [GvcA4Probe.java:41](<../validation/client/src/main/java/org/soutalab/facet/validation/GvcA4Probe.java#L41>) |
| `FACET_HINT_DISPLAY_LISTS` | [FacetGllessHint.java:1628](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java#L1628>) |
| `FACET_HINT_MATRIXMODE` | [FacetGllessHint.java:2351](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java#L2351>) |
| `FACET_HINT_MULTMATRIX` | [FacetGllessHint.java:2379](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java#L2379>) |
| `FACET_HUD_CENSUS` | [HudCensus.java:237](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/HudCensus.java#L237>), [HudCensus.java:240](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/HudCensus.java#L240>) |
| `FACET_HUD_GROUP` | [Lane2ImmediateRecorder.java:6867](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L6867>) |
| `FACET_HUD_P0` | [Lane2ImmediateRecorder.java:6933](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L6933>) |
| `FACET_HUD_P0_SUMMARY` | [Lane2ImmediateRecorder.java:6957](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L6957>) |
| `FACET_HURT_SPAWNED` | [ValidationClient.java:4079](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L4079>) |
| `FACET_ICONIFY` | [ValidationClient.java:5156](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L5156>) |
| `FACET_IDLE_CAP` | [FacetFramePacing.java:134](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FacetFramePacing.java#L134>) |
| `FACET_IMAGE_RELEASED` | [VulkanGlTexture.java:3291](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L3291>) |
| `FACET_IMGUNIT_ANSWER` | [DirectGlCaptureEntry.java:1445](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java#L1445>), [FacetGllessHint.java:1091](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java#L1091>) |
| `FACET_IMMEDIATE_DESCRIPTORS` | [VulkanImmediateItemRecordsPipeline.java:639](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanImmediateItemRecordsPipeline.java#L639>), [VulkanImmediateTextureRecordsPipeline.java:1209](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanImmediateTextureRecordsPipeline.java#L1209>) |
| `FACET_IMMEDIATE_ENQ` | [Lane2ImmediateRecorder.java:14913](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L14913>) |
| `FACET_IMMEDIATE_FOG` | [ImmediateFogState.java:349](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ImmediateFogState.java#L349>) |
| `FACET_INCOMPLETE_TEXTURE_BLACK` | [Lane2ImmediateRecorder.java:8900](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L8900>) |
| `FACET_INDIRECT_READBACK` | [Lane1TerrainFrontend.java:952](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/Lane1TerrainFrontend.java#L952>) |
| `FACET_INDIRECT_READBACK_SUMMARY` | [Lane1TerrainFrontend.java:916](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/Lane1TerrainFrontend.java#L916>) |
| `FACET_INVALIDATE_ORIGIN` | [Lane2TextureMirrorCoordinator.java:326](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2TextureMirrorCoordinator.java#L326>) |
| `FACET_ITEM_GROUP` | [Lane2ImmediateRecorder.java:19555](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L19555>) |
| `FACET_ITEM_MESH` | [RenderItemMixin.java:238](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/RenderItemMixin.java#L238>) |
| `FACET_ITEM_MESH_EMPTY` | [RenderItemMixin.java:336](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/RenderItemMixin.java#L336>) |
| `FACET_K6` | [WorldVertexBufferUploaderMixin.java:467](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/WorldVertexBufferUploaderMixin.java#L467>) |
| `FACET_LANE1_ATLAS_SAMPLER` | [Lane1TerrainFrontend.java:2225](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/Lane1TerrainFrontend.java#L2225>) |
| `FACET_LANE1_SETUP_STATS` | [FacetTerrainDriver.java:749](<../forge122/src/main/java/org/soutalab/facet/forge/terrain/FacetTerrainDriver.java#L749>) |
| `FACET_LANE1_SINK` | [Lane1SinkTrace.java:290](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/Lane1SinkTrace.java#L290>) |
| `FACET_LARGE_MIRROR_REMOVED` | [VulkanTextureRegistry.java:3054](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L3054>) |
| `FACET_LARGE_WINDOWS` | [BackendDiagnostics.java:1294](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendDiagnostics.java#L1294>) |
| `FACET_LAYOUT_TRACE` | [VulkanGlTexture.java:4859](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L4859>), [VulkanGlTexture.java:4862](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L4862>), [VulkanGlTexture.java:4864](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L4864>) |
| `FACET_LIFECYCLE` | [VulkanTextureRegistry.java:1328](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L1328>), [VulkanTextureRegistry.java:2553](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L2553>) |
| `FACET_LIGHTCOORD` | [Lane2ImmediateRecorder.java:8633](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L8633>) |
| `FACET_LIGHTMAP` | [Lane2TextureMirrorCoordinator.java:539](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2TextureMirrorCoordinator.java#L539>) |
| `FACET_LIGHTMAP_EXTENT` | [Lane2TextureMirrorCoordinator.java:529](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2TextureMirrorCoordinator.java#L529>) |
| `FACET_LIGHTMAP_FAILURE` | [Lane2TextureMirrorCoordinator.java:618](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2TextureMirrorCoordinator.java#L618>) |
| `FACET_LIGHTMAP_FALLBACK` | [Lane2TextureMirrorCoordinator.java:675](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2TextureMirrorCoordinator.java#L675>) |
| `FACET_LIGHTMAP_STAGE` | [Lane2TextureMirrorCoordinator.java:646](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2TextureMirrorCoordinator.java#L646>) |
| `FACET_LINE_NARROWED` | [Lane2ImmediateRecorder.java:8574](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L8574>) |
| `FACET_LINE_STREAM` | [LineStreamDump.java:61](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/LineStreamDump.java#L61>) |
| `FACET_LIT_FOG_SKIPPED` | [Lane2ImmediateRecorder.java:5322](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L5322>) |
| `FACET_LOADING_PROGRESS_CAPTURE` | [LoadingScreenRendererMixin.java:61](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/LoadingScreenRendererMixin.java#L61>), [ValidationClient.java:9602](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L9602>) |
| `FACET_LOADING_SCREEN` | [NativeLoadingScreen.java:226](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/NativeLoadingScreen.java#L226>), [FacetLoadingProgress.java:116](<../forge122/src/main/java/org/soutalab/facet/core/FacetLoadingProgress.java#L116>), [FacetLoadingProgress.java:126](<../forge122/src/main/java/org/soutalab/facet/core/FacetLoadingProgress.java#L126>), [FacetLoadingProgress.java:147](<../forge122/src/main/java/org/soutalab/facet/core/FacetLoadingProgress.java#L147>) |
| `FACET_LOG_LIMIT` | [FacetLogLimiter.java:194](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FacetLogLimiter.java#L194>) |
| `FACET_LOOP_SPAN` | [FrameBudgetTimings.java:493](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameBudgetTimings.java#L493>) |
| `FACET_LOOP_SPAN_SUMMARY` | [FrameBudgetTimings.java:726](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameBudgetTimings.java#L726>) |
| `FACET_LOS_WALL` | [ValidationClient.java:3998](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L3998>), [ValidationClient.java:4018](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L4018>) |
| `FACET_LT_CACHE` | [LittleTilesTerrainAdapter.java:234](<../forge122/src/main/java/org/soutalab/facet/impl/compat/littletiles/LittleTilesTerrainAdapter.java#L234>), [LittleTilesTerrainAdapter.java:289](<../forge122/src/main/java/org/soutalab/facet/impl/compat/littletiles/LittleTilesTerrainAdapter.java#L289>) |
| `FACET_LT_DISABLED` | [LittleTilesTerrainAdapter.java:138](<../forge122/src/main/java/org/soutalab/facet/impl/compat/littletiles/LittleTilesTerrainAdapter.java#L138>), [LittleTilesTerrainAdapter.java:410](<../forge122/src/main/java/org/soutalab/facet/impl/compat/littletiles/LittleTilesTerrainAdapter.java#L410>) |
| `FACET_LT_QUAD` | [LittleTilesTerrainAdapter.java:429](<../forge122/src/main/java/org/soutalab/facet/impl/compat/littletiles/LittleTilesTerrainAdapter.java#L429>) |
| `FACET_LT_TRIGGER` | [LittleTilesTerrainAdapter.java:169](<../forge122/src/main/java/org/soutalab/facet/impl/compat/littletiles/LittleTilesTerrainAdapter.java#L169>) |
| `FACET_MACHINE_GUI` | [ValidationClient.java:10324](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L10324>), [ValidationClient.java:10334](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L10334>), [ValidationClient.java:10340](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L10340>) |
| `FACET_MAP_RANGE_REFUSED` | [BufferStorageRecord.java:182](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BufferStorageRecord.java#L182>) |
| `FACET_MARK_CALLER` | [RenderGlobalMixin.java:305](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/terrain/RenderGlobalMixin.java#L305>) |
| `FACET_MARK_TRACE` | [RenderGlobalMixin.java:323](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/terrain/RenderGlobalMixin.java#L323>) |
| `FACET_MATRIX_DUMP` | [Lane2ImmediateRecorder.java:14897](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L14897>) |
| `FACET_MATRIX_NATIVE` | [FacetGllessHint.java:1345](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java#L1345>) |
| `FACET_MATRIX_TRACE` | [Lane2GlStateForwarder.java:467](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2GlStateForwarder.java#L467>) |
| `FACET_MEMORY_PROFILE` | [VulkanContext.java:5376](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L5376>) |
| `FACET_MENU_GROUP` | [Lane2ImmediateRecorder.java:19563](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L19563>) |
| `FACET_MENU_REGION_GATE` | [ValidationClient.java:13027](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L13027>) |
| `FACET_MERGE_CENSUS` | [Lane2ImmediateRecorder.java:20216](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L20216>) |
| `FACET_MIRROR` | [VulkanGlTexture.java:1893](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L1893>) |
| `FACET_MIRROR_COVERAGE` | [VulkanGlTexture.java:2229](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L2229>) |
| `FACET_MIRROR_COVERAGE_PROGRESS` | [VulkanGlTexture.java:2401](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L2401>) |
| `FACET_MIRROR_DEFERRED` | [VulkanTextureRegistry.java:219](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L219>) |
| `FACET_MIRROR_DRAW` | [Lane2ImmediateRecorder.java:19573](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L19573>) |
| `FACET_MIRROR_DUMP` | [VulkanGlTexture.java:3858](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L3858>) |
| `FACET_MIRROR_LEVEL` | [VulkanGlTexture.java:3872](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L3872>) |
| `FACET_MIRROR_MATERIALIZED` | [VulkanTextureRegistry.java:1177](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L1177>) |
| `FACET_MIRROR_PATCH` | [VulkanTextureRegistry.java:2076](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L2076>) |
| `FACET_MIRROR_PATCH_BEYOND_MIRROR` | [VulkanGlTexture.java:2345](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L2345>) |
| `FACET_MIRROR_PATCH_REFUSED` | [VulkanGlTexture.java:2484](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L2484>) |
| `FACET_MIRROR_RECREATE` | [VulkanGlTexture.java:3416](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L3416>) |
| `FACET_MIRROR_SOURCE` | [VulkanTextureRegistry.java:2318](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L2318>) |
| `FACET_MIRROR_SOURCE_CAP` | [VulkanTextureRegistry.java:2306](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L2306>) |
| `FACET_MIRROR_UPLOAD` | [VulkanGlTexture.java:1797](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L1797>) |
| `FACET_MODELVIEW_EXACT` | [BackendDiagnostics.java:1553](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendDiagnostics.java#L1553>) |
| `FACET_MODEL_BOUNDS` | [ModelReplay.java:484](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ModelReplay.java#L484>) |
| `FACET_MODEL_BUILD` | [ModelGeometryCache.java:439](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ModelGeometryCache.java#L439>) |
| `FACET_MODEL_ENQ` | [ModelReplay.java:471](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ModelReplay.java#L471>) |
| `FACET_MODEL_ENTRY` | [ModelReplay.java:85](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ModelReplay.java#L85>) |
| `FACET_MODEL_FOG_TEST` | [ValidationClient.java:7231](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L7231>) |
| `FACET_MODEL_GROUPS` | [FacetModelBatchGroups.java:94](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FacetModelBatchGroups.java#L94>) |
| `FACET_MODEL_INSTANCES` | [ModelReplay.java:623](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ModelReplay.java#L623>), [ModelReplay.java:659](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ModelReplay.java#L659>) |
| `FACET_MODEL_LAYER` | [ModelReplay.java:283](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ModelReplay.java#L283>) |
| `FACET_MODEL_LIFECYCLE` | [ModelListLifecycleProbe.java:294](<../validation/client/src/main/java/org/soutalab/facet/validation/ModelListLifecycleProbe.java#L294>) |
| `FACET_MODEL_LIFECYCLE_SEQUENCE` | [ModelListLifecycleProbe.java:123](<../validation/client/src/main/java/org/soutalab/facet/validation/ModelListLifecycleProbe.java#L123>) |
| `FACET_MODEL_LIGHT` | [ModelReplay.java:695](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ModelReplay.java#L695>) |
| `FACET_MODEL_LIST_CLOSE` | [VulkanModelQuadCapture.java:370](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanModelQuadCapture.java#L370>) |
| `FACET_MODEL_LIST_OPEN` | [VulkanModelQuadCapture.java:348](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanModelQuadCapture.java#L348>) |
| `FACET_MODEL_MATRIX` | [ModelReplay.java:305](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ModelReplay.java#L305>) |
| `FACET_MODEL_MESH` | [VulkanDynamicMesh.java:1397](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanDynamicMesh.java#L1397>) |
| `FACET_MODEL_MESH_DISPLACED` | [VulkanDynamicMesh.java:1357](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanDynamicMesh.java#L1357>) |
| `FACET_MODEL_MISSING` | [ModelGeometryCache.java:360](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ModelGeometryCache.java#L360>), [ModelReplay.java:172](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ModelReplay.java#L172>) |
| `FACET_MODEL_OFFTARGET` | [ModelReplay.java:109](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ModelReplay.java#L109>) |
| `FACET_MODEL_OFFTARGET_BATCHES` | [ModelReplay.java:116](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ModelReplay.java#L116>) |
| `FACET_MODEL_OFFTARGET_FLUSH` | [ModelReplay.java:567](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ModelReplay.java#L567>) |
| `FACET_MODEL_PHASE` | [PatchGroups.java:233](<../facet-vulkan/src/main/java/org/soutalab/facet/patch/PatchGroups.java#L233>), [ModelPhaseTrace.java:169](<../forge122/src/main/java/org/soutalab/facet/impl/model/ModelPhaseTrace.java#L169>), [ModelPhaseTrace.java:171](<../forge122/src/main/java/org/soutalab/facet/impl/model/ModelPhaseTrace.java#L171>), [ModelPhaseTrace.java:173](<../forge122/src/main/java/org/soutalab/facet/impl/model/ModelPhaseTrace.java#L173>), [ModelPhaseTrace.java:175](<../forge122/src/main/java/org/soutalab/facet/impl/model/ModelPhaseTrace.java#L175>), [ModelPhaseTrace.java:177](<../forge122/src/main/java/org/soutalab/facet/impl/model/ModelPhaseTrace.java#L177>), [ModelPhaseTrace.java:179](<../forge122/src/main/java/org/soutalab/facet/impl/model/ModelPhaseTrace.java#L179>), [ModelPhaseTrace.java:181](<../forge122/src/main/java/org/soutalab/facet/impl/model/ModelPhaseTrace.java#L181>), [ModelPhaseTrace.java:183](<../forge122/src/main/java/org/soutalab/facet/impl/model/ModelPhaseTrace.java#L183>), [ModelPhaseTrace.java:185](<../forge122/src/main/java/org/soutalab/facet/impl/model/ModelPhaseTrace.java#L185>), [ModelPhaseTrace.java:187](<../forge122/src/main/java/org/soutalab/facet/impl/model/ModelPhaseTrace.java#L187>) |
| `FACET_MODEL_QUAD` | [VulkanModelQuadCapture.java:303](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanModelQuadCapture.java#L303>) |
| `FACET_MODEL_QUAD_REFUSALS` | [VulkanModelQuadCapture.java:485](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanModelQuadCapture.java#L485>) |
| `FACET_MODEL_QUAD_REFUSED` | [VulkanModelQuadCapture.java:478](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanModelQuadCapture.java#L478>) |
| `FACET_MODEL_QUAD_SOURCE` | [VulkanModelQuadCapture.java:498](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanModelQuadCapture.java#L498>) |
| `FACET_MODEL_RECORDED_REPLAY` | [ModelReplay.java:160](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ModelReplay.java#L160>) |
| `FACET_MODEL_RECORDS` | [VulkanModelInstances.java:402](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanModelInstances.java#L402>) |
| `FACET_MODEL_RECORDS_GROW` | [VulkanModelInstances.java:362](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanModelInstances.java#L362>) |
| `FACET_MODEL_RECORDS_GROW_FAILED` | [VulkanModelInstances.java:374](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanModelInstances.java#L374>) |
| `FACET_MODEL_STATE` | [ModelReplay.java:295](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ModelReplay.java#L295>) |
| `FACET_MOD_SHADERC_TIMEOUT` | [ModShaderCompiler.java:161](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/shader/ModShaderCompiler.java#L161>) |
| `FACET_MOUSEOVER` | [ValidationClient.java:15113](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L15113>) |
| `FACET_MULT_MATRIX` | [DirectGlCaptureEntry.java:2609](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java#L2609>) |
| `FACET_NATIVE_DEVICE` | [VulkanContext.java:4255](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L4255>) |
| `FACET_NATIVE_DRAW_REFUSED` | [FacetNativeDraw.java:102](<../forge122/src/main/java/org/soutalab/facet/core/FacetNativeDraw.java#L102>) |
| `FACET_NATIVE_PASS` | [NativePassRegistry.java:302](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/NativePassRegistry.java#L302>) |
| `FACET_NULLFORMAT` | [WorldVertexBufferUploaderMixin.java:368](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/WorldVertexBufferUploaderMixin.java#L368>), [WorldVertexBufferUploaderMixin.java:381](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/WorldVertexBufferUploaderMixin.java#L381>) |
| `FACET_NULL_RENDERER` | [NullRenderer.java:65](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/NullRenderer.java#L65>), [NullRenderer.java:74](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/NullRenderer.java#L74>) |
| `FACET_OCCLUDES_CENSUS` | [ForgeBlockFaceData.java:375](<../forge122/src/main/java/org/soutalab/facet/forge/terrain/ForgeBlockFaceData.java#L375>) |
| `FACET_OOD` | [Lane2ImmediateRecorder.java:7536](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L7536>) |
| `FACET_OPAQUE_COPY_PROBE` | [RawFboIdentityProbe.java:347](<../validation/client/src/main/java/org/soutalab/facet/validation/RawFboIdentityProbe.java#L347>) |
| `FACET_OPENGLYPH` | [FacetFontGlyphCapture.java:454](<../forge122/src/main/java/org/soutalab/facet/impl/font/FacetFontGlyphCapture.java#L454>) |
| `FACET_ORTHO` | [Lane2GlStateForwarder.java:201](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2GlStateForwarder.java#L201>) |
| `FACET_OTHER_SPLIT` | [FrameBudgetTimings.java:634](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameBudgetTimings.java#L634>), [FrameBudgetTimings.java:649](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameBudgetTimings.java#L649>) |
| `FACET_OWNED_BUFFER` | [ClientArrayBufferOwnershipMixin.java:68](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/ClientArrayBufferOwnershipMixin.java#L68>), [ClientArrayBufferOwnershipMixin.java:80](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/ClientArrayBufferOwnershipMixin.java#L80>), [ClientArrayBufferOwnershipMixin.java:89](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/ClientArrayBufferOwnershipMixin.java#L89>) |
| `FACET_PACK_FRAME` | [PackFrameCorrespondence.java:104](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackFrameCorrespondence.java#L104>) |
| `FACET_PACK_PIPELINE_ENTRY` | [PackPipelineFactory.java:520](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackPipelineFactory.java#L520>), [PackPipelineFactory.java:565](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackPipelineFactory.java#L565>) |
| `FACET_PACK_PIPELINE_RETURN` | [PackPipelineFactory.java:496](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackPipelineFactory.java#L496>), [PackPipelineFactory.java:575](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackPipelineFactory.java#L575>) |
| `FACET_PACK_STATE` | [ShaderPackRuntime.java:97](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/ShaderPackRuntime.java#L97>) |
| `FACET_PACK_UNSUPPLIED_UNIFORMS` | [FacetPackCompiler.java:522](<../facet-vulkan/src/main/java/org/soutalab/facet/shader/compiler/FacetPackCompiler.java#L522>) |
| `FACET_PAIR_CLEAR_REFUSED` | [Lane2ImmediateRecorder.java:16567](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L16567>) |
| `FACET_PAIR_PROBE_CLEAR` | [Lane2ImmediateRecorder.java:14597](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L14597>) |
| `FACET_PAIR_SKIP` | [PresentSwapchain.java:1662](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PresentSwapchain.java#L1662>) |
| `FACET_PAIR_WINDOW_PRESERVE_DEPTH` | [Lane2ImmediateRecorder.java:14343](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L14343>) |
| `FACET_PASS_GPU` | [GpuPassTimingReport.java:84](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/GpuPassTimingReport.java#L84>) |
| `FACET_PASS_GPU_MARKS` | [GpuPassTimingReport.java:87](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/GpuPassTimingReport.java#L87>) |
| `FACET_PATCH_ESSENTIAL` | [PatchErrorRecorder.java:98](<../facet-vulkan/src/main/java/org/soutalab/facet/patch/PatchErrorRecorder.java#L98>) |
| `FACET_PATCH_IGNORED` | [PatchLedger.java:178](<../facet-vulkan/src/main/java/org/soutalab/facet/patch/PatchLedger.java#L178>), [PatchLedger.java:182](<../facet-vulkan/src/main/java/org/soutalab/facet/patch/PatchLedger.java#L182>), [PatchLedger.java:185](<../facet-vulkan/src/main/java/org/soutalab/facet/patch/PatchLedger.java#L185>), [PatchLedger.java:202](<../facet-vulkan/src/main/java/org/soutalab/facet/patch/PatchLedger.java#L202>), [PatchLedger.java:208](<../facet-vulkan/src/main/java/org/soutalab/facet/patch/PatchLedger.java#L208>) |
| `FACET_PATCH_QUARANTINED` | [PatchErrorRecorder.java:110](<../facet-vulkan/src/main/java/org/soutalab/facet/patch/PatchErrorRecorder.java#L110>) |
| `FACET_PATCH_RECORD_FAILED` | [PatchErrorRecorder.java:114](<../facet-vulkan/src/main/java/org/soutalab/facet/patch/PatchErrorRecorder.java#L114>) |
| `FACET_PATCH_REGISTERED` | [FacetMixinPlugin.java:211](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/FacetMixinPlugin.java#L211>) |
| `FACET_PATCH_REJECTED` | [VulkanTextureRegistry.java:2099](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L2099>) |
| `FACET_PATCH_SKIPPED` | [PatchLedger.java:270](<../facet-vulkan/src/main/java/org/soutalab/facet/patch/PatchLedger.java#L270>), [PatchLedger.java:273](<../facet-vulkan/src/main/java/org/soutalab/facet/patch/PatchLedger.java#L273>), [PatchLedger.java:276](<../facet-vulkan/src/main/java/org/soutalab/facet/patch/PatchLedger.java#L276>) |
| `FACET_PATCH_TABLE` | [PatchLedger.java:306](<../facet-vulkan/src/main/java/org/soutalab/facet/patch/PatchLedger.java#L306>), [FacetMixinPlugin.java:166](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/FacetMixinPlugin.java#L166>), [FacetMixinPlugin.java:173](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/FacetMixinPlugin.java#L173>), [FacetMixinPlugin.java:219](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/FacetMixinPlugin.java#L219>) |
| `FACET_PBO_REFUSED` | [DirectGlCaptureEntry.java:1566](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java#L1566>), [TextureCaptureStore.java:936](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TextureCaptureStore.java#L936>) |
| `FACET_PBO_UPLOAD` | [TextureCaptureStore.java:734](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TextureCaptureStore.java#L734>) |
| `FACET_PBR_COMPANION_FAILURE` | [TextureAtlasMixin.java:98](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/features/textures/TextureAtlasMixin.java#L98>) |
| `FACET_PICTURE_IDENTITY` | [ValidationClient.java:9721](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L9721>), [ValidationClient.java:9865](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L9865>) |
| `FACET_PIPELINE_CACHE` | [VulkanContext.java:3744](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L3744>), [VulkanContext.java:3763](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L3763>), [VulkanContext.java:3799](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L3799>) |
| `FACET_PIPELINE_CREATE` | [FacetLogLimiter.java:76](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FacetLogLimiter.java#L76>), [VulkanContext.java:3489](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L3489>) |
| `FACET_PIPELINE_CREATE_CENSUS` | [PipelineCreateCensus.java:176](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PipelineCreateCensus.java#L176>) |
| `FACET_PIPELINE_DESTROYED_WHILE_RECORDING` | [VulkanContext.java:5994](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L5994>) |
| `FACET_PIPELINE_SLOW` | [VulkanContext.java:3499](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L3499>) |
| `FACET_POINT_NARROWED` | [Lane2ImmediateRecorder.java:8602](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L8602>) |
| `FACET_PORTAL_RING` | [PortalRingTrace.java:196](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PortalRingTrace.java#L196>), [PortalRingTrace.java:205](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PortalRingTrace.java#L205>), [PortalRingTrace.java:226](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PortalRingTrace.java#L226>), [PortalRingTrace.java:249](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PortalRingTrace.java#L249>), [PortalRingTrace.java:290](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PortalRingTrace.java#L290>), [PortalRingTrace.java:327](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PortalRingTrace.java#L327>), [PortalRingTrace.java:354](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PortalRingTrace.java#L354>), [PortalRingTrace.java:387](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PortalRingTrace.java#L387>), [PortalRingTrace.java:391](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PortalRingTrace.java#L391>) |
| `FACET_POSITIONTEX_REFUSED` | [WorldVertexBufferUploaderMixin.java:567](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/WorldVertexBufferUploaderMixin.java#L567>) |
| `FACET_POSITION_NORMAL_REFUSED` | [WorldVertexBufferUploaderMixin.java:548](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/WorldVertexBufferUploaderMixin.java#L548>) |
| `FACET_POSITION_REFUSED` | [WorldVertexBufferUploaderMixin.java:538](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/WorldVertexBufferUploaderMixin.java#L538>) |
| `FACET_POSTPROCESS` | [ValidationClient.java:6799](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L6799>) |
| `FACET_POW_GUARD_CENSUS` | [ModGlslTranslator.java:3857](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/shader/ModGlslTranslator.java#L3857>) |
| `FACET_PRESENT` | [FacetLogLimiter.java:76](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FacetLogLimiter.java#L76>), [PresentSwapchain.java:758](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PresentSwapchain.java#L758>) |
| `FACET_PRESENTED_DUMP_HELD` | [PresentSwapchain.java:108](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PresentSwapchain.java#L108>) |
| `FACET_PRESENTED_IMAGE` | [ValidationClient.java:12446](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L12446>) |
| `FACET_PRESENT_COUNTER_RESTART` | [ValidationClient.java:5275](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L5275>) |
| `FACET_PRESENT_DIAGNOSTICS_FAILED` | [VulkanSwapchain.java:2270](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L2270>) |
| `FACET_PRESENT_INTERVAL` | [FrameBudgetTimings.java:408](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameBudgetTimings.java#L408>) |
| `FACET_PRESENT_INTERVAL_SUMMARY` | [FrameBudgetTimings.java:718](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameBudgetTimings.java#L718>) |
| `FACET_PRESENT_MODE` | [VulkanSwapchain.java:3484](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L3484>) |
| `FACET_PRESENT_MODE_REQUEST` | [VulkanSwapchain.java:220](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L220>), [VulkanSwapchain.java:261](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L261>), [VulkanSwapchain.java:287](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L287>) |
| `FACET_PRESENT_PATCH` | [PresentSwapchain.java:880](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PresentSwapchain.java#L880>) |
| `FACET_PRESENT_SELECTION_REFUSED` | [VulkanContext.java:4106](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L4106>) |
| `FACET_PRESENT_SLOW` | [PresentSwapchain.java:727](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PresentSwapchain.java#L727>) |
| `FACET_PRESENT_TIMING` | [VulkanSwapchain.java:1682](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L1682>) |
| `FACET_PREWARM_TEARDOWN` | [VulkanContext.java:3862](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L3862>) |
| `FACET_PROBE_BORROW` | [HighlightProbe.java:166](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/HighlightProbe.java#L166>) |
| `FACET_PROBE_DRAW` | [HighlightProbe.java:128](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/HighlightProbe.java#L128>) |
| `FACET_PROBE_POISON` | [HighlightProbe.java:99](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/HighlightProbe.java#L99>) |
| `FACET_PROJ_PROBE` | [Lane2ImmediateRecorder.java:14856](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L14856>) |
| `FACET_PUBLISH_FRAME_DEPTH_TEXTURE_REFUSED` | [Lane2ImmediateRecorder.java:7324](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L7324>) |
| `FACET_PUBLISH_FRAME_TEXTURE_REFUSED` | [Lane2ImmediateRecorder.java:7234](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L7234>) |
| `FACET_PUBLISH_REGISTRY_REFUSED` | [Lane2ImmediateRecorder.java:7349](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L7349>) |
| `FACET_RAW_ATTACH` | [FacetGllessHint.java:2202](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java#L2202>) |
| `FACET_RAW_ATTACH_RELATCH` | [Lane2OffscreenFboRouter.java:83](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2OffscreenFboRouter.java#L83>) |
| `FACET_RAW_BIND_GAME_FRAMEBUFFER` | [Lane2OffscreenFboRouter.java:139](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2OffscreenFboRouter.java#L139>) |
| `FACET_RAW_BIND_REGISTER` | [Lane2OffscreenFboRouter.java:163](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2OffscreenFboRouter.java#L163>) |
| `FACET_RAW_DEPTH_REGISTER` | [Lane2OffscreenFboRouter.java:238](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2OffscreenFboRouter.java#L238>) |
| `FACET_RAW_FBO` | [DirectGlCaptureEntry.java:2705](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java#L2705>) |
| `FACET_RAW_FBO_ADOPTED` | [Lane2OffscreenFboRouter.java:378](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2OffscreenFboRouter.java#L378>), [Lane2OffscreenFboRouter.java:405](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2OffscreenFboRouter.java#L405>) |
| `FACET_RAW_FBO_DEPTH` | [DirectGlCaptureEntry.java:2672](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java#L2672>) |
| `FACET_RAW_FBO_ID_PROBE` | [RawFboIdentityProbe.java:38](<../validation/client/src/main/java/org/soutalab/facet/validation/RawFboIdentityProbe.java#L38>), [RawFboIdentityProbe.java:272](<../validation/client/src/main/java/org/soutalab/facet/validation/RawFboIdentityProbe.java#L272>) |
| `FACET_RAW_FBO_LEVEL` | [DirectGlCaptureEntry.java:2660](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java#L2660>) |
| `FACET_READBACK_PHASES` | [VulkanSwapchain.java:910](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L910>) |
| `FACET_READBACK_QUARANTINED` | [VulkanContext.java:301](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L301>) |
| `FACET_READBACK_SUPPRESSED` | [VulkanGlTexture.java:1744](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L1744>) |
| `FACET_READ_PIXELS` | [DirectGlCaptureEntry.java:1548](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java#L1548>), [DirectGlCaptureEntry.java:1557](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java#L1557>), [DirectGlCaptureEntry.java:1604](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java#L1604>), [DirectGlCaptureEntry.java:1611](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java#L1611>), [TextureCopyService.java:1264](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TextureCopyService.java#L1264>) |
| `FACET_READ_PIXELS_ENTRY` | [DirectGlCaptureEntry.java:1533](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java#L1533>) |
| `FACET_READ_PIXELS_WINDOW` | [TextureCopyService.java:1256](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TextureCopyService.java#L1256>) |
| `FACET_READ_RESOLVE` | [TextureCopyService.java:1107](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TextureCopyService.java#L1107>) |
| `FACET_READ_VIRGIN_PAIR` | [TextureCopyService.java:1094](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TextureCopyService.java#L1094>) |
| `FACET_RECORD` | [BackendDiagnostics.java:43](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendDiagnostics.java#L43>) |
| `FACET_REFUSALS_BY_FORMAT` | [WorldVertexBufferUploaderMixin.java:277](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/WorldVertexBufferUploaderMixin.java#L277>) |
| `FACET_REGISTRY_TEXTURE` | [VulkanImmediateTextureRecordsPipeline.java:858](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanImmediateTextureRecordsPipeline.java#L858>) |
| `FACET_RENDERENTITIES` | [RenderGlobalAnchorMixin.java:129](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/terrain/RenderGlobalAnchorMixin.java#L129>) |
| `FACET_RENDERERLESS_ENTITY_SPAWNED` | [ValidationClient.java:4107](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L4107>) |
| `FACET_REPLACE_DROP` | [Lane2ImmediateRecorder.java:12191](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L12191>) |
| `FACET_RESIDENT_ERROR` | [ValidationClient.java:13826](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L13826>), [ValidationClient.java:14198](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L14198>), [ValidationClient.java:14214](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L14214>), [ValidationClient.java:14423](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L14423>), [ValidationClient.java:14455](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L14455>), [ValidationClient.java:14468](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L14468>) |
| `FACET_RESIDENT_FAIL_IGNORED` | [ValidationClient.java:8422](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L8422>) |
| `FACET_RESIDENT_JOB_DONE` | [ValidationClient.java:14420](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L14420>), [ValidationClient.java:14935](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L14935>) |
| `FACET_RESIDENT_JOB_FAILED` | [ValidationClient.java:14977](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L14977>) |
| `FACET_RESIDENT_JOB_REFUSED` | [ValidationClient.java:14317](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L14317>) |
| `FACET_RESIDENT_JOB_START` | [ValidationClient.java:14608](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L14608>) |
| `FACET_RESIDENT_PACK` | [ValidationClient.java:14291](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L14291>) |
| `FACET_RESIDENT_PRISTINE` | [ValidationClient.java:14194](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L14194>) |
| `FACET_RESIDENT_PRISTINE_RESTORED` | [ValidationClient.java:14211](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L14211>) |
| `FACET_RESIDENT_SESSION` | [ValidationClient.java:13862](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L13862>) |
| `FACET_RESIDENT_SHUTDOWN` | [ValidationClient.java:14543](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L14543>) |
| `FACET_RESIZE` | [ValidationClient.java:9028](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L9028>) |
| `FACET_RESIZE_COMPOSITOR` | [ValidationClient.java:9175](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L9175>), [ValidationClient.java:9176](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L9176>) |
| `FACET_RESIZE_FAILED` | [ValidationClient.java:9117](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L9117>), [ValidationClient.java:9151](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L9151>) |
| `FACET_RESIZE_OBSERVED` | [ValidationClient.java:9278](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L9278>) |
| `FACET_RESIZE_REQUEST` | [ValidationClient.java:9178](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L9178>), [ValidationClient.java:9180](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L9180>) |
| `FACET_RESOURCE_RELOAD` | [ValidationClient.java:5128](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L5128>) |
| `FACET_RESOURCE_RELOAD_FAILED` | [ValidationClient.java:5133](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L5133>) |
| `FACET_RETAINED_CENSUS` | [FrameStatsReport.java:199](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameStatsReport.java#L199>) |
| `FACET_SAMPLED_TEXEL` | [SampledTexelCapture.java:195](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/SampledTexelCapture.java#L195>) |
| `FACET_SAMPLED_TEXEL_AGG` | [SampledTexelCapture.java:204](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/SampledTexelCapture.java#L204>) |
| `FACET_SAMPLED_TEXEL_PX` | [SampledTexelCapture.java:226](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/SampledTexelCapture.java#L226>) |
| `FACET_SAMPLER` | [VulkanGlTexture.java:3399](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L3399>) |
| `FACET_SAMPLER_ANISOTROPY` | [VulkanGlTexture.java:2968](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L2968>) |
| `FACET_SAMPLER_FILTER` | [VulkanGlTexture.java:2974](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L2974>) |
| `FACET_SAMPLER_REACH` | [VulkanGlTexture.java:3038](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L3038>) |
| `FACET_SDL_EVENT` | [FacetSdlEventTrace.java:37](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FacetSdlEventTrace.java#L37>), [FacetSdlEventTrace.java:42](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FacetSdlEventTrace.java#L42>) |
| `FACET_SDL_LOG` | [FacetSdlLogTransformer.java:70](<../forge122/src/main/java/org/soutalab/facet/core/FacetSdlLogTransformer.java#L70>), [FacetSdlLogTransformer.java:75](<../forge122/src/main/java/org/soutalab/facet/core/FacetSdlLogTransformer.java#L75>) |
| `FACET_SELECTION_MATRIX` | [SelectionMatrixDump.java:118](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/SelectionMatrixDump.java#L118>) |
| `FACET_SELECTION_MATRIX_MISSING` | [SelectionMatrixDump.java:106](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/SelectionMatrixDump.java#L106>) |
| `FACET_SHADER_MODULE` | [SpirvShaders.java:240](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/SpirvShaders.java#L240>) |
| `FACET_SHADER_PROGRAM_REFUSED` | [Lane2ImmediateRecorder.java:9960](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L9960>) |
| `FACET_SHADER_PROGRAM_REFUSED_SITE` | [Lane2ImmediateRecorder.java:9969](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L9969>) |
| `FACET_SHADOW_STAGE` | [ValidationClient.java:15159](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L15159>) |
| `FACET_SHARED_DEPTH` | [Lane2ImmediateRecorder.java:14120](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L14120>) |
| `FACET_SHARED_DEPTH_CLEAR_REFUSED` | [Lane2ImmediateRecorder.java:15523](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L15523>) |
| `FACET_SHARED_LAYOUT` | [VulkanGlTexture.java:1481](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L1481>), [VulkanGlTexture.java:1521](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L1521>) |
| `FACET_SHARED_LAYOUT_ABANDON` | [VulkanGlTexture.java:698](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L698>), [VulkanGlTexture.java:790](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L790>) |
| `FACET_SHARED_LAYOUT_COMMIT` | [VulkanGlTexture.java:750](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L750>) |
| `FACET_SHARED_LAYOUT_DECLARED` | [VulkanGlTexture.java:823](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L823>) |
| `FACET_SHARED_LAYOUT_UNBOUND` | [VulkanGlTexture.java:966](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L966>) |
| `FACET_SIGN_TEXT_CACHE` | [SignTextCache.java:64](<../forge122/src/main/java/org/soutalab/facet/impl/render/producer/SignTextCache.java#L64>) |
| `FACET_SKIP_DECISION` | [VulkanTextureRegistry.java:1265](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L1265>) |
| `FACET_SKY_DRAW` | [Lane2ImmediateRecorder.java:19983](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L19983>) |
| `FACET_SKY_FAN` | [Lane2ImmediateRecorder.java:7667](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L7667>) |
| `FACET_SKY_FRAME` | [Lane2ImmediateRecorder.java:7654](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L7654>) |
| `FACET_SKY_FRAME_PROBE` | [Lane2ImmediateRecorder.java:7606](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L7606>) |
| `FACET_SKY_GROUP` | [Lane2ImmediateRecorder.java:7678](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L7678>) |
| `FACET_SKY_PRESENT_PROBE` | [PresentSwapchain.java:930](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PresentSwapchain.java#L930>) |
| `FACET_SLOTDUMP` | [VulkanTextureRegistry.java:469](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L469>), [VulkanTextureRegistry.java:476](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L476>), [VulkanTextureRegistry.java:569](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L569>) |
| `FACET_SLOT_WAIT` | [FrameCoordinator.java:897](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameCoordinator.java#L897>) |
| `FACET_SPLASH_FLIP` | [Lane2ImmediateRecorder.java:12471](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L12471>) |
| `FACET_SPLASH_HANDLES` | [Lane2ImmediateRecorder.java:12584](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L12584>), [Lane2ImmediateRecorder.java:12589](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L12589>) |
| `FACET_SPLASH_HOOK` | [MinecraftMixin.java:328](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/MinecraftMixin.java#L328>), [MinecraftMixin.java:346](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/MinecraftMixin.java#L346>), [MinecraftMixin.java:362](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/MinecraftMixin.java#L362>), [MinecraftMixin.java:366](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/MinecraftMixin.java#L366>), [ValidationClient.java:9510](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L9510>) |
| `FACET_SPLASH_PAIRPOST` | [Lane2ImmediateRecorder.java:12497](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L12497>) |
| `FACET_SPLASH_PROBE` | [Lane2ImmediateRecorder.java:12651](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L12651>) |
| `FACET_SRC` | [VulkanGlTexture.java:3695](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L3695>), [VulkanGlTexture.java:3812](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L3812>) |
| `FACET_STAGE_DUMP` | [TextureCopyService.java:897](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TextureCopyService.java#L897>) |
| `FACET_STAGE_QUARANTINED` | [StageGate.java:195](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/StageGate.java#L195>) |
| `FACET_STAGING_RELEASED` | [VulkanGlTexture.java:4741](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L4741>) |
| `FACET_STALE_COLOR_TEXTURE` | [Lane2ImmediateRecorder.java:7162](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L7162>) |
| `FACET_STALL` | [FrameCoordinator.java:1809](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameCoordinator.java#L1809>) |
| `FACET_SUBMIT_FAULT` | [VulkanSubmitFault.java:41](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSubmitFault.java#L41>) |
| `FACET_SURFACE_WAYLAND` | [VulkanSwapchain.java:1164](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L1164>) |
| `FACET_SURFACE_WIN32` | [VulkanSwapchain.java:1105](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L1105>) |
| `FACET_SWAPCHAIN` | [VulkanSwapchain.java:3593](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L3593>) |
| `FACET_SWAPCHAIN_ACQUIRE_ABANDONED` | [VulkanSwapchain.java:3096](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L3096>) |
| `FACET_SWAPCHAIN_DRAIN_UNCONFIRMED` | [VulkanSwapchain.java:3125](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L3125>) |
| `FACET_SWAPCHAIN_FAILED` | [PresentSwapchain.java:318](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PresentSwapchain.java#L318>) |
| `FACET_SWAPCHAIN_IMAGE_INIT` | [VulkanSwapchain.java:3755](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L3755>), [VulkanSwapchain.java:3767](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L3767>), [VulkanSwapchain.java:3779](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L3779>) |
| `FACET_SWAPCHAIN_INIT` | [VulkanSwapchain.java:3649](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L3649>) |
| `FACET_SWAPPOINT` | [MinecraftMixin.java:644](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/MinecraftMixin.java#L644>) |
| `FACET_SWAPPOINT_EXCEPTION` | [VulkanBackendAdapter.java:876](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanBackendAdapter.java#L876>) |
| `FACET_TARGET_FORMAT` | [TargetFormatCensus.java:270](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TargetFormatCensus.java#L270>) |
| `FACET_TARGET_IMAGE` | [Lane2ImmediateRecorder.java:6988](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L6988>) |
| `FACET_TEARDOWN` | [VulkanBackendAdapter.java:1415](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanBackendAdapter.java#L1415>), [VulkanContext.java:3215](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L3215>), [VulkanContext.java:3299](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L3299>), [VulkanContext.java:3338](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L3338>) |
| `FACET_TERRAIN_DEPTH_TARGET` | [Lane2OffscreenFboRouter.java:1151](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2OffscreenFboRouter.java#L1151>) |
| `FACET_TERRAIN_DEPTH_TARGET_DRAW` | [Lane2ImmediateRecorder.java:15769](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L15769>) |
| `FACET_TERRAIN_DEPTH_TARGET_REFUSED` | [Lane2OffscreenFboRouter.java:1119](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2OffscreenFboRouter.java#L1119>), [Lane2OffscreenFboRouter.java:1136](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2OffscreenFboRouter.java#L1136>), [Lane2OffscreenFboRouter.java:1144](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2OffscreenFboRouter.java#L1144>) |
| `FACET_TERRAIN_STATS` | [TerrainStatisticsReport.java:170](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TerrainStatisticsReport.java#L170>) |
| `FACET_TEXTURE_DELETED` | [CaptureUploadContext.java:224](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/CaptureUploadContext.java#L224>) |
| `FACET_TEXTURE_DIAG` | [CopyReadSide.java:1323](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/CopyReadSide.java#L1323>) |
| `FACET_TEXTURE_FAULT` | [VulkanTextureFault.java:98](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureFault.java#L98>) |
| `FACET_TEXTURE_IMAGE` | [BackendDiagnostics.java:1207](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendDiagnostics.java#L1207>) |
| `FACET_TEXTURE_RESPECIFIED` | [CaptureUploadContext.java:116](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/CaptureUploadContext.java#L116>) |
| `FACET_TEXTURE_SITE` | [WorldVertexBufferUploaderMixin.java:944](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/WorldVertexBufferUploaderMixin.java#L944>) |
| `FACET_TEXUNIT_ANSWER` | [DirectGlCaptureEntry.java:1437](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java#L1437>) |
| `FACET_TEX_COPY` | [CaptureUploadContext.java:295](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/CaptureUploadContext.java#L295>) |
| `FACET_TEX_COPY_SERVED` | [TextureCopyService.java:829](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TextureCopyService.java#L829>) |
| `FACET_TEX_PARAM` | [TextureParameterRecord.java:156](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TextureParameterRecord.java#L156>) |
| `FACET_TEX_PARAM_QUERY` | [TextureParameterRecord.java:287](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TextureParameterRecord.java#L287>) |
| `FACET_TEX_VERTICES` | [BackendDiagnostics.java:1241](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendDiagnostics.java#L1241>) |
| `FACET_TICK_SPLIT` | [TickTimings.java:361](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TickTimings.java#L361>), [TickTimings.java:376](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TickTimings.java#L376>) |
| `FACET_TICK_SPLIT2` | [TickTimings.java:365](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TickTimings.java#L365>), [TickTimings.java:419](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TickTimings.java#L419>) |
| `FACET_TRANSFORM_CENSUS` | [FacetGllessHint.java:1630](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java#L1630>) |
| `FACET_UNIT_BIND` | [Lane2ImmediateState.java:1011](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/lane2/Lane2ImmediateState.java#L1011>) |
| `FACET_UNIT_SWITCH` | [Lane2ImmediateState.java:1153](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/lane2/Lane2ImmediateState.java#L1153>) |
| `FACET_UNKNOWN_IDENTITY_MIRROR` | [Lane2ImmediateRecorder.java:13148](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L13148>) |
| `FACET_UNKNOWN_SYMBOLS` | [DirectGlCaptureEntry.java:301](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java#L301>) |
| `FACET_UNMAPPED` | [Lane2ImmediateRecorder.java:8776](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L8776>), [WorldVertexBufferUploaderMixin.java:354](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/WorldVertexBufferUploaderMixin.java#L354>) |
| `FACET_UNMAPPED_LAYOUT` | [Lane2ImmediateRecorder.java:8777](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L8777>), [WorldVertexBufferUploaderMixin.java:798](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/WorldVertexBufferUploaderMixin.java#L798>) |
| `FACET_UNMAPPED_REFUSED` | [WorldVertexBufferUploaderMixin.java:558](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/WorldVertexBufferUploaderMixin.java#L558>) |
| `FACET_UNSUPPORTED_INSTANCED` | [FacetGllessHint.java:1759](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java#L1759>), [FacetGllessNativeTransformer.java:922](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessNativeTransformer.java#L922>) |
| `FACET_UPLOAD_CALLER` | [TextureUtilMixin.java:181](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/TextureUtilMixin.java#L181>) |
| `FACET_UPLOAD_EXTENT` | [VulkanGlTexture.java:4555](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L4555>) |
| `FACET_UPLOAD_FLUSH` | [VulkanContext.java:5925](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L5925>) |
| `FACET_UPSTREAM` | [UpstreamArrivalCensus.java:144](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/UpstreamArrivalCensus.java#L144>) |
| `FACET_VALIDATION` | [ValidationSupport.java:97](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ValidationSupport.java#L97>) |
| `FACET_VALIDATION_UNAVAILABLE` | [VulkanContext.java:3963](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L3963>), [VulkanContext.java:3972](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L3972>) |
| `FACET_VERIFY` | [BackendReport.java:35](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendReport.java#L35>), [FacetF3Overlay.java:100](<../forge122/src/main/java/org/soutalab/facet/forge/ui/FacetF3Overlay.java#L100>) |
| `FACET_VULKAN` | [FacetPackCompiler.java:576](<../facet-vulkan/src/main/java/org/soutalab/facet/shader/compiler/FacetPackCompiler.java#L576>) |
| `FACET_VULKAN_DEVICE_LOST` | [VulkanContext.java:2538](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L2538>), [VulkanContext.java:2698](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L2698>), [VulkanContext.java:3124](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L3124>), [VulkanContext.java:3136](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L3136>), [VulkanContext.java:3183](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L3183>), [VulkanContext.java:3191](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L3191>), [VulkanContext.java:3239](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L3239>), [VulkanContext.java:3244](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L3244>), [VulkanContext.java:3260](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L3260>), [VulkanContext.java:3268](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L3268>) |
| `FACET_WAIT_CENSUS` | [VulkanContext.java:3149](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L3149>), [VulkanContext.java:3172](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L3172>), [VulkanContext.java:3276](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L3276>) |
| `FACET_WARM_WINDOW` | [ValidationClient.java:4580](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L4580>), [ValidationClient.java:4584](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L4584>) |
| `FACET_WINDOW` | [FacetWindow.java:69](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FacetWindow.java#L69>), [FacetWindow.java:118](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FacetWindow.java#L118>), [FacetWindow.java:125](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FacetWindow.java#L125>) |
| `FACET_WINDOW_CENSUS` | [BackendDiagnostics.java:1276](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendDiagnostics.java#L1276>) |
| `FACET_WINDOW_DESCRIPTORS` | [BackendDiagnostics.java:1515](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendDiagnostics.java#L1515>) |
| `FACET_WINDOW_DRAW` | [BackendDiagnostics.java:1289](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendDiagnostics.java#L1289>), [Lane2ImmediateRecorder.java:14557](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L14557>) |
| `FACET_WINDOW_GL` | [FacetGllessHint.java:1538](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java#L1538>), [FacetGllessHint.java:1636](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java#L1636>) |
| `FACET_WINDOW_IMAGES` | [BackendDiagnostics.java:1513](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendDiagnostics.java#L1513>) |
| `FACET_WINDOW_IMAGE_MEANS` | [BackendDiagnostics.java:1511](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendDiagnostics.java#L1511>) |
| `FACET_WINDOW_ORDER` | [Lane2ImmediateRecorder.java:12381](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L12381>) |
| `FACET_WINDOW_PIPELINES` | [BackendDiagnostics.java:1551](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendDiagnostics.java#L1551>) |
| `FACET_WINDOW_RENDERER` | [MinecraftMixin.java:567](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/MinecraftMixin.java#L567>), [MinecraftMixin.java:573](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/MinecraftMixin.java#L573>), [MinecraftMixin.java:593](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/MinecraftMixin.java#L593>) |
| `FACET_WINDOW_SITE` | [Lane2ImmediateRecorder.java:17747](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L17747>) |
| `FACET_WINDOW_SIZE_CHANGED` | [ValidationClient.java:9241](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L9241>) |
| `FACET_WINDOW_SPLIT` | [Lane2ImmediateRecorder.java:8019](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L8019>) |
| `FACET_WINDOW_STATE` | [BackendDiagnostics.java:1583](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendDiagnostics.java#L1583>) |
| `FACET_WINDOW_TEXMATRIX` | [BackendDiagnostics.java:1493](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendDiagnostics.java#L1493>) |
| `FACET_WINDOW_TILE_OFFSETS` | [BackendDiagnostics.java:1473](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendDiagnostics.java#L1473>) |
| `FACET_WINDOW_VERTEX_ALPHA` | [BackendDiagnostics.java:1478](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendDiagnostics.java#L1478>) |
| `FACET_WINDOW_VERTICES` | [BackendDiagnostics.java:1474](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendDiagnostics.java#L1474>) |
| `FACET_WORLD_ENTRY` | [FacetWorldEntryWatch.java:34](<../forge122/src/main/java/org/soutalab/facet/core/FacetWorldEntryWatch.java#L34>) |
| `FACET_WORLD_MATRIX` | [Lane2ImmediateRecorder.java:5244](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L5244>) |
| `FACET_WORLD_START` | [ValidationClient.java:9002](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L9002>) |
| `FACET_ZERO_HANDLE` | [VulkanGlTexture.java:2729](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L2729>) |
| `FACET_ZERO_VIEW_REFUSAL` | [VulkanImmediateItemRecordsPipeline.java:441](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanImmediateItemRecordsPipeline.java#L441>), [VulkanImmediateTextureRecordsPipeline.java:907](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanImmediateTextureRecordsPipeline.java#L907>), [VulkanImmediateTextureRecordsPipeline.java:1022](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanImmediateTextureRecordsPipeline.java#L1022>) |

## 計器バンドル（glprobe 場面カタログ）

出典は `docs/glprobe-scenes.json` の `bundles`（正本はカタログ側）で、バンドル→計器の対応を再生成で機械的に保つための表。
プロパティ／マーカーとして解決できた項目は索引内の位置へリンクする。解決できない項目は読み出し名としてそのまま載せる（終端 census・ハーネス JSON・VUID 収集など、ソース計器でない読み出し）。

| バンドル | 版 | 計器・読み出し | 種別 | 位置 |
|---|---|---|---|---|
| `bundle-discriminator` | 2 | `facet.debug.glprobeDiscriminator` | プロパティ | [GlProbeDiscriminatorLog.java:52](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/backend/GlProbeDiscriminatorLog.java#L52>) |
| `bundle-discriminator` | 2 | `facet.debug.ffpMatrixDump` | プロパティ | [FfpMatrixDump.java:56](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/ffp/FfpMatrixDump.java#L56>) |
| `bundle-discriminator-window` | 1 | `facet.debug.ffpMatrixDumpFrame` | プロパティ | [FfpMatrixDump.java:58](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/ffp/FfpMatrixDump.java#L58>) |
| `bundle-discriminator-window` | 1 | `facet.debug.ffpMatrixDumpFrames` | プロパティ | [FfpMatrixDump.java:60](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/ffp/FfpMatrixDump.java#L60>) |
| `bundle-drawuv` | 2 | `facet.debug.glprobeDrawUv` | プロパティ | [GlProbeDrawUvLog.java:40](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/backend/GlProbeDrawUvLog.java#L40>) |
| `bundle-fn-census` | 1 | `facet.debug.fnCensus` | プロパティ | [DirectGlCaptureEntry.java:487](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java#L487>) |
| `bundle-mirror` | 2 | `facet.vulkan.mirrorDump` | プロパティ | [VulkanGlTexture.java:140](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L140>) |
| `bundle-mirror` | 2 | `FACET_MIRROR_SOURCE rows` | マーカー | [VulkanTextureRegistry.java:2318](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L2318>) |
| `bundle-mirror` | 2 | `facet.debug.mirrorSourceWatch` | プロパティ | [VulkanTextureRegistry.java:372](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L372>) |
| `bundle-verify-core` | 1 | `FACET_VERIFY terminal census` | マーカー | [BackendReport.java:35](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendReport.java#L35>), [FacetF3Overlay.java:100](<../forge122/src/main/java/org/soutalab/facet/forge/ui/FacetF3Overlay.java#L100>) |
| `bundle-verify-core` | 1 | `VUID` | 読み出し |  |
| `bundle-verify-core` | 1 | `facet-validation.json` | 読み出し |  |
