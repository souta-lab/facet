# Facet 計器索引（自動生成）

生成: `python3 scripts/instrument-index.py`。手で編集しない。

システムプロパティの読み取りキー **318 個**／文字列内マーカー **586 個**。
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
| [facet.debug](#group-facet-debug) | 80 |
| [facet.droppedItemRange](#group-facet-droppedItemRange) | 1 |
| [facet.droppedItemRangeBlocks](#group-facet-droppedItemRangeBlocks) | 1 |
| [facet.droppedItemRangeSoftCap](#group-facet-droppedItemRangeSoftCap) | 1 |
| [facet.dynamicLights](#group-facet-dynamicLights) | 1 |
| [facet.entityLightCache](#group-facet-entityLightCache) | 1 |
| [facet.f3](#group-facet-f3) | 2 |
| [facet.font](#group-facet-font) | 8 |
| [facet.fontAppend](#group-facet-fontAppend) | 1 |
| [facet.fontAtlas](#group-facet-fontAtlas) | 1 |
| [facet.fontGlyph](#group-facet-fontGlyph) | 1 |
| [facet.forceIdentityTexmat](#group-facet-forceIdentityTexmat) | 1 |
| [facet.glless](#group-facet-glless) | 2 |
| [facet.glstub](#group-facet-glstub) | 1 |
| [facet.gpuPassTimings](#group-facet-gpuPassTimings) | 1 |
| [facet.itemMeshCache](#group-facet-itemMeshCache) | 1 |
| [facet.lane1](#group-facet-lane1) | 3 |
| [facet.mirrorDump](#group-facet-mirrorDump) | 1 |
| [facet.modelPhaseReport](#group-facet-modelPhaseReport) | 1 |
| [facet.native](#group-facet-native) | 2 |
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
| [facet.vulkan](#group-facet-vulkan) | 187 |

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
| `facet.clearlatch.lines` | `Integer.getInteger` | [Lane2ImmediateRecorder.java:695](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L695>) |

<a id="group-facet-debug"></a>
## `facet.debug.*`

| キー | 読み取りAPI | 位置 |
|---|---|---|
| `facet.debug.abParity` | `System.getProperty` | [Lane2ImmediateRecorder.java:16073](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L16073>) |
| `facet.debug.announceGrowth` | `System.getProperty` | [Lane2ImmediateRecorder.java:20094](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L20094>) |
| `facet.debug.announceLarge` | `System.getProperty` | [Lane2ImmediateRecorder.java:20096](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L20096>) |
| `facet.debug.announceRepeat` | `System.getProperty` | [Lane2ImmediateRecorder.java:20092](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L20092>) |
| `facet.debug.atlasPoisonCells` | `System.getProperty` | [AtlasWriteJournal.java:224](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/AtlasWriteJournal.java#L224>) |
| `facet.debug.atlasPoisonRepeat` | `Boolean.getBoolean` | [AtlasWriteJournal.java:202](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/AtlasWriteJournal.java#L202>) |
| `facet.debug.bindlessSlotDump` | `System.getProperty` | [Lane2ImmediateRecorder.java:21011](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L21011>), [VulkanTextureRegistry.java:419](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L419>), [BindlessTextureBinding.java:60](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/bindless/BindlessTextureBinding.java#L60>) |
| `facet.debug.bufferCensus` | `DebugProps.bool` | [Lane2ImmediateRecorder.java:19499](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L19499>) |
| `facet.debug.copyOrderProbe` | `DebugProps.bool` | [TextureCopyService.java:190](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TextureCopyService.java#L190>) |
| `facet.debug.displayListCensus` | `DebugProps.bool` | [VulkanDisplayListCensus.java:392](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanDisplayListCensus.java#L392>) |
| `facet.debug.drawAtlasQuad` | `DebugProps.bool` | [Lane2ImmediateRecorder.java:20101](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L20101>) |
| `facet.debug.drawBench` | `Integer.getInteger` | [Lane2ImmediateRecorder.java:20073](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L20073>) |
| `facet.debug.drawKeyCensus` | `DebugProps.bool` | [Lane2ImmediateRecorder.java:19488](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L19488>) |
| `facet.debug.dumpPairsAtPresent` | `Integer.getInteger` | [Lane2ImmediateRecorder.java:4246](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L4246>) |
| `facet.debug.dumpTextureIds` | `System.getProperty` | [Lane2ImmediateRecorder.java:4282](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L4282>) |
| `facet.debug.extraAllocations` | `Integer.getInteger` | [VulkanContext.java:3667](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L3667>) |
| `facet.debug.faceTableWatch` | `System.getProperty` | [FaceTableCensus.java:66](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FaceTableCensus.java#L66>) |
| `facet.debug.fboBind` | `DebugProps.bool` | [FramebufferMixin.java:39](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/FramebufferMixin.java#L39>) |
| `facet.debug.ffpMatrixDump` | `DebugProps.bool` | [FfpMatrixDump.java:56](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/ffp/FfpMatrixDump.java#L56>) |
| `facet.debug.ffpMatrixDumpFrame` | `Integer.getInteger` | [FfpMatrixDump.java:58](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/ffp/FfpMatrixDump.java#L58>) |
| `facet.debug.ffpMatrixDumpFrames` | `Integer.getInteger` | [FfpMatrixDump.java:60](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/ffp/FfpMatrixDump.java#L60>) |
| `facet.debug.ffpMatrixDumpLimit` | `Integer.getInteger` | [FfpMatrixDump.java:53](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/ffp/FfpMatrixDump.java#L53>) |
| `facet.debug.flickerArm` | `DebugProps.bool`, `System.getProperty` | [VulkanSwapchain.java:575](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L575>), [VulkanSwapchain.java:2346](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L2346>) |
| `facet.debug.flickerDump` | `DebugProps.bool` | [VulkanSwapchain.java:511](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L511>) |
| `facet.debug.flickerEvery` | `Integer.getInteger` | [VulkanSwapchain.java:517](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L517>) |
| `facet.debug.flickerFrom` | `Integer.getInteger` | [VulkanSwapchain.java:513](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L513>) |
| `facet.debug.flickerPairs` | `Integer.getInteger` | [VulkanSwapchain.java:515](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L515>) |
| `facet.debug.flickerSample` | `DebugProps.bool` | [VulkanSwapchain.java:507](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L507>) |
| `facet.debug.fnCensus` | `DebugProps.bool` | [DirectGlCaptureEntry.java:487](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java#L487>) |
| `facet.debug.frameTail` | `DebugProps.bool` | [GameLoopTiming.java:107](<../forge122/src/main/java/org/soutalab/facet/impl/profile/GameLoopTiming.java#L107>) |
| `facet.debug.glprobeDiscriminator` | `DebugProps.bool` | [GlProbeDiscriminatorLog.java:52](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/backend/GlProbeDiscriminatorLog.java#L52>) |
| `facet.debug.glprobeDiscriminatorCompileLimit` | `Integer.getInteger` | [GlProbeDiscriminatorLog.java:46](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/backend/GlProbeDiscriminatorLog.java#L46>) |
| `facet.debug.glprobeDiscriminatorPlaybackLimit` | `Integer.getInteger` | [GlProbeDiscriminatorLog.java:49](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/backend/GlProbeDiscriminatorLog.java#L49>) |
| `facet.debug.glprobeDrawUv` | `DebugProps.bool` | [GlProbeDrawUvLog.java:40](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/backend/GlProbeDrawUvLog.java#L40>) |
| `facet.debug.glprobeDrawUvLimit` | `Integer.getInteger` | [GlProbeDrawUvLog.java:38](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/backend/GlProbeDrawUvLog.java#L38>) |
| `facet.debug.groupCensus` | `DebugProps.bool` | [Lane2ImmediateRecorder.java:19491](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L19491>) |
| `facet.debug.guiDrawCensus` | `DebugProps.bool` | [GuiDrawCensus.java:76](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/GuiDrawCensus.java#L76>) |
| `facet.debug.guiDrawCensusMaxPerFrame` | `Integer.getInteger` | [GuiDrawCensus.java:83](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/GuiDrawCensus.java#L83>) |
| `facet.debug.guiDrawCensusRect` | `System.getProperty` | [GuiDrawCensus.java:79](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/GuiDrawCensus.java#L79>) |
| `facet.debug.itemCensus` | `DebugProps.bool` | [Lane2ImmediateRecorder.java:19546](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L19546>) |
| `facet.debug.itemCensusLimit` | `Integer.getInteger` | [Lane2ImmediateRecorder.java:19548](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L19548>) |
| `facet.debug.lane1SinkTrace` | `System.getProperty` | [Lane1SinkTrace.java:59](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/Lane1SinkTrace.java#L59>), [Lane1SinkTrace.java:384](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/Lane1SinkTrace.java#L384>) |
| `facet.debug.lightChainDump` | `DebugProps.bool` | [LightChainDump.java:134](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/LightChainDump.java#L134>) |
| `facet.debug.lightChainDumpLimit` | `Integer.getInteger` | [LightChainDump.java:140](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/LightChainDump.java#L140>) |
| `facet.debug.lightChainDumpProgram` | `Long.getLong` | [LightChainDump.java:143](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/LightChainDump.java#L143>) |
| `facet.debug.lightmapReadback` | `DebugProps.bool` | [LightmapReadback.java:116](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/LightmapReadback.java#L116>) |
| `facet.debug.lightmapReadbackLimit` | `Integer.getInteger` | [LightmapReadback.java:128](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/LightmapReadback.java#L128>) |
| `facet.debug.lightmapReadbackProgram` | `Long.getLong` | [LightmapReadback.java:119](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/LightmapReadback.java#L119>) |
| `facet.debug.lightmapReadbackUnit` | `Integer.getInteger` | [LightmapReadback.java:122](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/LightmapReadback.java#L122>) |
| `facet.debug.lineNoDepth` | `DebugProps.bool` | [Lane2ImmediateRecorder.java:809](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L809>) |
| `facet.debug.lineStreamDump` | `DebugProps.bool` | [LineStreamDump.java:39](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/LineStreamDump.java#L39>) |
| `facet.debug.logLinesPerTag` | `Integer.getInteger`, `System.getProperty` | [FacetLogLimiter.java:32](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FacetLogLimiter.java#L32>), [FacetLogLimiter.java:48](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FacetLogLimiter.java#L48>), [FacetLogLimiter.java:58](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FacetLogLimiter.java#L58>) |
| `facet.debug.ltCacheProbe` | `System.getProperty` | [LittleTilesTerrainAdapter.java:60](<../forge122/src/main/java/org/soutalab/facet/impl/compat/littletiles/LittleTilesTerrainAdapter.java#L60>) |
| `facet.debug.mirrorFontAtlas` | `DebugProps.bool` | [FacetFontAtlas.java:52](<../forge122/src/main/java/org/soutalab/facet/impl/font/FacetFontAtlas.java#L52>) |
| `facet.debug.mirrorSourceLogLimit` | `Integer.getInteger` | [VulkanTextureRegistry.java:328](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L328>) |
| `facet.debug.mirrorSourceWatch` | `System.getProperty` | [VulkanTextureRegistry.java:338](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L338>) |
| `facet.debug.modelLightFrame` | `Long.getLong` | [ModelReplay.java:661](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ModelReplay.java#L661>) |
| `facet.debug.modelPerCommandDraw` | `DebugProps.bool` | [VulkanModelInstances.java:114](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanModelInstances.java#L114>) |
| `facet.debug.modelRecords` | `Integer.getInteger` | [VulkanModelInstances.java:100](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanModelInstances.java#L100>), [VulkanModelInstances.java:208](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanModelInstances.java#L208>) |
| `facet.debug.noAffineBake` | `DebugProps.bool` | [Lane2ImmediateRecorder.java:12306](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L12306>) |
| `facet.debug.packAttachmentReadback` | `DebugProps.bool` | [PackAttachmentReadbackProbe.java:202](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackAttachmentReadbackProbe.java#L202>) |
| `facet.debug.packAttachmentReadbackDumpLimit` | `Integer.getInteger` | [PackAttachmentReadbackProbe.java:211](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackAttachmentReadbackProbe.java#L211>) |
| `facet.debug.packAttachmentReadbackFrame` | `Integer.getInteger` | [PackAttachmentReadbackProbe.java:209](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackAttachmentReadbackProbe.java#L209>) |
| `facet.debug.packAttachmentReadbackFrames` | `Integer.getInteger` | [PackAttachmentReadbackProbe.java:210](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackAttachmentReadbackProbe.java#L210>) |
| `facet.debug.packAttachmentReadbackPoints` | `System.getProperty` | [PackAttachmentReadbackProbe.java:208](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackAttachmentReadbackProbe.java#L208>) |
| `facet.debug.packAttachmentReadbackRegions` | `System.getProperty` | [PackAttachmentReadbackProbe.java:207](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackAttachmentReadbackProbe.java#L207>) |
| `facet.debug.packAttachmentReadbackTargets` | `System.getProperty` | [PackAttachmentReadbackProbe.java:206](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackAttachmentReadbackProbe.java#L206>) |
| `facet.debug.periodicLogs` | `DebugProps.bool`, `System.getProperty` | [PeriodicLog.java:14](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PeriodicLog.java#L14>), [PeriodicLog.java:34](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PeriodicLog.java#L34>) |
| `facet.debug.portalRing` | `DebugProps.bool` | [PortalRingTrace.java:64](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PortalRingTrace.java#L64>) |
| `facet.debug.pushComponentCensus` | `DebugProps.bool` | [Lane2ImmediateRecorder.java:19595](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L19595>) |
| `facet.debug.quadCensusSections` | `System.getProperty` | [SectionQuadCensus.java:88](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/SectionQuadCensus.java#L88>), [SectionQuadCensus.java:102](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/SectionQuadCensus.java#L102>) |
| `facet.debug.replaceTextures` | `System.getProperty` | [Lane2ImmediateRecorder.java:4306](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L4306>) |
| `facet.debug.retainedCensus` | `DebugProps.bool` | [Lane2ImmediateRecorder.java:19485](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L19485>) |
| `facet.debug.sampleWindowImages` | `DebugProps.bool` | [Lane2ImmediateRecorder.java:4263](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L4263>) |
| `facet.debug.sampledTexelCapture` | `System.getProperty` | [SampledTexelCapture.java:69](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/SampledTexelCapture.java#L69>) |
| `facet.debug.selectionMatrixDump` | `DebugProps.bool` | [SelectionMatrixDump.java:13](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/SelectionMatrixDump.java#L13>) |
| `facet.debug.skipDrawCalls` | `DebugProps.bool` | [VulkanDynamicMesh.java:861](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanDynamicMesh.java#L861>) |
| `facet.debug.skipTextures` | `System.getProperty` | [Lane2ImmediateRecorder.java:4339](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L4339>) |
| `facet.debug.vertexDumpTexture` | `Integer.getInteger` | [Lane2ImmediateRecorder.java:4271](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L4271>) |
| `facet.debug.windowCensus` | `DebugProps.bool` | [Lane2ImmediateRecorder.java:4330](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L4330>) |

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
| `facet.fontAtlas.dump` | `System.getProperty` | [FacetFontAtlas.java:53](<../forge122/src/main/java/org/soutalab/facet/impl/font/FacetFontAtlas.java#L53>) |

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

<a id="group-facet-glless"></a>
## `facet.glless.*`

| キー | 読み取りAPI | 位置 |
|---|---|---|
| `facet.glless.callerCensus` | `DebugProps.bool` | [FacetGllessNativeTransformer.java:686](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessNativeTransformer.java#L686>) |
| `facet.glless.census` | `DebugProps.bool` | [FacetGllessNativeTransformer.java:680](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessNativeTransformer.java#L680>) |

<a id="group-facet-glstub"></a>
## `facet.glstub.*`

| キー | 読み取りAPI | 位置 |
|---|---|---|
| `facet.glstub.alphaFuncOverride` | `Integer.getInteger` | [NativeRasterState.java:24](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/NativeRasterState.java#L24>) |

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
| `facet.lane1.gpuCull` | `System.getProperty` | [Lane1TerrainFrontend.java:326](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/Lane1TerrainFrontend.java#L326>) |
| `facet.lane1.hiZ` | `System.getProperty` | [Lane1TerrainFrontend.java:328](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/Lane1TerrainFrontend.java#L328>) |
| `facet.lane1.snapshotBudgetUs` | `Long.getLong` | [FacetTerrainDriver.java:85](<../forge122/src/main/java/org/soutalab/facet/forge/terrain/FacetTerrainDriver.java#L85>) |

<a id="group-facet-mirrorDump"></a>
## `facet.mirrorDump.*`

| キー | 読み取りAPI | 位置 |
|---|---|---|
| `facet.mirrorDump` | `System.getProperty` | [CopyReadSide.java:930](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/CopyReadSide.java#L930>) |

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
| `facet.native.modelInstances` | `System.getProperty` | [Lane2ImmediateRecorder.java:4027](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L4027>) |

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
| `facet.terrain.greedy` | `System.getProperty` | [FacetTerrainDriver.java:161](<../forge122/src/main/java/org/soutalab/facet/forge/terrain/FacetTerrainDriver.java#L161>), [MesherOptions.java:44](<../forge122/src/main/java/org/soutalab/facet/forge/terrain/MesherOptions.java#L44>) |

<a id="group-facet-validation"></a>
## `facet.validation.*`

| キー | 読み取りAPI | 位置 |
|---|---|---|
| `facet.validation` | `Boolean.getBoolean` | [HarnessConfig.java:70](<../facet-core/src/harness/java/org/soutalab/facet/harness/HarnessConfig.java#L70>) |

<a id="group-facet-vulkan"></a>
## `facet.vulkan.*`

| キー | 読み取りAPI | 位置 |
|---|---|---|
| `facet.vulkan.allowCpuDevice` | `DebugProps.bool` | [VulkanContext.java:128](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L128>) |
| `facet.vulkan.alphaFuncOverride` | `Integer.getInteger` | [Lane2ImmediateRecorder.java:3712](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L3712>) |
| `facet.vulkan.alphaTest` | `System.getProperty` | [Lane2ImmediateRecorder.java:3668](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L3668>) |
| `facet.vulkan.arenaCensus` | `DebugProps.bool` | [VulkanArena.java:76](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanArena.java#L76>) |
| `facet.vulkan.arenaVerify` | `DebugProps.bool` | [VulkanArena.java:78](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanArena.java#L78>) |
| `facet.vulkan.arenaVerifyBytes` | `Integer.getInteger` | [VulkanArena.java:80](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanArena.java#L80>) |
| `facet.vulkan.arenaVerifyOkReports` | `Integer.getInteger` | [VulkanArena.java:83](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanArena.java#L83>) |
| `facet.vulkan.assumeNoPresentSupport` | `DebugProps.bool` | [VulkanSwapchain.java:60](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L60>) |
| `facet.vulkan.atlasReadback` | `System.getProperty` | [AtlasEstablishmentReadback.java:37](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/AtlasEstablishmentReadback.java#L37>) |
| `facet.vulkan.atlasWriteJournal` | `System.getProperty` | [AtlasWriteJournal.java:81](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/AtlasWriteJournal.java#L81>) |
| `facet.vulkan.batchReuseCensus` | `DebugProps.bool` | [Lane2ImmediateRecorder.java:19640](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L19640>) |
| `facet.vulkan.chainClearLog` | `Integer.getInteger` | [Lane2ImmediateRecorder.java:4665](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L4665>) |
| `facet.vulkan.chainFrameDump` | `DebugProps.bool` | [Lane2ImmediateRecorder.java:4239](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L4239>) |
| `facet.vulkan.chainFrameDumps` | `Integer.getInteger` | [Lane2ImmediateRecorder.java:4248](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L4248>) |
| `facet.vulkan.compareBoundTexture` | `DebugProps.bool` | [Lane2ImmediateRecorder.java:2203](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L2203>) |
| `facet.vulkan.cpuSplit` | `DebugProps.bool` | [Lane2ImmediateRecorder.java:4462](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L4462>) |
| `facet.vulkan.crashBreadcrumbs` | `System.getProperty` | [CrashBreadcrumbs.java:17](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/CrashBreadcrumbs.java#L17>) |
| `facet.vulkan.debugFullscreenAfterFrames` | `Integer.getInteger` | [Lane2ImmediateRecorder.java:3486](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L3486>) |
| `facet.vulkan.debugResizeAfterFrames` | `Integer.getInteger` | [Lane2ImmediateRecorder.java:3499](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L3499>) |
| `facet.vulkan.debugResizeTo` | `System.getProperty` | [Lane2ImmediateRecorder.java:3501](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L3501>) |
| `facet.vulkan.depthFormat` | `System.getProperty` | [VulkanDepthFormat.java:246](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanDepthFormat.java#L246>) |
| `facet.vulkan.descWriteCensus` | `DebugProps.bool` | [VulkanDescriptorWrites.java:22](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanDescriptorWrites.java#L22>) |
| `facet.vulkan.descriptorPoolSets` | `Integer.getInteger` | [VulkanImmediateTextureRecordsPipeline.java:1155](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanImmediateTextureRecordsPipeline.java#L1155>) |
| `facet.vulkan.diagnostics` | `DebugProps.bool`, `System.getProperty` | [VulkanDiagnostics.java:35](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanDiagnostics.java#L35>), [VulkanDiagnostics.java:59](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanDiagnostics.java#L59>) |
| `facet.vulkan.displaySync` | `DebugProps.bool` | [MinecraftMixin.java:21](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/MinecraftMixin.java#L21>) |
| `facet.vulkan.drawSite` | `DebugProps.bool` | [Lane2ImmediateRecorder.java:2918](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L2918>) |
| `facet.vulkan.drawSiteCensus` | `DebugProps.bool` | [Lane2ImmediateRecorder.java:19828](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L19828>) |
| `facet.vulkan.drawSiteFormat` | `Integer.getInteger` | [Lane2ImmediateRecorder.java:2922](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L2922>) |
| `facet.vulkan.drawSiteLines` | `Integer.getInteger` | [Lane2ImmediateRecorder.java:2902](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L2902>) |
| `facet.vulkan.drawSiteMinFrame` | `Long.getLong` | [Lane2ImmediateRecorder.java:2906](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L2906>) |
| `facet.vulkan.drawStateCensus` | `DebugProps.bool` | [Lane2ImmediateRecorder.java:3188](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L3188>) |
| `facet.vulkan.drawStateMinFrame` | `Long.getLong` | [Lane2ImmediateRecorder.java:3191](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L3191>) |
| `facet.vulkan.enqAll` | `DebugProps.bool` | [Lane2ImmediateRecorder.java:2895](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L2895>) |
| `facet.vulkan.enqFormat` | `Integer.getInteger` | [Lane2ImmediateRecorder.java:2898](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L2898>) |
| `facet.vulkan.entityCacheAudit` | `DebugProps.bool` | [EntityGatherCensus.java:25](<../forge122/src/main/java/org/soutalab/facet/impl/render/entity/EntityGatherCensus.java#L25>) |
| `facet.vulkan.entityGatherCensus` | `DebugProps.bool` | [EntityGatherCensus.java:24](<../forge122/src/main/java/org/soutalab/facet/impl/render/entity/EntityGatherCensus.java#L24>) |
| `facet.vulkan.entityGatherCensusEvery` | `Integer.getInteger` | [EntityGatherCensus.java:27](<../forge122/src/main/java/org/soutalab/facet/impl/render/entity/EntityGatherCensus.java#L27>) |
| `facet.vulkan.eventTrace` | `DebugProps.bool` | [FacetSdlEventTrace.java:16](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FacetSdlEventTrace.java#L16>) |
| `facet.vulkan.failAllocationAt` | `Integer.getInteger` | [VulkanAllocationFault.java:14](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanAllocationFault.java#L14>) |
| `facet.vulkan.failAllocationSite` | `System.getProperty` | [VulkanAllocationFault.java:24](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanAllocationFault.java#L24>) |
| `facet.vulkan.failDescriptorSetAt` | `Long.getLong` | [VulkanDescriptorFault.java:16](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanDescriptorFault.java#L16>) |
| `facet.vulkan.failDescriptorSetSite` | `System.getProperty` | [VulkanDescriptorFault.java:17](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanDescriptorFault.java#L17>) |
| `facet.vulkan.failDeviceLost` | `DebugProps.bool` | [FrameCoordinator.java:2492](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameCoordinator.java#L2492>) |
| `facet.vulkan.failFenceWait` | `DebugProps.bool` | [FrameCoordinator.java:2485](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameCoordinator.java#L2485>) |
| `facet.vulkan.failIdleAfter` | `Integer.getInteger` | [Lane2ImmediateRecorder.java:2604](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L2604>) |
| `facet.vulkan.failSubmitAt` | `Long.getLong` | [VulkanSubmitFault.java:15](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSubmitFault.java#L15>) |
| `facet.vulkan.failSubmitSite` | `System.getProperty` | [VulkanSubmitFault.java:16](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSubmitFault.java#L16>) |
| `facet.vulkan.failSubmits` | `Integer.getInteger` | [FrameCoordinator.java:81](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameCoordinator.java#L81>) |
| `facet.vulkan.failTextureUploadAt` | `Long.getLong` | [VulkanTextureFault.java:15](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureFault.java#L15>) |
| `facet.vulkan.failTextureUploadSite` | `System.getProperty` | [VulkanTextureFault.java:16](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureFault.java#L16>) |
| `facet.vulkan.flushEntryCensus` | `DebugProps.bool` | [Lane2ImmediateRecorder.java:4498](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L4498>) |
| `facet.vulkan.flushReasonCensus` | `DebugProps.bool` | [Lane2ImmediateRecorder.java:13152](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L13152>) |
| `facet.vulkan.fogCaptureLog` | `Integer.getInteger` | [Lane2ImmediateRecorder.java:5205](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L5205>) |
| `facet.vulkan.forceAcquireOutOfDate` | `DebugProps.bool` | [VulkanSwapchain.java:469](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L469>) |
| `facet.vulkan.forceNoTerrainCulling` | `DebugProps.bool` | [TerrainStatisticsReport.java:90](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TerrainStatisticsReport.java#L90>) |
| `facet.vulkan.forceNoTerrainStatistics` | `DebugProps.bool` | [TerrainStatisticsReport.java:89](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TerrainStatisticsReport.java#L89>) |
| `facet.vulkan.forceNoTimestamps` | `DebugProps.bool` | [FrameCoordinator.java:1653](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameCoordinator.java#L1653>) |
| `facet.vulkan.forceOutOfDate` | `DebugProps.bool` | [VulkanSwapchain.java:464](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L464>) |
| `facet.vulkan.fractionalPowGuard` | `System.getProperty` | [ModGlslTranslator.java:3734](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/shader/ModGlslTranslator.java#L3734>) |
| `facet.vulkan.fractionalPowGuard.census` | `DebugProps.bool` | [ModGlslTranslator.java:3739](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/shader/ModGlslTranslator.java#L3739>) |
| `facet.vulkan.frameArenaInitialIndexBytes` | `Long.getLong` | [VulkanFrameArena.java:58](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanFrameArena.java#L58>) |
| `facet.vulkan.frameArenaInitialVertexBytes` | `Long.getLong` | [VulkanFrameArena.java:56](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanFrameArena.java#L56>) |
| `facet.vulkan.frameAtWindowFrame` | `Long.getLong` | [Lane2ImmediateRecorder.java:17622](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L17622>) |
| `facet.vulkan.frameAtWindowLines` | `Integer.getInteger` | [Lane2ImmediateRecorder.java:17626](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L17626>) |
| `facet.vulkan.frameClearMark` | `DebugProps.bool` | [Lane2ImmediateRecorder.java:17601](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L17601>) |
| `facet.vulkan.frameRingSlotMiB` | `Integer.getInteger` | [FrameLinearRing.java:83](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/hal/FrameLinearRing.java#L83>) |
| `facet.vulkan.frameSignature` | `DebugProps.bool` | [Lane2ImmediateRecorder.java:19291](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L19291>) |
| `facet.vulkan.frameSlots` | `Integer.getInteger` | [FrameSubmissionScheduler.java:43](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameSubmissionScheduler.java#L43>) |
| `facet.vulkan.freshPresentSemaphores` | `DebugProps.bool` | [VulkanSwapchain.java:608](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L608>) |
| `facet.vulkan.glDrawWindowCensus` | `DebugProps.bool` | [GlDrawWindowCensus.java:57](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/GlDrawWindowCensus.java#L57>) |
| `facet.vulkan.groupBounds` | `DebugProps.bool` | [Lane2ImmediateRecorder.java:2729](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L2729>) |
| `facet.vulkan.groupBoundsCount` | `Integer.getInteger` | [Lane2ImmediateRecorder.java:2772](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L2772>) |
| `facet.vulkan.groupBoundsFormat` | `Integer.getInteger`, `System.getProperty` | [Lane2ImmediateRecorder.java:2732](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L2732>), [Lane2ImmediateRecorder.java:2749](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L2749>) |
| `facet.vulkan.groupBoundsGuiOnly` | `DebugProps.bool` | [Lane2ImmediateRecorder.java:2790](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L2790>) |
| `facet.vulkan.groupBoundsMinFrame` | `Long.getLong` | [Lane2ImmediateRecorder.java:2783](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L2783>) |
| `facet.vulkan.groupDecayCensus` | `DebugProps.bool` | [GroupDecayCensus.java:26](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/GroupDecayCensus.java#L26>) |
| `facet.vulkan.groupDecayCensusFrames` | `Integer.getInteger` | [GroupDecayCensus.java:28](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/GroupDecayCensus.java#L28>) |
| `facet.vulkan.handleLog` | `DebugProps.bool` | [VulkanGlTexture.java:1622](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L1622>) |
| `facet.vulkan.handoffTimings` | `DebugProps.bool` | [Lane2ImmediateRecorder.java:3544](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L3544>) |
| `facet.vulkan.hideExternalFdExtensions` | `DebugProps.bool` | [VulkanContext.java:112](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L112>) |
| `facet.vulkan.hudCaptureFrames` | `Integer.getInteger` | [Lane2ImmediateRecorder.java:2808](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L2808>) |
| `facet.vulkan.hudCaptureMinFrame` | `Long.getLong` | [Lane2ImmediateRecorder.java:2819](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L2819>) |
| `facet.vulkan.hudCensusFrames` | `Integer.getInteger` | [HudCensus.java:32](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/HudCensus.java#L32>) |
| `facet.vulkan.hudCensusMinFrame` | `Long.getLong` | [HudCensus.java:33](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/HudCensus.java#L33>) |
| `facet.vulkan.hudP0Frames` | `Integer.getInteger` | [Lane2ImmediateRecorder.java:2838](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L2838>) |
| `facet.vulkan.hudP0MinFrame` | `Long.getLong` | [Lane2ImmediateRecorder.java:2842](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L2842>) |
| `facet.vulkan.immediate` | `DebugProps.bool` | [Lane2ImmediateRecorder.java:1263](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L1263>) |
| `facet.vulkan.immediateBlendAlpha` | `System.getProperty` | [Lane2ImmediateRecorder.java:3685](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L3685>) |
| `facet.vulkan.immediateBlendEquation` | `System.getProperty` | [Lane2ImmediateRecorder.java:3688](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L3688>) |
| `facet.vulkan.immediateColorMask` | `System.getProperty` | [Lane2ImmediateRecorder.java:3691](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L3691>) |
| `facet.vulkan.immediateFogDistance` | `System.getProperty` | [ImmediateFogState.java:78](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ImmediateFogState.java#L78>) |
| `facet.vulkan.immediateFogLog` | `Integer.getInteger` | [ImmediateFogState.java:84](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ImmediateFogState.java#L84>) |
| `facet.vulkan.immediateFormats` | `System.getProperty` | [Lane2ImmediateRecorder.java:4108](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L4108>) |
| `facet.vulkan.immediateStateCalls` | `DebugProps.bool` | [ImmediateStatistics.java:646](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ImmediateStatistics.java#L646>) |
| `facet.vulkan.immediateWindows` | `DebugProps.bool` | [Lane2ImmediateRecorder.java:4190](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L4190>) |
| `facet.vulkan.layoutTrace` | `DebugProps.bool` | [VulkanGlTexture.java:4967](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L4967>) |
| `facet.vulkan.lightDiagnostics` | `DebugProps.bool` | [Lane2ImmediateRecorder.java:2626](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L2626>) |
| `facet.vulkan.matrixDiagnostics` | `DebugProps.bool` | [Lane2ImmediateRecorder.java:2714](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L2714>) |
| `facet.vulkan.matrixTrace` | `DebugProps.bool` | [Lane2ImmediateRecorder.java:6423](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L6423>), [FacetGllessHint.java:2310](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java#L2310>) |
| `facet.vulkan.mergeCensus` | `DebugProps.bool` | [Lane2ImmediateRecorder.java:19472](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L19472>) |
| `facet.vulkan.mergeCensusPipelines` | `DebugProps.bool` | [Lane2ImmediateRecorder.java:19553](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L19553>) |
| `facet.vulkan.mirrorDrawLog` | `Integer.getInteger` | [Lane2ImmediateRecorder.java:4658](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L4658>) |
| `facet.vulkan.mirrorDump` | `System.getProperty` | [VulkanGlTexture.java:140](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L140>) |
| `facet.vulkan.mirrorDumpIds` | `System.getProperty` | [VulkanGlTexture.java:145](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L145>) |
| `facet.vulkan.mirrorEncode` | `System.getProperty` | [VulkanGlTexture.java:225](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L225>) |
| `facet.vulkan.mirrorPoison` | `System.getProperty` | [VulkanGlTexture.java:169](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L169>) |
| `facet.vulkan.mirrorPoisonFlat` | `System.getProperty` | [VulkanGlTexture.java:181](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L181>) |
| `facet.vulkan.mirrorReachOverride` | `Integer.getInteger` | [VulkanTextureRegistry.java:290](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L290>) |
| `facet.vulkan.mirrorRefreshFrames` | `Integer.getInteger` | [FrameCoordinator.java:1862](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameCoordinator.java#L1862>) |
| `facet.vulkan.mirrorUploadLog` | `Integer.getInteger` | [VulkanGlTexture.java:109](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L109>) |
| `facet.vulkan.modelDrawOnlyList` | `Integer.getInteger` | [Lane2ImmediateRecorder.java:20535](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L20535>) |
| `facet.vulkan.modelMatrixLines` | `Integer.getInteger` | [Lane2ImmediateRecorder.java:19728](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L19728>) |
| `facet.vulkan.modelQuadLimit` | `Integer.getInteger` | [ModelGeometryCache.java:33](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ModelGeometryCache.java#L33>) |
| `facet.vulkan.modelSegmentRecords` | `System.getProperty` | [VulkanModelInstances.java:93](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanModelInstances.java#L93>) |
| `facet.vulkan.noMerge` | `DebugProps.bool` | [Lane2ImmediateRecorder.java:19582](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L19582>) |
| `facet.vulkan.nullRenderer` | `DebugProps.bool` | [NullRenderer.java:29](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/NullRenderer.java#L29>) |
| `facet.vulkan.paceToRefresh` | `System.getProperty` | [FacetFramePacing.java:48](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FacetFramePacing.java#L48>), [FacetFramePacing.java:63](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FacetFramePacing.java#L63>) |
| `facet.vulkan.packFaultInject` | `Integer.getInteger` | [ShaderPackRuntime.java:240](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/ShaderPackRuntime.java#L240>) |
| `facet.vulkan.packFinalPoison` | `System.getProperty` | [PackFinalPoison.java:83](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackFinalPoison.java#L83>) |
| `facet.vulkan.packFrameCorrespondence` | `DebugProps.bool` | [PackFrameCorrespondence.java:32](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackFrameCorrespondence.java#L32>) |
| `facet.vulkan.packPipelineRecord` | `DebugProps.bool` | [PackPipelineCreationLog.java:40](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackPipelineCreationLog.java#L40>) |
| `facet.vulkan.packetTimings` | `DebugProps.bool` | [PacketCost.java:29](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PacketCost.java#L29>) |
| `facet.vulkan.pairProbeClear` | `DebugProps.bool` | [Lane2ImmediateRecorder.java:17690](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L17690>) |
| `facet.vulkan.pipelineCache` | `System.getProperty` | [VulkanContext.java:114](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L114>) |
| `facet.vulkan.pipelineCacheFile` | `System.getProperty` | [VulkanContext.java:3713](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L3713>) |
| `facet.vulkan.pipelineCreateCensus` | `DebugProps.bool` | [PipelineCreateCensus.java:52](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PipelineCreateCensus.java#L52>) |
| `facet.vulkan.pipelineCreateCensusSlowMs` | `Long.getLong` | [PipelineCreateCensus.java:55](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PipelineCreateCensus.java#L55>) |
| `facet.vulkan.positionNormalDepthTest` | `System.getProperty` | [Lane2ImmediateRecorder.java:3675](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L3675>) |
| `facet.vulkan.prepareCacheBits` | `Integer.getInteger` | [Lane2ImmediateRecorder.java:15644](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L15644>) |
| `facet.vulkan.presentMarker` | `DebugProps.bool` | [VulkanSwapchain.java:462](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L462>) |
| `facet.vulkan.presentNoRecord` | `DebugProps.bool` | [VulkanSwapchain.java:606](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L606>) |
| `facet.vulkan.presentPatch` | `DebugProps.bool` | [Lane2ImmediateRecorder.java:17673](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L17673>) |
| `facet.vulkan.presentPatchLines` | `Integer.getInteger` | [Lane2ImmediateRecorder.java:17677](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L17677>) |
| `facet.vulkan.presentPatchMinPresent` | `Integer.getInteger` | [Lane2ImmediateRecorder.java:17681](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L17681>) |
| `facet.vulkan.presentUnbindFlushGuard` | `System.getProperty` | [Lane2ImmediateRecorder.java:14046](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L14046>) |
| `facet.vulkan.probeHighlight` | `DebugProps.bool` | [HighlightProbe.java:36](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/HighlightProbe.java#L36>) |
| `facet.vulkan.probeHighlightBorrow` | `DebugProps.bool` | [HighlightProbe.java:41](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/HighlightProbe.java#L41>) |
| `facet.vulkan.probeHighlightMinFrame` | `Long.getLong` | [HighlightProbe.java:38](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/HighlightProbe.java#L38>) |
| `facet.vulkan.pumpBeforePresent` | `DebugProps.bool` | [Lane2ImmediateRecorder.java:3479](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L3479>) |
| `facet.vulkan.pumpInRedirect` | `System.getProperty` | [MinecraftMixin.java:32](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/MinecraftMixin.java#L32>) |
| `facet.vulkan.readResolveLog` | `Integer.getInteger` | [TextureCopyService.java:194](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TextureCopyService.java#L194>) |
| `facet.vulkan.rebuildDescriptors` | `DebugProps.bool` | [Lane2ImmediateRecorder.java:17661](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L17661>) |
| `facet.vulkan.recordsDedicatedPool` | `DebugProps.bool` | [InstanceDataStore.java:374](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/InstanceDataStore.java#L374>) |
| `facet.vulkan.recordsRingSlotMiB` | `Integer.getInteger`, `System.getProperty` | [RecordsRing.java:71](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/hal/RecordsRing.java#L71>), [RecordsRing.java:92](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/hal/RecordsRing.java#L92>) |
| `facet.vulkan.referenceRender` | `DebugProps.bool` | [Lane2ImmediateRecorder.java:2631](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L2631>) |
| `facet.vulkan.refuseImmediateFormat` | `Integer.getInteger` | [Lane2ImmediateRecorder.java:4232](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L4232>) |
| `facet.vulkan.refuseTerrainPass` | `DebugProps.bool` | [Lane2ImmediateRecorder.java:4234](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L4234>) |
| `facet.vulkan.retireRecordingGuard` | `DebugProps.bool` | [Lane2ImmediateRecorder.java:16238](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L16238>) |
| `facet.vulkan.scratchZero` | `System.getProperty` | [Lane2ImmediateRecorder.java:4802](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L4802>) |
| `facet.vulkan.shaderModules` | `DebugProps.bool` | [SpirvShaders.java:34](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/SpirvShaders.java#L34>) |
| `facet.vulkan.skipAnimatedUploads` | `System.getProperty` | [Lane2ImmediateRecorder.java:5548](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L5548>) |
| `facet.vulkan.skipGlComposite` | `DebugProps.bool` | [Lane2ImmediateRecorder.java:4201](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L4201>) |
| `facet.vulkan.skipPresent` | `DebugProps.bool` | [FrameCoordinator.java:1834](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameCoordinator.java#L1834>) |
| `facet.vulkan.skipSelfComposite` | `System.getProperty` | [Lane2ImmediateRecorder.java:17654](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L17654>) |
| `facet.vulkan.skyCensus` | `DebugProps.bool` | [Lane2ImmediateRecorder.java:765](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L765>) |
| `facet.vulkan.skyCensusLines` | `Integer.getInteger` | [Lane2ImmediateRecorder.java:822](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L822>) |
| `facet.vulkan.skyFrameProbe` | `Long.getLong` | [Lane2ImmediateRecorder.java:880](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L880>) |
| `facet.vulkan.skyFrameProbeLimit` | `Integer.getInteger` | [Lane2ImmediateRecorder.java:883](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L883>) |
| `facet.vulkan.skyGroupLines` | `Integer.getInteger` | [Lane2ImmediateRecorder.java:847](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L847>) |
| `facet.vulkan.skyNoDepth` | `DebugProps.bool` | [Lane2ImmediateRecorder.java:794](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L794>) |
| `facet.vulkan.skyNoFog` | `DebugProps.bool` | [Lane2ImmediateRecorder.java:784](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L784>) |
| `facet.vulkan.skyPoison` | `DebugProps.bool` | [Lane2ImmediateRecorder.java:775](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L775>) |
| `facet.vulkan.splashCensus` | `DebugProps.bool` | [Lane2ImmediateRecorder.java:19482](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L19482>) |
| `facet.vulkan.swapchainImages` | `Integer.getInteger`, `System.getProperty` | [VulkanSwapchain.java:320](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L320>), [VulkanSwapchain.java:321](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L321>) |
| `facet.vulkan.targetCensus` | `DebugProps.bool` | [Lane2ImmediateRecorder.java:8002](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L8002>) |
| `facet.vulkan.targetFormatCensus` | `DebugProps.bool` | [CaptureUploadContext.java:27](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/CaptureUploadContext.java#L27>), [TargetFormatCensus.java:58](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TargetFormatCensus.java#L58>) |
| `facet.vulkan.targetFormatClass` | `System.getProperty` | [Lane2ImmediateRecorder.java:339](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L339>) |
| `facet.vulkan.targetImageLines` | `Integer.getInteger` | [Lane2ImmediateRecorder.java:7992](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L7992>) |
| `facet.vulkan.terrainShadow` | `System.getProperty` | [Lane2ImmediateRecorder.java:3813](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L3813>) |
| `facet.vulkan.terrainShadowDarkness` | `System.getProperty` | [Lane2ImmediateRecorder.java:3817](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L3817>) |
| `facet.vulkan.terrainStatistics` | `DebugProps.bool` | [TerrainStatisticsReport.java:88](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TerrainStatisticsReport.java#L88>) |
| `facet.vulkan.terrainToBoundTarget` | `System.getProperty` | [Lane2ImmediateRecorder.java:3729](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L3729>) |
| `facet.vulkan.textureDiagnostics` | `DebugProps.bool` | [Lane2ImmediateRecorder.java:2634](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L2634>), [VulkanGlTexture.java:131](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L131>) |
| `facet.vulkan.uiTest` | `DebugProps.bool` | [Lane2ImmediateRecorder.java:17591](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L17591>) |
| `facet.vulkan.unflushedTargetLog` | `Integer.getInteger` | [Lane2ImmediateRecorder.java:2393](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L2393>) |
| `facet.vulkan.uploadBudgetMiB` | `Long.getLong` | [VulkanContext.java:1092](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L1092>) |
| `facet.vulkan.uploadCallerId` | `Integer.getInteger` | [Lane2ImmediateRecorder.java:19696](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L19696>) |
| `facet.vulkan.uploadTrace` | `DebugProps.bool` | [VulkanContext.java:608](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L608>) |
| `facet.vulkan.upstreamArrivalCensus` | `DebugProps.bool` | [UpstreamArrivalCensus.java:30](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/UpstreamArrivalCensus.java#L30>) |
| `facet.vulkan.upstreamArrivalCensusFrames` | `Integer.getInteger` | [UpstreamArrivalCensus.java:32](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/UpstreamArrivalCensus.java#L32>) |
| `facet.vulkan.vertexDiagnostics` | `DebugProps.bool` | [FrameCoordinator.java:2415](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameCoordinator.java#L2415>) |
| `facet.vulkan.vsync` | `System.getProperty` | [VulkanSwapchain.java:308](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L308>) |
| `facet.vulkan.windowDiag` | `DebugProps.bool` | [Lane2ImmediateRecorder.java:3575](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L3575>) |
| `facet.vulkan.windowDrawLines` | `Integer.getInteger` | [Lane2ImmediateRecorder.java:2926](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L2926>) |
| `facet.vulkan.windowDrawMinFrame` | `Long.getLong` | [Lane2ImmediateRecorder.java:2930](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L2930>) |
| `facet.vulkan.windowSplit` | `DebugProps.bool` | [Lane2ImmediateRecorder.java:1740](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L1740>) |
| `facet.vulkan.worldMatrixCensus` | `DebugProps.bool` | [Lane2ImmediateRecorder.java:749](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L749>) |

## 文字列内マーカー

| マーカー | 位置 |
|---|---|
| `FACET_ACCEPTED` | [Lane2ImmediateRecorder.java:11546](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L11546>) |
| `FACET_ACCEPT_FLUSH` | [FramePassTimings.java:1141](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FramePassTimings.java#L1141>) |
| `FACET_ADOPT_PROBE` | [FramebufferMixin.java:237](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/FramebufferMixin.java#L237>) |
| `FACET_ALLOCATION_EXPERIMENT` | [VulkanContext.java:3684](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L3684>) |
| `FACET_ALLOCATION_FAULT` | [VulkanAllocationFault.java:46](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanAllocationFault.java#L46>), [VulkanAllocationFault.java:60](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanAllocationFault.java#L60>) |
| `FACET_ALL_BLOCKS` | [ValidationClient.java:4144](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L4144>) |
| `FACET_ANIM` | [Lane2ImmediateRecorder.java:5962](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L5962>) |
| `FACET_ANIMATION_BATCH_FAILURE` | [TextureAtlasMixin.java:179](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/features/textures/TextureAtlasMixin.java#L179>) |
| `FACET_ANIM_ANNOUNCE` | [Lane2ImmediateRecorder.java:5671](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L5671>) |
| `FACET_ANIM_TICK` | [TextureAtlasMixin.java:329](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/features/textures/TextureAtlasMixin.java#L329>) |
| `FACET_ANNOUNCE_EXTENT` | [VulkanTextureRegistry.java:1661](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L1661>) |
| `FACET_ARENA_FRAGMENTATION` | [VulkanArena.java:815](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanArena.java#L815>) |
| `FACET_ARENA_UPLOAD` | [VulkanArena.java:633](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanArena.java#L633>) |
| `FACET_ARENA_VERIFY` | [VulkanArena.java:848](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanArena.java#L848>), [VulkanArena.java:857](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanArena.java#L857>), [VulkanArena.java:868](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanArena.java#L868>) |
| `FACET_ARRIVALS` | [WorldVertexBufferUploaderMixin.java:350](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/WorldVertexBufferUploaderMixin.java#L350>) |
| `FACET_ATLAS_POISON` | [AtlasWriteJournal.java:261](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/AtlasWriteJournal.java#L261>), [AtlasWriteJournal.java:268](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/AtlasWriteJournal.java#L268>) |
| `FACET_ATLAS_READBACK` | [AtlasEstablishmentReadback.java:84](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/AtlasEstablishmentReadback.java#L84>), [AtlasEstablishmentReadback.java:92](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/AtlasEstablishmentReadback.java#L92>) |
| `FACET_ATLAS_READBACK_CELL` | [AtlasEstablishmentReadback.java:185](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/AtlasEstablishmentReadback.java#L185>) |
| `FACET_ATLAS_READBACK_CELLS` | [AtlasEstablishmentReadback.java:163](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/AtlasEstablishmentReadback.java#L163>) |
| `FACET_ATLAS_READBACK_LEVEL` | [AtlasEstablishmentReadback.java:132](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/AtlasEstablishmentReadback.java#L132>) |
| `FACET_AXIS_CELL_ESCAPE_CENSUS` | [ForgeBlockFaceData.java:568](<../forge122/src/main/java/org/soutalab/facet/forge/terrain/ForgeBlockFaceData.java#L568>) |
| `FACET_BACKEND_CALLS` | [BackendCallCounters.java:161](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendCallCounters.java#L161>) |
| `FACET_BACKEND_DELETE` | [VulkanBackendAdapter.java:1262](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanBackendAdapter.java#L1262>) |
| `FACET_BATCH_ROUTE` | [Lane2ImmediateRecorder.java:22780](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L22780>) |
| `FACET_BATCH_SITE` | [Lane2ImmediateRecorder.java:10168](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L10168>) |
| `FACET_BELT_RESCUE_CENSUS` | [ForgeBlockFaceData.java:627](<../forge122/src/main/java/org/soutalab/facet/forge/terrain/ForgeBlockFaceData.java#L627>) |
| `FACET_BIND_ENTRY` | [Lane2ImmediateRecorder.java:8754](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L8754>) |
| `FACET_BIND_PENDING` | [Lane2ImmediateRecorder.java:8767](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L8767>) |
| `FACET_BLIT_DEPTH` | [DirectGlCaptureEntry.java:1554](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java#L1554>) |
| `FACET_BLIT_UNSERVED` | [DirectGlCaptureEntry.java:1506](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java#L1506>) |
| `FACET_BLOCKLAYER` | [RenderGlobalMixin.java:221](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/terrain/RenderGlobalMixin.java#L221>) |
| `FACET_BORROW_BYPASS` | [PresentSwapchain.java:372](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PresentSwapchain.java#L372>) |
| `FACET_BOUNDARY_SLOW` | [FrameCoordinator.java:1925](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameCoordinator.java#L1925>) |
| `FACET_BOUNDARY_SPLIT` | [FrameCoordinator.java:1967](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameCoordinator.java#L1967>) |
| `FACET_BOUND_TARGET_CENSUS` | [Lane2ImmediateRecorder.java:3765](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L3765>) |
| `FACET_BOX_PRE` | [Lane2ImmediateRecorder.java:14812](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L14812>) |
| `FACET_BOX_PROBE` | [TextureCopyService.java:940](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TextureCopyService.java#L940>) |
| `FACET_BUFFER_CENSUS` | [FrameStatsReport.java:151](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameStatsReport.java#L151>) |
| `FACET_BUFFER_RETIRED` | [VulkanContext.java:6248](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L6248>), [VulkanContext.java:6651](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L6651>) |
| `FACET_CAMERA_EVENT_PROBE` | [CameraEventProbe.java:26](<../validation/client/src/main/java/org/soutalab/facet/validation/CameraEventProbe.java#L26>) |
| `FACET_CANCEL_NOT_CANCELLABLE` | [GlStateManagerMixin.java:86](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/GlStateManagerMixin.java#L86>) |
| `FACET_CANCEL_STATE` | [GlStateManagerMixin.java:74](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/GlStateManagerMixin.java#L74>) |
| `FACET_CAPS_PROBE` | [FacetGllessHint.java:61](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java#L61>), [FacetGllessHint.java:76](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java#L76>) |
| `FACET_CAPTURE` | [Lane2ImmediateRecorder.java:21025](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L21025>) |
| `FACET_CAPTURED_UPLOAD` | [VulkanGlTexture.java:1695](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L1695>) |
| `FACET_CAPTURE_ENTITY_HOLD` | [ValidationClient.java:7833](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L7833>) |
| `FACET_CAPTURE_MISS` | [VulkanGlTexture.java:1716](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L1716>) |
| `FACET_CAPTURE_TRACE` | [ValidationClient.java:6546](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L6546>) |
| `FACET_CHAIN_CLEAR` | [Lane2ImmediateRecorder.java:4597](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L4597>) |
| `FACET_CHAIN_FRAME_DUMP` | [CopyReadSide.java:602](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/CopyReadSide.java#L602>), [CopyReadSide.java:632](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/CopyReadSide.java#L632>) |
| `FACET_CHAIN_INPUT_FLUSH` | [VulkanBackendAdapter.java:824](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanBackendAdapter.java#L824>) |
| `FACET_CHAIN_INPUT_FLUSH_FAILED` | [VulkanBackendAdapter.java:800](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanBackendAdapter.java#L800>) |
| `FACET_CHAIN_PAIR_CLEAR` | [Lane2ImmediateRecorder.java:16625](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L16625>) |
| `FACET_CHAIN_PASS` | [Lane2ImmediateRecorder.java:159](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L159>), [Lane2ImmediateRecorder.java:182](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L182>), [Lane2ImmediateRecorder.java:239](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L239>), [Lane2ImmediateRecorder.java:277](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L277>) |
| `FACET_CHAIN_SKIP` | [ShaderGroupMixin.java:196](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/ShaderGroupMixin.java#L196>) |
| `FACET_CHANGE_DIM` | [EntityPlayerMPMixin.java:32](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/EntityPlayerMPMixin.java#L32>) |
| `FACET_CHURN` | [ValidationClient.java:13589](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L13589>) |
| `FACET_CLEANUP_RETIRED` | [VulkanContext.java:6081](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L6081>) |
| `FACET_CLEAR_LATCH` | [Lane2ImmediateRecorder.java:18861](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L18861>) |
| `FACET_CLIENT_CHUNKS` | [ValidationClient.java:5166](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L5166>) |
| `FACET_CLOUD_CELLS` | [ForgeCloudCellsMixin.java:184](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/ForgeCloudCellsMixin.java#L184>), [ForgeCloudCellsMixin.java:266](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/ForgeCloudCellsMixin.java#L266>) |
| `FACET_COMMAND_BUFFER_TARGETS` | [ValidationClient.java:3264](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L3264>) |
| `FACET_COMPACTED_BATCH` | [WorldVertexBufferUploaderMixin.java:429](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/WorldVertexBufferUploaderMixin.java#L429>) |
| `FACET_COMPOSITE_LAYOUT_REFUSED` | [WorldVertexBufferUploaderMixin.java:531](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/WorldVertexBufferUploaderMixin.java#L531>) |
| `FACET_COMPOSITE_REFUSED` | [NativeFramebufferCompositor.java:47](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/NativeFramebufferCompositor.java#L47>), [NativeFramebufferCompositor.java:97](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/NativeFramebufferCompositor.java#L97>), [WorldVertexBufferUploaderMixin.java:574](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/WorldVertexBufferUploaderMixin.java#L574>) |
| `FACET_COPY_CALLER` | [TextureCopyService.java:444](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TextureCopyService.java#L444>) |
| `FACET_COPY_IMAGE` | [CaptureUploadContext.java:338](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/CaptureUploadContext.java#L338>), [CaptureUploadContext.java:375](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/CaptureUploadContext.java#L375>) |
| `FACET_COPY_ORDER` | [TextureCopyService.java:584](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TextureCopyService.java#L584>) |
| `FACET_COPY_READ` | [TextureCopyService.java:1724](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TextureCopyService.java#L1724>) |
| `FACET_COPY_READ_FORMAT_REFUSED` | [TextureCopyService.java:1713](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TextureCopyService.java#L1713>) |
| `FACET_CRASH_BREADCRUMBS` | [CrashBreadcrumbs.java:277](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/CrashBreadcrumbs.java#L277>), [CrashBreadcrumbs.java:302](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/CrashBreadcrumbs.java#L302>), [FacetLogLimiter.java:76](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FacetLogLimiter.java#L76>) |
| `FACET_CRASH_CONTEXT` | [CrashBreadcrumbs.java:287](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/CrashBreadcrumbs.java#L287>) |
| `FACET_CRUMB` | [CrashBreadcrumbs.java:294](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/CrashBreadcrumbs.java#L294>), [FacetLogLimiter.java:76](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FacetLogLimiter.java#L76>) |
| `FACET_DEAD_TEXTURE_REFUSED` | [VulkanDescriptorWrites.java:50](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanDescriptorWrites.java#L50>) |
| `FACET_DEBUG_ANNOUNCE` | [Lane2ImmediateRecorder.java:20184](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L20184>), [Lane2ImmediateRecorder.java:20186](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L20186>), [Lane2ImmediateRecorder.java:20188](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L20188>) |
| `FACET_DEBUG_ATLAS_QUAD` | [Lane2ImmediateRecorder.java:20213](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L20213>), [Lane2ImmediateRecorder.java:20215](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L20215>) |
| `FACET_DEBUG_FULLSCREEN` | [PresentSwapchain.java:689](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PresentSwapchain.java#L689>) |
| `FACET_DEBUG_GROWTH` | [Lane2ImmediateRecorder.java:20163](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L20163>), [Lane2ImmediateRecorder.java:20166](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L20166>), [Lane2ImmediateRecorder.java:20168](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L20168>) |
| `FACET_DEBUG_MIRROR` | [Lane2ImmediateRecorder.java:20221](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L20221>), [Lane2ImmediateRecorder.java:20224](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L20224>), [Lane2ImmediateRecorder.java:20227](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L20227>), [Lane2ImmediateRecorder.java:20229](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L20229>) |
| `FACET_DEBUG_REPEAT` | [Lane2ImmediateRecorder.java:20141](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L20141>), [Lane2ImmediateRecorder.java:20144](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L20144>) |
| `FACET_DEBUG_RESIZE` | [Lane2ImmediateRecorder.java:3526](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L3526>) |
| `FACET_DELETE_SETTLED_SLOW` | [VulkanBackendAdapter.java:1224](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanBackendAdapter.java#L1224>) |
| `FACET_DEPTH_COPY` | [CopyReadSide.java:296](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/CopyReadSide.java#L296>) |
| `FACET_DEPTH_COPY_SKIPPED` | [FacetGllessHint.java:1702](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java#L1702>) |
| `FACET_DEPTH_END` | [TextureCopyService.java:677](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TextureCopyService.java#L677>) |
| `FACET_DEPTH_NOTE` | [Lane2ImmediateRecorder.java:7137](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L7137>) |
| `FACET_DEPTH_STAGE` | [TextureCopyService.java:908](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TextureCopyService.java#L908>) |
| `FACET_DESCRIPTOR_FAULT` | [VulkanDescriptorFault.java:56](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanDescriptorFault.java#L56>) |
| `FACET_DESCRIPTOR_VK_RESULT` | [VulkanImmediateTextureRecordsPipeline.java:886](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanImmediateTextureRecordsPipeline.java#L886>) |
| `FACET_DESC_LAYOUT_WRITE` | [VulkanDescriptorWrites.java:91](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanDescriptorWrites.java#L91>) |
| `FACET_DESC_POOL_DESTROYED_WHILE_RECORDING` | [VulkanContext.java:6010](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L6010>) |
| `FACET_DESC_WRITE` | [VulkanImmediateBlockRecordsPipeline.java:60](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanImmediateBlockRecordsPipeline.java#L60>), [VulkanImmediateItemRecordsPipeline.java:80](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanImmediateItemRecordsPipeline.java#L80>), [VulkanImmediateParticleRecordsPipeline.java:67](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanImmediateParticleRecordsPipeline.java#L67>), [VulkanImmediateTextureRecordsPipeline.java:68](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanImmediateTextureRecordsPipeline.java#L68>) |
| `FACET_DEVICE_CONTRACT` | [VulkanContext.java:4730](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L4730>) |
| `FACET_DEVICE_DESCRIPTOR_LIMITS` | [VulkanContext.java:5179](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L5179>) |
| `FACET_DEVICE_FEATURES` | [VulkanContext.java:5371](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L5371>) |
| `FACET_DEVICE_LOST` | [FrameCoordinator.java:2878](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameCoordinator.java#L2878>), [FrameCoordinator.java:2976](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameCoordinator.java#L2976>) |
| `FACET_DIM_ARRIVED` | [ValidationClient.java:4882](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L4882>) |
| `FACET_DIM_BACK_ARRIVED` | [ValidationClient.java:4899](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L4899>) |
| `FACET_DIM_CHANGE` | [ValidationClient.java:4979](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L4979>) |
| `FACET_DIM_GATE` | [ValidationClient.java:7713](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L7713>) |
| `FACET_DIM_GATE_WAIT` | [ValidationClient.java:7707](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L7707>) |
| `FACET_DIM_LEFT` | [ValidationClient.java:4990](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L4990>) |
| `FACET_DIM_PLACEMENT` | [ValidationClient.java:8926](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L8926>) |
| `FACET_DIM_PORTAL_ESCAPE` | [ValidationClient.java:5045](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L5045>) |
| `FACET_DIM_TRACE` | [ValidationClient.java:5001](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L5001>), [ValidationClient.java:8522](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L8522>) |
| `FACET_DIRECT_SUPPLY` | [Lane2ImmediateRecorder.java:5817](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L5817>) |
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
| `FACET_DRAW_BENCH` | [Lane2ImmediateRecorder.java:20250](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L20250>) |
| `FACET_DRAW_KEY_CENSUS` | [FrameStatsReport.java:179](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameStatsReport.java#L179>) |
| `FACET_DRAW_SITE` | [Lane2ImmediateRecorder.java:22708](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L22708>) |
| `FACET_DRAW_STATE` | [Lane2ImmediateRecorder.java:23121](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L23121>) |
| `FACET_DRIVER_INFO` | [VulkanContext.java:4873](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L4873>) |
| `FACET_DUMP_WRITE` | [VulkanSwapchain.java:722](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L722>) |
| `FACET_DYNAMIC_LIGHT_ITEM_SPAWNED` | [ValidationClient.java:4050](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L4050>) |
| `FACET_EFFECT_PAIR_SPAWNED` | [ValidationClient.java:3973](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L3973>) |
| `FACET_EMPTY_UPLOAD` | [WorldVertexBufferUploaderMixin.java:174](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/WorldVertexBufferUploaderMixin.java#L174>) |
| `FACET_ENTITIES_SPAWNED` | [ValidationClient.java:3907](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L3907>) |
| `FACET_ENTITIES_SPAWNED_AFTER_TRANSFER` | [ValidationClient.java:4938](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L4938>) |
| `FACET_ENTITIES_SPAWN_DEFERRED` | [ValidationClient.java:4948](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L4948>), [ValidationClient.java:5634](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L5634>) |
| `FACET_ENTITY_CACHE_MISMATCH` | [EntityGatherCensus.java:93](<../forge122/src/main/java/org/soutalab/facet/impl/render/entity/EntityGatherCensus.java#L93>) |
| `FACET_ENTITY_GATHER` | [EntityGatherCensus.java:99](<../forge122/src/main/java/org/soutalab/facet/impl/render/entity/EntityGatherCensus.java#L99>) |
| `FACET_ENTITY_INDEX_MISMATCH` | [EntityGatherCensus.java:62](<../forge122/src/main/java/org/soutalab/facet/impl/render/entity/EntityGatherCensus.java#L62>) |
| `FACET_ENTITY_REFUSED` | [Lane2ImmediateRecorder.java:11568](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L11568>) |
| `FACET_ENTITY_REFUSED_SITE` | [Lane2ImmediateRecorder.java:11576](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L11576>) |
| `FACET_EXTERNAL_DEPTH_IMAGE` | [VulkanTextureRegistry.java:795](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L795>) |
| `FACET_EXTERNAL_IMAGE` | [VulkanTextureRegistry.java:681](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L681>), [VulkanTextureRegistry.java:866](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L866>) |
| `FACET_EXT_ANSWER` | [FacetGllessHint.java:241](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java#L241>), [FacetGllessHint.java:1084](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java#L1084>) |
| `FACET_F3_EVENT` | [FacetF3Overlay.java:135](<../forge122/src/main/java/org/soutalab/facet/forge/ui/FacetF3Overlay.java#L135>) |
| `FACET_F3_SECTION` | [FacetF3Overlay.java:167](<../forge122/src/main/java/org/soutalab/facet/forge/ui/FacetF3Overlay.java#L167>) |
| `FACET_F3_SECTION_REBUILD` | [FacetF3Overlay.java:123](<../forge122/src/main/java/org/soutalab/facet/forge/ui/FacetF3Overlay.java#L123>) |
| `FACET_FBO_BIND` | [FramebufferMixin.java:157](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/FramebufferMixin.java#L157>) |
| `FACET_FBO_CENSUS` | [Lane2ImmediateRecorder.java:8235](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L8235>) |
| `FACET_FBO_DEPTH_PUBLISHED` | [Lane2ImmediateRecorder.java:8589](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L8589>) |
| `FACET_FBO_PUBLISH_REFUSED` | [Lane2ImmediateRecorder.java:8216](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L8216>), [Lane2ImmediateRecorder.java:8287](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L8287>), [Lane2ImmediateRecorder.java:8297](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L8297>), [Lane2ImmediateRecorder.java:8318](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L8318>), [Lane2ImmediateRecorder.java:8343](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L8343>), [Lane2ImmediateRecorder.java:8535](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L8535>), [Lane2ImmediateRecorder.java:8556](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L8556>), [Lane2ImmediateRecorder.java:8575](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L8575>), [Lane2ImmediateRecorder.java:8665](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L8665>), [Lane2ImmediateRecorder.java:8697](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L8697>) |
| `FACET_FBO_TARGET_ENSURED` | [Lane2ImmediateRecorder.java:8260](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L8260>) |
| `FACET_FBO_TEXTURE_PUBLISHED` | [Lane2ImmediateRecorder.java:8354](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L8354>), [Lane2ImmediateRecorder.java:8709](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L8709>) |
| `FACET_FENCE_TIMEOUT` | [FrameCoordinator.java:2869](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameCoordinator.java#L2869>), [FrameCoordinator.java:2905](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameCoordinator.java#L2905>), [FrameCoordinator.java:2968](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameCoordinator.java#L2968>), [FrameCoordinator.java:3000](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameCoordinator.java#L3000>) |
| `FACET_FIXTURE_FRAME` | [ValidationClient.java:7252](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L7252>), [ValidationClient.java:7266](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L7266>) |
| `FACET_FIXTURE_TICK` | [ValidationClient.java:4596](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L4596>) |
| `FACET_FLICKER` | [VulkanSwapchain.java:2395](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L2395>) |
| `FACET_FLICKER_ARMED` | [VulkanSwapchain.java:2355](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L2355>) |
| `FACET_FLUSH_REASONS` | [Lane2ImmediateRecorder.java:13231](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L13231>) |
| `FACET_FLUSH_SITES` | [Lane2ImmediateRecorder.java:17760](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L17760>) |
| `FACET_FLUSH_SOURCES` | [Lane2ImmediateRecorder.java:17772](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L17772>) |
| `FACET_FMT5_POS` | [Lane2ImmediateRecorder.java:10255](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L10255>) |
| `FACET_FMT5_SITE` | [Lane2ImmediateRecorder.java:10289](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L10289>) |
| `FACET_FMT5_VERTEX` | [Lane2ImmediateRecorder.java:10278](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L10278>) |
| `FACET_FN_CENSUS` | [DirectGlCaptureEntry.java:303](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java#L303>) |
| `FACET_FOG_CAPTURE` | [Lane2ImmediateRecorder.java:5220](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L5220>) |
| `FACET_FOG_FEED` | [ImmediateFogState.java:215](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ImmediateFogState.java#L215>) |
| `FACET_FOG_STATE` | [ImmediateFogState.java:355](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ImmediateFogState.java#L355>) |
| `FACET_FONTAPPEND` | [FontBatch.java:545](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FontBatch.java#L545>) |
| `FACET_FONT_FLUSH_REENTRY` | [FontBatch.java:861](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FontBatch.java#L861>) |
| `FACET_FONT_GLYPH` | [FacetFontGlyphCapture.java:1370](<../forge122/src/main/java/org/soutalab/facet/impl/font/FacetFontGlyphCapture.java#L1370>), [FacetFontGlyphCapture.java:1500](<../forge122/src/main/java/org/soutalab/facet/impl/font/FacetFontGlyphCapture.java#L1500>) |
| `FACET_FONT_GLYPH_CENSUS` | [Lane2ImmediateRecorder.java:9522](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L9522>), [Lane2ImmediateRecorder.java:9524](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L9524>) |
| `FACET_FONT_GLYPH_MATRIX` | [FacetFontGlyphCapture.java:1343](<../forge122/src/main/java/org/soutalab/facet/impl/font/FacetFontGlyphCapture.java#L1343>) |
| `FACET_FONT_GLYPH_REFUSED` | [FacetFontGlyphCapture.java:942](<../forge122/src/main/java/org/soutalab/facet/impl/font/FacetFontGlyphCapture.java#L942>), [FacetFontGlyphCapture.java:1482](<../forge122/src/main/java/org/soutalab/facet/impl/font/FacetFontGlyphCapture.java#L1482>) |
| `FACET_FONT_GLYPH_SUMMARY` | [FacetFontGlyphCapture.java:1582](<../forge122/src/main/java/org/soutalab/facet/impl/font/FacetFontGlyphCapture.java#L1582>) |
| `FACET_FONT_RETAINED_DROPPED` | [FontBatch.java:987](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FontBatch.java#L987>), [FontBatch.java:1027](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FontBatch.java#L1027>) |
| `FACET_FONT_RUN_CENSUS` | [Lane2ImmediateRecorder.java:9494](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L9494>) |
| `FACET_FONT_RUN_REFUSED` | [Lane2ImmediateRecorder.java:9411](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L9411>) |
| `FACET_FONT_STATE` | [FacetFontGlyphCapture.java:469](<../forge122/src/main/java/org/soutalab/facet/impl/font/FacetFontGlyphCapture.java#L469>), [FacetFontGlyphCapture.java:473](<../forge122/src/main/java/org/soutalab/facet/impl/font/FacetFontGlyphCapture.java#L473>) |
| `FACET_FONT_WITNESS_CENSUS` | [Lane2ImmediateRecorder.java:9506](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L9506>) |
| `FACET_FORMAT_SITE` | [WorldVertexBufferUploaderMixin.java:920](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/WorldVertexBufferUploaderMixin.java#L920>) |
| `FACET_FRAMEBUFFER_HINT_FAILED` | [Lane2ImmediateRecorder.java:1199](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L1199>) |
| `FACET_FRAME_AT_WINDOW` | [Lane2ImmediateRecorder.java:14578](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L14578>) |
| `FACET_FRAME_BASE` | [Lane2ImmediateRecorder.java:9213](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L9213>) |
| `FACET_FRAME_BUDGET` | [FrameBudgetTimings.java:682](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameBudgetTimings.java#L682>) |
| `FACET_FRAME_BUDGET_SUMMARY` | [FrameBudgetTimings.java:735](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameBudgetTimings.java#L735>), [FrameBudgetTimings.java:739](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameBudgetTimings.java#L739>) |
| `FACET_FRAME_CENSUS` | [FacetFrameRelease.java:150](<../forge122/src/main/java/org/soutalab/facet/impl/FacetFrameRelease.java#L150>) |
| `FACET_FRAME_FORMAT_MOVED` | [VulkanContext.java:1358](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L1358>) |
| `FACET_FRAME_PASS_SPLIT` | [FramePassTimings.java:1137](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FramePassTimings.java#L1137>) |
| `FACET_FRAME_QUEUED` | [FrameCoordinator.java:1406](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameCoordinator.java#L1406>) |
| `FACET_FRAME_RELEASE` | [FacetFrameRelease.java:176](<../forge122/src/main/java/org/soutalab/facet/impl/FacetFrameRelease.java#L176>) |
| `FACET_FRAME_STATS` | [FrameStatsReport.java:215](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameStatsReport.java#L215>) |
| `FACET_FRAME_TAIL` | [GameLoopTiming.java:154](<../forge122/src/main/java/org/soutalab/facet/impl/profile/GameLoopTiming.java#L154>) |
| `FACET_FRAME_TARGET_DEFERRED` | [CopyReadSide.java:1099](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/CopyReadSide.java#L1099>) |
| `FACET_FRAME_TICK_CONSTANTS` | [FramePassTimings.java:549](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FramePassTimings.java#L549>) |
| `FACET_FRAME_TICK_PASSES` | [FramePassTimings.java:632](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FramePassTimings.java#L632>) |
| `FACET_FRAME_TICK_PERCENTILES` | [FramePassTimings.java:539](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FramePassTimings.java#L539>) |
| `FACET_FRAME_TICK_SPLIT` | [GameLoopTiming.java:190](<../forge122/src/main/java/org/soutalab/facet/impl/profile/GameLoopTiming.java#L190>) |
| `FACET_FRAME_TICK_TAIL` | [FramePassTimings.java:600](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FramePassTimings.java#L600>) |
| `FACET_FREE_MEMORY_SLOW` | [VulkanContext.java:3620](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L3620>) |
| `FACET_FUNNEL_FIRST_RAISE` | [FacetLightCache.java:342](<../forge122/src/main/java/org/soutalab/facet/impl/FacetLightCache.java#L342>) |
| `FACET_FUNNEL_FIRST_SOURCE_HIT` | [FacetLightCache.java:333](<../forge122/src/main/java/org/soutalab/facet/impl/FacetLightCache.java#L333>) |
| `FACET_FUNNEL_FIRST_SOURCE_QUERY` | [FacetLightCache.java:324](<../forge122/src/main/java/org/soutalab/facet/impl/FacetLightCache.java#L324>) |
| `FACET_FUNNEL_NO_RAISE_YET` | [FacetLightCache.java:351](<../forge122/src/main/java/org/soutalab/facet/impl/FacetLightCache.java#L351>) |
| `FACET_FUNNEL_SUMMARY` | [FacetLightCache.java:218](<../forge122/src/main/java/org/soutalab/facet/impl/FacetLightCache.java#L218>), [FacetLightCache.java:296](<../forge122/src/main/java/org/soutalab/facet/impl/FacetLightCache.java#L296>) |
| `FACET_GAME_CLEAR` | [Lane2ImmediateRecorder.java:18559](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L18559>) |
| `FACET_GAME_CLEAR_ROUTE` | [Lane2ImmediateRecorder.java:18688](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L18688>) |
| `FACET_GATHER_FIRST` | [MinecraftDynamicLightService.java:177](<../forge122/src/main/java/org/soutalab/facet/forge/light/MinecraftDynamicLightService.java#L177>) |
| `FACET_GET_TEX_IMAGE` | [TextureCopyService.java:1389](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TextureCopyService.java#L1389>) |
| `FACET_GLDRAW_WINDOW_CENSUS` | [GlDrawWindowCensus.java:153](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/GlDrawWindowCensus.java#L153>) |
| `FACET_GLESS_INVALIDATE` | [Lane2ImmediateRecorder.java:6021](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L6021>) |
| `FACET_GLPROBE_DRAW_UV` | [GlProbeDrawUvLog.java:69](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/backend/GlProbeDrawUvLog.java#L69>) |
| `FACET_GLPROBE_DRAW_UV_CAP` | [GlProbeDrawUvLog.java:64](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/backend/GlProbeDrawUvLog.java#L64>) |
| `FACET_GLPROBE_FFP_MATRIX` | [FfpMatrixDump.java:225](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/ffp/FfpMatrixDump.java#L225>) |
| `FACET_GLPROBE_FFP_MATRIX_CAP` | [FfpMatrixDump.java:197](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/ffp/FfpMatrixDump.java#L197>) |
| `FACET_GLPROBE_LIST_COMPILE` | [GlProbeDiscriminatorLog.java:90](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/backend/GlProbeDiscriminatorLog.java#L90>) |
| `FACET_GLPROBE_LIST_COMPILE_CAP` | [GlProbeDiscriminatorLog.java:85](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/backend/GlProbeDiscriminatorLog.java#L85>) |
| `FACET_GLPROBE_LIST_PLAYBACK` | [GlProbeDiscriminatorLog.java:119](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/backend/GlProbeDiscriminatorLog.java#L119>) |
| `FACET_GLPROBE_LIST_PLAYBACK_CAP` | [GlProbeDiscriminatorLog.java:107](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/backend/GlProbeDiscriminatorLog.java#L107>) |
| `FACET_GLSTUB` | [DirectGlCaptureEntry.java:402](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java#L402>), [DirectGlCaptureEntry.java:405](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java#L405>), [FacetGllessHint.java:3615](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java#L3615>), [FacetGllessHint.java:3619](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java#L3619>), [FacetGllessNativeTransformer.java:152](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessNativeTransformer.java#L152>), [FacetGllessSdlSwapTransformer.java:49](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessSdlSwapTransformer.java#L49>), [FacetGllessSplashTransformer.java:81](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessSplashTransformer.java#L81>), [FacetGllessSplashTransformer.java:115](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessSplashTransformer.java#L115>), [FacetGllessWindowGlTransformer.java:125](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessWindowGlTransformer.java#L125>), [FacetGllessWindowTransformer.java:81](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessWindowTransformer.java#L81>), [FacetLoadingPlugin.java:63](<../forge122/src/main/java/org/soutalab/facet/core/FacetLoadingPlugin.java#L63>), [FacetMixinPlugin.java:53](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/FacetMixinPlugin.java#L53>), [FacetMixinPlugin.java:55](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/FacetMixinPlugin.java#L55>), [MinecraftMixin.java:447](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/MinecraftMixin.java#L447>), [MinecraftMixin.java:453](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/MinecraftMixin.java#L453>) |
| `FACET_GLUPERSPECTIVE` | [Lane2ImmediateRecorder.java:6335](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L6335>) |
| `FACET_GLUPERSPECTIVE_SKIP` | [Lane2ImmediateRecorder.java:6364](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L6364>) |
| `FACET_GLYPH` | [FacetFontGlyphCapture.java:674](<../forge122/src/main/java/org/soutalab/facet/impl/font/FacetFontGlyphCapture.java#L674>), [FacetFontGlyphCapture.java:762](<../forge122/src/main/java/org/soutalab/facet/impl/font/FacetFontGlyphCapture.java#L762>) |
| `FACET_GLYPHEND` | [FacetFontGlyphCapture.java:1163](<../forge122/src/main/java/org/soutalab/facet/impl/font/FacetFontGlyphCapture.java#L1163>) |
| `FACET_GL_CALLERS` | [FacetGllessHint.java:1633](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java#L1633>) |
| `FACET_GL_CONTEXT_TERMS` | [FacetGllessContextTermsTransformer.java:88](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessContextTermsTransformer.java#L88>), [FacetGllessHint.java:3578](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java#L3578>), [FacetGllessHint.java:3585](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java#L3585>), [FacetGllessHint.java:3591](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java#L3591>) |
| `FACET_GL_DISPATCH_FAILURE` | [DirectGlCaptureEntry.java:602](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java#L602>) |
| `FACET_GL_SURFACE` | [FacetGllessNativeTransformer.java:833](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessNativeTransformer.java#L833>) |
| `FACET_GL_SURFACE_DRAWING` | [FacetGllessNativeTransformer.java:863](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessNativeTransformer.java#L863>) |
| `FACET_GL_SURFACE_NOOP` | [FacetGllessNativeTransformer.java:902](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessNativeTransformer.java#L902>) |
| `FACET_GPU_VERTEX` | [FrameCoordinator.java:3354](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameCoordinator.java#L3354>) |
| `FACET_GREGTECH_STAGE` | [ValidationClient.java:15424](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L15424>) |
| `FACET_GROUPS` | [Lane2ImmediateRecorder.java:5910](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L5910>) |
| `FACET_GROUP_BOUNDS` | [BackendDiagnostics.java:1765](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendDiagnostics.java#L1765>) |
| `FACET_GROUP_CLOSE` | [Lane2ImmediateRecorder.java:17449](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L17449>) |
| `FACET_GROUP_COMPOSITION` | [FrameStatsReport.java:174](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameStatsReport.java#L174>), [Lane2ImmediateRecorder.java:22773](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L22773>) |
| `FACET_GROUP_DECAY` | [GroupDecayCensus.java:84](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/GroupDecayCensus.java#L84>) |
| `FACET_GROUP_DETAIL` | [BackendDiagnostics.java:1260](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendDiagnostics.java#L1260>) |
| `FACET_GROUP_SCISSOR` | [Lane2ImmediateRecorder.java:23056](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L23056>) |
| `FACET_GROUP_VIEWPORT` | [Lane2ImmediateRecorder.java:23081](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L23081>) |
| `FACET_GUEST_MIP_LEVEL_REFUSED` | [VulkanGlTexture.java:2288](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L2288>) |
| `FACET_GUI_CLICK_FAILED` | [ValidationClient.java:10491](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L10491>) |
| `FACET_GUI_DRAW_CENSUS` | [GuiDrawCensus.java:168](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/GuiDrawCensus.java#L168>), [GuiDrawCensus.java:192](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/GuiDrawCensus.java#L192>), [GuiDrawCensus.java:211](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/GuiDrawCensus.java#L211>) |
| `FACET_GUI_DRAW_CENSUS_FRAME` | [GuiDrawCensus.java:300](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/GuiDrawCensus.java#L300>) |
| `FACET_GVC_A4_PROBE` | [GvcA4Probe.java:38](<../validation/client/src/main/java/org/soutalab/facet/validation/GvcA4Probe.java#L38>), [GvcA4Probe.java:41](<../validation/client/src/main/java/org/soutalab/facet/validation/GvcA4Probe.java#L41>) |
| `FACET_HINT_DISPLAY_LISTS` | [FacetGllessHint.java:1628](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java#L1628>) |
| `FACET_HINT_MATRIXMODE` | [FacetGllessHint.java:2342](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java#L2342>) |
| `FACET_HUD_CENSUS` | [HudCensus.java:237](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/HudCensus.java#L237>), [HudCensus.java:240](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/HudCensus.java#L240>) |
| `FACET_HUD_GROUP` | [Lane2ImmediateRecorder.java:7769](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L7769>) |
| `FACET_HUD_P0` | [Lane2ImmediateRecorder.java:7835](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L7835>) |
| `FACET_HUD_P0_SUMMARY` | [Lane2ImmediateRecorder.java:7859](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L7859>) |
| `FACET_HURT_SPAWNED` | [ValidationClient.java:4079](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L4079>) |
| `FACET_ICONIFY` | [ValidationClient.java:5156](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L5156>) |
| `FACET_IDLE_CAP` | [FacetFramePacing.java:134](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FacetFramePacing.java#L134>) |
| `FACET_IMAGE_RELEASED` | [VulkanGlTexture.java:3442](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L3442>) |
| `FACET_IMGUNIT_ANSWER` | [DirectGlCaptureEntry.java:1478](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java#L1478>), [FacetGllessHint.java:1091](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java#L1091>) |
| `FACET_IMMEDIATE_DESCRIPTORS` | [VulkanImmediateItemRecordsPipeline.java:639](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanImmediateItemRecordsPipeline.java#L639>), [VulkanImmediateTextureRecordsPipeline.java:1209](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanImmediateTextureRecordsPipeline.java#L1209>) |
| `FACET_IMMEDIATE_ENQ` | [Lane2ImmediateRecorder.java:17337](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L17337>) |
| `FACET_IMMEDIATE_FOG` | [ImmediateFogState.java:342](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ImmediateFogState.java#L342>) |
| `FACET_INCOMPLETE_TEXTURE_BLACK` | [Lane2ImmediateRecorder.java:10525](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L10525>) |
| `FACET_INDIRECT_READBACK` | [Lane1TerrainFrontend.java:975](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/Lane1TerrainFrontend.java#L975>) |
| `FACET_INDIRECT_READBACK_SUMMARY` | [Lane1TerrainFrontend.java:939](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/Lane1TerrainFrontend.java#L939>) |
| `FACET_INVALIDATE_ORIGIN` | [Lane2ImmediateRecorder.java:5734](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L5734>) |
| `FACET_ITEM_GROUP` | [Lane2ImmediateRecorder.java:22135](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L22135>) |
| `FACET_ITEM_MESH` | [RenderItemMixin.java:238](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/RenderItemMixin.java#L238>) |
| `FACET_ITEM_MESH_EMPTY` | [RenderItemMixin.java:336](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/RenderItemMixin.java#L336>) |
| `FACET_K6` | [WorldVertexBufferUploaderMixin.java:467](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/WorldVertexBufferUploaderMixin.java#L467>) |
| `FACET_LANE1_ATLAS_SAMPLER` | [Lane1TerrainFrontend.java:2251](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/Lane1TerrainFrontend.java#L2251>) |
| `FACET_LANE1_SETUP_STATS` | [FacetTerrainDriver.java:822](<../forge122/src/main/java/org/soutalab/facet/forge/terrain/FacetTerrainDriver.java#L822>) |
| `FACET_LANE1_SINK` | [Lane1SinkTrace.java:290](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/Lane1SinkTrace.java#L290>) |
| `FACET_LARGE_MIRROR_REMOVED` | [VulkanTextureRegistry.java:2999](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L2999>) |
| `FACET_LARGE_WINDOWS` | [BackendDiagnostics.java:1294](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendDiagnostics.java#L1294>) |
| `FACET_LAYOUT_TRACE` | [VulkanGlTexture.java:5020](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L5020>), [VulkanGlTexture.java:5023](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L5023>), [VulkanGlTexture.java:5025](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L5025>) |
| `FACET_LIFECYCLE` | [VulkanTextureRegistry.java:1292](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L1292>), [VulkanTextureRegistry.java:2513](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L2513>) |
| `FACET_LIGHTCHAIN_BLOCK` | [LightChainDump.java:328](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/LightChainDump.java#L328>) |
| `FACET_LIGHTCHAIN_CAP` | [LightChainDump.java:203](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/LightChainDump.java#L203>) |
| `FACET_LIGHTCHAIN_GLSTATE` | [LightChainDump.java:351](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/LightChainDump.java#L351>) |
| `FACET_LIGHTCHAIN_LAYOUT` | [LightChainDump.java:229](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/LightChainDump.java#L229>) |
| `FACET_LIGHTCHAIN_LAYOUT_ASM` | [LightChainDump.java:564](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/LightChainDump.java#L564>) |
| `FACET_LIGHTCHAIN_LIGHT` | [LightChainDump.java:729](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/LightChainDump.java#L729>), [LightChainDump.java:771](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/LightChainDump.java#L771>) |
| `FACET_LIGHTCHAIN_SAMPLERS` | [LightChainDump.java:287](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/LightChainDump.java#L287>) |
| `FACET_LIGHTCHAIN_UV` | [LightChainDump.java:870](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/LightChainDump.java#L870>), [LightChainDump.java:918](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/LightChainDump.java#L918>) |
| `FACET_LIGHTCOORD` | [Lane2ImmediateRecorder.java:10258](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L10258>) |
| `FACET_LIGHTMAP` | [Lane2ImmediateRecorder.java:15126](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L15126>) |
| `FACET_LIGHTMAP_EXTENT` | [Lane2ImmediateRecorder.java:15116](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L15116>) |
| `FACET_LIGHTMAP_FAILURE` | [Lane2ImmediateRecorder.java:15205](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L15205>) |
| `FACET_LIGHTMAP_FALLBACK` | [Lane2ImmediateRecorder.java:15237](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L15237>) |
| `FACET_LIGHTMAP_READBACK` | [LightmapReadback.java:260](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/LightmapReadback.java#L260>) |
| `FACET_LIGHTMAP_READBACK_CAP` | [LightmapReadback.java:447](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/LightmapReadback.java#L447>) |
| `FACET_LIGHTMAP_READBACK_FORM` | [LightmapReadback.java:319](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/LightmapReadback.java#L319>) |
| `FACET_LIGHTMAP_READBACK_GRID` | [LightmapReadback.java:291](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/LightmapReadback.java#L291>) |
| `FACET_LIGHTMAP_READBACK_VS_CAPTURE` | [LightmapReadback.java:305](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/LightmapReadback.java#L305>), [LightmapReadback.java:577](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/LightmapReadback.java#L577>), [LightmapReadback.java:580](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/LightmapReadback.java#L580>) |
| `FACET_LIGHTMAP_STAGE` | [Lane2ImmediateRecorder.java:15271](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L15271>) |
| `FACET_LINE_NARROWED` | [Lane2ImmediateRecorder.java:10199](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L10199>) |
| `FACET_LINE_STREAM` | [LineStreamDump.java:61](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/LineStreamDump.java#L61>) |
| `FACET_LIT_FOG_SKIPPED` | [Lane2ImmediateRecorder.java:5353](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L5353>) |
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
| `FACET_MATRIX_DUMP` | [Lane2ImmediateRecorder.java:17321](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L17321>) |
| `FACET_MATRIX_NATIVE` | [FacetGllessHint.java:1345](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java#L1345>) |
| `FACET_MATRIX_TRACE` | [Lane2ImmediateRecorder.java:6454](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L6454>) |
| `FACET_MEMORY_PROFILE` | [VulkanContext.java:5365](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L5365>) |
| `FACET_MENU_GROUP` | [Lane2ImmediateRecorder.java:22143](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L22143>) |
| `FACET_MENU_REGION_GATE` | [ValidationClient.java:13027](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L13027>) |
| `FACET_MERGE_CENSUS` | [Lane2ImmediateRecorder.java:22793](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L22793>) |
| `FACET_MIRROR` | [VulkanGlTexture.java:1886](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L1886>) |
| `FACET_MIRROR_COVERAGE` | [VulkanGlTexture.java:2222](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L2222>) |
| `FACET_MIRROR_COVERAGE_PROGRESS` | [VulkanGlTexture.java:2552](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L2552>) |
| `FACET_MIRROR_DEFERRED` | [VulkanTextureRegistry.java:204](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L204>) |
| `FACET_MIRROR_DRAW` | [Lane2ImmediateRecorder.java:22153](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L22153>) |
| `FACET_MIRROR_DUMP` | [VulkanGlTexture.java:4009](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L4009>) |
| `FACET_MIRROR_LEVEL` | [VulkanGlTexture.java:4023](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L4023>) |
| `FACET_MIRROR_MATERIALIZED` | [VulkanTextureRegistry.java:1141](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L1141>) |
| `FACET_MIRROR_PATCH` | [VulkanTextureRegistry.java:2036](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L2036>) |
| `FACET_MIRROR_PATCH_BEYOND_MIRROR` | [VulkanGlTexture.java:2496](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L2496>) |
| `FACET_MIRROR_PATCH_REFUSED` | [VulkanGlTexture.java:2635](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L2635>) |
| `FACET_MIRROR_RECREATE` | [VulkanGlTexture.java:3567](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L3567>) |
| `FACET_MIRROR_SOURCE` | [VulkanTextureRegistry.java:2278](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L2278>) |
| `FACET_MIRROR_SOURCE_CAP` | [VulkanTextureRegistry.java:2266](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L2266>) |
| `FACET_MIRROR_UPLOAD` | [VulkanGlTexture.java:1790](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L1790>) |
| `FACET_MODELVIEW_EXACT` | [BackendDiagnostics.java:1553](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendDiagnostics.java#L1553>) |
| `FACET_MODEL_BOUNDS` | [ModelReplay.java:558](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ModelReplay.java#L558>) |
| `FACET_MODEL_BUILD` | [ModelGeometryCache.java:434](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ModelGeometryCache.java#L434>) |
| `FACET_MODEL_ENQ` | [ModelReplay.java:545](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ModelReplay.java#L545>) |
| `FACET_MODEL_ENTRY` | [ModelReplay.java:100](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ModelReplay.java#L100>) |
| `FACET_MODEL_FOG_TEST` | [ValidationClient.java:7231](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L7231>) |
| `FACET_MODEL_GROUPS` | [FacetModelBatchGroups.java:94](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FacetModelBatchGroups.java#L94>) |
| `FACET_MODEL_INSTANCES` | [ModelReplay.java:697](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ModelReplay.java#L697>), [ModelReplay.java:733](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ModelReplay.java#L733>) |
| `FACET_MODEL_LAYER` | [ModelReplay.java:298](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ModelReplay.java#L298>) |
| `FACET_MODEL_LIFECYCLE` | [ModelListLifecycleProbe.java:294](<../validation/client/src/main/java/org/soutalab/facet/validation/ModelListLifecycleProbe.java#L294>) |
| `FACET_MODEL_LIFECYCLE_SEQUENCE` | [ModelListLifecycleProbe.java:123](<../validation/client/src/main/java/org/soutalab/facet/validation/ModelListLifecycleProbe.java#L123>) |
| `FACET_MODEL_LIGHT` | [ModelReplay.java:769](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ModelReplay.java#L769>) |
| `FACET_MODEL_LIST_CLOSE` | [VulkanModelQuadCapture.java:370](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanModelQuadCapture.java#L370>) |
| `FACET_MODEL_LIST_OPEN` | [VulkanModelQuadCapture.java:348](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanModelQuadCapture.java#L348>) |
| `FACET_MODEL_MATRIX` | [ModelReplay.java:320](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ModelReplay.java#L320>) |
| `FACET_MODEL_MESH` | [VulkanDynamicMesh.java:1397](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanDynamicMesh.java#L1397>) |
| `FACET_MODEL_MESH_DISPLACED` | [VulkanDynamicMesh.java:1357](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanDynamicMesh.java#L1357>) |
| `FACET_MODEL_MISSING` | [ModelGeometryCache.java:355](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ModelGeometryCache.java#L355>), [ModelReplay.java:187](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ModelReplay.java#L187>) |
| `FACET_MODEL_OFFTARGET` | [ModelReplay.java:124](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ModelReplay.java#L124>) |
| `FACET_MODEL_OFFTARGET_BATCHES` | [ModelReplay.java:131](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ModelReplay.java#L131>) |
| `FACET_MODEL_OFFTARGET_FLUSH` | [ModelReplay.java:641](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ModelReplay.java#L641>) |
| `FACET_MODEL_PHASE` | [PatchGroups.java:233](<../facet-vulkan/src/main/java/org/soutalab/facet/patch/PatchGroups.java#L233>), [ModelPhaseTrace.java:169](<../forge122/src/main/java/org/soutalab/facet/impl/model/ModelPhaseTrace.java#L169>), [ModelPhaseTrace.java:171](<../forge122/src/main/java/org/soutalab/facet/impl/model/ModelPhaseTrace.java#L171>), [ModelPhaseTrace.java:173](<../forge122/src/main/java/org/soutalab/facet/impl/model/ModelPhaseTrace.java#L173>), [ModelPhaseTrace.java:175](<../forge122/src/main/java/org/soutalab/facet/impl/model/ModelPhaseTrace.java#L175>), [ModelPhaseTrace.java:177](<../forge122/src/main/java/org/soutalab/facet/impl/model/ModelPhaseTrace.java#L177>), [ModelPhaseTrace.java:179](<../forge122/src/main/java/org/soutalab/facet/impl/model/ModelPhaseTrace.java#L179>), [ModelPhaseTrace.java:181](<../forge122/src/main/java/org/soutalab/facet/impl/model/ModelPhaseTrace.java#L181>), [ModelPhaseTrace.java:183](<../forge122/src/main/java/org/soutalab/facet/impl/model/ModelPhaseTrace.java#L183>), [ModelPhaseTrace.java:185](<../forge122/src/main/java/org/soutalab/facet/impl/model/ModelPhaseTrace.java#L185>), [ModelPhaseTrace.java:187](<../forge122/src/main/java/org/soutalab/facet/impl/model/ModelPhaseTrace.java#L187>) |
| `FACET_MODEL_QUAD` | [VulkanModelQuadCapture.java:303](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanModelQuadCapture.java#L303>) |
| `FACET_MODEL_QUAD_REFUSALS` | [VulkanModelQuadCapture.java:485](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanModelQuadCapture.java#L485>) |
| `FACET_MODEL_QUAD_REFUSED` | [VulkanModelQuadCapture.java:478](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanModelQuadCapture.java#L478>) |
| `FACET_MODEL_QUAD_SOURCE` | [VulkanModelQuadCapture.java:498](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanModelQuadCapture.java#L498>) |
| `FACET_MODEL_RECORDED_REPLAY` | [ModelReplay.java:175](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ModelReplay.java#L175>) |
| `FACET_MODEL_RECORDS` | [VulkanModelInstances.java:402](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanModelInstances.java#L402>) |
| `FACET_MODEL_RECORDS_GROW` | [VulkanModelInstances.java:362](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanModelInstances.java#L362>) |
| `FACET_MODEL_RECORDS_GROW_FAILED` | [VulkanModelInstances.java:374](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanModelInstances.java#L374>) |
| `FACET_MODEL_STATE` | [ModelReplay.java:310](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ModelReplay.java#L310>) |
| `FACET_MOD_SHADERC_TIMEOUT` | [ModShaderCompiler.java:161](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/shader/ModShaderCompiler.java#L161>) |
| `FACET_MOUSEOVER` | [ValidationClient.java:15113](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L15113>) |
| `FACET_MULT_MATRIX` | [DirectGlCaptureEntry.java:2642](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java#L2642>) |
| `FACET_NATIVE_DEVICE` | [VulkanContext.java:4244](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L4244>) |
| `FACET_NATIVE_DRAW_REFUSED` | [FacetNativeDraw.java:102](<../forge122/src/main/java/org/soutalab/facet/core/FacetNativeDraw.java#L102>) |
| `FACET_NATIVE_PASS` | [NativePassRegistry.java:302](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/NativePassRegistry.java#L302>) |
| `FACET_NULLFORMAT` | [WorldVertexBufferUploaderMixin.java:368](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/WorldVertexBufferUploaderMixin.java#L368>), [WorldVertexBufferUploaderMixin.java:381](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/WorldVertexBufferUploaderMixin.java#L381>) |
| `FACET_NULL_RENDERER` | [NullRenderer.java:65](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/NullRenderer.java#L65>), [NullRenderer.java:74](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/NullRenderer.java#L74>) |
| `FACET_OCCLUDES_CENSUS` | [ForgeBlockFaceData.java:375](<../forge122/src/main/java/org/soutalab/facet/forge/terrain/ForgeBlockFaceData.java#L375>) |
| `FACET_OOD` | [Lane2ImmediateRecorder.java:8975](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L8975>) |
| `FACET_OPAQUE_COPY_PROBE` | [RawFboIdentityProbe.java:347](<../validation/client/src/main/java/org/soutalab/facet/validation/RawFboIdentityProbe.java#L347>) |
| `FACET_OPENGLYPH` | [FacetFontGlyphCapture.java:454](<../forge122/src/main/java/org/soutalab/facet/impl/font/FacetFontGlyphCapture.java#L454>) |
| `FACET_ORTHO` | [Lane2ImmediateRecorder.java:6156](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L6156>) |
| `FACET_OTHER_SPLIT` | [FrameBudgetTimings.java:634](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameBudgetTimings.java#L634>), [FrameBudgetTimings.java:649](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameBudgetTimings.java#L649>) |
| `FACET_OWNED_BUFFER` | [ClientArrayBufferOwnershipMixin.java:68](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/ClientArrayBufferOwnershipMixin.java#L68>), [ClientArrayBufferOwnershipMixin.java:80](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/ClientArrayBufferOwnershipMixin.java#L80>), [ClientArrayBufferOwnershipMixin.java:89](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/ClientArrayBufferOwnershipMixin.java#L89>) |
| `FACET_PACK_ATTACH_READBACK` | [PackAttachmentReadbackProbe.java:223](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackAttachmentReadbackProbe.java#L223>), [PackAttachmentReadbackProbe.java:600](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackAttachmentReadbackProbe.java#L600>), [PackAttachmentReadbackProbe.java:604](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackAttachmentReadbackProbe.java#L604>), [PackAttachmentReadbackProbe.java:617](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackAttachmentReadbackProbe.java#L617>) |
| `FACET_PACK_ATTACH_READBACK_PAIR` | [PackAttachmentReadbackProbe.java:691](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackAttachmentReadbackProbe.java#L691>) |
| `FACET_PACK_FRAME` | [PackFrameCorrespondence.java:104](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackFrameCorrespondence.java#L104>) |
| `FACET_PACK_PIPELINE_ENTRY` | [PackPipelineFactory.java:520](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackPipelineFactory.java#L520>), [PackPipelineFactory.java:565](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackPipelineFactory.java#L565>) |
| `FACET_PACK_PIPELINE_RETURN` | [PackPipelineFactory.java:496](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackPipelineFactory.java#L496>), [PackPipelineFactory.java:575](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackPipelineFactory.java#L575>) |
| `FACET_PACK_STATE` | [ShaderPackRuntime.java:97](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/ShaderPackRuntime.java#L97>) |
| `FACET_PACK_UNSUPPLIED_UNIFORMS` | [FacetPackCompiler.java:522](<../facet-vulkan/src/main/java/org/soutalab/facet/shader/compiler/FacetPackCompiler.java#L522>) |
| `FACET_PAIR_CLEAR_REFUSED` | [Lane2ImmediateRecorder.java:19058](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L19058>) |
| `FACET_PAIR_PROBE_CLEAR` | [Lane2ImmediateRecorder.java:16907](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L16907>) |
| `FACET_PAIR_SKIP` | [PresentSwapchain.java:1660](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PresentSwapchain.java#L1660>) |
| `FACET_PASS_GPU` | [GpuPassTimingReport.java:84](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/GpuPassTimingReport.java#L84>) |
| `FACET_PASS_GPU_MARKS` | [GpuPassTimingReport.java:87](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/GpuPassTimingReport.java#L87>) |
| `FACET_PATCH_ESSENTIAL` | [PatchErrorRecorder.java:98](<../facet-vulkan/src/main/java/org/soutalab/facet/patch/PatchErrorRecorder.java#L98>) |
| `FACET_PATCH_IGNORED` | [PatchLedger.java:178](<../facet-vulkan/src/main/java/org/soutalab/facet/patch/PatchLedger.java#L178>), [PatchLedger.java:182](<../facet-vulkan/src/main/java/org/soutalab/facet/patch/PatchLedger.java#L182>), [PatchLedger.java:185](<../facet-vulkan/src/main/java/org/soutalab/facet/patch/PatchLedger.java#L185>), [PatchLedger.java:202](<../facet-vulkan/src/main/java/org/soutalab/facet/patch/PatchLedger.java#L202>), [PatchLedger.java:208](<../facet-vulkan/src/main/java/org/soutalab/facet/patch/PatchLedger.java#L208>) |
| `FACET_PATCH_QUARANTINED` | [PatchErrorRecorder.java:110](<../facet-vulkan/src/main/java/org/soutalab/facet/patch/PatchErrorRecorder.java#L110>) |
| `FACET_PATCH_RECORD_FAILED` | [PatchErrorRecorder.java:114](<../facet-vulkan/src/main/java/org/soutalab/facet/patch/PatchErrorRecorder.java#L114>) |
| `FACET_PATCH_REGISTERED` | [FacetMixinPlugin.java:211](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/FacetMixinPlugin.java#L211>) |
| `FACET_PATCH_REJECTED` | [VulkanTextureRegistry.java:2059](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L2059>) |
| `FACET_PATCH_SKIPPED` | [PatchLedger.java:270](<../facet-vulkan/src/main/java/org/soutalab/facet/patch/PatchLedger.java#L270>), [PatchLedger.java:273](<../facet-vulkan/src/main/java/org/soutalab/facet/patch/PatchLedger.java#L273>), [PatchLedger.java:276](<../facet-vulkan/src/main/java/org/soutalab/facet/patch/PatchLedger.java#L276>) |
| `FACET_PATCH_TABLE` | [PatchLedger.java:306](<../facet-vulkan/src/main/java/org/soutalab/facet/patch/PatchLedger.java#L306>), [FacetMixinPlugin.java:166](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/FacetMixinPlugin.java#L166>), [FacetMixinPlugin.java:173](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/FacetMixinPlugin.java#L173>), [FacetMixinPlugin.java:219](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/FacetMixinPlugin.java#L219>) |
| `FACET_PBO_REFUSED` | [DirectGlCaptureEntry.java:1599](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java#L1599>), [TextureCaptureStore.java:936](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TextureCaptureStore.java#L936>) |
| `FACET_PBO_UPLOAD` | [TextureCaptureStore.java:734](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TextureCaptureStore.java#L734>) |
| `FACET_PBR_COMPANION_BUDGET_REFUSAL` | [AtlasPbrCompanionComposer.java:355](<../forge122/src/main/java/org/soutalab/facet/forge/terrain/AtlasPbrCompanionComposer.java#L355>) |
| `FACET_PBR_COMPANION_FAILURE` | [TextureAtlasMixin.java:98](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/features/textures/TextureAtlasMixin.java#L98>) |
| `FACET_PICTURE_IDENTITY` | [ValidationClient.java:9721](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L9721>), [ValidationClient.java:9865](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L9865>) |
| `FACET_PIPELINE_CACHE` | [VulkanContext.java:3733](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L3733>), [VulkanContext.java:3752](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L3752>), [VulkanContext.java:3788](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L3788>) |
| `FACET_PIPELINE_CREATE` | [FacetLogLimiter.java:76](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FacetLogLimiter.java#L76>), [VulkanContext.java:3478](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L3478>) |
| `FACET_PIPELINE_CREATE_CENSUS` | [PipelineCreateCensus.java:176](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PipelineCreateCensus.java#L176>) |
| `FACET_PIPELINE_DESTROYED_WHILE_RECORDING` | [VulkanContext.java:5983](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L5983>) |
| `FACET_PIPELINE_SLOW` | [VulkanContext.java:3488](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L3488>) |
| `FACET_POINT_NARROWED` | [Lane2ImmediateRecorder.java:10227](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L10227>) |
| `FACET_PORTAL_RING` | [PortalRingTrace.java:196](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PortalRingTrace.java#L196>), [PortalRingTrace.java:205](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PortalRingTrace.java#L205>), [PortalRingTrace.java:226](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PortalRingTrace.java#L226>), [PortalRingTrace.java:249](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PortalRingTrace.java#L249>), [PortalRingTrace.java:290](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PortalRingTrace.java#L290>), [PortalRingTrace.java:327](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PortalRingTrace.java#L327>), [PortalRingTrace.java:354](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PortalRingTrace.java#L354>), [PortalRingTrace.java:387](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PortalRingTrace.java#L387>), [PortalRingTrace.java:391](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PortalRingTrace.java#L391>) |
| `FACET_POSITIONTEX_REFUSED` | [WorldVertexBufferUploaderMixin.java:567](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/WorldVertexBufferUploaderMixin.java#L567>) |
| `FACET_POSITION_NORMAL_REFUSED` | [WorldVertexBufferUploaderMixin.java:548](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/WorldVertexBufferUploaderMixin.java#L548>) |
| `FACET_POSITION_REFUSED` | [WorldVertexBufferUploaderMixin.java:538](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/WorldVertexBufferUploaderMixin.java#L538>) |
| `FACET_POSTPROCESS` | [ValidationClient.java:6799](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L6799>) |
| `FACET_POW_GUARD_CENSUS` | [ModGlslTranslator.java:3786](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/shader/ModGlslTranslator.java#L3786>) |
| `FACET_PRESENT` | [FacetLogLimiter.java:76](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FacetLogLimiter.java#L76>), [PresentSwapchain.java:758](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PresentSwapchain.java#L758>) |
| `FACET_PRESENTED_DUMP_HELD` | [PresentSwapchain.java:108](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PresentSwapchain.java#L108>) |
| `FACET_PRESENTED_IMAGE` | [ValidationClient.java:12446](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L12446>) |
| `FACET_PRESENT_COUNTER_RESTART` | [ValidationClient.java:5275](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L5275>) |
| `FACET_PRESENT_DIAGNOSTICS_FAILED` | [VulkanSwapchain.java:2252](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L2252>) |
| `FACET_PRESENT_INTERVAL` | [FrameBudgetTimings.java:408](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameBudgetTimings.java#L408>) |
| `FACET_PRESENT_INTERVAL_SUMMARY` | [FrameBudgetTimings.java:718](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameBudgetTimings.java#L718>) |
| `FACET_PRESENT_MODE` | [VulkanSwapchain.java:3466](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L3466>) |
| `FACET_PRESENT_MODE_REQUEST` | [VulkanSwapchain.java:217](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L217>), [VulkanSwapchain.java:258](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L258>), [VulkanSwapchain.java:284](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L284>) |
| `FACET_PRESENT_PATCH` | [PresentSwapchain.java:878](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PresentSwapchain.java#L878>) |
| `FACET_PRESENT_SELECTION_REFUSED` | [VulkanContext.java:4095](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L4095>) |
| `FACET_PRESENT_SLOW` | [PresentSwapchain.java:727](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PresentSwapchain.java#L727>) |
| `FACET_PRESENT_TIMING` | [VulkanSwapchain.java:1664](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L1664>) |
| `FACET_PREWARM_TEARDOWN` | [VulkanContext.java:3851](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L3851>) |
| `FACET_PROBE_BORROW` | [HighlightProbe.java:166](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/HighlightProbe.java#L166>) |
| `FACET_PROBE_DRAW` | [HighlightProbe.java:128](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/HighlightProbe.java#L128>) |
| `FACET_PROBE_POISON` | [HighlightProbe.java:99](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/HighlightProbe.java#L99>) |
| `FACET_PROJ_PROBE` | [Lane2ImmediateRecorder.java:17280](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L17280>) |
| `FACET_PUBLISH_FRAME_DEPTH_TEXTURE_REFUSED` | [Lane2ImmediateRecorder.java:8614](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L8614>) |
| `FACET_PUBLISH_FRAME_TEXTURE_REFUSED` | [Lane2ImmediateRecorder.java:8427](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L8427>) |
| `FACET_PUBLISH_REGISTRY_REFUSED` | [Lane2ImmediateRecorder.java:8639](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L8639>) |
| `FACET_RAW_ATTACH` | [FacetGllessHint.java:2202](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java#L2202>) |
| `FACET_RAW_ATTACH_RELATCH` | [Lane2ImmediateRecorder.java:7271](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L7271>) |
| `FACET_RAW_BIND_GAME_FRAMEBUFFER` | [Lane2ImmediateRecorder.java:7328](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L7328>) |
| `FACET_RAW_BIND_REGISTER` | [Lane2ImmediateRecorder.java:7352](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L7352>) |
| `FACET_RAW_DEPTH_REGISTER` | [Lane2ImmediateRecorder.java:7427](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L7427>) |
| `FACET_RAW_FBO` | [DirectGlCaptureEntry.java:2738](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java#L2738>) |
| `FACET_RAW_FBO_ADOPTED` | [Lane2ImmediateRecorder.java:8049](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L8049>), [Lane2ImmediateRecorder.java:8076](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L8076>) |
| `FACET_RAW_FBO_DEPTH` | [DirectGlCaptureEntry.java:2705](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java#L2705>) |
| `FACET_RAW_FBO_ID_PROBE` | [RawFboIdentityProbe.java:38](<../validation/client/src/main/java/org/soutalab/facet/validation/RawFboIdentityProbe.java#L38>), [RawFboIdentityProbe.java:272](<../validation/client/src/main/java/org/soutalab/facet/validation/RawFboIdentityProbe.java#L272>) |
| `FACET_RAW_FBO_LEVEL` | [DirectGlCaptureEntry.java:2693](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java#L2693>) |
| `FACET_READBACK_PHASES` | [VulkanSwapchain.java:904](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L904>) |
| `FACET_READBACK_QUARANTINED` | [VulkanContext.java:292](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L292>) |
| `FACET_READ_PIXELS` | [DirectGlCaptureEntry.java:1581](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java#L1581>), [DirectGlCaptureEntry.java:1590](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java#L1590>), [DirectGlCaptureEntry.java:1637](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java#L1637>), [DirectGlCaptureEntry.java:1644](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java#L1644>), [TextureCopyService.java:1239](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TextureCopyService.java#L1239>) |
| `FACET_READ_PIXELS_ENTRY` | [DirectGlCaptureEntry.java:1566](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java#L1566>) |
| `FACET_READ_PIXELS_WINDOW` | [TextureCopyService.java:1231](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TextureCopyService.java#L1231>) |
| `FACET_READ_RESOLVE` | [TextureCopyService.java:1082](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TextureCopyService.java#L1082>) |
| `FACET_READ_VIRGIN_PAIR` | [TextureCopyService.java:1069](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TextureCopyService.java#L1069>) |
| `FACET_RECORD` | [BackendDiagnostics.java:43](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendDiagnostics.java#L43>) |
| `FACET_REFUSALS_BY_FORMAT` | [WorldVertexBufferUploaderMixin.java:277](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/WorldVertexBufferUploaderMixin.java#L277>) |
| `FACET_REGISTRY_TEXTURE` | [VulkanImmediateTextureRecordsPipeline.java:858](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanImmediateTextureRecordsPipeline.java#L858>) |
| `FACET_RENDERENTITIES` | [RenderGlobalAnchorMixin.java:129](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/terrain/RenderGlobalAnchorMixin.java#L129>) |
| `FACET_RENDERERLESS_ENTITY_SPAWNED` | [ValidationClient.java:4107](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L4107>) |
| `FACET_REPLACE_DROP` | [Lane2ImmediateRecorder.java:14320](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L14320>) |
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
| `FACET_SAMPLER` | [VulkanGlTexture.java:3550](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L3550>) |
| `FACET_SAMPLER_ANISOTROPY` | [VulkanGlTexture.java:3119](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L3119>) |
| `FACET_SAMPLER_FILTER` | [VulkanGlTexture.java:3125](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L3125>) |
| `FACET_SAMPLER_REACH` | [VulkanGlTexture.java:3189](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L3189>) |
| `FACET_SDL_EVENT` | [FacetSdlEventTrace.java:37](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FacetSdlEventTrace.java#L37>), [FacetSdlEventTrace.java:42](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FacetSdlEventTrace.java#L42>) |
| `FACET_SDL_LOG` | [FacetSdlLogTransformer.java:70](<../forge122/src/main/java/org/soutalab/facet/core/FacetSdlLogTransformer.java#L70>), [FacetSdlLogTransformer.java:75](<../forge122/src/main/java/org/soutalab/facet/core/FacetSdlLogTransformer.java#L75>) |
| `FACET_SELECTION_MATRIX` | [SelectionMatrixDump.java:118](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/SelectionMatrixDump.java#L118>) |
| `FACET_SELECTION_MATRIX_MISSING` | [SelectionMatrixDump.java:106](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/SelectionMatrixDump.java#L106>) |
| `FACET_SHADER_MODULE` | [SpirvShaders.java:240](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/SpirvShaders.java#L240>) |
| `FACET_SHADER_PROGRAM_REFUSED` | [Lane2ImmediateRecorder.java:11585](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L11585>) |
| `FACET_SHADER_PROGRAM_REFUSED_SITE` | [Lane2ImmediateRecorder.java:11594](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L11594>) |
| `FACET_SHADOW_STAGE` | [ValidationClient.java:15159](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L15159>) |
| `FACET_SHARED_DEPTH` | [Lane2ImmediateRecorder.java:16456](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L16456>) |
| `FACET_SHARED_DEPTH_CLEAR_REFUSED` | [Lane2ImmediateRecorder.java:18008](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L18008>) |
| `FACET_SHARED_LAYOUT` | [VulkanGlTexture.java:1484](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L1484>), [VulkanGlTexture.java:1524](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L1524>) |
| `FACET_SHARED_LAYOUT_ABANDON` | [VulkanGlTexture.java:701](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L701>), [VulkanGlTexture.java:793](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L793>) |
| `FACET_SHARED_LAYOUT_COMMIT` | [VulkanGlTexture.java:753](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L753>) |
| `FACET_SHARED_LAYOUT_DECLARED` | [VulkanGlTexture.java:826](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L826>) |
| `FACET_SHARED_LAYOUT_UNBOUND` | [VulkanGlTexture.java:969](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L969>) |
| `FACET_SIGN_TEXT_CACHE` | [SignTextCache.java:64](<../forge122/src/main/java/org/soutalab/facet/impl/render/producer/SignTextCache.java#L64>) |
| `FACET_SKIP_DECISION` | [VulkanTextureRegistry.java:1229](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L1229>) |
| `FACET_SKY_DRAW` | [Lane2ImmediateRecorder.java:22560](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L22560>) |
| `FACET_SKY_FAN` | [Lane2ImmediateRecorder.java:9106](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L9106>) |
| `FACET_SKY_FRAME` | [Lane2ImmediateRecorder.java:9093](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L9093>) |
| `FACET_SKY_FRAME_PROBE` | [Lane2ImmediateRecorder.java:9045](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L9045>) |
| `FACET_SKY_GROUP` | [Lane2ImmediateRecorder.java:9117](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L9117>) |
| `FACET_SKY_PRESENT_PROBE` | [PresentSwapchain.java:928](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PresentSwapchain.java#L928>) |
| `FACET_SLOTDUMP` | [VulkanTextureRegistry.java:435](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L435>), [VulkanTextureRegistry.java:442](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L442>), [VulkanTextureRegistry.java:535](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L535>) |
| `FACET_SLOT_WAIT` | [FrameCoordinator.java:897](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameCoordinator.java#L897>) |
| `FACET_SPLASH_FLIP` | [Lane2ImmediateRecorder.java:14600](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L14600>) |
| `FACET_SPLASH_HANDLES` | [Lane2ImmediateRecorder.java:14713](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L14713>), [Lane2ImmediateRecorder.java:14718](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L14718>) |
| `FACET_SPLASH_HOOK` | [MinecraftMixin.java:328](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/MinecraftMixin.java#L328>), [MinecraftMixin.java:346](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/MinecraftMixin.java#L346>), [MinecraftMixin.java:362](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/MinecraftMixin.java#L362>), [MinecraftMixin.java:366](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/MinecraftMixin.java#L366>), [ValidationClient.java:9510](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L9510>) |
| `FACET_SPLASH_PAIRPOST` | [Lane2ImmediateRecorder.java:14626](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L14626>) |
| `FACET_SPLASH_PROBE` | [Lane2ImmediateRecorder.java:14780](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L14780>) |
| `FACET_SRC` | [VulkanGlTexture.java:3846](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L3846>), [VulkanGlTexture.java:3963](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L3963>) |
| `FACET_STAGE_DUMP` | [TextureCopyService.java:872](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TextureCopyService.java#L872>) |
| `FACET_STAGE_QUARANTINED` | [StageGate.java:195](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/StageGate.java#L195>) |
| `FACET_STAGING_RELEASED` | [VulkanGlTexture.java:4902](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L4902>) |
| `FACET_STALE_COLOR_TEXTURE` | [Lane2ImmediateRecorder.java:8125](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L8125>) |
| `FACET_STALL` | [FrameCoordinator.java:1809](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameCoordinator.java#L1809>) |
| `FACET_SUBMIT_FAULT` | [VulkanSubmitFault.java:41](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSubmitFault.java#L41>) |
| `FACET_SURFACE_WAYLAND` | [VulkanSwapchain.java:1158](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L1158>) |
| `FACET_SURFACE_WIN32` | [VulkanSwapchain.java:1099](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L1099>) |
| `FACET_SWAPCHAIN` | [VulkanSwapchain.java:3575](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L3575>) |
| `FACET_SWAPCHAIN_ACQUIRE_ABANDONED` | [VulkanSwapchain.java:3078](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L3078>) |
| `FACET_SWAPCHAIN_DRAIN_UNCONFIRMED` | [VulkanSwapchain.java:3107](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L3107>) |
| `FACET_SWAPCHAIN_FAILED` | [PresentSwapchain.java:318](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PresentSwapchain.java#L318>) |
| `FACET_SWAPCHAIN_IMAGE_INIT` | [VulkanSwapchain.java:3737](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L3737>), [VulkanSwapchain.java:3749](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L3749>), [VulkanSwapchain.java:3761](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L3761>) |
| `FACET_SWAPCHAIN_INIT` | [VulkanSwapchain.java:3631](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L3631>) |
| `FACET_SWAPPOINT` | [MinecraftMixin.java:644](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/MinecraftMixin.java#L644>) |
| `FACET_SWAPPOINT_EXCEPTION` | [VulkanBackendAdapter.java:876](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanBackendAdapter.java#L876>) |
| `FACET_TARGET_FORMAT` | [TargetFormatCensus.java:270](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TargetFormatCensus.java#L270>) |
| `FACET_TARGET_IMAGE` | [Lane2ImmediateRecorder.java:7890](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L7890>) |
| `FACET_TEARDOWN` | [VulkanBackendAdapter.java:1415](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanBackendAdapter.java#L1415>), [VulkanContext.java:3204](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L3204>), [VulkanContext.java:3288](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L3288>), [VulkanContext.java:3327](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L3327>) |
| `FACET_TERRAIN_DEPTH_TARGET_DRAW` | [Lane2ImmediateRecorder.java:18254](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L18254>) |
| `FACET_TERRAIN_STATS` | [TerrainStatisticsReport.java:170](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TerrainStatisticsReport.java#L170>) |
| `FACET_TEXTURE_DELETED` | [CaptureUploadContext.java:224](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/CaptureUploadContext.java#L224>) |
| `FACET_TEXTURE_DIAG` | [CopyReadSide.java:1311](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/CopyReadSide.java#L1311>) |
| `FACET_TEXTURE_FAULT` | [VulkanTextureFault.java:98](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureFault.java#L98>) |
| `FACET_TEXTURE_IMAGE` | [BackendDiagnostics.java:1207](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendDiagnostics.java#L1207>) |
| `FACET_TEXTURE_RESPECIFIED` | [CaptureUploadContext.java:116](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/CaptureUploadContext.java#L116>) |
| `FACET_TEXTURE_SITE` | [WorldVertexBufferUploaderMixin.java:944](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/WorldVertexBufferUploaderMixin.java#L944>) |
| `FACET_TEXUNIT_ANSWER` | [DirectGlCaptureEntry.java:1470](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java#L1470>) |
| `FACET_TEX_COPY` | [CaptureUploadContext.java:295](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/CaptureUploadContext.java#L295>) |
| `FACET_TEX_COPY_SERVED` | [TextureCopyService.java:804](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TextureCopyService.java#L804>) |
| `FACET_TEX_PARAM` | [TextureParameterRecord.java:156](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TextureParameterRecord.java#L156>) |
| `FACET_TEX_PARAM_QUERY` | [TextureParameterRecord.java:287](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TextureParameterRecord.java#L287>) |
| `FACET_TEX_VERTICES` | [BackendDiagnostics.java:1241](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendDiagnostics.java#L1241>) |
| `FACET_TICK_SPLIT` | [TickTimings.java:361](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TickTimings.java#L361>), [TickTimings.java:376](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TickTimings.java#L376>) |
| `FACET_TICK_SPLIT2` | [TickTimings.java:365](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TickTimings.java#L365>), [TickTimings.java:419](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TickTimings.java#L419>) |
| `FACET_TRANSFORM_CENSUS` | [FacetGllessHint.java:1630](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java#L1630>) |
| `FACET_UNIT_BIND` | [Lane2ImmediateState.java:1011](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/lane2/Lane2ImmediateState.java#L1011>) |
| `FACET_UNIT_SWITCH` | [Lane2ImmediateState.java:1153](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/lane2/Lane2ImmediateState.java#L1153>) |
| `FACET_UNKNOWN_IDENTITY_MIRROR` | [Lane2ImmediateRecorder.java:15484](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L15484>) |
| `FACET_UNKNOWN_SYMBOLS` | [DirectGlCaptureEntry.java:301](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java#L301>) |
| `FACET_UNMAPPED` | [Lane2ImmediateRecorder.java:10401](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L10401>), [WorldVertexBufferUploaderMixin.java:354](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/WorldVertexBufferUploaderMixin.java#L354>) |
| `FACET_UNMAPPED_LAYOUT` | [Lane2ImmediateRecorder.java:10402](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L10402>), [WorldVertexBufferUploaderMixin.java:798](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/WorldVertexBufferUploaderMixin.java#L798>) |
| `FACET_UNMAPPED_REFUSED` | [WorldVertexBufferUploaderMixin.java:558](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/WorldVertexBufferUploaderMixin.java#L558>) |
| `FACET_UNSUPPORTED_INSTANCED` | [FacetGllessHint.java:1759](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java#L1759>), [FacetGllessNativeTransformer.java:911](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessNativeTransformer.java#L911>) |
| `FACET_UPLOAD_CALLER` | [TextureUtilMixin.java:181](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/TextureUtilMixin.java#L181>) |
| `FACET_UPLOAD_EXTENT` | [VulkanGlTexture.java:4716](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L4716>) |
| `FACET_UPLOAD_FLUSH` | [VulkanContext.java:5914](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L5914>) |
| `FACET_UPSTREAM` | [UpstreamArrivalCensus.java:144](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/UpstreamArrivalCensus.java#L144>) |
| `FACET_VALIDATION` | [ValidationSupport.java:97](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ValidationSupport.java#L97>) |
| `FACET_VALIDATION_UNAVAILABLE` | [VulkanContext.java:3952](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L3952>), [VulkanContext.java:3961](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L3961>) |
| `FACET_VERIFY` | [BackendReport.java:35](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendReport.java#L35>), [FacetF3Overlay.java:100](<../forge122/src/main/java/org/soutalab/facet/forge/ui/FacetF3Overlay.java#L100>) |
| `FACET_VULKAN` | [FacetPackCompiler.java:576](<../facet-vulkan/src/main/java/org/soutalab/facet/shader/compiler/FacetPackCompiler.java#L576>) |
| `FACET_VULKAN_DEVICE_LOST` | [VulkanContext.java:2527](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L2527>), [VulkanContext.java:2687](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L2687>), [VulkanContext.java:3113](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L3113>), [VulkanContext.java:3125](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L3125>), [VulkanContext.java:3172](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L3172>), [VulkanContext.java:3180](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L3180>), [VulkanContext.java:3228](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L3228>), [VulkanContext.java:3233](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L3233>), [VulkanContext.java:3249](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L3249>), [VulkanContext.java:3257](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L3257>) |
| `FACET_WAIT_CENSUS` | [VulkanContext.java:3138](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L3138>), [VulkanContext.java:3161](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L3161>), [VulkanContext.java:3265](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L3265>) |
| `FACET_WARM_WINDOW` | [ValidationClient.java:4580](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L4580>), [ValidationClient.java:4584](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L4584>) |
| `FACET_WINDOW` | [FacetWindow.java:69](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FacetWindow.java#L69>), [FacetWindow.java:118](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FacetWindow.java#L118>), [FacetWindow.java:125](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FacetWindow.java#L125>) |
| `FACET_WINDOW_CENSUS` | [BackendDiagnostics.java:1276](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendDiagnostics.java#L1276>) |
| `FACET_WINDOW_DESCRIPTORS` | [BackendDiagnostics.java:1515](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendDiagnostics.java#L1515>) |
| `FACET_WINDOW_DRAW` | [BackendDiagnostics.java:1289](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendDiagnostics.java#L1289>), [Lane2ImmediateRecorder.java:16867](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L16867>) |
| `FACET_WINDOW_GL` | [FacetGllessHint.java:1538](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java#L1538>), [FacetGllessHint.java:1636](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java#L1636>) |
| `FACET_WINDOW_IMAGES` | [BackendDiagnostics.java:1513](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendDiagnostics.java#L1513>) |
| `FACET_WINDOW_IMAGE_MEANS` | [BackendDiagnostics.java:1511](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendDiagnostics.java#L1511>) |
| `FACET_WINDOW_ORDER` | [Lane2ImmediateRecorder.java:14510](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L14510>) |
| `FACET_WINDOW_PIPELINES` | [BackendDiagnostics.java:1551](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendDiagnostics.java#L1551>) |
| `FACET_WINDOW_RENDERER` | [MinecraftMixin.java:567](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/MinecraftMixin.java#L567>), [MinecraftMixin.java:573](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/MinecraftMixin.java#L573>), [MinecraftMixin.java:593](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/MinecraftMixin.java#L593>) |
| `FACET_WINDOW_SITE` | [Lane2ImmediateRecorder.java:20350](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L20350>) |
| `FACET_WINDOW_SIZE_CHANGED` | [ValidationClient.java:9241](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L9241>) |
| `FACET_WINDOW_SPLIT` | [Lane2ImmediateRecorder.java:9648](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L9648>) |
| `FACET_WINDOW_STATE` | [BackendDiagnostics.java:1583](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendDiagnostics.java#L1583>) |
| `FACET_WINDOW_TEXMATRIX` | [BackendDiagnostics.java:1493](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendDiagnostics.java#L1493>) |
| `FACET_WINDOW_TILE_OFFSETS` | [BackendDiagnostics.java:1473](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendDiagnostics.java#L1473>) |
| `FACET_WINDOW_VERTEX_ALPHA` | [BackendDiagnostics.java:1478](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendDiagnostics.java#L1478>) |
| `FACET_WINDOW_VERTICES` | [BackendDiagnostics.java:1474](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendDiagnostics.java#L1474>) |
| `FACET_WORLD_ENTRY` | [FacetWorldEntryWatch.java:34](<../forge122/src/main/java/org/soutalab/facet/core/FacetWorldEntryWatch.java#L34>) |
| `FACET_WORLD_MATRIX` | [Lane2ImmediateRecorder.java:5275](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L5275>) |
| `FACET_WORLD_START` | [ValidationClient.java:9002](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L9002>) |
| `FACET_ZERO_HANDLE` | [VulkanGlTexture.java:2880](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L2880>) |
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
| `bundle-mirror` | 2 | `FACET_MIRROR_SOURCE rows` | マーカー | [VulkanTextureRegistry.java:2278](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L2278>) |
| `bundle-mirror` | 2 | `facet.debug.mirrorSourceWatch` | プロパティ | [VulkanTextureRegistry.java:338](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L338>) |
| `bundle-verify-core` | 1 | `FACET_VERIFY terminal census` | マーカー | [BackendReport.java:35](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendReport.java#L35>), [FacetF3Overlay.java:100](<../forge122/src/main/java/org/soutalab/facet/forge/ui/FacetF3Overlay.java#L100>) |
| `bundle-verify-core` | 1 | `VUID` | 読み出し |  |
| `bundle-verify-core` | 1 | `facet-validation.json` | 読み出し |  |
