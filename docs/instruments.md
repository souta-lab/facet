# Facet 計器索引（自動生成）

生成: `python3 scripts/instrument-index.py`。手で編集しない。

システムプロパティの読み取りキー **64 個**／文字列内マーカー **594 個**。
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
| [facet.debug](#group-facet-debug) | 34 |
| [facet.dynamicLights](#group-facet-dynamicLights) | 1 |
| [facet.f3](#group-facet-f3) | 1 |
| [facet.glless](#group-facet-glless) | 1 |
| [facet.lane1](#group-facet-lane1) | 2 |
| [facet.patch](#group-facet-patch) | 2 |
| [facet.releaseTextureCpuData](#group-facet-releaseTextureCpuData) | 1 |
| [facet.shaderc](#group-facet-shaderc) | 1 |
| [facet.spirvCache](#group-facet-spirvCache) | 2 |
| [facet.terrain](#group-facet-terrain) | 1 |
| [facet.validation](#group-facet-validation) | 1 |
| [facet.vulkan](#group-facet-vulkan) | 16 |

<a id="group-facet-allowCompetitors"></a>
## `facet.allowCompetitors.*`

| キー | 読み取りAPI | 位置 |
|---|---|---|
| `facet.allowCompetitors` | `DebugProps.bool` | [FacetCompetitors.java:133](<../forge122/src/main/java/org/soutalab/facet/core/FacetCompetitors.java#L133>) |

<a id="group-facet-debug"></a>
## `facet.debug.*`

| キー | 読み取りAPI | 位置 |
|---|---|---|
| `facet.debug.atlasPoisonCells` | `System.getProperty` | [AtlasWriteJournal.java:224](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/AtlasWriteJournal.java#L224>) |
| `facet.debug.atlasPoisonRepeat` | `Boolean.getBoolean` | [AtlasWriteJournal.java:202](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/AtlasWriteJournal.java#L202>) |
| `facet.debug.bindlessSlotDump` | `System.getProperty` | [Lane2ImmediateRecorder.java:21111](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L21111>), [VulkanTextureRegistry.java:425](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L425>), [BindlessTextureBinding.java:60](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/bindless/BindlessTextureBinding.java#L60>) |
| `facet.debug.faceTableWatch` | `System.getProperty` | [FaceTableCensus.java:66](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FaceTableCensus.java#L66>) |
| `facet.debug.flickerArm` | `DebugProps.bool`, `System.getProperty` | [VulkanSwapchain.java:577](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L577>), [VulkanSwapchain.java:2517](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L2517>) |
| `facet.debug.flickerDump` | `DebugProps.bool` | [VulkanSwapchain.java:513](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L513>) |
| `facet.debug.flickerSample` | `DebugProps.bool` | [VulkanSwapchain.java:509](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L509>) |
| `facet.debug.glprobeDrawUv` | `DebugProps.bool` | [GlProbeDrawUvLog.java:40](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/backend/GlProbeDrawUvLog.java#L40>) |
| `facet.debug.groupCensus` | `DebugProps.bool` | [Lane2ImmediateRecorder.java:19571](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L19571>) |
| `facet.debug.guiDrawCensus` | `DebugProps.bool` | [GuiDrawCensus.java:94](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/GuiDrawCensus.java#L94>) |
| `facet.debug.indirectGateDump` | `DebugProps.bool` | [IndirectGateDump.java:60](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/backend/IndirectGateDump.java#L60>) |
| `facet.debug.indirectGateDumpLimit` | `Integer.getInteger` | [IndirectGateDump.java:49](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/backend/IndirectGateDump.java#L49>) |
| `facet.debug.lane1SinkTrace` | `System.getProperty` | [Lane1SinkTrace.java:59](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/Lane1SinkTrace.java#L59>), [Lane1SinkTrace.java:384](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/Lane1SinkTrace.java#L384>) |
| `facet.debug.lightLevelDump` | `DebugProps.bool` | [LightLevelDump.java:95](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/backend/LightLevelDump.java#L95>) |
| `facet.debug.lightLevelDumpLimit` | `Integer.getInteger` | [LightLevelDump.java:72](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/backend/LightLevelDump.java#L72>) |
| `facet.debug.lineNoDepth` | `DebugProps.bool` | [Lane2ImmediateRecorder.java:809](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L809>) |
| `facet.debug.lineStreamDump` | `DebugProps.bool` | [LineStreamDump.java:39](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/LineStreamDump.java#L39>) |
| `facet.debug.logLinesPerTag` | `Integer.getInteger`, `System.getProperty` | [FacetLogLimiter.java:36](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FacetLogLimiter.java#L36>), [FacetLogLimiter.java:52](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FacetLogLimiter.java#L52>), [FacetLogLimiter.java:62](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FacetLogLimiter.java#L62>) |
| `facet.debug.ltCacheProbe` | `System.getProperty` | [LittleTilesTerrainAdapter.java:60](<../forge122/src/main/java/org/soutalab/facet/impl/compat/littletiles/LittleTilesTerrainAdapter.java#L60>) |
| `facet.debug.mirrorSourceLogLimit` | `Integer.getInteger` | [VulkanTextureRegistry.java:334](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L334>) |
| `facet.debug.mirrorSourceWatch` | `System.getProperty` | [VulkanTextureRegistry.java:344](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L344>) |
| `facet.debug.modelPerCommandDraw` | `DebugProps.bool` | [VulkanModelInstances.java:114](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanModelInstances.java#L114>) |
| `facet.debug.packAttachmentReadback` | `DebugProps.bool` | [PackAttachmentReadbackProbe.java:202](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackAttachmentReadbackProbe.java#L202>) |
| `facet.debug.packAttachmentReadbackDumpLimit` | `Integer.getInteger` | [PackAttachmentReadbackProbe.java:211](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackAttachmentReadbackProbe.java#L211>) |
| `facet.debug.packAttachmentReadbackFrame` | `Integer.getInteger` | [PackAttachmentReadbackProbe.java:209](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackAttachmentReadbackProbe.java#L209>) |
| `facet.debug.packAttachmentReadbackFrames` | `Integer.getInteger` | [PackAttachmentReadbackProbe.java:210](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackAttachmentReadbackProbe.java#L210>) |
| `facet.debug.packAttachmentReadbackPoints` | `System.getProperty` | [PackAttachmentReadbackProbe.java:208](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackAttachmentReadbackProbe.java#L208>) |
| `facet.debug.packAttachmentReadbackRegions` | `System.getProperty` | [PackAttachmentReadbackProbe.java:207](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackAttachmentReadbackProbe.java#L207>) |
| `facet.debug.packAttachmentReadbackTargets` | `System.getProperty` | [PackAttachmentReadbackProbe.java:206](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackAttachmentReadbackProbe.java#L206>) |
| `facet.debug.periodicLogs` | `DebugProps.bool`, `System.getProperty` | [PeriodicLog.java:14](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PeriodicLog.java#L14>), [PeriodicLog.java:34](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PeriodicLog.java#L34>) |
| `facet.debug.probes` | `System.getProperty` | [FacetDebugFlags.java:138](<../facet-core/src/main/java/org/soutalab/facet/core/FacetDebugFlags.java#L138>) |
| `facet.debug.quadCensusSections` | `System.getProperty` | [SectionQuadCensus.java:105](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/SectionQuadCensus.java#L105>) |
| `facet.debug.sampledTexelCapture` | `System.getProperty` | [SampledTexelCapture.java:69](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/SampledTexelCapture.java#L69>) |
| `facet.debug.skipDrawCalls` | `DebugProps.bool` | [VulkanDynamicMesh.java:861](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanDynamicMesh.java#L861>) |

<a id="group-facet-dynamicLights"></a>
## `facet.dynamicLights.*`

| キー | 読み取りAPI | 位置 |
|---|---|---|
| `facet.dynamicLights` | `System.getProperty` | [MinecraftDynamicLightService.java:48](<../forge122/src/main/java/org/soutalab/facet/forge/light/MinecraftDynamicLightService.java#L48>) |

<a id="group-facet-f3"></a>
## `facet.f3.*`

| キー | 読み取りAPI | 位置 |
|---|---|---|
| `facet.f3.fullSummary` | `DebugProps.bool`, `System.getProperty` | [FacetF3Overlay.java:37](<../forge122/src/main/java/org/soutalab/facet/forge/ui/FacetF3Overlay.java#L37>), [FacetF3Overlay.java:72](<../forge122/src/main/java/org/soutalab/facet/forge/ui/FacetF3Overlay.java#L72>) |

<a id="group-facet-glless"></a>
## `facet.glless.*`

| キー | 読み取りAPI | 位置 |
|---|---|---|
| `facet.glless.census` | `DebugProps.bool` | [FacetGllessNativeTransformer.java:687](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessNativeTransformer.java#L687>) |

<a id="group-facet-lane1"></a>
## `facet.lane1.*`

| キー | 読み取りAPI | 位置 |
|---|---|---|
| `facet.lane1.gpuCull` | `System.getProperty` | [Lane1TerrainFrontend.java:381](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/Lane1TerrainFrontend.java#L381>) |
| `facet.lane1.hiZ` | `System.getProperty` | [Lane1TerrainFrontend.java:383](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/Lane1TerrainFrontend.java#L383>) |

<a id="group-facet-patch"></a>
## `facet.patch.*`

| キー | 読み取りAPI | 位置 |
|---|---|---|
| `facet.patch.census` | `DebugProps.bool` | [PatchLedger.java:134](<../facet-vulkan/src/main/java/org/soutalab/facet/patch/PatchLedger.java#L134>) |
| `facet.patch.file` | `System.getProperty` | [PatchLedger.java:130](<../facet-vulkan/src/main/java/org/soutalab/facet/patch/PatchLedger.java#L130>) |

<a id="group-facet-releaseTextureCpuData"></a>
## `facet.releaseTextureCpuData.*`

| キー | 読み取りAPI | 位置 |
|---|---|---|
| `facet.releaseTextureCpuData` | `DebugProps.bool` | [FacetFrameRelease.java:43](<../forge122/src/main/java/org/soutalab/facet/impl/FacetFrameRelease.java#L43>) |

<a id="group-facet-shaderc"></a>
## `facet.shaderc.*`

| キー | 読み取りAPI | 位置 |
|---|---|---|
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
| `facet.vulkan.atlasReadback` | `System.getProperty` | [AtlasEstablishmentReadback.java:37](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/AtlasEstablishmentReadback.java#L37>) |
| `facet.vulkan.atlasWriteJournal` | `System.getProperty` | [AtlasWriteJournal.java:81](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/AtlasWriteJournal.java#L81>) |
| `facet.vulkan.depthFormat` | `System.getProperty` | [VulkanDepthFormat.java:246](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanDepthFormat.java#L246>) |
| `facet.vulkan.diagnostics` | `DebugProps.bool`, `System.getProperty` | [VulkanDiagnostics.java:35](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanDiagnostics.java#L35>), [VulkanDiagnostics.java:59](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanDiagnostics.java#L59>) |
| `facet.vulkan.failFenceWait` | `DebugProps.bool` | [FrameCoordinator.java:2507](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameCoordinator.java#L2507>) |
| `facet.vulkan.fractionalPowGuard` | `System.getProperty` | [ModGlslTranslator.java:3919](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/shader/ModGlslTranslator.java#L3919>) |
| `facet.vulkan.frameSlots` | `Integer.getInteger` | [FrameSubmissionScheduler.java:43](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameSubmissionScheduler.java#L43>) |
| `facet.vulkan.hideExternalFdExtensions` | `DebugProps.bool` | [VulkanContext.java:112](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L112>) |
| `facet.vulkan.mirrorDump` | `System.getProperty` | [VulkanGlTexture.java:140](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L140>) |
| `facet.vulkan.paceToRefresh` | `System.getProperty` | [FacetFramePacing.java:48](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FacetFramePacing.java#L48>), [FacetFramePacing.java:63](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FacetFramePacing.java#L63>) |
| `facet.vulkan.packFaultInject` | `Integer.getInteger` | [ShaderPackRuntime.java:298](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/ShaderPackRuntime.java#L298>) |
| `facet.vulkan.packFinalPoison` | `System.getProperty` | [PackFinalPoison.java:83](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackFinalPoison.java#L83>) |
| `facet.vulkan.presentMarker` | `DebugProps.bool` | [VulkanSwapchain.java:464](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L464>) |
| `facet.vulkan.recordsDedicatedPool` | `DebugProps.bool` | [InstanceDataStore.java:374](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/InstanceDataStore.java#L374>) |
| `facet.vulkan.swapchainImages` | `Integer.getInteger`, `System.getProperty` | [VulkanSwapchain.java:322](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L322>), [VulkanSwapchain.java:323](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L323>) |
| `facet.vulkan.terrainToBoundTarget` | `System.getProperty` | [Lane2ImmediateRecorder.java:3740](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L3740>) |

## 文字列内マーカー

| マーカー | 位置 |
|---|---|
| `FACET_ACCEPTED` | [Lane2ImmediateRecorder.java:11558](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L11558>) |
| `FACET_ACCEPT_FLUSH` | [FramePassTimings.java:1141](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FramePassTimings.java#L1141>) |
| `FACET_ADOPT_PROBE` | [FramebufferMixin.java:237](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/FramebufferMixin.java#L237>) |
| `FACET_ALLOCATION_EXPERIMENT` | [VulkanContext.java:3684](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L3684>) |
| `FACET_ALLOCATION_FAULT` | [VulkanAllocationFault.java:46](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanAllocationFault.java#L46>), [VulkanAllocationFault.java:60](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanAllocationFault.java#L60>) |
| `FACET_ALL_BLOCKS` | [ValidationClient.java:4144](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L4144>) |
| `FACET_ANIM` | [Lane2ImmediateRecorder.java:5938](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L5938>) |
| `FACET_ANIMATION_BATCH_FAILURE` | [TextureAtlasMixin.java:180](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/features/textures/TextureAtlasMixin.java#L180>) |
| `FACET_ANIM_ANNOUNCE` | [Lane2ImmediateRecorder.java:5647](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L5647>) |
| `FACET_ANIM_TICK` | [TextureAtlasMixin.java:330](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/features/textures/TextureAtlasMixin.java#L330>) |
| `FACET_ANNOUNCE_EXTENT` | [VulkanTextureRegistry.java:1674](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L1674>) |
| `FACET_ARENA_FRAGMENTATION` | [VulkanArena.java:815](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanArena.java#L815>) |
| `FACET_ARENA_UPLOAD` | [VulkanArena.java:633](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanArena.java#L633>) |
| `FACET_ARENA_VERIFY` | [VulkanArena.java:848](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanArena.java#L848>), [VulkanArena.java:857](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanArena.java#L857>), [VulkanArena.java:868](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanArena.java#L868>) |
| `FACET_ARRIVALS` | [WorldVertexBufferUploaderMixin.java:350](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/WorldVertexBufferUploaderMixin.java#L350>) |
| `FACET_ATLAS_POISON` | [AtlasWriteJournal.java:261](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/AtlasWriteJournal.java#L261>), [AtlasWriteJournal.java:268](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/AtlasWriteJournal.java#L268>) |
| `FACET_ATLAS_READBACK` | [AtlasEstablishmentReadback.java:84](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/AtlasEstablishmentReadback.java#L84>), [AtlasEstablishmentReadback.java:92](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/AtlasEstablishmentReadback.java#L92>) |
| `FACET_ATLAS_READBACK_CELL` | [AtlasEstablishmentReadback.java:185](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/AtlasEstablishmentReadback.java#L185>) |
| `FACET_ATLAS_READBACK_CELLS` | [AtlasEstablishmentReadback.java:163](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/AtlasEstablishmentReadback.java#L163>) |
| `FACET_ATLAS_READBACK_LEVEL` | [AtlasEstablishmentReadback.java:132](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/AtlasEstablishmentReadback.java#L132>) |
| `FACET_AXIS_CELL_ESCAPE_CENSUS` | [ForgeBlockFaceData.java:719](<../forge122/src/main/java/org/soutalab/facet/forge/terrain/ForgeBlockFaceData.java#L719>) |
| `FACET_BACKEND_CALLS` | [BackendCallCounters.java:161](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendCallCounters.java#L161>) |
| `FACET_BACKEND_DELETE` | [VulkanBackendAdapter.java:1348](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanBackendAdapter.java#L1348>) |
| `FACET_BAKE_CENSUS` | [ModelBakePolicy.java:127](<../forge122/src/main/java/org/soutalab/facet/impl/model/ModelBakePolicy.java#L127>) |
| `FACET_BATCH_ROUTE` | [Lane2ImmediateRecorder.java:22882](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L22882>) |
| `FACET_BATCH_SITE` | [Lane2ImmediateRecorder.java:10114](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L10114>) |
| `FACET_BELT_RESCUE_CENSUS` | [ForgeBlockFaceData.java:789](<../forge122/src/main/java/org/soutalab/facet/forge/terrain/ForgeBlockFaceData.java#L789>) |
| `FACET_BE_BAKE_CENSUS` | [StaticBlockEntityBake.java:214](<../facet-core/src/main/java/org/soutalab/facet/core/frame/StaticBlockEntityBake.java#L214>) |
| `FACET_BIND_ENTRY` | [Lane2ImmediateRecorder.java:8730](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L8730>) |
| `FACET_BIND_PENDING` | [Lane2ImmediateRecorder.java:8743](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L8743>) |
| `FACET_BLIT_DEPTH` | [DirectGlCaptureEntry.java:1570](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java#L1570>) |
| `FACET_BLIT_UNSERVED` | [DirectGlCaptureEntry.java:1522](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java#L1522>) |
| `FACET_BLOCKLAYER` | [RenderGlobalMixin.java:221](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/terrain/RenderGlobalMixin.java#L221>) |
| `FACET_BORROW_BYPASS` | [PresentSwapchain.java:408](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PresentSwapchain.java#L408>) |
| `FACET_BOUNDARY_SLOW` | [FrameCoordinator.java:1925](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameCoordinator.java#L1925>) |
| `FACET_BOUNDARY_SPLIT` | [FrameCoordinator.java:1989](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameCoordinator.java#L1989>) |
| `FACET_BOUND_TARGET_CENSUS` | [Lane2ImmediateRecorder.java:3776](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L3776>) |
| `FACET_BOX_PRE` | [Lane2ImmediateRecorder.java:14873](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L14873>) |
| `FACET_BOX_PROBE` | [TextureCopyService.java:940](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TextureCopyService.java#L940>) |
| `FACET_BUFFER_CENSUS` | [FrameStatsReport.java:151](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameStatsReport.java#L151>) |
| `FACET_BUFFER_RETIRED` | [VulkanContext.java:6380](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L6380>), [VulkanContext.java:6783](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L6783>) |
| `FACET_CAMERA_EVENT_PROBE` | [CameraEventProbe.java:26](<../validation/client/src/main/java/org/soutalab/facet/validation/CameraEventProbe.java#L26>) |
| `FACET_CANCEL_NOT_CANCELLABLE` | [GlStateManagerMixin.java:86](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/GlStateManagerMixin.java#L86>) |
| `FACET_CANCEL_STATE` | [GlStateManagerMixin.java:74](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/GlStateManagerMixin.java#L74>) |
| `FACET_CAPS_PROBE` | [FacetGllessHint.java:61](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java#L61>), [FacetGllessHint.java:76](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java#L76>) |
| `FACET_CAPTURE` | [Lane2ImmediateRecorder.java:21125](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L21125>) |
| `FACET_CAPTURED_UPLOAD` | [VulkanGlTexture.java:1707](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L1707>) |
| `FACET_CAPTURESPAN` | [CaptureSpanDump.java:434](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/backend/CaptureSpanDump.java#L434>) |
| `FACET_CAPTURESPAN_CAP` | [CaptureSpanDump.java:429](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/backend/CaptureSpanDump.java#L429>) |
| `FACET_CAPTURE_ENTITY_HOLD` | [ValidationClient.java:7833](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L7833>) |
| `FACET_CAPTURE_MISS` | [VulkanGlTexture.java:1728](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L1728>) |
| `FACET_CAPTURE_TRACE` | [ValidationClient.java:6546](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L6546>) |
| `FACET_CHAIN_CLEAR` | [Lane2ImmediateRecorder.java:4609](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L4609>) |
| `FACET_CHAIN_FRAME_DUMP` | [CopyReadSide.java:602](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/CopyReadSide.java#L602>), [CopyReadSide.java:632](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/CopyReadSide.java#L632>) |
| `FACET_CHAIN_INPUT_FLUSH` | [VulkanBackendAdapter.java:910](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanBackendAdapter.java#L910>) |
| `FACET_CHAIN_INPUT_FLUSH_FAILED` | [VulkanBackendAdapter.java:886](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanBackendAdapter.java#L886>) |
| `FACET_CHAIN_PAIR_CLEAR` | [Lane2ImmediateRecorder.java:16687](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L16687>) |
| `FACET_CHAIN_PASS` | [Lane2ImmediateRecorder.java:159](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L159>), [Lane2ImmediateRecorder.java:182](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L182>), [Lane2ImmediateRecorder.java:239](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L239>), [Lane2ImmediateRecorder.java:277](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L277>) |
| `FACET_CHAIN_SKIP` | [ShaderGroupMixin.java:196](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/ShaderGroupMixin.java#L196>) |
| `FACET_CHANGE_DIM` | [EntityPlayerMPMixin.java:32](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/EntityPlayerMPMixin.java#L32>) |
| `FACET_CHURN` | [ValidationClient.java:13589](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L13589>) |
| `FACET_CLEANUP_RETIRED` | [VulkanContext.java:6213](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L6213>) |
| `FACET_CLEAR_LATCH` | [Lane2ImmediateRecorder.java:18941](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L18941>) |
| `FACET_CLIENT_CHUNKS` | [ValidationClient.java:5166](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L5166>) |
| `FACET_CLOUD_CELLS` | [ForgeCloudCellsMixin.java:184](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/ForgeCloudCellsMixin.java#L184>), [ForgeCloudCellsMixin.java:266](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/ForgeCloudCellsMixin.java#L266>) |
| `FACET_COMMAND_BUFFER_TARGETS` | [ValidationClient.java:3264](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L3264>) |
| `FACET_COMPACTED_BATCH` | [WorldVertexBufferUploaderMixin.java:429](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/WorldVertexBufferUploaderMixin.java#L429>) |
| `FACET_COMPOSITE_LAYOUT_REFUSED` | [WorldVertexBufferUploaderMixin.java:531](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/WorldVertexBufferUploaderMixin.java#L531>) |
| `FACET_COMPOSITE_REFUSED` | [NativeFramebufferCompositor.java:47](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/NativeFramebufferCompositor.java#L47>), [NativeFramebufferCompositor.java:97](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/NativeFramebufferCompositor.java#L97>), [WorldVertexBufferUploaderMixin.java:574](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/WorldVertexBufferUploaderMixin.java#L574>) |
| `FACET_COPY_CALLER` | [TextureCopyService.java:444](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TextureCopyService.java#L444>) |
| `FACET_COPY_IMAGE` | [CaptureUploadContext.java:338](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/CaptureUploadContext.java#L338>), [CaptureUploadContext.java:375](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/CaptureUploadContext.java#L375>) |
| `FACET_COPY_ORDER` | [TextureCopyService.java:584](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TextureCopyService.java#L584>) |
| `FACET_COPY_READ` | [TextureCopyService.java:1740](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TextureCopyService.java#L1740>) |
| `FACET_COPY_READ_FORMAT_REFUSED` | [TextureCopyService.java:1729](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TextureCopyService.java#L1729>) |
| `FACET_CRASH_BREADCRUMBS` | [CrashBreadcrumbs.java:277](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/CrashBreadcrumbs.java#L277>), [CrashBreadcrumbs.java:302](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/CrashBreadcrumbs.java#L302>), [FacetLogLimiter.java:82](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FacetLogLimiter.java#L82>) |
| `FACET_CRASH_CONTEXT` | [CrashBreadcrumbs.java:287](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/CrashBreadcrumbs.java#L287>) |
| `FACET_CRUMB` | [CrashBreadcrumbs.java:294](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/CrashBreadcrumbs.java#L294>), [FacetLogLimiter.java:82](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FacetLogLimiter.java#L82>) |
| `FACET_DEAD_TEXTURE_REFUSED` | [VulkanDescriptorWrites.java:50](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanDescriptorWrites.java#L50>) |
| `FACET_DEBUG_ANNOUNCE` | [Lane2ImmediateRecorder.java:20264](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L20264>), [Lane2ImmediateRecorder.java:20266](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L20266>), [Lane2ImmediateRecorder.java:20268](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L20268>) |
| `FACET_DEBUG_ATLAS_QUAD` | [Lane2ImmediateRecorder.java:20293](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L20293>), [Lane2ImmediateRecorder.java:20295](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L20295>) |
| `FACET_DEBUG_FULLSCREEN` | [PresentSwapchain.java:725](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PresentSwapchain.java#L725>) |
| `FACET_DEBUG_GROWTH` | [Lane2ImmediateRecorder.java:20243](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L20243>), [Lane2ImmediateRecorder.java:20246](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L20246>), [Lane2ImmediateRecorder.java:20248](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L20248>) |
| `FACET_DEBUG_MIRROR` | [Lane2ImmediateRecorder.java:20301](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L20301>), [Lane2ImmediateRecorder.java:20304](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L20304>), [Lane2ImmediateRecorder.java:20307](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L20307>), [Lane2ImmediateRecorder.java:20309](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L20309>) |
| `FACET_DEBUG_REPEAT` | [Lane2ImmediateRecorder.java:20221](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L20221>), [Lane2ImmediateRecorder.java:20224](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L20224>) |
| `FACET_DEBUG_RESIZE` | [Lane2ImmediateRecorder.java:3537](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L3537>) |
| `FACET_DELETE_SETTLED_SLOW` | [VulkanBackendAdapter.java:1310](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanBackendAdapter.java#L1310>) |
| `FACET_DEPTH_COPY` | [CopyReadSide.java:296](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/CopyReadSide.java#L296>) |
| `FACET_DEPTH_COPY_SKIPPED` | [FacetGllessHint.java:1702](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java#L1702>) |
| `FACET_DEPTH_END` | [TextureCopyService.java:677](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TextureCopyService.java#L677>) |
| `FACET_DEPTH_NOTE` | [Lane2ImmediateRecorder.java:7113](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L7113>) |
| `FACET_DEPTH_STAGE` | [TextureCopyService.java:908](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TextureCopyService.java#L908>) |
| `FACET_DESCRIPTOR_FAULT` | [VulkanDescriptorFault.java:56](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanDescriptorFault.java#L56>) |
| `FACET_DESCRIPTOR_VK_RESULT` | [VulkanImmediateTextureRecordsPipeline.java:886](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanImmediateTextureRecordsPipeline.java#L886>) |
| `FACET_DESC_LAYOUT_WRITE` | [VulkanDescriptorWrites.java:91](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanDescriptorWrites.java#L91>) |
| `FACET_DESC_POOL_DESTROYED_WHILE_RECORDING` | [VulkanContext.java:6142](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L6142>) |
| `FACET_DESC_WRITE` | [VulkanImmediateBlockRecordsPipeline.java:60](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanImmediateBlockRecordsPipeline.java#L60>), [VulkanImmediateItemRecordsPipeline.java:80](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanImmediateItemRecordsPipeline.java#L80>), [VulkanImmediateParticleRecordsPipeline.java:67](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanImmediateParticleRecordsPipeline.java#L67>), [VulkanImmediateTextureRecordsPipeline.java:68](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanImmediateTextureRecordsPipeline.java#L68>) |
| `FACET_DEVICE_CONTRACT` | [VulkanContext.java:4834](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L4834>) |
| `FACET_DEVICE_DESCRIPTOR_LIMITS` | [VulkanContext.java:5306](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L5306>) |
| `FACET_DEVICE_FEATURES` | [VulkanContext.java:5498](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L5498>) |
| `FACET_DEVICE_LOST` | [FrameCoordinator.java:2900](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameCoordinator.java#L2900>), [FrameCoordinator.java:2998](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameCoordinator.java#L2998>) |
| `FACET_DIM_ARRIVED` | [ValidationClient.java:4882](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L4882>) |
| `FACET_DIM_BACK_ARRIVED` | [ValidationClient.java:4899](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L4899>) |
| `FACET_DIM_CHANGE` | [ValidationClient.java:4979](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L4979>) |
| `FACET_DIM_GATE` | [ValidationClient.java:7713](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L7713>) |
| `FACET_DIM_GATE_WAIT` | [ValidationClient.java:7707](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L7707>) |
| `FACET_DIM_LEFT` | [ValidationClient.java:4990](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L4990>) |
| `FACET_DIM_PLACEMENT` | [ValidationClient.java:8926](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L8926>) |
| `FACET_DIM_PORTAL_ESCAPE` | [ValidationClient.java:5045](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L5045>) |
| `FACET_DIM_TRACE` | [ValidationClient.java:5001](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L5001>), [ValidationClient.java:8522](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L8522>) |
| `FACET_DIRECT_SUPPLY` | [Lane2ImmediateRecorder.java:5793](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L5793>) |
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
| `FACET_DRAW_BENCH` | [Lane2ImmediateRecorder.java:20330](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L20330>) |
| `FACET_DRAW_KEY_CENSUS` | [FrameStatsReport.java:179](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameStatsReport.java#L179>) |
| `FACET_DRAW_SITE` | [Lane2ImmediateRecorder.java:22810](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L22810>) |
| `FACET_DRAW_STATE` | [Lane2ImmediateRecorder.java:23239](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L23239>) |
| `FACET_DRIVER_INFO` | [VulkanContext.java:4977](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L4977>) |
| `FACET_DUMP_WRITE` | [VulkanSwapchain.java:724](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L724>) |
| `FACET_DYNAMIC_LIGHT_ITEM_SPAWNED` | [ValidationClient.java:4050](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L4050>) |
| `FACET_EFFECT_PAIR_SPAWNED` | [ValidationClient.java:3973](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L3973>) |
| `FACET_EMPTY_UPLOAD` | [WorldVertexBufferUploaderMixin.java:174](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/WorldVertexBufferUploaderMixin.java#L174>) |
| `FACET_ENTITIES_SPAWNED` | [ValidationClient.java:3907](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L3907>) |
| `FACET_ENTITIES_SPAWNED_AFTER_TRANSFER` | [ValidationClient.java:4938](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L4938>) |
| `FACET_ENTITIES_SPAWN_DEFERRED` | [ValidationClient.java:4948](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L4948>), [ValidationClient.java:5634](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L5634>) |
| `FACET_ENTITY_CACHE_MISMATCH` | [EntityGatherCensus.java:93](<../forge122/src/main/java/org/soutalab/facet/impl/render/entity/EntityGatherCensus.java#L93>) |
| `FACET_ENTITY_GATHER` | [EntityGatherCensus.java:99](<../forge122/src/main/java/org/soutalab/facet/impl/render/entity/EntityGatherCensus.java#L99>) |
| `FACET_ENTITY_INDEX_MISMATCH` | [EntityGatherCensus.java:62](<../forge122/src/main/java/org/soutalab/facet/impl/render/entity/EntityGatherCensus.java#L62>) |
| `FACET_ENTITY_REFUSED` | [Lane2ImmediateRecorder.java:11580](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L11580>) |
| `FACET_ENTITY_REFUSED_SITE` | [Lane2ImmediateRecorder.java:11588](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L11588>) |
| `FACET_EXTERNAL_DEPTH_IMAGE` | [VulkanTextureRegistry.java:801](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L801>) |
| `FACET_EXTERNAL_IMAGE` | [VulkanTextureRegistry.java:687](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L687>), [VulkanTextureRegistry.java:872](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L872>) |
| `FACET_EXT_ANSWER` | [FacetGllessHint.java:241](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java#L241>), [FacetGllessHint.java:1084](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java#L1084>) |
| `FACET_F3_EVENT` | [FacetF3Overlay.java:135](<../forge122/src/main/java/org/soutalab/facet/forge/ui/FacetF3Overlay.java#L135>) |
| `FACET_F3_SECTION` | [FacetF3Overlay.java:167](<../forge122/src/main/java/org/soutalab/facet/forge/ui/FacetF3Overlay.java#L167>) |
| `FACET_F3_SECTION_REBUILD` | [FacetF3Overlay.java:123](<../forge122/src/main/java/org/soutalab/facet/forge/ui/FacetF3Overlay.java#L123>) |
| `FACET_FBO_BIND` | [FramebufferMixin.java:157](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/FramebufferMixin.java#L157>) |
| `FACET_FBO_CENSUS` | [Lane2ImmediateRecorder.java:8211](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L8211>) |
| `FACET_FBO_DEPTH_PUBLISHED` | [Lane2ImmediateRecorder.java:8565](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L8565>) |
| `FACET_FBO_PUBLISH_REFUSED` | [Lane2ImmediateRecorder.java:8192](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L8192>), [Lane2ImmediateRecorder.java:8263](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L8263>), [Lane2ImmediateRecorder.java:8273](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L8273>), [Lane2ImmediateRecorder.java:8294](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L8294>), [Lane2ImmediateRecorder.java:8319](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L8319>), [Lane2ImmediateRecorder.java:8511](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L8511>), [Lane2ImmediateRecorder.java:8532](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L8532>), [Lane2ImmediateRecorder.java:8551](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L8551>), [Lane2ImmediateRecorder.java:8641](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L8641>), [Lane2ImmediateRecorder.java:8673](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L8673>) |
| `FACET_FBO_TARGET_ENSURED` | [Lane2ImmediateRecorder.java:8236](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L8236>) |
| `FACET_FBO_TEXTURE_PUBLISHED` | [Lane2ImmediateRecorder.java:8330](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L8330>), [Lane2ImmediateRecorder.java:8685](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L8685>) |
| `FACET_FENCE_TIMEOUT` | [FrameCoordinator.java:2891](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameCoordinator.java#L2891>), [FrameCoordinator.java:2927](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameCoordinator.java#L2927>), [FrameCoordinator.java:2990](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameCoordinator.java#L2990>), [FrameCoordinator.java:3022](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameCoordinator.java#L3022>) |
| `FACET_FIXTURE_FRAME` | [ValidationClient.java:7252](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L7252>), [ValidationClient.java:7266](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L7266>) |
| `FACET_FIXTURE_TICK` | [ValidationClient.java:4596](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L4596>) |
| `FACET_FLICKER` | [VulkanSwapchain.java:2566](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L2566>) |
| `FACET_FLICKER_ARMED` | [VulkanSwapchain.java:2526](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L2526>) |
| `FACET_FLUSH_REASONS` | [Lane2ImmediateRecorder.java:13247](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L13247>) |
| `FACET_FLUSH_SITES` | [Lane2ImmediateRecorder.java:17826](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L17826>) |
| `FACET_FLUSH_SOURCES` | [Lane2ImmediateRecorder.java:17838](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L17838>) |
| `FACET_FMT5_POS` | [Lane2ImmediateRecorder.java:10247](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L10247>) |
| `FACET_FMT5_SITE` | [Lane2ImmediateRecorder.java:10281](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L10281>) |
| `FACET_FMT5_VERTEX` | [Lane2ImmediateRecorder.java:10270](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L10270>) |
| `FACET_FN_CENSUS` | [DirectGlCaptureEntry.java:305](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java#L305>) |
| `FACET_FOG_CAPTURE` | [Lane2ImmediateRecorder.java:5196](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L5196>) |
| `FACET_FOG_FEED` | [ImmediateFogState.java:215](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ImmediateFogState.java#L215>) |
| `FACET_FOG_STATE` | [ImmediateFogState.java:355](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ImmediateFogState.java#L355>) |
| `FACET_FONTAPPEND` | [FontBatch.java:545](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FontBatch.java#L545>) |
| `FACET_FONT_FLUSH_REENTRY` | [FontBatch.java:861](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FontBatch.java#L861>) |
| `FACET_FONT_GLYPH` | [FacetFontGlyphCapture.java:1380](<../forge122/src/main/java/org/soutalab/facet/impl/font/FacetFontGlyphCapture.java#L1380>), [FacetFontGlyphCapture.java:1510](<../forge122/src/main/java/org/soutalab/facet/impl/font/FacetFontGlyphCapture.java#L1510>) |
| `FACET_FONT_GLYPH_CENSUS` | [Lane2ImmediateRecorder.java:9498](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L9498>), [Lane2ImmediateRecorder.java:9500](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L9500>) |
| `FACET_FONT_GLYPH_MATRIX` | [FacetFontGlyphCapture.java:1353](<../forge122/src/main/java/org/soutalab/facet/impl/font/FacetFontGlyphCapture.java#L1353>) |
| `FACET_FONT_GLYPH_REFUSED` | [FacetFontGlyphCapture.java:952](<../forge122/src/main/java/org/soutalab/facet/impl/font/FacetFontGlyphCapture.java#L952>), [FacetFontGlyphCapture.java:1492](<../forge122/src/main/java/org/soutalab/facet/impl/font/FacetFontGlyphCapture.java#L1492>) |
| `FACET_FONT_GLYPH_SUMMARY` | [FacetFontGlyphCapture.java:1592](<../forge122/src/main/java/org/soutalab/facet/impl/font/FacetFontGlyphCapture.java#L1592>) |
| `FACET_FONT_RETAINED_DROPPED` | [FontBatch.java:987](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FontBatch.java#L987>), [FontBatch.java:1027](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FontBatch.java#L1027>) |
| `FACET_FONT_RUN_CENSUS` | [Lane2ImmediateRecorder.java:9470](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L9470>) |
| `FACET_FONT_RUN_REFUSED` | [Lane2ImmediateRecorder.java:9387](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L9387>) |
| `FACET_FONT_STATE` | [FacetFontGlyphCapture.java:469](<../forge122/src/main/java/org/soutalab/facet/impl/font/FacetFontGlyphCapture.java#L469>), [FacetFontGlyphCapture.java:473](<../forge122/src/main/java/org/soutalab/facet/impl/font/FacetFontGlyphCapture.java#L473>) |
| `FACET_FONT_WITNESS_CENSUS` | [Lane2ImmediateRecorder.java:9482](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L9482>) |
| `FACET_FORMAT_SITE` | [WorldVertexBufferUploaderMixin.java:920](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/WorldVertexBufferUploaderMixin.java#L920>) |
| `FACET_FRAMEBUFFER_HINT_FAILED` | [Lane2ImmediateRecorder.java:1199](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L1199>) |
| `FACET_FRAME_AT_WINDOW` | [Lane2ImmediateRecorder.java:14639](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L14639>) |
| `FACET_FRAME_BASE` | [Lane2ImmediateRecorder.java:9189](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L9189>) |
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
| `FACET_GAME_CLEAR` | [Lane2ImmediateRecorder.java:18639](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L18639>) |
| `FACET_GAME_CLEAR_ROUTE` | [Lane2ImmediateRecorder.java:18768](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L18768>) |
| `FACET_GATHER_FIRST` | [MinecraftDynamicLightService.java:177](<../forge122/src/main/java/org/soutalab/facet/forge/light/MinecraftDynamicLightService.java#L177>) |
| `FACET_GET_TEX_IMAGE` | [TextureCopyService.java:1395](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TextureCopyService.java#L1395>) |
| `FACET_GLDRAW_WINDOW_CENSUS` | [GlDrawWindowCensus.java:153](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/GlDrawWindowCensus.java#L153>) |
| `FACET_GLESS_INVALIDATE` | [Lane2ImmediateRecorder.java:5997](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L5997>) |
| `FACET_GLPROBE_DRAW_UV` | [GlProbeDrawUvLog.java:69](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/backend/GlProbeDrawUvLog.java#L69>) |
| `FACET_GLPROBE_DRAW_UV_CAP` | [GlProbeDrawUvLog.java:64](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/backend/GlProbeDrawUvLog.java#L64>) |
| `FACET_GLPROBE_FFP_MATRIX` | [FfpMatrixDump.java:225](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/ffp/FfpMatrixDump.java#L225>) |
| `FACET_GLPROBE_FFP_MATRIX_CAP` | [FfpMatrixDump.java:197](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/ffp/FfpMatrixDump.java#L197>) |
| `FACET_GLPROBE_LIST_COMPILE` | [GlProbeDiscriminatorLog.java:90](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/backend/GlProbeDiscriminatorLog.java#L90>) |
| `FACET_GLPROBE_LIST_COMPILE_CAP` | [GlProbeDiscriminatorLog.java:85](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/backend/GlProbeDiscriminatorLog.java#L85>) |
| `FACET_GLPROBE_LIST_PLAYBACK` | [GlProbeDiscriminatorLog.java:119](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/backend/GlProbeDiscriminatorLog.java#L119>) |
| `FACET_GLPROBE_LIST_PLAYBACK_CAP` | [GlProbeDiscriminatorLog.java:107](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/backend/GlProbeDiscriminatorLog.java#L107>) |
| `FACET_GLSTUB` | [DirectGlCaptureEntry.java:404](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java#L404>), [DirectGlCaptureEntry.java:407](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java#L407>), [FacetGllessCapsFieldsTransformer.java:231](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessCapsFieldsTransformer.java#L231>), [FacetGllessHint.java:3742](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java#L3742>), [FacetGllessHint.java:3746](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java#L3746>), [FacetGllessNativeTransformer.java:152](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessNativeTransformer.java#L152>), [FacetGllessSdlSwapTransformer.java:49](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessSdlSwapTransformer.java#L49>), [FacetGllessSplashTransformer.java:81](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessSplashTransformer.java#L81>), [FacetGllessSplashTransformer.java:115](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessSplashTransformer.java#L115>), [FacetGllessWindowGlTransformer.java:125](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessWindowGlTransformer.java#L125>), [FacetGllessWindowTransformer.java:81](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessWindowTransformer.java#L81>), [FacetLoadingPlugin.java:79](<../forge122/src/main/java/org/soutalab/facet/core/FacetLoadingPlugin.java#L79>), [FacetLoadingPlugin.java:116](<../forge122/src/main/java/org/soutalab/facet/core/FacetLoadingPlugin.java#L116>), [FacetMixinPlugin.java:53](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/FacetMixinPlugin.java#L53>), [FacetMixinPlugin.java:55](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/FacetMixinPlugin.java#L55>), [MinecraftMixin.java:447](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/MinecraftMixin.java#L447>), [MinecraftMixin.java:453](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/MinecraftMixin.java#L453>) |
| `FACET_GLUPERSPECTIVE` | [Lane2ImmediateRecorder.java:6310](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L6310>) |
| `FACET_GLUPERSPECTIVE_SKIP` | [Lane2ImmediateRecorder.java:6339](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L6339>) |
| `FACET_GLYPH` | [FacetFontGlyphCapture.java:681](<../forge122/src/main/java/org/soutalab/facet/impl/font/FacetFontGlyphCapture.java#L681>), [FacetFontGlyphCapture.java:769](<../forge122/src/main/java/org/soutalab/facet/impl/font/FacetFontGlyphCapture.java#L769>) |
| `FACET_GLYPHEND` | [FacetFontGlyphCapture.java:1173](<../forge122/src/main/java/org/soutalab/facet/impl/font/FacetFontGlyphCapture.java#L1173>) |
| `FACET_GL_CALLERS` | [FacetGllessHint.java:1633](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java#L1633>) |
| `FACET_GL_CONTEXT_TERMS` | [FacetGllessContextTermsTransformer.java:88](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessContextTermsTransformer.java#L88>), [FacetGllessHint.java:3705](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java#L3705>), [FacetGllessHint.java:3712](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java#L3712>), [FacetGllessHint.java:3718](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java#L3718>) |
| `FACET_GL_DISPATCH_FAILURE` | [DirectGlCaptureEntry.java:604](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java#L604>) |
| `FACET_GL_SURFACE` | [FacetGllessNativeTransformer.java:840](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessNativeTransformer.java#L840>) |
| `FACET_GL_SURFACE_DRAWING` | [FacetGllessNativeTransformer.java:870](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessNativeTransformer.java#L870>) |
| `FACET_GL_SURFACE_NOOP` | [FacetGllessNativeTransformer.java:909](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessNativeTransformer.java#L909>) |
| `FACET_GPU_VERTEX` | [FrameCoordinator.java:3376](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameCoordinator.java#L3376>) |
| `FACET_GREGTECH_STAGE` | [ValidationClient.java:15424](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L15424>) |
| `FACET_GROUPS` | [Lane2ImmediateRecorder.java:5886](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L5886>) |
| `FACET_GROUP_BOUNDS` | [BackendDiagnostics.java:1766](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendDiagnostics.java#L1766>) |
| `FACET_GROUP_CLOSE` | [Lane2ImmediateRecorder.java:17514](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L17514>) |
| `FACET_GROUP_COMPOSITION` | [FrameStatsReport.java:174](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameStatsReport.java#L174>), [Lane2ImmediateRecorder.java:22875](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L22875>) |
| `FACET_GROUP_DECAY` | [GroupDecayCensus.java:84](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/GroupDecayCensus.java#L84>) |
| `FACET_GROUP_DETAIL` | [BackendDiagnostics.java:1261](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendDiagnostics.java#L1261>) |
| `FACET_GROUP_SCISSOR` | [Lane2ImmediateRecorder.java:23174](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L23174>) |
| `FACET_GROUP_VIEWPORT` | [Lane2ImmediateRecorder.java:23199](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L23199>) |
| `FACET_GUEST_MIP_LEVEL_REFUSED` | [VulkanGlTexture.java:2317](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L2317>) |
| `FACET_GUI_CLICK_FAILED` | [ValidationClient.java:10491](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L10491>) |
| `FACET_GUI_DRAW_CENSUS` | [GuiDrawCensus.java:195](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/GuiDrawCensus.java#L195>), [GuiDrawCensus.java:394](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/GuiDrawCensus.java#L394>), [GuiDrawCensus.java:413](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/GuiDrawCensus.java#L413>) |
| `FACET_GUI_DRAW_CENSUS_FRAME` | [GuiDrawCensus.java:506](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/GuiDrawCensus.java#L506>) |
| `FACET_GUI_DRAW_CENSUS_PART` | [GuiDrawCensus.java:278](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/GuiDrawCensus.java#L278>), [GuiDrawCensus.java:309](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/GuiDrawCensus.java#L309>) |
| `FACET_GUI_DRAW_CENSUS_STRIP` | [GuiDrawCensus.java:336](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/GuiDrawCensus.java#L336>) |
| `FACET_GVC_A4_PROBE` | [GvcA4Probe.java:38](<../validation/client/src/main/java/org/soutalab/facet/validation/GvcA4Probe.java#L38>), [GvcA4Probe.java:41](<../validation/client/src/main/java/org/soutalab/facet/validation/GvcA4Probe.java#L41>) |
| `FACET_HAND_TRACE_DRAW` | [PackFrameExecutor.java:2728](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackFrameExecutor.java#L2728>), [PackFrameExecutor.java:2749](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackFrameExecutor.java#L2749>) |
| `FACET_HINT_DISPLAY_LISTS` | [FacetGllessHint.java:1628](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java#L1628>) |
| `FACET_HINT_MATRIXMODE` | [FacetGllessHint.java:2355](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java#L2355>) |
| `FACET_HUD_CENSUS` | [HudCensus.java:237](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/HudCensus.java#L237>), [HudCensus.java:240](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/HudCensus.java#L240>) |
| `FACET_HUD_GROUP` | [Lane2ImmediateRecorder.java:7745](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L7745>) |
| `FACET_HUD_P0` | [Lane2ImmediateRecorder.java:7811](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L7811>) |
| `FACET_HUD_P0_SUMMARY` | [Lane2ImmediateRecorder.java:7835](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L7835>) |
| `FACET_HURT_SPAWNED` | [ValidationClient.java:4079](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L4079>) |
| `FACET_ICONIFY` | [ValidationClient.java:5156](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L5156>) |
| `FACET_IDLE_CAP` | [FacetFramePacing.java:134](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FacetFramePacing.java#L134>) |
| `FACET_IMAGE_RELEASED` | [VulkanGlTexture.java:3504](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L3504>) |
| `FACET_IMGUNIT_ANSWER` | [DirectGlCaptureEntry.java:1494](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java#L1494>), [FacetGllessHint.java:1091](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java#L1091>) |
| `FACET_IMMEDIATE_DESCRIPTORS` | [VulkanImmediateItemRecordsPipeline.java:639](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanImmediateItemRecordsPipeline.java#L639>), [VulkanImmediateTextureRecordsPipeline.java:1209](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanImmediateTextureRecordsPipeline.java#L1209>) |
| `FACET_IMMEDIATE_ENQ` | [Lane2ImmediateRecorder.java:17402](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L17402>) |
| `FACET_IMMEDIATE_FOG` | [ImmediateFogState.java:342](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ImmediateFogState.java#L342>) |
| `FACET_INCOMPLETE_TEXTURE_BLACK` | [Lane2ImmediateRecorder.java:10517](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L10517>) |
| `FACET_INDIRECT_GATE` | [IndirectGateDump.java:150](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/backend/IndirectGateDump.java#L150>) |
| `FACET_INDIRECT_GATE_CAP` | [IndirectGateDump.java:145](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/backend/IndirectGateDump.java#L145>) |
| `FACET_INDIRECT_READBACK` | [Lane1TerrainFrontend.java:1072](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/Lane1TerrainFrontend.java#L1072>) |
| `FACET_INDIRECT_READBACK_SUMMARY` | [Lane1TerrainFrontend.java:1036](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/Lane1TerrainFrontend.java#L1036>) |
| `FACET_INSTANCE_EXTENSIONS` | [VulkanContext.java:4056](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L4056>) |
| `FACET_INVALIDATE_ORIGIN` | [Lane2ImmediateRecorder.java:5710](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L5710>) |
| `FACET_ITEM_GROUP` | [Lane2ImmediateRecorder.java:22231](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L22231>) |
| `FACET_ITEM_MESH` | [RenderItemMixin.java:238](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/RenderItemMixin.java#L238>) |
| `FACET_ITEM_MESH_EMPTY` | [RenderItemMixin.java:336](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/RenderItemMixin.java#L336>) |
| `FACET_K6` | [WorldVertexBufferUploaderMixin.java:467](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/WorldVertexBufferUploaderMixin.java#L467>) |
| `FACET_LANE1_ATLAS_SAMPLER` | [Lane1TerrainFrontend.java:2863](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/Lane1TerrainFrontend.java#L2863>) |
| `FACET_LANE1_SETUP_STATS` | [FacetTerrainDriver.java:912](<../forge122/src/main/java/org/soutalab/facet/forge/terrain/FacetTerrainDriver.java#L912>) |
| `FACET_LANE1_SINK` | [Lane1SinkTrace.java:290](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/Lane1SinkTrace.java#L290>) |
| `FACET_LARGE_MIRROR_REMOVED` | [VulkanTextureRegistry.java:3012](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L3012>) |
| `FACET_LARGE_WINDOWS` | [BackendDiagnostics.java:1295](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendDiagnostics.java#L1295>) |
| `FACET_LAYOUT_TRACE` | [VulkanGlTexture.java:5074](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L5074>), [VulkanGlTexture.java:5077](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L5077>), [VulkanGlTexture.java:5079](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L5079>) |
| `FACET_LIFECYCLE` | [VulkanTextureRegistry.java:1298](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L1298>), [VulkanTextureRegistry.java:2526](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L2526>) |
| `FACET_LIGHTCOORD` | [Lane2ImmediateRecorder.java:10250](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L10250>) |
| `FACET_LIGHTLEVEL` | [LightLevelDump.java:261](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/backend/LightLevelDump.java#L261>) |
| `FACET_LIGHTLEVEL_CAP` | [LightLevelDump.java:133](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/backend/LightLevelDump.java#L133>), [LightLevelDump.java:256](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/backend/LightLevelDump.java#L256>) |
| `FACET_LIGHTLEVEL_SHAPE` | [LightLevelDump.java:138](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/backend/LightLevelDump.java#L138>) |
| `FACET_LIGHTMAP` | [Lane2ImmediateRecorder.java:15188](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L15188>) |
| `FACET_LIGHTMAP_EXTENT` | [Lane2ImmediateRecorder.java:15178](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L15178>) |
| `FACET_LIGHTMAP_FAILURE` | [Lane2ImmediateRecorder.java:15267](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L15267>) |
| `FACET_LIGHTMAP_FALLBACK` | [Lane2ImmediateRecorder.java:15299](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L15299>) |
| `FACET_LIGHTMAP_STAGE` | [Lane2ImmediateRecorder.java:15333](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L15333>) |
| `FACET_LINE_NARROWED` | [Lane2ImmediateRecorder.java:10191](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L10191>) |
| `FACET_LINE_STREAM` | [LineStreamDump.java:61](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/LineStreamDump.java#L61>) |
| `FACET_LIT_FOG_SKIPPED` | [Lane2ImmediateRecorder.java:5329](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L5329>) |
| `FACET_LOADING_PROGRESS_CAPTURE` | [LoadingScreenRendererMixin.java:61](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/LoadingScreenRendererMixin.java#L61>), [ValidationClient.java:9602](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L9602>) |
| `FACET_LOADING_SCREEN` | [NativeLoadingScreen.java:237](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/NativeLoadingScreen.java#L237>), [FacetLoadingProgress.java:117](<../forge122/src/main/java/org/soutalab/facet/core/FacetLoadingProgress.java#L117>), [FacetLoadingProgress.java:155](<../forge122/src/main/java/org/soutalab/facet/core/FacetLoadingProgress.java#L155>), [FacetLoadingProgress.java:165](<../forge122/src/main/java/org/soutalab/facet/core/FacetLoadingProgress.java#L165>), [FacetLoadingProgress.java:187](<../forge122/src/main/java/org/soutalab/facet/core/FacetLoadingProgress.java#L187>), [ClsScreen.java:499](<../forge122/src/main/java/org/soutalab/facet/forge/splash/cls/ClsScreen.java#L499>), [ClsSplash.java:64](<../forge122/src/main/java/org/soutalab/facet/forge/splash/cls/ClsSplash.java#L64>), [ClsSplash.java:107](<../forge122/src/main/java/org/soutalab/facet/forge/splash/cls/ClsSplash.java#L107>) |
| `FACET_LOG_LIMIT` | [FacetLogLimiter.java:201](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FacetLogLimiter.java#L201>) |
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
| `FACET_MATRIX_DUMP` | [Lane2ImmediateRecorder.java:17386](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L17386>) |
| `FACET_MATRIX_NATIVE` | [FacetGllessHint.java:1345](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java#L1345>) |
| `FACET_MATRIX_TRACE` | [Lane2ImmediateRecorder.java:6430](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L6430>) |
| `FACET_MEMORY_PROFILE` | [VulkanContext.java:5492](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L5492>) |
| `FACET_MENU_GROUP` | [Lane2ImmediateRecorder.java:22239](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L22239>) |
| `FACET_MENU_REGION_GATE` | [ValidationClient.java:13027](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L13027>) |
| `FACET_MERGE_CENSUS` | [Lane2ImmediateRecorder.java:22895](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L22895>) |
| `FACET_MIRROR` | [VulkanGlTexture.java:1898](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L1898>) |
| `FACET_MIRROR_COVERAGE` | [VulkanGlTexture.java:2234](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L2234>) |
| `FACET_MIRROR_COVERAGE_PROGRESS` | [VulkanGlTexture.java:2582](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L2582>) |
| `FACET_MIRROR_DEFERRED` | [VulkanTextureRegistry.java:204](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L204>) |
| `FACET_MIRROR_DRAW` | [Lane2ImmediateRecorder.java:22249](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L22249>) |
| `FACET_MIRROR_DUMP` | [VulkanGlTexture.java:4073](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L4073>) |
| `FACET_MIRROR_LEVEL` | [VulkanGlTexture.java:4087](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L4087>) |
| `FACET_MIRROR_MATERIALIZED` | [VulkanTextureRegistry.java:1147](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L1147>) |
| `FACET_MIRROR_PATCH` | [VulkanTextureRegistry.java:2049](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L2049>) |
| `FACET_MIRROR_PATCH_BEYOND_MIRROR` | [VulkanGlTexture.java:2526](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L2526>) |
| `FACET_MIRROR_PATCH_REFUSED` | [VulkanGlTexture.java:2665](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L2665>) |
| `FACET_MIRROR_RECREATE` | [VulkanGlTexture.java:3630](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L3630>) |
| `FACET_MIRROR_SOURCE` | [VulkanTextureRegistry.java:2291](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L2291>) |
| `FACET_MIRROR_SOURCE_CAP` | [VulkanTextureRegistry.java:2279](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L2279>) |
| `FACET_MIRROR_UPLOAD` | [VulkanGlTexture.java:1802](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L1802>) |
| `FACET_MODELVIEW_EXACT` | [BackendDiagnostics.java:1554](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendDiagnostics.java#L1554>) |
| `FACET_MODEL_BOUNDS` | [ModelReplay.java:569](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ModelReplay.java#L569>) |
| `FACET_MODEL_BUILD` | [ModelGeometryCache.java:434](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ModelGeometryCache.java#L434>) |
| `FACET_MODEL_ENQ` | [ModelReplay.java:556](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ModelReplay.java#L556>) |
| `FACET_MODEL_ENTRY` | [ModelReplay.java:100](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ModelReplay.java#L100>) |
| `FACET_MODEL_FOG_TEST` | [ValidationClient.java:7231](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L7231>) |
| `FACET_MODEL_GROUPS` | [FacetModelBatchGroups.java:94](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FacetModelBatchGroups.java#L94>) |
| `FACET_MODEL_INSTANCES` | [ModelReplay.java:708](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ModelReplay.java#L708>), [ModelReplay.java:744](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ModelReplay.java#L744>) |
| `FACET_MODEL_LAYER` | [ModelReplay.java:298](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ModelReplay.java#L298>) |
| `FACET_MODEL_LIFECYCLE` | [ModelListLifecycleProbe.java:294](<../validation/client/src/main/java/org/soutalab/facet/validation/ModelListLifecycleProbe.java#L294>) |
| `FACET_MODEL_LIFECYCLE_SEQUENCE` | [ModelListLifecycleProbe.java:123](<../validation/client/src/main/java/org/soutalab/facet/validation/ModelListLifecycleProbe.java#L123>) |
| `FACET_MODEL_LIGHT` | [ModelReplay.java:780](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ModelReplay.java#L780>) |
| `FACET_MODEL_LIST_CLOSE` | [VulkanModelQuadCapture.java:370](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanModelQuadCapture.java#L370>) |
| `FACET_MODEL_LIST_OPEN` | [VulkanModelQuadCapture.java:348](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanModelQuadCapture.java#L348>) |
| `FACET_MODEL_MATRIX` | [ModelReplay.java:320](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ModelReplay.java#L320>) |
| `FACET_MODEL_MESH` | [VulkanDynamicMesh.java:1397](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanDynamicMesh.java#L1397>) |
| `FACET_MODEL_MESH_DISPLACED` | [VulkanDynamicMesh.java:1357](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanDynamicMesh.java#L1357>) |
| `FACET_MODEL_MISSING` | [ModelGeometryCache.java:355](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ModelGeometryCache.java#L355>), [ModelReplay.java:187](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ModelReplay.java#L187>) |
| `FACET_MODEL_OFFTARGET` | [ModelReplay.java:124](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ModelReplay.java#L124>) |
| `FACET_MODEL_OFFTARGET_BATCHES` | [ModelReplay.java:131](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ModelReplay.java#L131>) |
| `FACET_MODEL_OFFTARGET_FLUSH` | [ModelReplay.java:652](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ModelReplay.java#L652>) |
| `FACET_MODEL_PHASE` | [PatchGroups.java:233](<../facet-vulkan/src/main/java/org/soutalab/facet/patch/PatchGroups.java#L233>), [ModelPhaseTrace.java:175](<../forge122/src/main/java/org/soutalab/facet/impl/model/ModelPhaseTrace.java#L175>), [ModelPhaseTrace.java:177](<../forge122/src/main/java/org/soutalab/facet/impl/model/ModelPhaseTrace.java#L177>), [ModelPhaseTrace.java:179](<../forge122/src/main/java/org/soutalab/facet/impl/model/ModelPhaseTrace.java#L179>), [ModelPhaseTrace.java:181](<../forge122/src/main/java/org/soutalab/facet/impl/model/ModelPhaseTrace.java#L181>), [ModelPhaseTrace.java:183](<../forge122/src/main/java/org/soutalab/facet/impl/model/ModelPhaseTrace.java#L183>), [ModelPhaseTrace.java:185](<../forge122/src/main/java/org/soutalab/facet/impl/model/ModelPhaseTrace.java#L185>), [ModelPhaseTrace.java:187](<../forge122/src/main/java/org/soutalab/facet/impl/model/ModelPhaseTrace.java#L187>), [ModelPhaseTrace.java:191](<../forge122/src/main/java/org/soutalab/facet/impl/model/ModelPhaseTrace.java#L191>), [ModelPhaseTrace.java:193](<../forge122/src/main/java/org/soutalab/facet/impl/model/ModelPhaseTrace.java#L193>), [ModelPhaseTrace.java:195](<../forge122/src/main/java/org/soutalab/facet/impl/model/ModelPhaseTrace.java#L195>) |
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
| `FACET_MULT_MATRIX` | [DirectGlCaptureEntry.java:2663](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java#L2663>) |
| `FACET_NATIVE_DEVICE` | [VulkanContext.java:4320](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L4320>) |
| `FACET_NATIVE_DRAW_NO_BACKEND` | [FacetNativeDraw.java:86](<../forge122/src/main/java/org/soutalab/facet/core/FacetNativeDraw.java#L86>) |
| `FACET_NATIVE_DRAW_REFUSED` | [FacetNativeDraw.java:125](<../forge122/src/main/java/org/soutalab/facet/core/FacetNativeDraw.java#L125>) |
| `FACET_NATIVE_PASS` | [NativePassRegistry.java:302](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/NativePassRegistry.java#L302>) |
| `FACET_NULLFORMAT` | [WorldVertexBufferUploaderMixin.java:368](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/WorldVertexBufferUploaderMixin.java#L368>), [WorldVertexBufferUploaderMixin.java:381](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/WorldVertexBufferUploaderMixin.java#L381>) |
| `FACET_NULL_RENDERER` | [NullRenderer.java:65](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/NullRenderer.java#L65>), [NullRenderer.java:74](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/NullRenderer.java#L74>) |
| `FACET_OCCLUDES_CENSUS` | [ForgeBlockFaceData.java:496](<../forge122/src/main/java/org/soutalab/facet/forge/terrain/ForgeBlockFaceData.java#L496>) |
| `FACET_OOD` | [Lane2ImmediateRecorder.java:8951](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L8951>) |
| `FACET_OPAQUE_COPY_PROBE` | [RawFboIdentityProbe.java:347](<../validation/client/src/main/java/org/soutalab/facet/validation/RawFboIdentityProbe.java#L347>) |
| `FACET_OPENGLYPH` | [FacetFontGlyphCapture.java:454](<../forge122/src/main/java/org/soutalab/facet/impl/font/FacetFontGlyphCapture.java#L454>) |
| `FACET_ORTHO` | [Lane2ImmediateRecorder.java:6132](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L6132>) |
| `FACET_OTHER_SPLIT` | [FrameBudgetTimings.java:634](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameBudgetTimings.java#L634>), [FrameBudgetTimings.java:649](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameBudgetTimings.java#L649>) |
| `FACET_OWNED_BUFFER` | [ClientArrayBufferOwnershipMixin.java:68](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/ClientArrayBufferOwnershipMixin.java#L68>), [ClientArrayBufferOwnershipMixin.java:80](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/ClientArrayBufferOwnershipMixin.java#L80>), [ClientArrayBufferOwnershipMixin.java:89](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/ClientArrayBufferOwnershipMixin.java#L89>) |
| `FACET_PACK_ATTACH_READBACK` | [PackAttachmentReadbackProbe.java:223](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackAttachmentReadbackProbe.java#L223>), [PackAttachmentReadbackProbe.java:600](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackAttachmentReadbackProbe.java#L600>), [PackAttachmentReadbackProbe.java:604](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackAttachmentReadbackProbe.java#L604>), [PackAttachmentReadbackProbe.java:617](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackAttachmentReadbackProbe.java#L617>) |
| `FACET_PACK_ATTACH_READBACK_PAIR` | [PackAttachmentReadbackProbe.java:691](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackAttachmentReadbackProbe.java#L691>) |
| `FACET_PACK_FRAME` | [PackFrameCorrespondence.java:104](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackFrameCorrespondence.java#L104>) |
| `FACET_PACK_PIPELINE_ENTRY` | [PackPipelineFactory.java:541](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackPipelineFactory.java#L541>), [PackPipelineFactory.java:586](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackPipelineFactory.java#L586>) |
| `FACET_PACK_PIPELINE_RETURN` | [PackPipelineFactory.java:517](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackPipelineFactory.java#L517>), [PackPipelineFactory.java:596](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackPipelineFactory.java#L596>) |
| `FACET_PACK_STATE` | [ShaderPackRuntime.java:151](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/ShaderPackRuntime.java#L151>) |
| `FACET_PACK_UNSUPPLIED_UNIFORMS` | [FacetPackCompiler.java:587](<../facet-vulkan/src/main/java/org/soutalab/facet/shader/compiler/FacetPackCompiler.java#L587>) |
| `FACET_PAIR_CLEAR_REFUSED` | [Lane2ImmediateRecorder.java:19138](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L19138>) |
| `FACET_PAIR_PROBE_CLEAR` | [Lane2ImmediateRecorder.java:16969](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L16969>) |
| `FACET_PAIR_SKIP` | [PresentSwapchain.java:1696](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PresentSwapchain.java#L1696>) |
| `FACET_PASS_GPU` | [GpuPassTimingReport.java:84](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/GpuPassTimingReport.java#L84>) |
| `FACET_PASS_GPU_MARKS` | [GpuPassTimingReport.java:87](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/GpuPassTimingReport.java#L87>) |
| `FACET_PATCH_ESSENTIAL` | [PatchErrorRecorder.java:98](<../facet-vulkan/src/main/java/org/soutalab/facet/patch/PatchErrorRecorder.java#L98>) |
| `FACET_PATCH_IGNORED` | [PatchLedger.java:178](<../facet-vulkan/src/main/java/org/soutalab/facet/patch/PatchLedger.java#L178>), [PatchLedger.java:182](<../facet-vulkan/src/main/java/org/soutalab/facet/patch/PatchLedger.java#L182>), [PatchLedger.java:185](<../facet-vulkan/src/main/java/org/soutalab/facet/patch/PatchLedger.java#L185>), [PatchLedger.java:202](<../facet-vulkan/src/main/java/org/soutalab/facet/patch/PatchLedger.java#L202>), [PatchLedger.java:208](<../facet-vulkan/src/main/java/org/soutalab/facet/patch/PatchLedger.java#L208>) |
| `FACET_PATCH_QUARANTINED` | [PatchErrorRecorder.java:110](<../facet-vulkan/src/main/java/org/soutalab/facet/patch/PatchErrorRecorder.java#L110>) |
| `FACET_PATCH_RECORD_FAILED` | [PatchErrorRecorder.java:114](<../facet-vulkan/src/main/java/org/soutalab/facet/patch/PatchErrorRecorder.java#L114>) |
| `FACET_PATCH_REGISTERED` | [FacetMixinPlugin.java:211](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/FacetMixinPlugin.java#L211>) |
| `FACET_PATCH_REJECTED` | [VulkanTextureRegistry.java:2072](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L2072>) |
| `FACET_PATCH_SKIPPED` | [PatchLedger.java:270](<../facet-vulkan/src/main/java/org/soutalab/facet/patch/PatchLedger.java#L270>), [PatchLedger.java:273](<../facet-vulkan/src/main/java/org/soutalab/facet/patch/PatchLedger.java#L273>), [PatchLedger.java:276](<../facet-vulkan/src/main/java/org/soutalab/facet/patch/PatchLedger.java#L276>) |
| `FACET_PATCH_TABLE` | [PatchLedger.java:306](<../facet-vulkan/src/main/java/org/soutalab/facet/patch/PatchLedger.java#L306>), [FacetMixinPlugin.java:166](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/FacetMixinPlugin.java#L166>), [FacetMixinPlugin.java:173](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/FacetMixinPlugin.java#L173>), [FacetMixinPlugin.java:219](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/FacetMixinPlugin.java#L219>) |
| `FACET_PBO_REFUSED` | [DirectGlCaptureEntry.java:1615](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java#L1615>), [TextureCaptureStore.java:936](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TextureCaptureStore.java#L936>) |
| `FACET_PBO_UPLOAD` | [TextureCaptureStore.java:734](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TextureCaptureStore.java#L734>) |
| `FACET_PBR_COMPANION_BUDGET_REFUSAL` | [AtlasPbrCompanionComposer.java:386](<../forge122/src/main/java/org/soutalab/facet/forge/terrain/AtlasPbrCompanionComposer.java#L386>) |
| `FACET_PBR_COMPANION_FAILURE` | [TextureAtlasMixin.java:99](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/features/textures/TextureAtlasMixin.java#L99>) |
| `FACET_PICTURE_IDENTITY` | [ValidationClient.java:9721](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L9721>), [ValidationClient.java:9865](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L9865>) |
| `FACET_PIPELINE_CACHE` | [VulkanContext.java:3733](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L3733>), [VulkanContext.java:3752](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L3752>), [VulkanContext.java:3788](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L3788>) |
| `FACET_PIPELINE_CREATE` | [FacetLogLimiter.java:82](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FacetLogLimiter.java#L82>), [VulkanContext.java:3478](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L3478>) |
| `FACET_PIPELINE_CREATE_CENSUS` | [PipelineCreateCensus.java:176](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PipelineCreateCensus.java#L176>) |
| `FACET_PIPELINE_DESTROYED_WHILE_RECORDING` | [VulkanContext.java:6115](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L6115>) |
| `FACET_PIPELINE_SLOW` | [VulkanContext.java:3488](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L3488>) |
| `FACET_POINT_NARROWED` | [Lane2ImmediateRecorder.java:10219](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L10219>) |
| `FACET_POOL_QUAD_CENSUS` | [ForgeBlockFaceData.java:890](<../forge122/src/main/java/org/soutalab/facet/forge/terrain/ForgeBlockFaceData.java#L890>), [ForgeBlockFaceData.java:908](<../forge122/src/main/java/org/soutalab/facet/forge/terrain/ForgeBlockFaceData.java#L908>), [ForgeBlockFaceData.java:917](<../forge122/src/main/java/org/soutalab/facet/forge/terrain/ForgeBlockFaceData.java#L917>) |
| `FACET_POOL_STATE_DUMP` | [FacetTerrainDriver.java:1120](<../forge122/src/main/java/org/soutalab/facet/forge/terrain/FacetTerrainDriver.java#L1120>) |
| `FACET_PORTAL_RING` | [PortalRingTrace.java:196](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PortalRingTrace.java#L196>), [PortalRingTrace.java:205](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PortalRingTrace.java#L205>), [PortalRingTrace.java:226](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PortalRingTrace.java#L226>), [PortalRingTrace.java:249](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PortalRingTrace.java#L249>), [PortalRingTrace.java:290](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PortalRingTrace.java#L290>), [PortalRingTrace.java:327](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PortalRingTrace.java#L327>), [PortalRingTrace.java:354](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PortalRingTrace.java#L354>), [PortalRingTrace.java:387](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PortalRingTrace.java#L387>), [PortalRingTrace.java:391](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PortalRingTrace.java#L391>) |
| `FACET_POSITIONTEX_REFUSED` | [WorldVertexBufferUploaderMixin.java:567](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/WorldVertexBufferUploaderMixin.java#L567>) |
| `FACET_POSITION_NORMAL_REFUSED` | [WorldVertexBufferUploaderMixin.java:548](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/WorldVertexBufferUploaderMixin.java#L548>) |
| `FACET_POSITION_REFUSED` | [WorldVertexBufferUploaderMixin.java:538](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/WorldVertexBufferUploaderMixin.java#L538>) |
| `FACET_POSTPROCESS` | [ValidationClient.java:6799](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L6799>) |
| `FACET_POW_GUARD_CENSUS` | [ModGlslTranslator.java:3971](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/shader/ModGlslTranslator.java#L3971>) |
| `FACET_PRESENT` | [FacetLogLimiter.java:82](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FacetLogLimiter.java#L82>), [PresentSwapchain.java:794](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PresentSwapchain.java#L794>) |
| `FACET_PRESENTED_DUMP_HELD` | [PresentSwapchain.java:122](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PresentSwapchain.java#L122>) |
| `FACET_PRESENTED_IMAGE` | [ValidationClient.java:12446](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L12446>) |
| `FACET_PRESENT_COUNTER_RESTART` | [ValidationClient.java:5275](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L5275>) |
| `FACET_PRESENT_DIAGNOSTICS_FAILED` | [VulkanSwapchain.java:2423](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L2423>) |
| `FACET_PRESENT_INTERVAL` | [FrameBudgetTimings.java:408](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameBudgetTimings.java#L408>) |
| `FACET_PRESENT_INTERVAL_SUMMARY` | [FrameBudgetTimings.java:718](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameBudgetTimings.java#L718>) |
| `FACET_PRESENT_MODE` | [VulkanSwapchain.java:3668](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L3668>) |
| `FACET_PRESENT_MODE_REQUEST` | [VulkanSwapchain.java:219](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L219>), [VulkanSwapchain.java:260](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L260>), [VulkanSwapchain.java:286](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L286>) |
| `FACET_PRESENT_PATCH` | [PresentSwapchain.java:914](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PresentSwapchain.java#L914>) |
| `FACET_PRESENT_SELECTION_REFUSED` | [VulkanContext.java:4171](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L4171>) |
| `FACET_PRESENT_SLOW` | [PresentSwapchain.java:763](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PresentSwapchain.java#L763>) |
| `FACET_PRESENT_TIMING` | [VulkanSwapchain.java:1835](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L1835>) |
| `FACET_PREWARM_TEARDOWN` | [VulkanContext.java:3851](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L3851>) |
| `FACET_PROBE_BORROW` | [HighlightProbe.java:166](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/HighlightProbe.java#L166>) |
| `FACET_PROBE_DRAW` | [HighlightProbe.java:128](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/HighlightProbe.java#L128>) |
| `FACET_PROBE_POISON` | [HighlightProbe.java:99](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/HighlightProbe.java#L99>) |
| `FACET_PROJ_PROBE` | [Lane2ImmediateRecorder.java:17345](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L17345>) |
| `FACET_PUBLISH_FRAME_DEPTH_TEXTURE_REFUSED` | [Lane2ImmediateRecorder.java:8590](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L8590>) |
| `FACET_PUBLISH_FRAME_TEXTURE_REFUSED` | [Lane2ImmediateRecorder.java:8403](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L8403>) |
| `FACET_PUBLISH_REGISTRY_REFUSED` | [Lane2ImmediateRecorder.java:8615](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L8615>) |
| `FACET_RAW_ATTACH` | [FacetGllessHint.java:2215](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java#L2215>) |
| `FACET_RAW_ATTACH_RELATCH` | [Lane2ImmediateRecorder.java:7247](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L7247>) |
| `FACET_RAW_BIND_GAME_FRAMEBUFFER` | [Lane2ImmediateRecorder.java:7304](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L7304>) |
| `FACET_RAW_BIND_REGISTER` | [Lane2ImmediateRecorder.java:7328](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L7328>) |
| `FACET_RAW_DEPTH_REGISTER` | [Lane2ImmediateRecorder.java:7403](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L7403>) |
| `FACET_RAW_FBO` | [DirectGlCaptureEntry.java:2759](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java#L2759>) |
| `FACET_RAW_FBO_ADOPTED` | [Lane2ImmediateRecorder.java:8025](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L8025>), [Lane2ImmediateRecorder.java:8052](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L8052>) |
| `FACET_RAW_FBO_DEPTH` | [DirectGlCaptureEntry.java:2726](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java#L2726>) |
| `FACET_RAW_FBO_ID_PROBE` | [RawFboIdentityProbe.java:38](<../validation/client/src/main/java/org/soutalab/facet/validation/RawFboIdentityProbe.java#L38>), [RawFboIdentityProbe.java:272](<../validation/client/src/main/java/org/soutalab/facet/validation/RawFboIdentityProbe.java#L272>) |
| `FACET_RAW_FBO_LEVEL` | [DirectGlCaptureEntry.java:2714](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java#L2714>) |
| `FACET_READBACK_PHASES` | [VulkanSwapchain.java:906](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L906>) |
| `FACET_READBACK_QUARANTINED` | [VulkanContext.java:292](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L292>) |
| `FACET_READ_PIXELS` | [DirectGlCaptureEntry.java:1597](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java#L1597>), [DirectGlCaptureEntry.java:1606](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java#L1606>), [DirectGlCaptureEntry.java:1653](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java#L1653>), [DirectGlCaptureEntry.java:1660](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java#L1660>), [TextureCopyService.java:1239](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TextureCopyService.java#L1239>) |
| `FACET_READ_PIXELS_ENTRY` | [DirectGlCaptureEntry.java:1582](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java#L1582>) |
| `FACET_READ_PIXELS_WINDOW` | [TextureCopyService.java:1231](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TextureCopyService.java#L1231>) |
| `FACET_READ_RESOLVE` | [TextureCopyService.java:1082](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TextureCopyService.java#L1082>) |
| `FACET_READ_VIRGIN_PAIR` | [TextureCopyService.java:1069](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TextureCopyService.java#L1069>) |
| `FACET_RECORD` | [BackendDiagnostics.java:43](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendDiagnostics.java#L43>) |
| `FACET_REFUSALS_BY_FORMAT` | [WorldVertexBufferUploaderMixin.java:277](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/WorldVertexBufferUploaderMixin.java#L277>) |
| `FACET_REGISTRY_TEXTURE` | [VulkanImmediateTextureRecordsPipeline.java:858](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanImmediateTextureRecordsPipeline.java#L858>) |
| `FACET_RENDERENTITIES` | [RenderGlobalAnchorMixin.java:129](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/terrain/RenderGlobalAnchorMixin.java#L129>) |
| `FACET_RENDERERLESS_ENTITY_SPAWNED` | [ValidationClient.java:4107](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L4107>) |
| `FACET_REPLACE_DROP` | [Lane2ImmediateRecorder.java:14378](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L14378>) |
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
| `FACET_SAMPLER` | [VulkanGlTexture.java:3613](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L3613>) |
| `FACET_SAMPLER_ANISOTROPY` | [VulkanGlTexture.java:3149](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L3149>) |
| `FACET_SAMPLER_FILTER` | [VulkanGlTexture.java:3155](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L3155>) |
| `FACET_SAMPLER_REACH` | [VulkanGlTexture.java:3223](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L3223>), [VulkanGlTexture.java:3251](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L3251>) |
| `FACET_SDL_EVENT` | [FacetSdlEventTrace.java:37](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FacetSdlEventTrace.java#L37>), [FacetSdlEventTrace.java:42](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FacetSdlEventTrace.java#L42>) |
| `FACET_SDL_LOG` | [FacetSdlLogTransformer.java:70](<../forge122/src/main/java/org/soutalab/facet/core/FacetSdlLogTransformer.java#L70>), [FacetSdlLogTransformer.java:75](<../forge122/src/main/java/org/soutalab/facet/core/FacetSdlLogTransformer.java#L75>) |
| `FACET_SELECTION_MATRIX` | [SelectionMatrixDump.java:118](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/SelectionMatrixDump.java#L118>) |
| `FACET_SELECTION_MATRIX_MISSING` | [SelectionMatrixDump.java:106](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/SelectionMatrixDump.java#L106>) |
| `FACET_SHADER_MODULE` | [SpirvShaders.java:240](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/SpirvShaders.java#L240>) |
| `FACET_SHADER_PROGRAM_REFUSED` | [Lane2ImmediateRecorder.java:11597](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L11597>) |
| `FACET_SHADER_PROGRAM_REFUSED_SITE` | [Lane2ImmediateRecorder.java:11606](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L11606>) |
| `FACET_SHADOW_STAGE` | [ValidationClient.java:15159](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L15159>) |
| `FACET_SHARED_DEPTH` | [Lane2ImmediateRecorder.java:16518](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L16518>) |
| `FACET_SHARED_DEPTH_CLEAR_REFUSED` | [Lane2ImmediateRecorder.java:18074](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L18074>) |
| `FACET_SHARED_LAYOUT` | [VulkanGlTexture.java:1496](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L1496>), [VulkanGlTexture.java:1536](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L1536>) |
| `FACET_SHARED_LAYOUT_ABANDON` | [VulkanGlTexture.java:713](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L713>), [VulkanGlTexture.java:805](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L805>) |
| `FACET_SHARED_LAYOUT_COMMIT` | [VulkanGlTexture.java:765](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L765>) |
| `FACET_SHARED_LAYOUT_DECLARED` | [VulkanGlTexture.java:838](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L838>) |
| `FACET_SHARED_LAYOUT_UNBOUND` | [VulkanGlTexture.java:981](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L981>) |
| `FACET_SIGN_TEXT_CACHE` | [SignTextCache.java:64](<../forge122/src/main/java/org/soutalab/facet/impl/render/producer/SignTextCache.java#L64>) |
| `FACET_SKIP_DECISION` | [VulkanTextureRegistry.java:1235](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L1235>) |
| `FACET_SKY_DRAW` | [Lane2ImmediateRecorder.java:22662](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L22662>) |
| `FACET_SKY_FAN` | [Lane2ImmediateRecorder.java:9082](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L9082>) |
| `FACET_SKY_FRAME` | [Lane2ImmediateRecorder.java:9069](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L9069>) |
| `FACET_SKY_FRAME_PROBE` | [Lane2ImmediateRecorder.java:9021](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L9021>) |
| `FACET_SKY_GROUP` | [Lane2ImmediateRecorder.java:9093](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L9093>) |
| `FACET_SKY_PRESENT_PROBE` | [PresentSwapchain.java:964](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PresentSwapchain.java#L964>) |
| `FACET_SLOTDUMP` | [VulkanTextureRegistry.java:441](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L441>), [VulkanTextureRegistry.java:448](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L448>), [VulkanTextureRegistry.java:541](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L541>) |
| `FACET_SLOT_WAIT` | [FrameCoordinator.java:897](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameCoordinator.java#L897>) |
| `FACET_SMOKE_SLOT` | [ModelSmokeSlots.java:64](<../forge122/src/main/java/org/soutalab/facet/impl/model/ModelSmokeSlots.java#L64>) |
| `FACET_SPLASH_FLIP` | [Lane2ImmediateRecorder.java:14661](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L14661>) |
| `FACET_SPLASH_HANDLES` | [Lane2ImmediateRecorder.java:14774](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L14774>), [Lane2ImmediateRecorder.java:14779](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L14779>) |
| `FACET_SPLASH_HOOK` | [MinecraftMixin.java:328](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/MinecraftMixin.java#L328>), [MinecraftMixin.java:346](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/MinecraftMixin.java#L346>), [MinecraftMixin.java:362](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/MinecraftMixin.java#L362>), [MinecraftMixin.java:366](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/MinecraftMixin.java#L366>), [ValidationClient.java:9510](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L9510>) |
| `FACET_SPLASH_PAIRPOST` | [Lane2ImmediateRecorder.java:14687](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L14687>) |
| `FACET_SPLASH_PROBE` | [Lane2ImmediateRecorder.java:14841](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L14841>) |
| `FACET_SRC` | [VulkanGlTexture.java:3910](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L3910>), [VulkanGlTexture.java:4027](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L4027>) |
| `FACET_STAGE_DUMP` | [TextureCopyService.java:872](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TextureCopyService.java#L872>) |
| `FACET_STAGE_QUARANTINED` | [StageGate.java:195](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/StageGate.java#L195>) |
| `FACET_STAGING_RELEASED` | [VulkanGlTexture.java:4956](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L4956>) |
| `FACET_STALE_COLOR_TEXTURE` | [Lane2ImmediateRecorder.java:8101](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L8101>) |
| `FACET_STALL` | [FrameCoordinator.java:1809](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameCoordinator.java#L1809>) |
| `FACET_STREAM_SLICE_REFUSED` | [DirectGlDrawAssembler.java:2038](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/backend/DirectGlDrawAssembler.java#L2038>) |
| `FACET_SUBMIT_FAULT` | [VulkanSubmitFault.java:41](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSubmitFault.java#L41>) |
| `FACET_SURFACE_ANDROID` | [VulkanSwapchain.java:1368](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L1368>) |
| `FACET_SURFACE_WAYLAND` | [VulkanSwapchain.java:1162](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L1162>) |
| `FACET_SURFACE_WIN32` | [VulkanSwapchain.java:1103](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L1103>) |
| `FACET_SWAPCHAIN` | [VulkanSwapchain.java:3789](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L3789>) |
| `FACET_SWAPCHAIN_ACQUIRE_ABANDONED` | [VulkanSwapchain.java:3249](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L3249>) |
| `FACET_SWAPCHAIN_DRAIN_UNCONFIRMED` | [VulkanSwapchain.java:3278](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L3278>) |
| `FACET_SWAPCHAIN_FAILED` | [PresentSwapchain.java:354](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PresentSwapchain.java#L354>) |
| `FACET_SWAPCHAIN_IMAGE_INIT` | [VulkanSwapchain.java:3951](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L3951>), [VulkanSwapchain.java:3963](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L3963>), [VulkanSwapchain.java:3975](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L3975>) |
| `FACET_SWAPCHAIN_INIT` | [VulkanSwapchain.java:3845](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L3845>) |
| `FACET_SWAPPOINT` | [MinecraftMixin.java:644](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/MinecraftMixin.java#L644>) |
| `FACET_SWAPPOINT_EXCEPTION` | [VulkanBackendAdapter.java:962](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanBackendAdapter.java#L962>) |
| `FACET_TARGET_FORMAT` | [TargetFormatCensus.java:270](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TargetFormatCensus.java#L270>) |
| `FACET_TARGET_IMAGE` | [Lane2ImmediateRecorder.java:7866](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L7866>) |
| `FACET_TEARDOWN` | [VulkanBackendAdapter.java:1501](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanBackendAdapter.java#L1501>), [VulkanContext.java:3204](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L3204>), [VulkanContext.java:3288](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L3288>), [VulkanContext.java:3327](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L3327>) |
| `FACET_TERRAIN_CENSUS` | [FacetLogLimiter.java:83](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FacetLogLimiter.java#L83>), [FacetTerrainDriver.java:680](<../forge122/src/main/java/org/soutalab/facet/forge/terrain/FacetTerrainDriver.java#L680>), [FacetTerrainDriver.java:886](<../forge122/src/main/java/org/soutalab/facet/forge/terrain/FacetTerrainDriver.java#L886>) |
| `FACET_TERRAIN_DEPTH_TARGET_DRAW` | [Lane2ImmediateRecorder.java:18320](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L18320>) |
| `FACET_TERRAIN_STATS` | [TerrainStatisticsReport.java:170](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TerrainStatisticsReport.java#L170>) |
| `FACET_TEXTURE_DELETED` | [CaptureUploadContext.java:224](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/CaptureUploadContext.java#L224>) |
| `FACET_TEXTURE_DIAG` | [CopyReadSide.java:1311](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/CopyReadSide.java#L1311>) |
| `FACET_TEXTURE_FAULT` | [VulkanTextureFault.java:98](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureFault.java#L98>) |
| `FACET_TEXTURE_IMAGE` | [BackendDiagnostics.java:1208](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendDiagnostics.java#L1208>) |
| `FACET_TEXTURE_RESPECIFIED` | [CaptureUploadContext.java:116](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/CaptureUploadContext.java#L116>) |
| `FACET_TEXTURE_SITE` | [WorldVertexBufferUploaderMixin.java:944](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/WorldVertexBufferUploaderMixin.java#L944>) |
| `FACET_TEXUNIT_ANSWER` | [DirectGlCaptureEntry.java:1486](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java#L1486>) |
| `FACET_TEX_COPY` | [CaptureUploadContext.java:295](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/CaptureUploadContext.java#L295>) |
| `FACET_TEX_COPY_SERVED` | [TextureCopyService.java:804](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TextureCopyService.java#L804>) |
| `FACET_TEX_PARAM` | [TextureParameterRecord.java:156](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TextureParameterRecord.java#L156>) |
| `FACET_TEX_PARAM_QUERY` | [TextureParameterRecord.java:287](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TextureParameterRecord.java#L287>) |
| `FACET_TEX_VERTICES` | [BackendDiagnostics.java:1242](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendDiagnostics.java#L1242>) |
| `FACET_TICK_SPLIT` | [TickTimings.java:361](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TickTimings.java#L361>), [TickTimings.java:376](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TickTimings.java#L376>) |
| `FACET_TICK_SPLIT2` | [TickTimings.java:365](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TickTimings.java#L365>), [TickTimings.java:419](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TickTimings.java#L419>) |
| `FACET_TRANSFORM_CENSUS` | [FacetGllessHint.java:1630](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java#L1630>) |
| `FACET_UNIT_BIND` | [Lane2ImmediateState.java:1011](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/lane2/Lane2ImmediateState.java#L1011>) |
| `FACET_UNIT_SWITCH` | [Lane2ImmediateState.java:1153](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/lane2/Lane2ImmediateState.java#L1153>) |
| `FACET_UNKNOWN_IDENTITY_MIRROR` | [Lane2ImmediateRecorder.java:15546](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L15546>) |
| `FACET_UNKNOWN_SYMBOLS` | [DirectGlCaptureEntry.java:303](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java#L303>) |
| `FACET_UNMAPPED` | [Lane2ImmediateRecorder.java:10393](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L10393>), [WorldVertexBufferUploaderMixin.java:354](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/WorldVertexBufferUploaderMixin.java#L354>) |
| `FACET_UNMAPPED_LAYOUT` | [Lane2ImmediateRecorder.java:10394](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L10394>), [WorldVertexBufferUploaderMixin.java:798](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/WorldVertexBufferUploaderMixin.java#L798>) |
| `FACET_UNMAPPED_REFUSED` | [WorldVertexBufferUploaderMixin.java:558](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/WorldVertexBufferUploaderMixin.java#L558>) |
| `FACET_UNSUPPORTED_INSTANCED` | [FacetGllessHint.java:1759](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java#L1759>), [FacetGllessNativeTransformer.java:918](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessNativeTransformer.java#L918>) |
| `FACET_UPLOAD_CALLER` | [TextureUtilMixin.java:181](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/TextureUtilMixin.java#L181>) |
| `FACET_UPLOAD_EXTENT` | [VulkanGlTexture.java:4770](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L4770>) |
| `FACET_UPLOAD_FLUSH` | [VulkanContext.java:6046](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L6046>) |
| `FACET_UPSTREAM` | [UpstreamArrivalCensus.java:144](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/UpstreamArrivalCensus.java#L144>) |
| `FACET_VALIDATION` | [ValidationSupport.java:97](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ValidationSupport.java#L97>) |
| `FACET_VALIDATION_UNAVAILABLE` | [VulkanContext.java:4022](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L4022>), [VulkanContext.java:4031](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L4031>) |
| `FACET_VERIFY` | [BackendReport.java:35](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendReport.java#L35>), [FacetF3Overlay.java:100](<../forge122/src/main/java/org/soutalab/facet/forge/ui/FacetF3Overlay.java#L100>) |
| `FACET_VERTEX_WRITE_PROBE` | [VertexWriteProbe.java:254](<../facet-core/src/harness/java/org/soutalab/facet/harness/VertexWriteProbe.java#L254>) |
| `FACET_VULKAN` | [FacetPackCompiler.java:641](<../facet-vulkan/src/main/java/org/soutalab/facet/shader/compiler/FacetPackCompiler.java#L641>) |
| `FACET_VULKAN_DEVICE_LOST` | [VulkanContext.java:2527](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L2527>), [VulkanContext.java:2687](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L2687>), [VulkanContext.java:3113](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L3113>), [VulkanContext.java:3125](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L3125>), [VulkanContext.java:3172](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L3172>), [VulkanContext.java:3180](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L3180>), [VulkanContext.java:3228](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L3228>), [VulkanContext.java:3233](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L3233>), [VulkanContext.java:3249](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L3249>), [VulkanContext.java:3257](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L3257>) |
| `FACET_WAIT_CENSUS` | [VulkanContext.java:3138](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L3138>), [VulkanContext.java:3161](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L3161>), [VulkanContext.java:3265](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L3265>) |
| `FACET_WARM_WINDOW` | [ValidationClient.java:4580](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L4580>), [ValidationClient.java:4584](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L4584>) |
| `FACET_WINDOW` | [FacetWindow.java:69](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FacetWindow.java#L69>), [FacetWindow.java:118](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FacetWindow.java#L118>), [FacetWindow.java:125](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FacetWindow.java#L125>) |
| `FACET_WINDOW_CENSUS` | [BackendDiagnostics.java:1277](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendDiagnostics.java#L1277>) |
| `FACET_WINDOW_DESCRIPTORS` | [BackendDiagnostics.java:1516](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendDiagnostics.java#L1516>) |
| `FACET_WINDOW_DRAW` | [BackendDiagnostics.java:1290](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendDiagnostics.java#L1290>), [Lane2ImmediateRecorder.java:16929](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L16929>) |
| `FACET_WINDOW_GL` | [FacetGllessHint.java:1538](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java#L1538>), [FacetGllessHint.java:1636](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java#L1636>) |
| `FACET_WINDOW_IMAGES` | [BackendDiagnostics.java:1514](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendDiagnostics.java#L1514>) |
| `FACET_WINDOW_IMAGE_MEANS` | [BackendDiagnostics.java:1512](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendDiagnostics.java#L1512>) |
| `FACET_WINDOW_ORDER` | [Lane2ImmediateRecorder.java:14571](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L14571>) |
| `FACET_WINDOW_PIPELINES` | [BackendDiagnostics.java:1552](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendDiagnostics.java#L1552>) |
| `FACET_WINDOW_RENDERER` | [MinecraftMixin.java:567](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/MinecraftMixin.java#L567>), [MinecraftMixin.java:573](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/MinecraftMixin.java#L573>), [MinecraftMixin.java:593](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/MinecraftMixin.java#L593>) |
| `FACET_WINDOW_SITE` | [Lane2ImmediateRecorder.java:20430](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L20430>) |
| `FACET_WINDOW_SIZE_CHANGED` | [ValidationClient.java:9241](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L9241>) |
| `FACET_WINDOW_SPLIT` | [Lane2ImmediateRecorder.java:9624](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L9624>) |
| `FACET_WINDOW_STATE` | [BackendDiagnostics.java:1584](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendDiagnostics.java#L1584>) |
| `FACET_WINDOW_TEXMATRIX` | [BackendDiagnostics.java:1494](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendDiagnostics.java#L1494>) |
| `FACET_WINDOW_TILE_OFFSETS` | [BackendDiagnostics.java:1474](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendDiagnostics.java#L1474>) |
| `FACET_WINDOW_VERTEX_ALPHA` | [BackendDiagnostics.java:1479](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendDiagnostics.java#L1479>) |
| `FACET_WINDOW_VERTICES` | [BackendDiagnostics.java:1475](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendDiagnostics.java#L1475>) |
| `FACET_WORLD_ENTRY` | [FacetWorldEntryWatch.java:34](<../forge122/src/main/java/org/soutalab/facet/core/FacetWorldEntryWatch.java#L34>) |
| `FACET_WORLD_MATRIX` | [Lane2ImmediateRecorder.java:5251](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L5251>) |
| `FACET_WORLD_START` | [ValidationClient.java:9002](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L9002>) |
| `FACET_ZERO_HANDLE` | [VulkanGlTexture.java:2910](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L2910>) |
| `FACET_ZERO_VIEW_REFUSAL` | [VulkanImmediateItemRecordsPipeline.java:441](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanImmediateItemRecordsPipeline.java#L441>), [VulkanImmediateTextureRecordsPipeline.java:907](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanImmediateTextureRecordsPipeline.java#L907>), [VulkanImmediateTextureRecordsPipeline.java:1022](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanImmediateTextureRecordsPipeline.java#L1022>) |

## 計器バンドル（glprobe 場面カタログ）

出典は `docs/glprobe-scenes.json` の `bundles`（正本はカタログ側）で、バンドル→計器の対応を再生成で機械的に保つための表。
プロパティ／マーカーとして解決できた項目は索引内の位置へリンクする。解決できない項目は読み出し名としてそのまま載せる（終端 census・ハーネス JSON・VUID 収集など、ソース計器でない読み出し）。

| バンドル | 版 | 計器・読み出し | 種別 | 位置 |
|---|---|---|---|---|
| `bundle-discriminator` | 2 | `facet.debug.glprobeDiscriminator` | 読み出し |  |
| `bundle-discriminator` | 2 | `facet.debug.ffpMatrixDump` | 読み出し |  |
| `bundle-discriminator-window` | 1 | `facet.debug.ffpMatrixDumpFrame` | 読み出し |  |
| `bundle-discriminator-window` | 1 | `facet.debug.ffpMatrixDumpFrames` | 読み出し |  |
| `bundle-drawuv` | 2 | `facet.debug.glprobeDrawUv` | プロパティ | [GlProbeDrawUvLog.java:40](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/backend/GlProbeDrawUvLog.java#L40>) |
| `bundle-fn-census` | 1 | `facet.debug.fnCensus` | 読み出し |  |
| `bundle-mirror` | 2 | `facet.vulkan.mirrorDump` | プロパティ | [VulkanGlTexture.java:140](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L140>) |
| `bundle-mirror` | 2 | `FACET_MIRROR_SOURCE rows` | マーカー | [VulkanTextureRegistry.java:2291](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L2291>) |
| `bundle-mirror` | 2 | `facet.debug.mirrorSourceWatch` | プロパティ | [VulkanTextureRegistry.java:344](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L344>) |
| `bundle-verify-core` | 1 | `FACET_VERIFY terminal census` | マーカー | [BackendReport.java:35](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendReport.java#L35>), [FacetF3Overlay.java:100](<../forge122/src/main/java/org/soutalab/facet/forge/ui/FacetF3Overlay.java#L100>) |
| `bundle-verify-core` | 1 | `VUID` | 読み出し |  |
| `bundle-verify-core` | 1 | `facet-validation.json` | 読み出し |  |
