# Facet 計器索引（自動生成）

生成: `python3 scripts/instrument-index.py`。手で編集しない。

システムプロパティの読み取りキー **80 個**／文字列内マーカー **669 個**。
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
| [facet.debug](#group-facet-debug) | 37 |
| [facet.dynamicLights](#group-facet-dynamicLights) | 1 |
| [facet.f3](#group-facet-f3) | 1 |
| [facet.glless](#group-facet-glless) | 1 |
| [facet.lane1](#group-facet-lane1) | 2 |
| [facet.luxColoredLights](#group-facet-luxColoredLights) | 1 |
| [facet.pack](#group-facet-pack) | 2 |
| [facet.patch](#group-facet-patch) | 2 |
| [facet.quickbench](#group-facet-quickbench) | 2 |
| [facet.shaderc](#group-facet-shaderc) | 2 |
| [facet.spirvCache](#group-facet-spirvCache) | 2 |
| [facet.terrain](#group-facet-terrain) | 1 |
| [facet.validation](#group-facet-validation) | 1 |
| [facet.vulkan](#group-facet-vulkan) | 24 |

<a id="group-facet-allowCompetitors"></a>
## `facet.allowCompetitors.*`

| キー | 読み取りAPI | 位置 |
|---|---|---|
| `facet.allowCompetitors` | `DebugProps.bool` | [FacetCompetitors.java:155](<../forge122/src/main/java/org/soutalab/facet/core/FacetCompetitors.java#L155>) |

<a id="group-facet-debug"></a>
## `facet.debug.*`

| キー | 読み取りAPI | 位置 |
|---|---|---|
| `facet.debug.atlasPoisonCells` | `System.getProperty` | [AtlasWriteJournal.java:224](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/AtlasWriteJournal.java#L224>) |
| `facet.debug.atlasPoisonRepeat` | `Boolean.getBoolean` | [AtlasWriteJournal.java:202](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/AtlasWriteJournal.java#L202>) |
| `facet.debug.bindlessSlotDump` | `System.getProperty` | [Lane2ImmediateRecorder.java:22927](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L22927>), [VulkanTextureRegistry.java:541](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L541>), [BindlessTextureBinding.java:60](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/bindless/BindlessTextureBinding.java#L60>) |
| `facet.debug.faceTableWatch` | `System.getProperty` | [FaceTableCensus.java:66](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FaceTableCensus.java#L66>) |
| `facet.debug.flickerArm` | `DebugProps.bool`, `System.getProperty` | [VulkanSwapchain.java:619](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L619>), [VulkanSwapchain.java:2739](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L2739>) |
| `facet.debug.flickerDump` | `DebugProps.bool` | [VulkanSwapchain.java:555](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L555>) |
| `facet.debug.flickerSample` | `DebugProps.bool` | [VulkanSwapchain.java:551](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L551>) |
| `facet.debug.glprobeDrawUv` | `DebugProps.bool` | [GlProbeDrawUvLog.java:40](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/backend/GlProbeDrawUvLog.java#L40>) |
| `facet.debug.groupCensus` | `DebugProps.bool` | [Lane2ImmediateRecorder.java:21377](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L21377>) |
| `facet.debug.guiDrawCensus` | `DebugProps.bool` | [GuiDrawCensus.java:94](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/GuiDrawCensus.java#L94>) |
| `facet.debug.indirectGateDump` | `DebugProps.bool` | [IndirectGateDump.java:60](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/backend/IndirectGateDump.java#L60>) |
| `facet.debug.indirectGateDumpLimit` | `Integer.getInteger` | [IndirectGateDump.java:49](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/backend/IndirectGateDump.java#L49>) |
| `facet.debug.lane1SinkTrace` | `System.getProperty` | [Lane1SinkTrace.java:59](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/Lane1SinkTrace.java#L59>), [Lane1SinkTrace.java:384](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/Lane1SinkTrace.java#L384>) |
| `facet.debug.lane4DisableBayerFade` | `DebugProps.bool` | [Lane4LodFrontend.java:217](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane4/Lane4LodFrontend.java#L217>) |
| `facet.debug.lane4DisableOverlapDiscard` | `DebugProps.bool` | [Lane4LodFrontend.java:222](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane4/Lane4LodFrontend.java#L222>) |
| `facet.debug.lightLevelDump` | `DebugProps.bool` | [LightLevelDump.java:95](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/backend/LightLevelDump.java#L95>) |
| `facet.debug.lightLevelDumpLimit` | `Integer.getInteger` | [LightLevelDump.java:72](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/backend/LightLevelDump.java#L72>) |
| `facet.debug.lineNoDepth` | `DebugProps.bool` | [Lane2ImmediateRecorder.java:585](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L585>) |
| `facet.debug.lineStreamDump` | `DebugProps.bool` | [LineStreamDump.java:39](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/LineStreamDump.java#L39>) |
| `facet.debug.logLinesPerTag` | `Integer.getInteger`, `System.getProperty` | [FacetLogLimiter.java:36](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FacetLogLimiter.java#L36>), [FacetLogLimiter.java:52](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FacetLogLimiter.java#L52>), [FacetLogLimiter.java:62](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FacetLogLimiter.java#L62>) |
| `facet.debug.ltCacheProbe` | `System.getProperty` | [LittleTilesTerrainAdapter.java:60](<../forge122/src/main/java/org/soutalab/facet/impl/compat/littletiles/LittleTilesTerrainAdapter.java#L60>) |
| `facet.debug.mirrorSourceLogLimit` | `Integer.getInteger` | [VulkanTextureRegistry.java:344](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L344>) |
| `facet.debug.mirrorSourceWatch` | `System.getProperty` | [VulkanTextureRegistry.java:354](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L354>) |
| `facet.debug.modelPerCommandDraw` | `DebugProps.bool` | [VulkanModelInstances.java:115](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanModelInstances.java#L115>) |
| `facet.debug.packAttachmentReadback` | `DebugProps.bool` | [PackAttachmentReadbackProbe.java:202](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackAttachmentReadbackProbe.java#L202>) |
| `facet.debug.packAttachmentReadbackDumpLimit` | `Integer.getInteger` | [PackAttachmentReadbackProbe.java:211](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackAttachmentReadbackProbe.java#L211>) |
| `facet.debug.packAttachmentReadbackFrame` | `Integer.getInteger` | [PackAttachmentReadbackProbe.java:209](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackAttachmentReadbackProbe.java#L209>) |
| `facet.debug.packAttachmentReadbackFrames` | `Integer.getInteger` | [PackAttachmentReadbackProbe.java:210](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackAttachmentReadbackProbe.java#L210>) |
| `facet.debug.packAttachmentReadbackPoints` | `System.getProperty` | [PackAttachmentReadbackProbe.java:208](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackAttachmentReadbackProbe.java#L208>) |
| `facet.debug.packAttachmentReadbackRegions` | `System.getProperty` | [PackAttachmentReadbackProbe.java:207](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackAttachmentReadbackProbe.java#L207>) |
| `facet.debug.packAttachmentReadbackTargets` | `System.getProperty` | [PackAttachmentReadbackProbe.java:206](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackAttachmentReadbackProbe.java#L206>) |
| `facet.debug.packRepackGrowthLog` | `DebugProps.bool` | [PackGpuVertexRepack.java:542](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackGpuVertexRepack.java#L542>) |
| `facet.debug.periodicLogs` | `DebugProps.bool`, `System.getProperty` | [PeriodicLog.java:14](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PeriodicLog.java#L14>), [PeriodicLog.java:34](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PeriodicLog.java#L34>) |
| `facet.debug.probes` | `System.getProperty` | [FacetDebugFlags.java:169](<../facet-core/src/main/java/org/soutalab/facet/core/FacetDebugFlags.java#L169>) |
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
| `facet.lane1.gpuCull` | `System.getProperty` | [Lane1TerrainFrontend.java:739](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/Lane1TerrainFrontend.java#L739>), [Lane1TerrainFrontend.java:743](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/Lane1TerrainFrontend.java#L743>) |
| `facet.lane1.hiZ` | `System.getProperty` | [Lane1TerrainFrontend.java:740](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/Lane1TerrainFrontend.java#L740>), [Lane1TerrainFrontend.java:745](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/Lane1TerrainFrontend.java#L745>), [Lane1TerrainFrontend.java:747](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/Lane1TerrainFrontend.java#L747>) |

<a id="group-facet-luxColoredLights"></a>
## `facet.luxColoredLights.*`

| キー | 読み取りAPI | 位置 |
|---|---|---|
| `facet.luxColoredLights` | `System.getProperty` | [LuxColoredLightFeed.java:61](<../forge122/src/main/java/org/soutalab/facet/forge/light/LuxColoredLightFeed.java#L61>) |

<a id="group-facet-pack"></a>
## `facet.pack.*`

| キー | 読み取りAPI | 位置 |
|---|---|---|
| `facet.pack.gpuVertexRepack` | `System.getProperty` | [PackGpuVertexRepack.java:537](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackGpuVertexRepack.java#L537>) |
| `facet.pack.repackCachePersistent` | `System.getProperty` | [PackRepackCache.java:97](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackRepackCache.java#L97>) |

<a id="group-facet-patch"></a>
## `facet.patch.*`

| キー | 読み取りAPI | 位置 |
|---|---|---|
| `facet.patch.census` | `DebugProps.bool` | [PatchLedger.java:134](<../facet-vulkan/src/main/java/org/soutalab/facet/patch/PatchLedger.java#L134>) |
| `facet.patch.file` | `System.getProperty` | [PatchLedger.java:130](<../facet-vulkan/src/main/java/org/soutalab/facet/patch/PatchLedger.java#L130>) |

<a id="group-facet-quickbench"></a>
## `facet.quickbench.*`

| キー | 読み取りAPI | 位置 |
|---|---|---|
| `facet.quickbench.capture` | `System.getProperty` | [QuickBenchCapture.java:39](<../forge122/src/main/java/org/soutalab/facet/forge/terrain/QuickBenchCapture.java#L39>) |
| `facet.quickbench.captureMax` | `Integer.getInteger` | [QuickBenchCapture.java:40](<../forge122/src/main/java/org/soutalab/facet/forge/terrain/QuickBenchCapture.java#L40>) |

<a id="group-facet-shaderc"></a>
## `facet.shaderc.*`

| キー | 読み取りAPI | 位置 |
|---|---|---|
| `facet.shaderc.slotWaitMs` | `Long.getLong` | [ModShaderCompiler.java:89](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/shader/ModShaderCompiler.java#L89>) |
| `facet.shaderc.timeoutMs` | `Long.getLong` | [ModShaderCompiler.java:48](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/shader/ModShaderCompiler.java#L48>) |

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
| `facet.terrain.greedy` | `System.getProperty` | [FacetTerrainDriver.java:191](<../forge122/src/main/java/org/soutalab/facet/forge/terrain/FacetTerrainDriver.java#L191>), [MesherOptions.java:44](<../forge122/src/main/java/org/soutalab/facet/forge/terrain/MesherOptions.java#L44>) |

<a id="group-facet-validation"></a>
## `facet.validation.*`

| キー | 読み取りAPI | 位置 |
|---|---|---|
| `facet.validation` | `Boolean.getBoolean`, `System.getProperty` | [HarnessConfig.java:70](<../facet-core/src/harness/java/org/soutalab/facet/harness/HarnessConfig.java#L70>), [FramePassTimings.java:614](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FramePassTimings.java#L614>) |

<a id="group-facet-vulkan"></a>
## `facet.vulkan.*`

| キー | 読み取りAPI | 位置 |
|---|---|---|
| `facet.vulkan.asyncPresent` | `System.getProperty` | [AsyncPresentSubmitter.java:67](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/AsyncPresentSubmitter.java#L67>) |
| `facet.vulkan.asyncPresentWaitBoundMillis` | `Long.getLong` | [AsyncPresentSubmitter.java:105](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/AsyncPresentSubmitter.java#L105>) |
| `facet.vulkan.atlasReadback` | `System.getProperty` | [AtlasEstablishmentReadback.java:37](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/AtlasEstablishmentReadback.java#L37>) |
| `facet.vulkan.atlasWriteJournal` | `System.getProperty` | [AtlasWriteJournal.java:81](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/AtlasWriteJournal.java#L81>) |
| `facet.vulkan.bindless` | `System.getProperty` | [VulkanContext.java:6643](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L6643>) |
| `facet.vulkan.depthFormat` | `System.getProperty` | [VulkanDepthFormat.java:246](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanDepthFormat.java#L246>) |
| `facet.vulkan.diagnostics` | `DebugProps.bool`, `System.getProperty` | [VulkanDiagnostics.java:35](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanDiagnostics.java#L35>), [VulkanDiagnostics.java:59](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanDiagnostics.java#L59>) |
| `facet.vulkan.failFenceWait` | `DebugProps.bool` | [FrameCoordinator.java:2854](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameCoordinator.java#L2854>) |
| `facet.vulkan.fractionalPowGuard` | `System.getProperty` | [ModGlslTranslator.java:4414](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/shader/ModGlslTranslator.java#L4414>) |
| `facet.vulkan.frameSlots` | `Integer.getInteger` | [FrameSubmissionScheduler.java:43](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameSubmissionScheduler.java#L43>) |
| `facet.vulkan.hideExternalFdExtensions` | `DebugProps.bool` | [VulkanContext.java:115](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L115>) |
| `facet.vulkan.mirrorDump` | `System.getProperty` | [VulkanGlTexture.java:154](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L154>) |
| `facet.vulkan.paceToRefresh` | `System.getProperty` | [FacetFramePacing.java:48](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FacetFramePacing.java#L48>), [FacetFramePacing.java:88](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FacetFramePacing.java#L88>) |
| `facet.vulkan.packFaultInject` | `Integer.getInteger` | [ShaderPackRuntime.java:298](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/ShaderPackRuntime.java#L298>) |
| `facet.vulkan.packFinalPoison` | `System.getProperty` | [PackFinalPoison.java:83](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackFinalPoison.java#L83>) |
| `facet.vulkan.packShadowRebuildBudget` | `System.getProperty` | [ShadowMapReuseController.java:454](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/ShadowMapReuseController.java#L454>) |
| `facet.vulkan.presentMarker` | `DebugProps.bool` | [VulkanSwapchain.java:501](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L501>) |
| `facet.vulkan.presentTransferOnly` | `System.getProperty` | [VulkanSwapchain.java:95](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L95>) |
| `facet.vulkan.recordsDedicatedPool` | `DebugProps.bool` | [InstanceDataStore.java:376](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/InstanceDataStore.java#L376>) |
| `facet.vulkan.shadowCache` | `System.getProperty` | [ShadowMapReuseController.java:416](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/ShadowMapReuseController.java#L416>) |
| `facet.vulkan.shadowUpdateInterval` | `System.getProperty` | [ShadowMapReuseController.java:445](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/ShadowMapReuseController.java#L445>) |
| `facet.vulkan.swapchainImages` | `Integer.getInteger`, `System.getProperty` | [VulkanSwapchain.java:359](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L359>), [VulkanSwapchain.java:360](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L360>) |
| `facet.vulkan.terrainCensusLog` | `System.getProperty` | [FacetTerrainDriver.java:404](<../forge122/src/main/java/org/soutalab/facet/forge/terrain/FacetTerrainDriver.java#L404>) |
| `facet.vulkan.terrainToBoundTarget` | `System.getProperty` | [Lane2ImmediateRecorder.java:3611](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L3611>) |

## 文字列内マーカー

| マーカー | 位置 |
|---|---|
| `FACET_ACCEPTED` | [Lane2ImmediateRecorder.java:12875](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L12875>) |
| `FACET_ACCEPT_FLUSH` | [FramePassTimings.java:1367](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FramePassTimings.java#L1367>) |
| `FACET_ADOPT_PROBE` | [FramebufferMixin.java:237](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/FramebufferMixin.java#L237>) |
| `FACET_ALLOCATION_EXPERIMENT` | [VulkanContext.java:4752](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L4752>) |
| `FACET_ALLOCATION_FAULT` | [VulkanAllocationFault.java:46](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanAllocationFault.java#L46>), [VulkanAllocationFault.java:60](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanAllocationFault.java#L60>) |
| `FACET_ALL_BLOCKS` | [ValidationClient.java:4188](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L4188>) |
| `FACET_ANIM` | [Lane2ImmediateRecorder.java:5856](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L5856>) |
| `FACET_ANIMATION_BATCH_FAILURE` | [TextureAtlasMixin.java:188](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/features/textures/TextureAtlasMixin.java#L188>) |
| `FACET_ANIM_ANNOUNCE` | [Lane2ImmediateRecorder.java:5546](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L5546>) |
| `FACET_ANIM_TICK` | [TextureAtlasMixin.java:338](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/features/textures/TextureAtlasMixin.java#L338>) |
| `FACET_ANNOUNCE_EXTENT` | [VulkanTextureRegistry.java:1879](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L1879>) |
| `FACET_ARENA_FRAGMENTATION` | [VulkanArena.java:815](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanArena.java#L815>) |
| `FACET_ARENA_UPLOAD` | [VulkanArena.java:633](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanArena.java#L633>) |
| `FACET_ARENA_VERIFY` | [VulkanArena.java:848](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanArena.java#L848>), [VulkanArena.java:857](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanArena.java#L857>), [VulkanArena.java:868](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanArena.java#L868>) |
| `FACET_ARRIVALS` | [WorldVertexBufferUploaderMixin.java:350](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/WorldVertexBufferUploaderMixin.java#L350>) |
| `FACET_ASYNC_COMPUTE` | [VulkanContext.java:6778](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L6778>) |
| `FACET_ATLAS_POISON` | [AtlasWriteJournal.java:261](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/AtlasWriteJournal.java#L261>), [AtlasWriteJournal.java:268](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/AtlasWriteJournal.java#L268>) |
| `FACET_ATLAS_READBACK` | [AtlasEstablishmentReadback.java:84](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/AtlasEstablishmentReadback.java#L84>), [AtlasEstablishmentReadback.java:92](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/AtlasEstablishmentReadback.java#L92>) |
| `FACET_ATLAS_READBACK_CELL` | [AtlasEstablishmentReadback.java:185](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/AtlasEstablishmentReadback.java#L185>) |
| `FACET_ATLAS_READBACK_CELLS` | [AtlasEstablishmentReadback.java:163](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/AtlasEstablishmentReadback.java#L163>) |
| `FACET_ATLAS_READBACK_LEVEL` | [AtlasEstablishmentReadback.java:132](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/AtlasEstablishmentReadback.java#L132>) |
| `FACET_AXIS_CELL_ESCAPE_CENSUS` | [ForgeBlockFaceData.java:1010](<../forge122/src/main/java/org/soutalab/facet/forge/terrain/ForgeBlockFaceData.java#L1010>) |
| `FACET_BACKEND_CALLS` | [BackendCallCounters.java:443](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendCallCounters.java#L443>) |
| `FACET_BACKEND_DELETE` | [VulkanBackendAdapter.java:1700](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanBackendAdapter.java#L1700>) |
| `FACET_BAKE_CENSUS` | [ModelBakePolicy.java:127](<../forge122/src/main/java/org/soutalab/facet/impl/model/ModelBakePolicy.java#L127>) |
| `FACET_BATCH_ROUTE` | [Lane2ImmediateRecorder.java:24901](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L24901>) |
| `FACET_BATCH_SITE` | [Lane2ImmediateRecorder.java:11401](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L11401>) |
| `FACET_BELT_RESCUE_CENSUS` | [ForgeBlockFaceData.java:1069](<../forge122/src/main/java/org/soutalab/facet/forge/terrain/ForgeBlockFaceData.java#L1069>) |
| `FACET_BE_BAKE_CENSUS` | [StaticBlockEntityBake.java:214](<../facet-core/src/main/java/org/soutalab/facet/core/frame/StaticBlockEntityBake.java#L214>) |
| `FACET_BINDING7_READBACK` | [LightmapDeviceReadback.java:65](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/LightmapDeviceReadback.java#L65>), [LightmapDeviceReadback.java:75](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/LightmapDeviceReadback.java#L75>), [LightmapDeviceReadback.java:83](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/LightmapDeviceReadback.java#L83>), [LightmapDeviceReadback.java:112](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/LightmapDeviceReadback.java#L112>) |
| `FACET_BINDLESS_CAPABILITIES` | [VulkanContext.java:6649](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L6649>) |
| `FACET_BIND_ENTRY` | [Lane2ImmediateRecorder.java:9611](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L9611>) |
| `FACET_BIND_PENDING` | [Lane2ImmediateRecorder.java:9624](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L9624>) |
| `FACET_BLIT_DEPTH` | [DirectGlCaptureEntry.java:1607](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java#L1607>) |
| `FACET_BLIT_UNSERVED` | [DirectGlCaptureEntry.java:1559](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java#L1559>) |
| `FACET_BLOCKLAYER` | [RenderGlobalMixin.java:221](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/terrain/RenderGlobalMixin.java#L221>) |
| `FACET_BORROW_BYPASS` | [PresentSwapchain.java:449](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PresentSwapchain.java#L449>) |
| `FACET_BOUNDARY_SLOW` | [FrameCoordinator.java:2220](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameCoordinator.java#L2220>) |
| `FACET_BOUNDARY_SPLIT` | [FrameCoordinator.java:2284](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameCoordinator.java#L2284>) |
| `FACET_BOUND_TARGET_CENSUS` | [Lane2ImmediateRecorder.java:3647](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L3647>) |
| `FACET_BOX_PRE` | [Lane2ImmediateRecorder.java:16416](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L16416>) |
| `FACET_BOX_PROBE` | [TextureCopyService.java:947](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TextureCopyService.java#L947>) |
| `FACET_BUFFER_CENSUS` | [FrameStatsReport.java:175](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameStatsReport.java#L175>) |
| `FACET_BUFFER_RETIRED` | [VulkanContext.java:7999](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L7999>), [VulkanContext.java:8404](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L8404>) |
| `FACET_CAMERA_EVENT_PROBE` | [CameraEventProbe.java:26](<../validation/client/src/main/java/org/soutalab/facet/validation/CameraEventProbe.java#L26>) |
| `FACET_CANCEL_NOT_CANCELLABLE` | [GlStateManagerMixin.java:96](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/GlStateManagerMixin.java#L96>) |
| `FACET_CANCEL_STATE` | [GlStateManagerMixin.java:84](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/GlStateManagerMixin.java#L84>) |
| `FACET_CAPS_PROBE` | [FacetGllessHint.java:61](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java#L61>), [FacetGllessHint.java:76](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java#L76>) |
| `FACET_CAPTURE` | [Lane2ImmediateRecorder.java:22941](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L22941>) |
| `FACET_CAPTURED_UPLOAD` | [VulkanGlTexture.java:1772](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L1772>) |
| `FACET_CAPTURESPAN` | [CaptureSpanDump.java:434](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/backend/CaptureSpanDump.java#L434>) |
| `FACET_CAPTURESPAN_CAP` | [CaptureSpanDump.java:429](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/backend/CaptureSpanDump.java#L429>) |
| `FACET_CAPTURE_ENTITY_HOLD` | [ValidationClient.java:8015](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L8015>) |
| `FACET_CAPTURE_MISS` | [VulkanGlTexture.java:1793](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L1793>) |
| `FACET_CAPTURE_PROBE` | [ValidationClient.java:5231](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L5231>) |
| `FACET_CAPTURE_TRACE` | [ValidationClient.java:6697](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L6697>) |
| `FACET_CHAIN_CLEAR` | [Lane2ImmediateRecorder.java:4487](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L4487>) |
| `FACET_CHAIN_FRAME_DUMP` | [CopyReadSide.java:652](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/CopyReadSide.java#L652>), [CopyReadSide.java:682](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/CopyReadSide.java#L682>) |
| `FACET_CHAIN_INPUT_FLUSH` | [VulkanBackendAdapter.java:1276](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanBackendAdapter.java#L1276>) |
| `FACET_CHAIN_INPUT_FLUSH_FAILED` | [VulkanBackendAdapter.java:1252](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanBackendAdapter.java#L1252>) |
| `FACET_CHAIN_PAIR_CLEAR` | [Lane2ImmediateRecorder.java:18372](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L18372>) |
| `FACET_CHAIN_SKIP` | [ShaderGroupMixin.java:196](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/ShaderGroupMixin.java#L196>) |
| `FACET_CHANGE_DIM` | [EntityPlayerMPMixin.java:32](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/EntityPlayerMPMixin.java#L32>) |
| `FACET_CHURN` | [ValidationClient.java:13771](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L13771>) |
| `FACET_CLEANUP_RETIRED` | [VulkanContext.java:7832](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L7832>) |
| `FACET_CLEAR_LATCH` | [Lane2ImmediateRecorder.java:20766](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L20766>) |
| `FACET_CLIENT_CHUNKS` | [ValidationClient.java:5239](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L5239>) |
| `FACET_CLOUD_CELLS` | [ForgeCloudCellsMixin.java:208](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/ForgeCloudCellsMixin.java#L208>), [ForgeCloudCellsMixin.java:319](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/ForgeCloudCellsMixin.java#L319>) |
| `FACET_COMMAND_BUFFER_TARGETS` | [ValidationClient.java:3298](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L3298>) |
| `FACET_COMPACTED_BATCH` | [WorldVertexBufferUploaderMixin.java:429](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/WorldVertexBufferUploaderMixin.java#L429>) |
| `FACET_COMPOSITE_LAYOUT_REFUSED` | [WorldVertexBufferUploaderMixin.java:529](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/WorldVertexBufferUploaderMixin.java#L529>) |
| `FACET_COMPOSITE_REFUSED` | [NativeFramebufferCompositor.java:47](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/NativeFramebufferCompositor.java#L47>), [NativeFramebufferCompositor.java:97](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/NativeFramebufferCompositor.java#L97>), [WorldVertexBufferUploaderMixin.java:572](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/WorldVertexBufferUploaderMixin.java#L572>) |
| `FACET_COPY_CALLER` | [TextureCopyService.java:444](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TextureCopyService.java#L444>) |
| `FACET_COPY_IMAGE` | [CaptureUploadContext.java:338](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/CaptureUploadContext.java#L338>), [CaptureUploadContext.java:375](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/CaptureUploadContext.java#L375>) |
| `FACET_COPY_ORDER` | [TextureCopyService.java:585](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TextureCopyService.java#L585>) |
| `FACET_COPY_READ` | [TextureCopyService.java:1938](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TextureCopyService.java#L1938>) |
| `FACET_COPY_READ_FORMAT_REFUSED` | [TextureCopyService.java:1927](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TextureCopyService.java#L1927>) |
| `FACET_CORNERLIGHT` | [CornerLightCensus.java:65](<../forge122/src/main/java/org/soutalab/facet/forge/terrain/CornerLightCensus.java#L65>) |
| `FACET_CRASH_BREADCRUMBS` | [CrashBreadcrumbs.java:353](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/CrashBreadcrumbs.java#L353>), [CrashBreadcrumbs.java:378](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/CrashBreadcrumbs.java#L378>), [FacetLogLimiter.java:104](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FacetLogLimiter.java#L104>) |
| `FACET_CRASH_CONTEXT` | [CrashBreadcrumbs.java:363](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/CrashBreadcrumbs.java#L363>) |
| `FACET_CRUMB` | [CrashBreadcrumbs.java:370](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/CrashBreadcrumbs.java#L370>), [FacetLogLimiter.java:104](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FacetLogLimiter.java#L104>) |
| `FACET_DEAD_TEXTURE_REFUSED` | [VulkanDescriptorWrites.java:50](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanDescriptorWrites.java#L50>) |
| `FACET_DEBUG_ANNOUNCE` | [Lane2ImmediateRecorder.java:22101](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L22101>), [Lane2ImmediateRecorder.java:22103](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L22103>), [Lane2ImmediateRecorder.java:22105](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L22105>) |
| `FACET_DEBUG_ATLAS_QUAD` | [Lane2ImmediateRecorder.java:22130](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L22130>), [Lane2ImmediateRecorder.java:22132](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L22132>) |
| `FACET_DEBUG_FULLSCREEN` | [PresentSwapchain.java:706](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PresentSwapchain.java#L706>) |
| `FACET_DEBUG_GROWTH` | [Lane2ImmediateRecorder.java:22080](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L22080>), [Lane2ImmediateRecorder.java:22083](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L22083>), [Lane2ImmediateRecorder.java:22085](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L22085>) |
| `FACET_DEBUG_MIRROR` | [Lane2ImmediateRecorder.java:22138](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L22138>), [Lane2ImmediateRecorder.java:22141](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L22141>), [Lane2ImmediateRecorder.java:22144](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L22144>), [Lane2ImmediateRecorder.java:22146](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L22146>) |
| `FACET_DEBUG_REPEAT` | [Lane2ImmediateRecorder.java:22058](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L22058>), [Lane2ImmediateRecorder.java:22061](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L22061>) |
| `FACET_DEBUG_RESIZE` | [Lane2ImmediateRecorder.java:3397](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L3397>) |
| `FACET_DELETE_SETTLED_SLOW` | [VulkanBackendAdapter.java:1660](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanBackendAdapter.java#L1660>) |
| `FACET_DEPTH_CLEAR_APPLY` | [GllessFrameTarget.java:1277](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/GllessFrameTarget.java#L1277>) |
| `FACET_DEPTH_CLEAR_ROUTE` | [Lane2ImmediateRecorder.java:6874](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L6874>) |
| `FACET_DEPTH_COPY` | [CopyReadSide.java:303](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/CopyReadSide.java#L303>) |
| `FACET_DEPTH_COPY_SKIPPED` | [FacetGllessHint.java:1728](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java#L1728>) |
| `FACET_DEPTH_END` | [TextureCopyService.java:680](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TextureCopyService.java#L680>) |
| `FACET_DEPTH_NOTE` | [Lane2ImmediateRecorder.java:7823](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L7823>) |
| `FACET_DEPTH_STAGE` | [TextureCopyService.java:914](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TextureCopyService.java#L914>) |
| `FACET_DESCRIPTOR_FAULT` | [VulkanDescriptorFault.java:56](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanDescriptorFault.java#L56>) |
| `FACET_DESCRIPTOR_VK_RESULT` | [VulkanImmediateTextureRecordsPipeline.java:910](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanImmediateTextureRecordsPipeline.java#L910>) |
| `FACET_DESC_LAYOUT_WRITE` | [VulkanDescriptorWrites.java:101](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanDescriptorWrites.java#L101>) |
| `FACET_DESC_POOL_DESTROYED_WHILE_RECORDING` | [VulkanContext.java:7680](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L7680>) |
| `FACET_DESC_WRITE` | [VulkanImmediateBlockRecordsPipeline.java:61](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanImmediateBlockRecordsPipeline.java#L61>), [VulkanImmediateItemRecordsPipeline.java:135](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanImmediateItemRecordsPipeline.java#L135>), [VulkanImmediateParticleRecordsPipeline.java:68](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanImmediateParticleRecordsPipeline.java#L68>), [VulkanImmediateTextureRecordsPipeline.java:69](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanImmediateTextureRecordsPipeline.java#L69>) |
| `FACET_DEVICE_CONTRACT` | [VulkanContext.java:5992](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L5992>) |
| `FACET_DEVICE_DESCRIPTOR_LIMITS` | [VulkanContext.java:6497](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L6497>) |
| `FACET_DEVICE_FEATURES` | [VulkanContext.java:6785](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L6785>) |
| `FACET_DEVICE_LOST` | [FrameCoordinator.java:3302](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameCoordinator.java#L3302>), [FrameCoordinator.java:3414](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameCoordinator.java#L3414>) |
| `FACET_DIM_ARRIVED` | [ValidationClient.java:4926](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L4926>) |
| `FACET_DIM_BACK_ARRIVED` | [ValidationClient.java:4943](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L4943>) |
| `FACET_DIM_CHANGE` | [ValidationClient.java:5023](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L5023>) |
| `FACET_DIM_GATE` | [ValidationClient.java:7895](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L7895>) |
| `FACET_DIM_GATE_WAIT` | [ValidationClient.java:7889](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L7889>) |
| `FACET_DIM_LEFT` | [ValidationClient.java:5034](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L5034>) |
| `FACET_DIM_PLACEMENT` | [ValidationClient.java:9108](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L9108>) |
| `FACET_DIM_PORTAL_ESCAPE` | [ValidationClient.java:5089](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L5089>) |
| `FACET_DIM_TRACE` | [ValidationClient.java:5045](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L5045>), [ValidationClient.java:8704](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L8704>) |
| `FACET_DIRECT_SUPPLY` | [Lane2ImmediateRecorder.java:5710](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L5710>) |
| `FACET_DISPLAYLIST_COMPILED` | [DisplayListLegacyScreen.java:540](<../validation/client/src/main/java/org/soutalab/facet/validation/DisplayListLegacyScreen.java#L540>) |
| `FACET_DISPLAY_LIST` | [VulkanDisplayListCensus.java:447](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanDisplayListCensus.java#L447>) |
| `FACET_DISPLAY_LIST_CANCELLED` | [VulkanDisplayListCensus.java:372](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanDisplayListCensus.java#L372>) |
| `FACET_DISPLAY_LIST_COMPILE_TEXTURE` | [VulkanDisplayListCensus.java:196](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanDisplayListCensus.java#L196>) |
| `FACET_DISPLAY_LIST_ORIGIN` | [VulkanDisplayListCensus.java:155](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanDisplayListCensus.java#L155>) |
| `FACET_DISPLAY_LIST_ORIGIN_UNKNOWN` | [VulkanDisplayListCensus.java:171](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanDisplayListCensus.java#L171>) |
| `FACET_DISPLAY_LIST_REPLAY` | [VulkanDisplayListCensus.java:503](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanDisplayListCensus.java#L503>) |
| `FACET_DISPLAY_LIST_TEXTURE_UNKNOWN` | [VulkanDisplayListCensus.java:475](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanDisplayListCensus.java#L475>) |
| `FACET_DISPLAY_LIST_UNKNOWN` | [VulkanDisplayListCensus.java:421](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanDisplayListCensus.java#L421>) |
| `FACET_DLREC_BRIGHT` | [DisplayListManager.java:1288](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/DisplayListManager.java#L1288>) |
| `FACET_DLREC_DRAWCMDS` | [DisplayListManager.java:1106](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/DisplayListManager.java#L1106>) |
| `FACET_DLREC_EMPTY` | [DisplayListManager.java:1003](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/DisplayListManager.java#L1003>) |
| `FACET_DLREC_FORMAT` | [DisplayListManager.java:1026](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/DisplayListManager.java#L1026>) |
| `FACET_DOOR_STAGE` | [ValidationClient.java:15468](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L15468>) |
| `FACET_DRAWS` | [DrawCounters.java:103](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/DrawCounters.java#L103>) |
| `FACET_DRAWSAMPLE_AUDIT` | [DrawSampleAudit.java:118](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/DrawSampleAudit.java#L118>), [DrawSampleAudit.java:128](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/DrawSampleAudit.java#L128>), [DrawSampleAudit.java:139](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/DrawSampleAudit.java#L139>), [DrawSampleAudit.java:170](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/DrawSampleAudit.java#L170>), [DrawSampleAudit.java:179](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/DrawSampleAudit.java#L179>) |
| `FACET_DRAW_BENCH` | [Lane2ImmediateRecorder.java:22167](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L22167>) |
| `FACET_DRAW_KEY_CENSUS` | [FrameStatsReport.java:203](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameStatsReport.java#L203>) |
| `FACET_DRAW_SITE` | [Lane2ImmediateRecorder.java:24829](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L24829>) |
| `FACET_DRAW_STATE` | [Lane2ImmediateRecorder.java:25264](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L25264>) |
| `FACET_DRIVER_INFO` | [VulkanContext.java:6148](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L6148>) |
| `FACET_DUMP_WRITE` | [VulkanSwapchain.java:766](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L766>) |
| `FACET_DYNAMIC_LIGHT_ITEM_SPAWNED` | [ValidationClient.java:4094](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L4094>) |
| `FACET_EFFECT_PAIR_SPAWNED` | [ValidationClient.java:4017](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L4017>) |
| `FACET_EMPTY_UPLOAD` | [WorldVertexBufferUploaderMixin.java:174](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/WorldVertexBufferUploaderMixin.java#L174>) |
| `FACET_ENTITIES_SPAWNED` | [ValidationClient.java:3944](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L3944>) |
| `FACET_ENTITIES_SPAWNED_AFTER_TRANSFER` | [ValidationClient.java:4982](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L4982>) |
| `FACET_ENTITIES_SPAWN_DEFERRED` | [ValidationClient.java:4992](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L4992>), [ValidationClient.java:5730](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L5730>) |
| `FACET_ENTITY_CACHE_MISMATCH` | [EntityGatherCensus.java:93](<../forge122/src/main/java/org/soutalab/facet/impl/render/entity/EntityGatherCensus.java#L93>) |
| `FACET_ENTITY_GATHER` | [EntityGatherCensus.java:99](<../forge122/src/main/java/org/soutalab/facet/impl/render/entity/EntityGatherCensus.java#L99>) |
| `FACET_ENTITY_INDEX_MISMATCH` | [EntityGatherCensus.java:62](<../forge122/src/main/java/org/soutalab/facet/impl/render/entity/EntityGatherCensus.java#L62>) |
| `FACET_ENTITY_REFUSED` | [Lane2ImmediateRecorder.java:12897](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L12897>) |
| `FACET_ENTITY_REFUSED_SITE` | [Lane2ImmediateRecorder.java:12905](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L12905>) |
| `FACET_EXTERNAL_DEPTH_IMAGE` | [VulkanTextureRegistry.java:933](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L933>) |
| `FACET_EXTERNAL_IMAGE` | [VulkanTextureRegistry.java:818](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L818>), [VulkanTextureRegistry.java:1005](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L1005>) |
| `FACET_EXT_ANSWER` | [FacetGllessHint.java:241](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java#L241>), [FacetGllessHint.java:1110](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java#L1110>) |
| `FACET_F3_EVENT` | [FacetF3Overlay.java:139](<../forge122/src/main/java/org/soutalab/facet/forge/ui/FacetF3Overlay.java#L139>) |
| `FACET_F3_SECTION` | [FacetF3Overlay.java:171](<../forge122/src/main/java/org/soutalab/facet/forge/ui/FacetF3Overlay.java#L171>) |
| `FACET_F3_SECTION_REBUILD` | [FacetF3Overlay.java:127](<../forge122/src/main/java/org/soutalab/facet/forge/ui/FacetF3Overlay.java#L127>) |
| `FACET_FBO_BIND` | [FramebufferMixin.java:157](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/FramebufferMixin.java#L157>) |
| `FACET_FBO_CENSUS` | [Lane2ImmediateRecorder.java:9091](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L9091>) |
| `FACET_FBO_DEPTH_PUBLISHED` | [Lane2ImmediateRecorder.java:9445](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L9445>) |
| `FACET_FBO_PUBLISH_REFUSED` | [Lane2ImmediateRecorder.java:9072](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L9072>), [Lane2ImmediateRecorder.java:9143](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L9143>), [Lane2ImmediateRecorder.java:9153](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L9153>), [Lane2ImmediateRecorder.java:9174](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L9174>), [Lane2ImmediateRecorder.java:9199](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L9199>), [Lane2ImmediateRecorder.java:9391](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L9391>), [Lane2ImmediateRecorder.java:9412](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L9412>), [Lane2ImmediateRecorder.java:9431](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L9431>), [Lane2ImmediateRecorder.java:9521](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L9521>), [Lane2ImmediateRecorder.java:9553](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L9553>) |
| `FACET_FBO_TARGET_ENSURED` | [Lane2ImmediateRecorder.java:9116](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L9116>) |
| `FACET_FBO_TEXTURE_PUBLISHED` | [Lane2ImmediateRecorder.java:9210](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L9210>), [Lane2ImmediateRecorder.java:9565](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L9565>) |
| `FACET_FENCE_TIMEOUT` | [FrameCoordinator.java:3293](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameCoordinator.java#L3293>), [FrameCoordinator.java:3329](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameCoordinator.java#L3329>), [FrameCoordinator.java:3406](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameCoordinator.java#L3406>), [FrameCoordinator.java:3438](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameCoordinator.java#L3438>) |
| `FACET_FIXTURE_FRAME` | [ValidationClient.java:7433](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L7433>), [ValidationClient.java:7447](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L7447>) |
| `FACET_FIXTURE_TICK` | [ValidationClient.java:4640](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L4640>) |
| `FACET_FLICKER` | [VulkanSwapchain.java:2788](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L2788>) |
| `FACET_FLICKER_ARMED` | [VulkanSwapchain.java:2748](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L2748>) |
| `FACET_FLUSH_REASONS` | [Lane2ImmediateRecorder.java:14643](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L14643>) |
| `FACET_FLUSH_SITES` | [Lane2ImmediateRecorder.java:19574](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L19574>) |
| `FACET_FLUSH_SOURCES` | [Lane2ImmediateRecorder.java:19586](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L19586>) |
| `FACET_FMT5_POS` | [Lane2ImmediateRecorder.java:11534](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L11534>) |
| `FACET_FMT5_SITE` | [Lane2ImmediateRecorder.java:11568](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L11568>) |
| `FACET_FMT5_VERTEX` | [Lane2ImmediateRecorder.java:11557](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L11557>) |
| `FACET_FN_CENSUS` | [DirectGlCaptureEntry.java:307](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java#L307>) |
| `FACET_FOG_CAPTURE` | [Lane2ImmediateRecorder.java:5083](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L5083>) |
| `FACET_FOG_FEED` | [ImmediateFogState.java:338](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ImmediateFogState.java#L338>) |
| `FACET_FOG_STATE` | [ImmediateFogState.java:478](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ImmediateFogState.java#L478>) |
| `FACET_FONTAPPEND` | [FontBatch.java:567](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FontBatch.java#L567>) |
| `FACET_FONT_FLUSH_REENTRY` | [FontBatch.java:910](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FontBatch.java#L910>) |
| `FACET_FONT_GLYPH` | [FacetFontGlyphCapture.java:1405](<../forge122/src/main/java/org/soutalab/facet/impl/font/FacetFontGlyphCapture.java#L1405>), [FacetFontGlyphCapture.java:1535](<../forge122/src/main/java/org/soutalab/facet/impl/font/FacetFontGlyphCapture.java#L1535>) |
| `FACET_FONT_GLYPH_CENSUS` | [Lane2ImmediateRecorder.java:10441](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L10441>), [Lane2ImmediateRecorder.java:10443](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L10443>) |
| `FACET_FONT_GLYPH_MATRIX` | [FacetFontGlyphCapture.java:1378](<../forge122/src/main/java/org/soutalab/facet/impl/font/FacetFontGlyphCapture.java#L1378>) |
| `FACET_FONT_GLYPH_REFUSED` | [FacetFontGlyphCapture.java:977](<../forge122/src/main/java/org/soutalab/facet/impl/font/FacetFontGlyphCapture.java#L977>), [FacetFontGlyphCapture.java:1517](<../forge122/src/main/java/org/soutalab/facet/impl/font/FacetFontGlyphCapture.java#L1517>) |
| `FACET_FONT_GLYPH_SUMMARY` | [FacetFontGlyphCapture.java:1617](<../forge122/src/main/java/org/soutalab/facet/impl/font/FacetFontGlyphCapture.java#L1617>) |
| `FACET_FONT_RETAINED_DROPPED` | [FontBatch.java:1043](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FontBatch.java#L1043>), [FontBatch.java:1083](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FontBatch.java#L1083>) |
| `FACET_FONT_RUN_CENSUS` | [Lane2ImmediateRecorder.java:10413](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L10413>) |
| `FACET_FONT_RUN_REFUSED` | [Lane2ImmediateRecorder.java:10329](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L10329>) |
| `FACET_FONT_STATE` | [FacetFontGlyphCapture.java:469](<../forge122/src/main/java/org/soutalab/facet/impl/font/FacetFontGlyphCapture.java#L469>), [FacetFontGlyphCapture.java:473](<../forge122/src/main/java/org/soutalab/facet/impl/font/FacetFontGlyphCapture.java#L473>) |
| `FACET_FONT_WITNESS_CENSUS` | [Lane2ImmediateRecorder.java:10425](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L10425>) |
| `FACET_FORMAT_SITE` | [WorldVertexBufferUploaderMixin.java:918](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/WorldVertexBufferUploaderMixin.java#L918>) |
| `FACET_FP16` | [PackSpirvCompiler.java:782](<../facet-vulkan/src/main/java/org/soutalab/facet/shader/compiler/PackSpirvCompiler.java#L782>) |
| `FACET_FRAGMENT_LIGHT` | [FragmentLightCapture.java:61](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/FragmentLightCapture.java#L61>) |
| `FACET_FRAGMENT_LIGHT_AGG` | [FragmentLightCapture.java:67](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/FragmentLightCapture.java#L67>) |
| `FACET_FRAMEBUFFER_HINT_FAILED` | [Lane2ImmediateRecorder.java:973](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L973>) |
| `FACET_FRAME_AT_WINDOW` | [Lane2ImmediateRecorder.java:16181](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L16181>) |
| `FACET_FRAME_BASE` | [Lane2ImmediateRecorder.java:10114](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L10114>) |
| `FACET_FRAME_BUDGET` | [FrameBudgetTimings.java:930](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameBudgetTimings.java#L930>) |
| `FACET_FRAME_BUDGET_SUMMARY` | [FrameBudgetTimings.java:989](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameBudgetTimings.java#L989>), [FrameBudgetTimings.java:993](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameBudgetTimings.java#L993>) |
| `FACET_FRAME_CENSUS` | [FacetFrameRelease.java:162](<../forge122/src/main/java/org/soutalab/facet/impl/FacetFrameRelease.java#L162>) |
| `FACET_FRAME_FORMAT_MOVED` | [VulkanContext.java:1755](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L1755>) |
| `FACET_FRAME_PASS_SPLIT` | [FramePassTimings.java:1361](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FramePassTimings.java#L1361>) |
| `FACET_FRAME_PASS_SPLIT_INSIDE` | [FramePassTimings.java:1362](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FramePassTimings.java#L1362>) |
| `FACET_FRAME_PASS_SPLIT_TICK` | [FramePassTimings.java:1363](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FramePassTimings.java#L1363>) |
| `FACET_FRAME_QUEUED` | [FrameCoordinator.java:1636](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameCoordinator.java#L1636>) |
| `FACET_FRAME_RELEASE` | [FacetFrameRelease.java:188](<../forge122/src/main/java/org/soutalab/facet/impl/FacetFrameRelease.java#L188>) |
| `FACET_FRAME_SLOW` | [FrameSlowTimings.java:191](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameSlowTimings.java#L191>) |
| `FACET_FRAME_SLOW_SUMMARY` | [FrameSlowTimings.java:224](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameSlowTimings.java#L224>) |
| `FACET_FRAME_STATS` | [FrameStatsReport.java:239](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameStatsReport.java#L239>) |
| `FACET_FRAME_TAIL` | [GameLoopTiming.java:154](<../forge122/src/main/java/org/soutalab/facet/impl/profile/GameLoopTiming.java#L154>) |
| `FACET_FRAME_TARGET_DEFERRED` | [CopyReadSide.java:1187](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/CopyReadSide.java#L1187>) |
| `FACET_FRAME_TICK_CONSTANTS` | [FramePassTimings.java:757](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FramePassTimings.java#L757>) |
| `FACET_FRAME_TICK_PASSES` | [FramePassTimings.java:840](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FramePassTimings.java#L840>) |
| `FACET_FRAME_TICK_PERCENTILES` | [FramePassTimings.java:747](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FramePassTimings.java#L747>) |
| `FACET_FRAME_TICK_SPLIT` | [GameLoopTiming.java:190](<../forge122/src/main/java/org/soutalab/facet/impl/profile/GameLoopTiming.java#L190>) |
| `FACET_FRAME_TICK_TAIL` | [FramePassTimings.java:808](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FramePassTimings.java#L808>) |
| `FACET_FREE_MEMORY_SLOW` | [VulkanContext.java:4688](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L4688>) |
| `FACET_FUNNEL_FIRST_RAISE` | [FacetLightCache.java:342](<../forge122/src/main/java/org/soutalab/facet/impl/FacetLightCache.java#L342>) |
| `FACET_FUNNEL_FIRST_SOURCE_HIT` | [FacetLightCache.java:333](<../forge122/src/main/java/org/soutalab/facet/impl/FacetLightCache.java#L333>) |
| `FACET_FUNNEL_FIRST_SOURCE_QUERY` | [FacetLightCache.java:324](<../forge122/src/main/java/org/soutalab/facet/impl/FacetLightCache.java#L324>) |
| `FACET_FUNNEL_NO_RAISE_YET` | [FacetLightCache.java:351](<../forge122/src/main/java/org/soutalab/facet/impl/FacetLightCache.java#L351>) |
| `FACET_FUNNEL_SUMMARY` | [FacetLightCache.java:218](<../forge122/src/main/java/org/soutalab/facet/impl/FacetLightCache.java#L218>), [FacetLightCache.java:296](<../forge122/src/main/java/org/soutalab/facet/impl/FacetLightCache.java#L296>) |
| `FACET_GAME_CLEAR` | [Lane2ImmediateRecorder.java:20298](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L20298>) |
| `FACET_GAME_CLEAR_ROUTE` | [Lane2ImmediateRecorder.java:20427](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L20427>) |
| `FACET_GATHER_FIRST` | [MinecraftDynamicLightService.java:177](<../forge122/src/main/java/org/soutalab/facet/forge/light/MinecraftDynamicLightService.java#L177>) |
| `FACET_GET_TEX_IMAGE` | [TextureCopyService.java:1492](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TextureCopyService.java#L1492>) |
| `FACET_GET_TEX_IMAGE_REFUSED` | [TextureCopyService.java:1523](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TextureCopyService.java#L1523>) |
| `FACET_GET_TEX_IMAGE_UNSERVED` | [DirectGlCaptureEntry.java:2735](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java#L2735>) |
| `FACET_GET_TEX_IMAGE_WINDOW` | [TextureCopyService.java:1377](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TextureCopyService.java#L1377>) |
| `FACET_GLDRAW_WINDOW_CENSUS` | [GlDrawWindowCensus.java:153](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/GlDrawWindowCensus.java#L153>) |
| `FACET_GLESS_INVALIDATE` | [Lane2ImmediateRecorder.java:5915](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L5915>) |
| `FACET_GLPROBE_DRAW_UV` | [GlProbeDrawUvLog.java:69](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/backend/GlProbeDrawUvLog.java#L69>) |
| `FACET_GLPROBE_DRAW_UV_CAP` | [GlProbeDrawUvLog.java:64](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/backend/GlProbeDrawUvLog.java#L64>) |
| `FACET_GLPROBE_FFP_MATRIX` | [FfpMatrixDump.java:225](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/ffp/FfpMatrixDump.java#L225>) |
| `FACET_GLPROBE_FFP_MATRIX_CAP` | [FfpMatrixDump.java:197](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/ffp/FfpMatrixDump.java#L197>) |
| `FACET_GLPROBE_LIST_COMPILE` | [GlProbeDiscriminatorLog.java:90](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/backend/GlProbeDiscriminatorLog.java#L90>) |
| `FACET_GLPROBE_LIST_COMPILE_CAP` | [GlProbeDiscriminatorLog.java:85](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/backend/GlProbeDiscriminatorLog.java#L85>) |
| `FACET_GLPROBE_LIST_PLAYBACK` | [GlProbeDiscriminatorLog.java:119](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/backend/GlProbeDiscriminatorLog.java#L119>) |
| `FACET_GLPROBE_LIST_PLAYBACK_CAP` | [GlProbeDiscriminatorLog.java:107](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/backend/GlProbeDiscriminatorLog.java#L107>) |
| `FACET_GLSTUB` | [DirectGlCaptureEntry.java:417](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java#L417>), [DirectGlCaptureEntry.java:420](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java#L420>), [FacetGllessCapsFieldsTransformer.java:231](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessCapsFieldsTransformer.java#L231>), [FacetGllessHint.java:3768](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java#L3768>), [FacetGllessHint.java:3772](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java#L3772>), [FacetGllessNativeTransformer.java:152](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessNativeTransformer.java#L152>), [FacetGllessSdlSwapTransformer.java:49](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessSdlSwapTransformer.java#L49>), [FacetGllessSplashTransformer.java:81](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessSplashTransformer.java#L81>), [FacetGllessSplashTransformer.java:115](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessSplashTransformer.java#L115>), [FacetGllessWindowGlTransformer.java:125](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessWindowGlTransformer.java#L125>), [FacetGllessWindowTransformer.java:81](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessWindowTransformer.java#L81>), [FacetLoadingPlugin.java:79](<../forge122/src/main/java/org/soutalab/facet/core/FacetLoadingPlugin.java#L79>), [FacetLoadingPlugin.java:116](<../forge122/src/main/java/org/soutalab/facet/core/FacetLoadingPlugin.java#L116>), [FacetMixinPlugin.java:53](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/FacetMixinPlugin.java#L53>), [FacetMixinPlugin.java:55](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/FacetMixinPlugin.java#L55>), [MinecraftMixin.java:480](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/MinecraftMixin.java#L480>), [MinecraftMixin.java:486](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/MinecraftMixin.java#L486>) |
| `FACET_GLUPERSPECTIVE` | [Lane2ImmediateRecorder.java:6228](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L6228>) |
| `FACET_GLUPERSPECTIVE_SKIP` | [Lane2ImmediateRecorder.java:6257](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L6257>) |
| `FACET_GLYPH` | [FacetFontGlyphCapture.java:696](<../forge122/src/main/java/org/soutalab/facet/impl/font/FacetFontGlyphCapture.java#L696>), [FacetFontGlyphCapture.java:794](<../forge122/src/main/java/org/soutalab/facet/impl/font/FacetFontGlyphCapture.java#L794>) |
| `FACET_GLYPHEND` | [FacetFontGlyphCapture.java:1198](<../forge122/src/main/java/org/soutalab/facet/impl/font/FacetFontGlyphCapture.java#L1198>) |
| `FACET_GL_CALLERS` | [FacetGllessHint.java:1659](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java#L1659>) |
| `FACET_GL_CONTEXT_TERMS` | [FacetGllessContextTermsTransformer.java:88](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessContextTermsTransformer.java#L88>), [FacetGllessHint.java:3731](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java#L3731>), [FacetGllessHint.java:3738](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java#L3738>), [FacetGllessHint.java:3744](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java#L3744>) |
| `FACET_GL_DISPATCH_FAILURE` | [DirectGlCaptureEntry.java:617](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java#L617>) |
| `FACET_GL_SURFACE` | [FacetGllessNativeTransformer.java:840](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessNativeTransformer.java#L840>) |
| `FACET_GL_SURFACE_DRAWING` | [FacetGllessNativeTransformer.java:870](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessNativeTransformer.java#L870>) |
| `FACET_GL_SURFACE_NOOP` | [FacetGllessNativeTransformer.java:909](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessNativeTransformer.java#L909>) |
| `FACET_GPU_VERTEX` | [FrameCoordinator.java:3831](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameCoordinator.java#L3831>) |
| `FACET_GRAPH_CENSUS` | [PackFrameExecutor.java:1956](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackFrameExecutor.java#L1956>) |
| `FACET_GRAPH_VARIANT` | [PackFrameExecutor.java:1935](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackFrameExecutor.java#L1935>) |
| `FACET_GREGTECH_STAGE` | [ValidationClient.java:15667](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L15667>) |
| `FACET_GROUPS` | [Lane2ImmediateRecorder.java:5804](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L5804>) |
| `FACET_GROUP_BOUNDS` | [BackendDiagnostics.java:1790](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendDiagnostics.java#L1790>) |
| `FACET_GROUP_CLOSE` | [Lane2ImmediateRecorder.java:19254](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L19254>) |
| `FACET_GROUP_COMPOSITION` | [FrameStatsReport.java:198](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameStatsReport.java#L198>), [Lane2ImmediateRecorder.java:24894](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L24894>) |
| `FACET_GROUP_DECAY` | [GroupDecayCensus.java:84](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/GroupDecayCensus.java#L84>) |
| `FACET_GROUP_DETAIL` | [BackendDiagnostics.java:1285](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendDiagnostics.java#L1285>) |
| `FACET_GROUP_SCISSOR` | [Lane2ImmediateRecorder.java:25199](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L25199>) |
| `FACET_GROUP_VIEWPORT` | [Lane2ImmediateRecorder.java:25224](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L25224>) |
| `FACET_GUEST_MIP_LEVEL_REFUSED` | [VulkanGlTexture.java:2579](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L2579>) |
| `FACET_GUI_CLICK_FAILED` | [ValidationClient.java:10673](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L10673>) |
| `FACET_GUI_DRAW_CENSUS` | [GuiDrawCensus.java:195](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/GuiDrawCensus.java#L195>), [GuiDrawCensus.java:394](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/GuiDrawCensus.java#L394>), [GuiDrawCensus.java:413](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/GuiDrawCensus.java#L413>) |
| `FACET_GUI_DRAW_CENSUS_FRAME` | [GuiDrawCensus.java:506](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/GuiDrawCensus.java#L506>) |
| `FACET_GUI_DRAW_CENSUS_PART` | [GuiDrawCensus.java:278](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/GuiDrawCensus.java#L278>), [GuiDrawCensus.java:309](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/GuiDrawCensus.java#L309>) |
| `FACET_GUI_DRAW_CENSUS_STRIP` | [GuiDrawCensus.java:336](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/GuiDrawCensus.java#L336>) |
| `FACET_GUI_TEX_TRACE` | [GuiTexTrace.java:118](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/GuiTexTrace.java#L118>) |
| `FACET_GUI_TEX_TRACE_BEGIN` | [GuiTexTrace.java:115](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/GuiTexTrace.java#L115>) |
| `FACET_GUI_TEX_TRACE_END` | [GuiTexTrace.java:120](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/GuiTexTrace.java#L120>) |
| `FACET_GUI_TEX_TRACE_WINDOW` | [GuiTexTrace.java:108](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/GuiTexTrace.java#L108>) |
| `FACET_GVC_A4_PROBE` | [GvcA4Probe.java:38](<../validation/client/src/main/java/org/soutalab/facet/validation/GvcA4Probe.java#L38>), [GvcA4Probe.java:41](<../validation/client/src/main/java/org/soutalab/facet/validation/GvcA4Probe.java#L41>) |
| `FACET_HALFRES_PLAN` | [FacetPackCompiler.java:3390](<../facet-vulkan/src/main/java/org/soutalab/facet/shader/compiler/FacetPackCompiler.java#L3390>) |
| `FACET_HALFRES_REJECT` | [FacetPackCompiler.java:3325](<../facet-vulkan/src/main/java/org/soutalab/facet/shader/compiler/FacetPackCompiler.java#L3325>) |
| `FACET_HALFRES_UNSEEN` | [FacetPackCompiler.java:3328](<../facet-vulkan/src/main/java/org/soutalab/facet/shader/compiler/FacetPackCompiler.java#L3328>) |
| `FACET_HAND_CLEAR` | [Lane2ImmediateRecorder.java:7035](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L7035>) |
| `FACET_HAND_TRACE_DRAW` | [PackFrameExecutor.java:6093](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackFrameExecutor.java#L6093>), [PackFrameExecutor.java:6129](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackFrameExecutor.java#L6129>) |
| `FACET_HAND_UV` | [ModelReplay.java:575](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ModelReplay.java#L575>) |
| `FACET_HINT_DISPLAY_LISTS` | [FacetGllessHint.java:1654](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java#L1654>) |
| `FACET_HINT_MATRIXMODE` | [FacetGllessHint.java:2381](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java#L2381>) |
| `FACET_HIZ_REDUCTION_GPU` | [HiZReductionTiming.java:87](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/HiZReductionTiming.java#L87>) |
| `FACET_HUD_CACHE` | [HudCacheRuntime.java:458](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/hud/HudCacheRuntime.java#L458>) |
| `FACET_HUD_CENSUS` | [HudCensus.java:237](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/HudCensus.java#L237>), [HudCensus.java:240](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/HudCensus.java#L240>) |
| `FACET_HUD_GROUP` | [Lane2ImmediateRecorder.java:8454](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L8454>) |
| `FACET_HUD_P0` | [Lane2ImmediateRecorder.java:8691](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L8691>) |
| `FACET_HUD_P0_SUMMARY` | [Lane2ImmediateRecorder.java:8715](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L8715>) |
| `FACET_HURT_SPAWNED` | [ValidationClient.java:4123](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L4123>) |
| `FACET_ICONIFY` | [ValidationClient.java:5200](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L5200>) |
| `FACET_IDLE_CAP` | [FacetFramePacing.java:171](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FacetFramePacing.java#L171>) |
| `FACET_IMAGE_RELEASED` | [VulkanGlTexture.java:3841](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L3841>) |
| `FACET_IMGUNIT_ANSWER` | [DirectGlCaptureEntry.java:1531](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java#L1531>), [FacetGllessHint.java:1117](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java#L1117>) |
| `FACET_IMMEDIATE_DESCRIPTORS` | [VulkanImmediateItemRecordsPipeline.java:773](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanImmediateItemRecordsPipeline.java#L773>), [VulkanImmediateTextureRecordsPipeline.java:1233](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanImmediateTextureRecordsPipeline.java#L1233>) |
| `FACET_IMMEDIATE_ENQ` | [Lane2ImmediateRecorder.java:19137](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L19137>) |
| `FACET_IMMEDIATE_FOG` | [ImmediateFogState.java:465](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ImmediateFogState.java#L465>) |
| `FACET_INCOMPLETE_TEXTURE_BLACK` | [Lane2ImmediateRecorder.java:11811](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L11811>) |
| `FACET_INDIRECT_GATE` | [IndirectGateDump.java:150](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/backend/IndirectGateDump.java#L150>) |
| `FACET_INDIRECT_GATE_CAP` | [IndirectGateDump.java:145](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/backend/IndirectGateDump.java#L145>) |
| `FACET_INDIRECT_READBACK` | [Lane1TerrainFrontend.java:2090](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/Lane1TerrainFrontend.java#L2090>) |
| `FACET_INDIRECT_READBACK_SUMMARY` | [Lane1TerrainFrontend.java:1986](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/Lane1TerrainFrontend.java#L1986>) |
| `FACET_INSTANCE_EXTENSIONS` | [VulkanContext.java:5124](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L5124>) |
| `FACET_INVALIDATE_ORIGIN` | [Lane2ImmediateRecorder.java:5614](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L5614>) |
| `FACET_ITEM_BIND` | [VulkanImmediateItemRecordsPipeline.java:115](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanImmediateItemRecordsPipeline.java#L115>) |
| `FACET_ITEM_DESC` | [VulkanImmediateItemRecordsPipeline.java:82](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanImmediateItemRecordsPipeline.java#L82>) |
| `FACET_ITEM_GROUP` | [Lane2ImmediateRecorder.java:24223](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L24223>) |
| `FACET_ITEM_LIGHT` | [Lane2ImmediateRecorder.java:12470](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L12470>) |
| `FACET_ITEM_MESH` | [RenderItemMixin.java:245](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/RenderItemMixin.java#L245>) |
| `FACET_ITEM_MESH_EMPTY` | [RenderItemMixin.java:314](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/RenderItemMixin.java#L314>) |
| `FACET_JM_DEPTH` | [Lane2ImmediateRecorder.java:7222](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L7222>) |
| `FACET_JM_DRAW` | [Lane2ImmediateRecorder.java:7365](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L7365>) |
| `FACET_JM_GROUP` | [Lane2ImmediateRecorder.java:7178](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L7178>) |
| `FACET_JM_TILE` | [Lane2ImmediateRecorder.java:7272](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L7272>) |
| `FACET_JM_WINDOW` | [Lane2ImmediateRecorder.java:7294](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L7294>) |
| `FACET_K6` | [WorldVertexBufferUploaderMixin.java:466](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/WorldVertexBufferUploaderMixin.java#L466>) |
| `FACET_LANE1_ATLAS_SAMPLER` | [Lane1TerrainFrontend.java:5279](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/Lane1TerrainFrontend.java#L5279>) |
| `FACET_LANE1_SETUP_STATS` | [FacetTerrainDriver.java:1225](<../forge122/src/main/java/org/soutalab/facet/forge/terrain/FacetTerrainDriver.java#L1225>) |
| `FACET_LANE1_SINK` | [Lane1SinkTrace.java:290](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/Lane1SinkTrace.java#L290>) |
| `FACET_LANE4_CENSUS` | [Lane4LodFrontend.java:703](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane4/Lane4LodFrontend.java#L703>) |
| `FACET_LANE4_DEBUG_KNOBS` | [Lane4LodFrontend.java:231](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane4/Lane4LodFrontend.java#L231>) |
| `FACET_LANE4_MASK_CENSUS` | [FacetLodDriver.java:532](<../forge122/src/main/java/org/soutalab/facet/forge/lod/FacetLodDriver.java#L532>) |
| `FACET_LANE4_UPLOAD_DROPPED` | [FacetLodDriver.java:222](<../forge122/src/main/java/org/soutalab/facet/forge/lod/FacetLodDriver.java#L222>) |
| `FACET_LARGE_MIRROR_REMOVED` | [VulkanTextureRegistry.java:3315](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L3315>) |
| `FACET_LARGE_WINDOWS` | [BackendDiagnostics.java:1319](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendDiagnostics.java#L1319>) |
| `FACET_LAYOUT_TRACE` | [VulkanGlTexture.java:5536](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L5536>), [VulkanGlTexture.java:5539](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L5539>), [VulkanGlTexture.java:5541](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L5541>) |
| `FACET_LIFECYCLE` | [VulkanTextureRegistry.java:1503](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L1503>), [VulkanTextureRegistry.java:2802](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L2802>) |
| `FACET_LIGHTCOORD` | [Lane2ImmediateRecorder.java:11537](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L11537>) |
| `FACET_LIGHTLEVEL` | [LightLevelDump.java:261](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/backend/LightLevelDump.java#L261>) |
| `FACET_LIGHTLEVEL_CAP` | [LightLevelDump.java:133](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/backend/LightLevelDump.java#L133>), [LightLevelDump.java:256](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/backend/LightLevelDump.java#L256>) |
| `FACET_LIGHTLEVEL_SHAPE` | [LightLevelDump.java:138](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/backend/LightLevelDump.java#L138>) |
| `FACET_LIGHTMAP` | [Lane2ImmediateRecorder.java:16741](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L16741>) |
| `FACET_LIGHTMAP_CENSUS` | [LightmapMirrorCensus.java:92](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/LightmapMirrorCensus.java#L92>) |
| `FACET_LIGHTMAP_EXTENT` | [Lane2ImmediateRecorder.java:16731](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L16731>) |
| `FACET_LIGHTMAP_FAILURE` | [Lane2ImmediateRecorder.java:16820](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L16820>) |
| `FACET_LIGHTMAP_FALLBACK` | [Lane2ImmediateRecorder.java:16896](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L16896>) |
| `FACET_LIGHTMAP_STAGE` | [Lane2ImmediateRecorder.java:16930](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L16930>) |
| `FACET_LINE_NARROWED` | [Lane2ImmediateRecorder.java:11478](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L11478>) |
| `FACET_LINE_STREAM` | [LineStreamDump.java:61](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/LineStreamDump.java#L61>) |
| `FACET_LIT_FOG_SKIPPED` | [Lane2ImmediateRecorder.java:5216](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L5216>) |
| `FACET_LOADING_PROGRESS_CAPTURE` | [LoadingScreenRendererMixin.java:61](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/LoadingScreenRendererMixin.java#L61>), [ValidationClient.java:9784](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L9784>) |
| `FACET_LOADING_SCREEN` | [NativeLoadingScreen.java:237](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/NativeLoadingScreen.java#L237>), [FacetLoadingProgress.java:117](<../forge122/src/main/java/org/soutalab/facet/core/FacetLoadingProgress.java#L117>), [FacetLoadingProgress.java:155](<../forge122/src/main/java/org/soutalab/facet/core/FacetLoadingProgress.java#L155>), [FacetLoadingProgress.java:165](<../forge122/src/main/java/org/soutalab/facet/core/FacetLoadingProgress.java#L165>), [FacetLoadingProgress.java:187](<../forge122/src/main/java/org/soutalab/facet/core/FacetLoadingProgress.java#L187>), [ClsScreen.java:499](<../forge122/src/main/java/org/soutalab/facet/forge/splash/cls/ClsScreen.java#L499>), [ClsSplash.java:64](<../forge122/src/main/java/org/soutalab/facet/forge/splash/cls/ClsSplash.java#L64>), [ClsSplash.java:107](<../forge122/src/main/java/org/soutalab/facet/forge/splash/cls/ClsSplash.java#L107>) |
| `FACET_LOD_FOG` | [Lane4LodFrontend.java:669](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane4/Lane4LodFrontend.java#L669>) |
| `FACET_LOG_LIMIT` | [FacetLogLimiter.java:223](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FacetLogLimiter.java#L223>) |
| `FACET_LOOP_SPAN` | [FrameBudgetTimings.java:680](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameBudgetTimings.java#L680>) |
| `FACET_LOOP_SPAN_SUMMARY` | [FrameBudgetTimings.java:976](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameBudgetTimings.java#L976>) |
| `FACET_LOS_WALL` | [ValidationClient.java:4042](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L4042>), [ValidationClient.java:4062](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L4062>) |
| `FACET_LT_CACHE` | [LittleTilesTerrainAdapter.java:234](<../forge122/src/main/java/org/soutalab/facet/impl/compat/littletiles/LittleTilesTerrainAdapter.java#L234>), [LittleTilesTerrainAdapter.java:289](<../forge122/src/main/java/org/soutalab/facet/impl/compat/littletiles/LittleTilesTerrainAdapter.java#L289>) |
| `FACET_LT_DISABLED` | [LittleTilesTerrainAdapter.java:138](<../forge122/src/main/java/org/soutalab/facet/impl/compat/littletiles/LittleTilesTerrainAdapter.java#L138>), [LittleTilesTerrainAdapter.java:410](<../forge122/src/main/java/org/soutalab/facet/impl/compat/littletiles/LittleTilesTerrainAdapter.java#L410>) |
| `FACET_LT_QUAD` | [LittleTilesTerrainAdapter.java:429](<../forge122/src/main/java/org/soutalab/facet/impl/compat/littletiles/LittleTilesTerrainAdapter.java#L429>) |
| `FACET_LT_TRIGGER` | [LittleTilesTerrainAdapter.java:169](<../forge122/src/main/java/org/soutalab/facet/impl/compat/littletiles/LittleTilesTerrainAdapter.java#L169>) |
| `FACET_LUX_FEED` | [LuxColoredLightFeed.java:147](<../forge122/src/main/java/org/soutalab/facet/forge/light/LuxColoredLightFeed.java#L147>), [LuxColoredLightFeed.java:151](<../forge122/src/main/java/org/soutalab/facet/forge/light/LuxColoredLightFeed.java#L151>), [LuxColoredLightFeed.java:259](<../forge122/src/main/java/org/soutalab/facet/forge/light/LuxColoredLightFeed.java#L259>) |
| `FACET_MACHINE_GUI` | [ValidationClient.java:10506](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L10506>), [ValidationClient.java:10516](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L10516>), [ValidationClient.java:10522](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L10522>) |
| `FACET_MAP_RANGE_REFUSED` | [BufferStorageRecord.java:182](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BufferStorageRecord.java#L182>) |
| `FACET_MARK_CALLER` | [RenderGlobalMixin.java:307](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/terrain/RenderGlobalMixin.java#L307>) |
| `FACET_MARK_TRACE` | [RenderGlobalMixin.java:325](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/terrain/RenderGlobalMixin.java#L325>) |
| `FACET_MATRIX_DUMP` | [Lane2ImmediateRecorder.java:19121](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L19121>) |
| `FACET_MATRIX_NATIVE` | [FacetGllessHint.java:1371](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java#L1371>) |
| `FACET_MATRIX_TRACE` | [Lane2ImmediateRecorder.java:6348](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L6348>) |
| `FACET_MEMORY_BUDGET` | [MemoryBudgetReport.java:113](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/MemoryBudgetReport.java#L113>), [MemoryBudgetReport.java:119](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/MemoryBudgetReport.java#L119>), [MemoryBudgetReport.java:123](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/MemoryBudgetReport.java#L123>) |
| `FACET_MEMORY_PROFILE` | [VulkanContext.java:6767](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L6767>) |
| `FACET_MENU_GROUP` | [FacetLogLimiter.java:82](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FacetLogLimiter.java#L82>), [Lane2ImmediateRecorder.java:24231](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L24231>) |
| `FACET_MENU_REGION_GATE` | [ValidationClient.java:13209](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L13209>) |
| `FACET_MERGE_CENSUS` | [Lane2ImmediateRecorder.java:24914](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L24914>) |
| `FACET_MIRROR` | [VulkanGlTexture.java:2099](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L2099>) |
| `FACET_MIRROR_ADOPTED` | [VulkanTextureRegistry.java:1175](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L1175>) |
| `FACET_MIRROR_COVERAGE` | [VulkanGlTexture.java:2496](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L2496>) |
| `FACET_MIRROR_COVERAGE_PROGRESS` | [VulkanGlTexture.java:2874](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L2874>) |
| `FACET_MIRROR_DEFERRED` | [VulkanTextureRegistry.java:214](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L214>) |
| `FACET_MIRROR_DRAW` | [Lane2ImmediateRecorder.java:24241](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L24241>) |
| `FACET_MIRROR_DUMP` | [VulkanGlTexture.java:4420](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L4420>) |
| `FACET_MIRROR_LEVEL` | [VulkanGlTexture.java:4434](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L4434>) |
| `FACET_MIRROR_MATERIALIZED` | [VulkanTextureRegistry.java:1352](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L1352>) |
| `FACET_MIRROR_PATCH` | [VulkanTextureRegistry.java:2261](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L2261>) |
| `FACET_MIRROR_PATCH_BEYOND_MIRROR` | [VulkanGlTexture.java:2788](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L2788>) |
| `FACET_MIRROR_PATCH_REFUSED` | [VulkanGlTexture.java:2957](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L2957>) |
| `FACET_MIRROR_RECREATE` | [VulkanGlTexture.java:3968](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L3968>) |
| `FACET_MIRROR_SOURCE` | [VulkanTextureRegistry.java:2504](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L2504>) |
| `FACET_MIRROR_SOURCE_CAP` | [VulkanTextureRegistry.java:2492](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L2492>) |
| `FACET_MIRROR_UPLOAD` | [VulkanGlTexture.java:1942](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L1942>) |
| `FACET_MODELVIEW_EXACT` | [BackendDiagnostics.java:1578](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendDiagnostics.java#L1578>) |
| `FACET_MODEL_BOUNDS` | [ModelReplay.java:654](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ModelReplay.java#L654>) |
| `FACET_MODEL_BUILD` | [ModelGeometryCache.java:434](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ModelGeometryCache.java#L434>) |
| `FACET_MODEL_ENQ` | [ModelReplay.java:641](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ModelReplay.java#L641>) |
| `FACET_MODEL_ENTRY` | [ModelReplay.java:100](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ModelReplay.java#L100>) |
| `FACET_MODEL_FOG_TEST` | [ValidationClient.java:7412](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L7412>) |
| `FACET_MODEL_GROUPS` | [FacetModelBatchGroups.java:94](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FacetModelBatchGroups.java#L94>) |
| `FACET_MODEL_INSTANCES` | [ModelReplay.java:793](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ModelReplay.java#L793>), [ModelReplay.java:830](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ModelReplay.java#L830>) |
| `FACET_MODEL_LAYER` | [ModelReplay.java:298](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ModelReplay.java#L298>) |
| `FACET_MODEL_LIFECYCLE` | [ModelListLifecycleProbe.java:294](<../validation/client/src/main/java/org/soutalab/facet/validation/ModelListLifecycleProbe.java#L294>) |
| `FACET_MODEL_LIFECYCLE_SEQUENCE` | [ModelListLifecycleProbe.java:123](<../validation/client/src/main/java/org/soutalab/facet/validation/ModelListLifecycleProbe.java#L123>) |
| `FACET_MODEL_LIGHT` | [ModelReplay.java:866](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ModelReplay.java#L866>) |
| `FACET_MODEL_LIST_CLOSE` | [VulkanModelQuadCapture.java:370](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanModelQuadCapture.java#L370>) |
| `FACET_MODEL_LIST_OPEN` | [VulkanModelQuadCapture.java:348](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanModelQuadCapture.java#L348>) |
| `FACET_MODEL_MATRIX` | [ModelReplay.java:320](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ModelReplay.java#L320>) |
| `FACET_MODEL_MESH` | [VulkanDynamicMesh.java:1399](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanDynamicMesh.java#L1399>) |
| `FACET_MODEL_MESH_DISPLACED` | [VulkanDynamicMesh.java:1359](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanDynamicMesh.java#L1359>) |
| `FACET_MODEL_MISSING` | [ModelGeometryCache.java:355](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ModelGeometryCache.java#L355>), [ModelReplay.java:187](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ModelReplay.java#L187>) |
| `FACET_MODEL_OFFTARGET` | [ModelReplay.java:124](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ModelReplay.java#L124>) |
| `FACET_MODEL_OFFTARGET_BATCHES` | [ModelReplay.java:131](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ModelReplay.java#L131>) |
| `FACET_MODEL_OFFTARGET_FLUSH` | [ModelReplay.java:737](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ModelReplay.java#L737>) |
| `FACET_MODEL_PHASE` | [PatchGroups.java:234](<../facet-vulkan/src/main/java/org/soutalab/facet/patch/PatchGroups.java#L234>), [ModelPhaseTrace.java:175](<../forge122/src/main/java/org/soutalab/facet/impl/model/ModelPhaseTrace.java#L175>), [ModelPhaseTrace.java:177](<../forge122/src/main/java/org/soutalab/facet/impl/model/ModelPhaseTrace.java#L177>), [ModelPhaseTrace.java:179](<../forge122/src/main/java/org/soutalab/facet/impl/model/ModelPhaseTrace.java#L179>), [ModelPhaseTrace.java:181](<../forge122/src/main/java/org/soutalab/facet/impl/model/ModelPhaseTrace.java#L181>), [ModelPhaseTrace.java:183](<../forge122/src/main/java/org/soutalab/facet/impl/model/ModelPhaseTrace.java#L183>), [ModelPhaseTrace.java:185](<../forge122/src/main/java/org/soutalab/facet/impl/model/ModelPhaseTrace.java#L185>), [ModelPhaseTrace.java:187](<../forge122/src/main/java/org/soutalab/facet/impl/model/ModelPhaseTrace.java#L187>), [ModelPhaseTrace.java:191](<../forge122/src/main/java/org/soutalab/facet/impl/model/ModelPhaseTrace.java#L191>), [ModelPhaseTrace.java:193](<../forge122/src/main/java/org/soutalab/facet/impl/model/ModelPhaseTrace.java#L193>), [ModelPhaseTrace.java:195](<../forge122/src/main/java/org/soutalab/facet/impl/model/ModelPhaseTrace.java#L195>) |
| `FACET_MODEL_QUAD` | [VulkanModelQuadCapture.java:303](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanModelQuadCapture.java#L303>) |
| `FACET_MODEL_QUAD_REFUSALS` | [VulkanModelQuadCapture.java:485](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanModelQuadCapture.java#L485>) |
| `FACET_MODEL_QUAD_REFUSED` | [VulkanModelQuadCapture.java:478](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanModelQuadCapture.java#L478>) |
| `FACET_MODEL_QUAD_SOURCE` | [VulkanModelQuadCapture.java:498](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanModelQuadCapture.java#L498>) |
| `FACET_MODEL_RECORDED_REPLAY` | [ModelReplay.java:175](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ModelReplay.java#L175>) |
| `FACET_MODEL_RECORDS` | [VulkanModelInstances.java:422](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanModelInstances.java#L422>) |
| `FACET_MODEL_RECORDS_GROW` | [VulkanModelInstances.java:378](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanModelInstances.java#L378>) |
| `FACET_MODEL_RECORDS_GROW_FAILED` | [VulkanModelInstances.java:390](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanModelInstances.java#L390>) |
| `FACET_MODEL_STATE` | [ModelReplay.java:310](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ModelReplay.java#L310>) |
| `FACET_MOD_SHADERC_LATE_STORE` | [ModShaderCompiler.java:336](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/shader/ModShaderCompiler.java#L336>) |
| `FACET_MOD_SHADERC_TIMEOUT` | [ModShaderCompiler.java:387](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/shader/ModShaderCompiler.java#L387>) |
| `FACET_MOUSEOVER` | [ValidationClient.java:15295](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L15295>) |
| `FACET_MULT_MATRIX` | [DirectGlCaptureEntry.java:2700](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java#L2700>) |
| `FACET_NATIVE_DEVICE` | [VulkanContext.java:5388](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L5388>) |
| `FACET_NATIVE_DRAW_NO_BACKEND` | [FacetNativeDraw.java:87](<../forge122/src/main/java/org/soutalab/facet/core/FacetNativeDraw.java#L87>) |
| `FACET_NATIVE_DRAW_REFUSED` | [FacetNativeDraw.java:130](<../forge122/src/main/java/org/soutalab/facet/core/FacetNativeDraw.java#L130>) |
| `FACET_NATIVE_PASS` | [NativePassRegistry.java:302](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/NativePassRegistry.java#L302>) |
| `FACET_NULLFORMAT` | [WorldVertexBufferUploaderMixin.java:368](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/WorldVertexBufferUploaderMixin.java#L368>), [WorldVertexBufferUploaderMixin.java:381](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/WorldVertexBufferUploaderMixin.java#L381>) |
| `FACET_NULL_RENDERER` | [NullRenderer.java:66](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/NullRenderer.java#L66>), [NullRenderer.java:75](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/NullRenderer.java#L75>) |
| `FACET_OCCLUDES_CENSUS` | [ForgeBlockFaceData.java:817](<../forge122/src/main/java/org/soutalab/facet/forge/terrain/ForgeBlockFaceData.java#L817>) |
| `FACET_OCCLUSION_CENSUS` | [OcclusionCullManager.java:224](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/OcclusionCullManager.java#L224>) |
| `FACET_OOD` | [Lane2ImmediateRecorder.java:9840](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L9840>) |
| `FACET_OPAQUE_COPY_PROBE` | [RawFboIdentityProbe.java:347](<../validation/client/src/main/java/org/soutalab/facet/validation/RawFboIdentityProbe.java#L347>) |
| `FACET_OPENGLYPH` | [FacetFontGlyphCapture.java:454](<../forge122/src/main/java/org/soutalab/facet/impl/font/FacetFontGlyphCapture.java#L454>) |
| `FACET_ORTHO` | [Lane2ImmediateRecorder.java:6050](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L6050>) |
| `FACET_OTHER_SPLIT` | [FrameBudgetTimings.java:876](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameBudgetTimings.java#L876>), [FrameBudgetTimings.java:893](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameBudgetTimings.java#L893>) |
| `FACET_OWNED_BUFFER` | [ClientArrayBufferOwnershipMixin.java:68](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/ClientArrayBufferOwnershipMixin.java#L68>), [ClientArrayBufferOwnershipMixin.java:80](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/ClientArrayBufferOwnershipMixin.java#L80>), [ClientArrayBufferOwnershipMixin.java:89](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/ClientArrayBufferOwnershipMixin.java#L89>) |
| `FACET_PACK_ATTACH_READBACK` | [PackAttachmentReadbackProbe.java:223](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackAttachmentReadbackProbe.java#L223>), [PackAttachmentReadbackProbe.java:603](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackAttachmentReadbackProbe.java#L603>), [PackAttachmentReadbackProbe.java:607](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackAttachmentReadbackProbe.java#L607>), [PackAttachmentReadbackProbe.java:620](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackAttachmentReadbackProbe.java#L620>) |
| `FACET_PACK_ATTACH_READBACK_PAIR` | [PackAttachmentReadbackProbe.java:694](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackAttachmentReadbackProbe.java#L694>) |
| `FACET_PACK_FRAME` | [PackFrameCorrespondence.java:191](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackFrameCorrespondence.java#L191>) |
| `FACET_PACK_PIPELINE_ENTRY` | [PackPipelineFactory.java:676](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackPipelineFactory.java#L676>), [PackPipelineFactory.java:725](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackPipelineFactory.java#L725>) |
| `FACET_PACK_PIPELINE_RETURN` | [PackPipelineFactory.java:652](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackPipelineFactory.java#L652>), [PackPipelineFactory.java:735](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackPipelineFactory.java#L735>) |
| `FACET_PACK_PLAN_OPTIMIZER` | [FacetPackCompiler.java:798](<../facet-vulkan/src/main/java/org/soutalab/facet/shader/compiler/FacetPackCompiler.java#L798>) |
| `FACET_PACK_REPACK_CACHE_MODE` | [PackRepackCache.java:105](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackRepackCache.java#L105>) |
| `FACET_PACK_REPACK_DESC_UPDATE` | [PackGpuVertexRepack.java:1406](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackGpuVertexRepack.java#L1406>) |
| `FACET_PACK_REPACK_GROWTH` | [PackGpuVertexRepack.java:1393](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackGpuVertexRepack.java#L1393>) |
| `FACET_PACK_REPACK_GROWTH_ARMED` | [PackGpuVertexRepack.java:1385](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackGpuVertexRepack.java#L1385>) |
| `FACET_PACK_STATE` | [ShaderPackRuntime.java:151](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/ShaderPackRuntime.java#L151>) |
| `FACET_PACK_TERRAIN_STATS` | [PackFrameExecutor.java:6420](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackFrameExecutor.java#L6420>) |
| `FACET_PACK_UNSUPPLIED_UNIFORMS` | [FacetPackCompiler.java:810](<../facet-vulkan/src/main/java/org/soutalab/facet/shader/compiler/FacetPackCompiler.java#L810>) |
| `FACET_PAIR_CLEAR_REFUSED` | [Lane2ImmediateRecorder.java:20933](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L20933>) |
| `FACET_PAIR_PROBE_CLEAR` | [Lane2ImmediateRecorder.java:18697](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L18697>) |
| `FACET_PAIR_SKIP` | [PresentSwapchain.java:1813](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PresentSwapchain.java#L1813>) |
| `FACET_PASS_GPU` | [GpuPassTimingReport.java:125](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/GpuPassTimingReport.java#L125>) |
| `FACET_PASS_GPU_MARKS` | [GpuPassTimingReport.java:128](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/GpuPassTimingReport.java#L128>) |
| `FACET_PASS_VERTICES` | [ShadowVertexCensus.java:344](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/ShadowVertexCensus.java#L344>) |
| `FACET_PATCH_ESSENTIAL` | [PatchErrorRecorder.java:98](<../facet-vulkan/src/main/java/org/soutalab/facet/patch/PatchErrorRecorder.java#L98>) |
| `FACET_PATCH_IGNORED` | [PatchLedger.java:178](<../facet-vulkan/src/main/java/org/soutalab/facet/patch/PatchLedger.java#L178>), [PatchLedger.java:182](<../facet-vulkan/src/main/java/org/soutalab/facet/patch/PatchLedger.java#L182>), [PatchLedger.java:185](<../facet-vulkan/src/main/java/org/soutalab/facet/patch/PatchLedger.java#L185>), [PatchLedger.java:202](<../facet-vulkan/src/main/java/org/soutalab/facet/patch/PatchLedger.java#L202>), [PatchLedger.java:208](<../facet-vulkan/src/main/java/org/soutalab/facet/patch/PatchLedger.java#L208>) |
| `FACET_PATCH_QUARANTINED` | [PatchErrorRecorder.java:110](<../facet-vulkan/src/main/java/org/soutalab/facet/patch/PatchErrorRecorder.java#L110>) |
| `FACET_PATCH_RECORD_FAILED` | [PatchErrorRecorder.java:114](<../facet-vulkan/src/main/java/org/soutalab/facet/patch/PatchErrorRecorder.java#L114>) |
| `FACET_PATCH_REGISTERED` | [FacetMixinPlugin.java:211](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/FacetMixinPlugin.java#L211>) |
| `FACET_PATCH_REJECTED` | [VulkanTextureRegistry.java:2284](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L2284>) |
| `FACET_PATCH_SKIPPED` | [PatchLedger.java:270](<../facet-vulkan/src/main/java/org/soutalab/facet/patch/PatchLedger.java#L270>), [PatchLedger.java:273](<../facet-vulkan/src/main/java/org/soutalab/facet/patch/PatchLedger.java#L273>), [PatchLedger.java:276](<../facet-vulkan/src/main/java/org/soutalab/facet/patch/PatchLedger.java#L276>) |
| `FACET_PATCH_TABLE` | [PatchLedger.java:306](<../facet-vulkan/src/main/java/org/soutalab/facet/patch/PatchLedger.java#L306>), [FacetMixinPlugin.java:166](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/FacetMixinPlugin.java#L166>), [FacetMixinPlugin.java:173](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/FacetMixinPlugin.java#L173>), [FacetMixinPlugin.java:219](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/FacetMixinPlugin.java#L219>) |
| `FACET_PBO_REFUSED` | [DirectGlCaptureEntry.java:1652](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java#L1652>), [TextureCaptureStore.java:1133](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TextureCaptureStore.java#L1133>) |
| `FACET_PBO_UPLOAD` | [TextureCaptureStore.java:919](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TextureCaptureStore.java#L919>) |
| `FACET_PBR_COMPANION_BUDGET_REFUSAL` | [AtlasPbrCompanionComposer.java:386](<../forge122/src/main/java/org/soutalab/facet/forge/terrain/AtlasPbrCompanionComposer.java#L386>) |
| `FACET_PBR_COMPANION_FAILURE` | [TextureAtlasMixin.java:107](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/features/textures/TextureAtlasMixin.java#L107>) |
| `FACET_PICTURE_IDENTITY` | [ValidationClient.java:9903](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L9903>), [ValidationClient.java:10047](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L10047>) |
| `FACET_PIPELINE_CACHE` | [VulkanContext.java:4801](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L4801>), [VulkanContext.java:4820](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L4820>), [VulkanContext.java:4856](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L4856>) |
| `FACET_PIPELINE_CREATE` | [FacetLogLimiter.java:104](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FacetLogLimiter.java#L104>), [VulkanContext.java:4541](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L4541>) |
| `FACET_PIPELINE_CREATE_CENSUS` | [PipelineCreateCensus.java:180](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PipelineCreateCensus.java#L180>) |
| `FACET_PIPELINE_DESTROYED_WHILE_RECORDING` | [VulkanContext.java:7653](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L7653>) |
| `FACET_PIPELINE_SLOW` | [VulkanContext.java:4551](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L4551>) |
| `FACET_POINT_NARROWED` | [Lane2ImmediateRecorder.java:11506](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L11506>) |
| `FACET_POOL_QUAD_CENSUS` | [ForgeBlockFaceData.java:1166](<../forge122/src/main/java/org/soutalab/facet/forge/terrain/ForgeBlockFaceData.java#L1166>), [ForgeBlockFaceData.java:1184](<../forge122/src/main/java/org/soutalab/facet/forge/terrain/ForgeBlockFaceData.java#L1184>), [ForgeBlockFaceData.java:1193](<../forge122/src/main/java/org/soutalab/facet/forge/terrain/ForgeBlockFaceData.java#L1193>) |
| `FACET_POOL_STATE_DUMP` | [FacetTerrainDriver.java:1477](<../forge122/src/main/java/org/soutalab/facet/forge/terrain/FacetTerrainDriver.java#L1477>) |
| `FACET_PORTAL_RING` | [PortalRingTrace.java:196](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PortalRingTrace.java#L196>), [PortalRingTrace.java:205](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PortalRingTrace.java#L205>), [PortalRingTrace.java:226](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PortalRingTrace.java#L226>), [PortalRingTrace.java:249](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PortalRingTrace.java#L249>), [PortalRingTrace.java:290](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PortalRingTrace.java#L290>), [PortalRingTrace.java:327](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PortalRingTrace.java#L327>), [PortalRingTrace.java:354](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PortalRingTrace.java#L354>), [PortalRingTrace.java:387](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PortalRingTrace.java#L387>), [PortalRingTrace.java:391](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PortalRingTrace.java#L391>) |
| `FACET_POSITIONTEX_REFUSED` | [WorldVertexBufferUploaderMixin.java:565](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/WorldVertexBufferUploaderMixin.java#L565>) |
| `FACET_POSITION_NORMAL_REFUSED` | [WorldVertexBufferUploaderMixin.java:546](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/WorldVertexBufferUploaderMixin.java#L546>) |
| `FACET_POSITION_REFUSED` | [WorldVertexBufferUploaderMixin.java:536](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/WorldVertexBufferUploaderMixin.java#L536>) |
| `FACET_POSTPROCESS` | [ValidationClient.java:6950](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L6950>) |
| `FACET_POW_GUARD_CENSUS` | [ModGlslTranslator.java:4466](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/shader/ModGlslTranslator.java#L4466>) |
| `FACET_PRESENT` | [FacetLogLimiter.java:104](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FacetLogLimiter.java#L104>), [PresentSwapchain.java:775](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PresentSwapchain.java#L775>) |
| `FACET_PRESENTED_DUMP_HELD` | [PresentSwapchain.java:123](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PresentSwapchain.java#L123>) |
| `FACET_PRESENTED_IMAGE` | [ValidationClient.java:12628](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L12628>) |
| `FACET_PRESENT_COUNTER_RESTART` | [ValidationClient.java:5348](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L5348>) |
| `FACET_PRESENT_DIAGNOSTICS_FAILED` | [VulkanSwapchain.java:2645](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L2645>) |
| `FACET_PRESENT_INTERVAL` | [FrameBudgetTimings.java:505](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameBudgetTimings.java#L505>) |
| `FACET_PRESENT_INTERVAL_SUMMARY` | [FrameBudgetTimings.java:968](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameBudgetTimings.java#L968>) |
| `FACET_PRESENT_MODE` | [VulkanSwapchain.java:3964](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L3964>) |
| `FACET_PRESENT_MODE_REQUEST` | [VulkanSwapchain.java:256](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L256>), [VulkanSwapchain.java:297](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L297>), [VulkanSwapchain.java:323](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L323>) |
| `FACET_PRESENT_PATCH` | [PresentSwapchain.java:895](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PresentSwapchain.java#L895>) |
| `FACET_PRESENT_SELECTION_REFUSED` | [VulkanContext.java:5239](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L5239>) |
| `FACET_PRESENT_SLOW` | [PresentSwapchain.java:744](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PresentSwapchain.java#L744>) |
| `FACET_PRESENT_STALE_DROPPED` | [AsyncPresentSubmitter.java:510](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/AsyncPresentSubmitter.java#L510>) |
| `FACET_PRESENT_STALL` | [AsyncPresentSubmitter.java:369](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/AsyncPresentSubmitter.java#L369>) |
| `FACET_PRESENT_TIMING` | [VulkanSwapchain.java:1977](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L1977>) |
| `FACET_PRESENT_WAIT_SLOW` | [AsyncPresentSubmitter.java:385](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/AsyncPresentSubmitter.java#L385>) |
| `FACET_PREWARM_TEARDOWN` | [VulkanContext.java:4919](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L4919>) |
| `FACET_PROBE_BORROW` | [HighlightProbe.java:166](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/HighlightProbe.java#L166>) |
| `FACET_PROBE_DRAW` | [HighlightProbe.java:128](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/HighlightProbe.java#L128>) |
| `FACET_PROBE_POISON` | [HighlightProbe.java:99](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/HighlightProbe.java#L99>) |
| `FACET_PROJ_PROBE` | [Lane2ImmediateRecorder.java:19080](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L19080>) |
| `FACET_PUBLISH_FRAME_DEPTH_TEXTURE_REFUSED` | [Lane2ImmediateRecorder.java:9470](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L9470>) |
| `FACET_PUBLISH_FRAME_TEXTURE_REFUSED` | [Lane2ImmediateRecorder.java:9283](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L9283>) |
| `FACET_PUBLISH_REGISTRY_REFUSED` | [Lane2ImmediateRecorder.java:9495](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L9495>) |
| `FACET_RAW_ATTACH` | [FacetGllessHint.java:2241](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java#L2241>) |
| `FACET_RAW_ATTACH_RELATCH` | [Lane2ImmediateRecorder.java:7956](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L7956>) |
| `FACET_RAW_BIND_GAME_FRAMEBUFFER` | [Lane2ImmediateRecorder.java:8013](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L8013>) |
| `FACET_RAW_BIND_REGISTER` | [Lane2ImmediateRecorder.java:8037](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L8037>) |
| `FACET_RAW_DEPTH_REGISTER` | [Lane2ImmediateRecorder.java:8112](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L8112>) |
| `FACET_RAW_FBO` | [DirectGlCaptureEntry.java:2809](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java#L2809>) |
| `FACET_RAW_FBO_ADOPTED` | [Lane2ImmediateRecorder.java:8905](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L8905>), [Lane2ImmediateRecorder.java:8932](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L8932>) |
| `FACET_RAW_FBO_DEPTH` | [DirectGlCaptureEntry.java:2776](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java#L2776>) |
| `FACET_RAW_FBO_ID_PROBE` | [RawFboIdentityProbe.java:38](<../validation/client/src/main/java/org/soutalab/facet/validation/RawFboIdentityProbe.java#L38>), [RawFboIdentityProbe.java:272](<../validation/client/src/main/java/org/soutalab/facet/validation/RawFboIdentityProbe.java#L272>) |
| `FACET_RAW_FBO_LEVEL` | [DirectGlCaptureEntry.java:2764](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java#L2764>) |
| `FACET_READBACK_PHASES` | [VulkanSwapchain.java:948](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L948>) |
| `FACET_READBACK_QUARANTINED` | [VulkanContext.java:301](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L301>) |
| `FACET_READ_PIXELS` | [DirectGlCaptureEntry.java:1634](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java#L1634>), [DirectGlCaptureEntry.java:1643](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java#L1643>), [DirectGlCaptureEntry.java:1690](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java#L1690>), [DirectGlCaptureEntry.java:1697](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java#L1697>), [TextureCopyService.java:1260](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TextureCopyService.java#L1260>) |
| `FACET_READ_PIXELS_ENTRY` | [DirectGlCaptureEntry.java:1619](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java#L1619>) |
| `FACET_READ_PIXELS_WINDOW` | [TextureCopyService.java:1252](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TextureCopyService.java#L1252>) |
| `FACET_READ_RESOLVE` | [TextureCopyService.java:1103](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TextureCopyService.java#L1103>) |
| `FACET_READ_VIRGIN_PAIR` | [TextureCopyService.java:1090](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TextureCopyService.java#L1090>) |
| `FACET_REALIMG` | [VulkanGlTexture.java:4473](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L4473>), [VulkanGlTexture.java:4483](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L4483>) |
| `FACET_RECORD` | [BackendDiagnostics.java:43](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendDiagnostics.java#L43>) |
| `FACET_REFUSALS_BY_FORMAT` | [WorldVertexBufferUploaderMixin.java:277](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/WorldVertexBufferUploaderMixin.java#L277>) |
| `FACET_REGISTRY_TEXTURE` | [VulkanImmediateTextureRecordsPipeline.java:882](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanImmediateTextureRecordsPipeline.java#L882>) |
| `FACET_RENDERENTITIES` | [RenderGlobalAnchorMixin.java:133](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/terrain/RenderGlobalAnchorMixin.java#L133>) |
| `FACET_RENDERERLESS_ENTITY_SPAWNED` | [ValidationClient.java:4151](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L4151>) |
| `FACET_REPLACE_DROP` | [Lane2ImmediateRecorder.java:15920](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L15920>) |
| `FACET_RESIDENT_ERROR` | [ValidationClient.java:14008](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L14008>), [ValidationClient.java:14380](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L14380>), [ValidationClient.java:14396](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L14396>), [ValidationClient.java:14605](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L14605>), [ValidationClient.java:14637](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L14637>), [ValidationClient.java:14650](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L14650>) |
| `FACET_RESIDENT_FAIL_IGNORED` | [ValidationClient.java:8604](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L8604>) |
| `FACET_RESIDENT_JOB_DONE` | [ValidationClient.java:14602](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L14602>), [ValidationClient.java:15117](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L15117>) |
| `FACET_RESIDENT_JOB_FAILED` | [ValidationClient.java:15159](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L15159>) |
| `FACET_RESIDENT_JOB_REFUSED` | [ValidationClient.java:14499](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L14499>) |
| `FACET_RESIDENT_JOB_START` | [ValidationClient.java:14790](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L14790>) |
| `FACET_RESIDENT_PACK` | [ValidationClient.java:14473](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L14473>) |
| `FACET_RESIDENT_PRISTINE` | [ValidationClient.java:14376](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L14376>) |
| `FACET_RESIDENT_PRISTINE_RESTORED` | [ValidationClient.java:14393](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L14393>) |
| `FACET_RESIDENT_SESSION` | [ValidationClient.java:14044](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L14044>) |
| `FACET_RESIDENT_SHUTDOWN` | [ValidationClient.java:14725](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L14725>) |
| `FACET_RESIZE` | [ValidationClient.java:9210](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L9210>) |
| `FACET_RESIZE_COMPOSITOR` | [ValidationClient.java:9357](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L9357>), [ValidationClient.java:9358](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L9358>) |
| `FACET_RESIZE_FAILED` | [ValidationClient.java:9299](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L9299>), [ValidationClient.java:9333](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L9333>) |
| `FACET_RESIZE_OBSERVED` | [ValidationClient.java:9460](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L9460>) |
| `FACET_RESIZE_REQUEST` | [ValidationClient.java:9360](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L9360>), [ValidationClient.java:9362](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L9362>) |
| `FACET_RESOURCE_RELOAD` | [ValidationClient.java:5172](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L5172>) |
| `FACET_RESOURCE_RELOAD_FAILED` | [ValidationClient.java:5177](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L5177>) |
| `FACET_RETAINED_CENSUS` | [FrameStatsReport.java:223](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameStatsReport.java#L223>) |
| `FACET_SAMPLED_TEXEL` | [SampledTexelCapture.java:192](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/SampledTexelCapture.java#L192>) |
| `FACET_SAMPLED_TEXEL_AGG` | [SampledTexelCapture.java:201](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/SampledTexelCapture.java#L201>) |
| `FACET_SAMPLED_TEXEL_PX` | [SampledTexelCapture.java:223](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/SampledTexelCapture.java#L223>) |
| `FACET_SAMPLER` | [VulkanGlTexture.java:3950](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L3950>) |
| `FACET_SAMPLER_ANISOTROPY` | [VulkanGlTexture.java:3484](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L3484>) |
| `FACET_SAMPLER_FILTER` | [VulkanGlTexture.java:3490](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L3490>) |
| `FACET_SAMPLER_REACH` | [VulkanGlTexture.java:3559](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L3559>), [VulkanGlTexture.java:3587](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L3587>) |
| `FACET_SDL_EVENT` | [FacetSdlEventTrace.java:37](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FacetSdlEventTrace.java#L37>), [FacetSdlEventTrace.java:42](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FacetSdlEventTrace.java#L42>) |
| `FACET_SDL_LOG` | [FacetSdlLogTransformer.java:70](<../forge122/src/main/java/org/soutalab/facet/core/FacetSdlLogTransformer.java#L70>), [FacetSdlLogTransformer.java:75](<../forge122/src/main/java/org/soutalab/facet/core/FacetSdlLogTransformer.java#L75>) |
| `FACET_SELECTION_MATRIX` | [SelectionMatrixDump.java:118](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/SelectionMatrixDump.java#L118>) |
| `FACET_SELECTION_MATRIX_MISSING` | [SelectionMatrixDump.java:106](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/SelectionMatrixDump.java#L106>) |
| `FACET_SELF_COMPOSITE_SKIPPED` | [MinecraftMixin.java:97](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/MinecraftMixin.java#L97>) |
| `FACET_SHADER_MODULE` | [SpirvShaders.java:297](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/SpirvShaders.java#L297>) |
| `FACET_SHADER_PROGRAM_REFUSED` | [Lane2ImmediateRecorder.java:12914](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L12914>) |
| `FACET_SHADER_PROGRAM_REFUSED_SITE` | [Lane2ImmediateRecorder.java:12923](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L12923>) |
| `FACET_SHADOW_CACHE` | [PackFrameExecutor.java:1413](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackFrameExecutor.java#L1413>) |
| `FACET_SHADOW_PASS` | [ShadowVertexCensus.java:320](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/ShadowVertexCensus.java#L320>) |
| `FACET_SHADOW_STAGE` | [ValidationClient.java:15341](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L15341>) |
| `FACET_SHARED_DEPTH` | [Lane2ImmediateRecorder.java:18199](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L18199>) |
| `FACET_SHARED_DEPTH_CLEAR_REFUSED` | [Lane2ImmediateRecorder.java:19822](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L19822>) |
| `FACET_SHARED_LAYOUT` | [VulkanGlTexture.java:1543](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L1543>), [VulkanGlTexture.java:1583](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L1583>) |
| `FACET_SHARED_LAYOUT_ABANDON` | [VulkanGlTexture.java:741](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L741>), [VulkanGlTexture.java:837](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L837>) |
| `FACET_SHARED_LAYOUT_COMMIT` | [VulkanGlTexture.java:796](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L796>) |
| `FACET_SHARED_LAYOUT_DECLARED` | [VulkanGlTexture.java:871](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L871>) |
| `FACET_SHARED_LAYOUT_UNBOUND` | [VulkanGlTexture.java:1015](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L1015>) |
| `FACET_SIGN_TEXT_CACHE` | [SignTextCache.java:65](<../forge122/src/main/java/org/soutalab/facet/impl/render/producer/SignTextCache.java#L65>) |
| `FACET_SKIP_DECISION` | [VulkanTextureRegistry.java:1440](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L1440>) |
| `FACET_SKY_DRAW` | [Lane2ImmediateRecorder.java:24678](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L24678>) |
| `FACET_SKY_FAN` | [Lane2ImmediateRecorder.java:10007](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L10007>) |
| `FACET_SKY_FRAME` | [Lane2ImmediateRecorder.java:9994](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L9994>) |
| `FACET_SKY_FRAME_PROBE` | [Lane2ImmediateRecorder.java:9920](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L9920>) |
| `FACET_SKY_GROUP` | [Lane2ImmediateRecorder.java:10018](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L10018>) |
| `FACET_SKY_PRESENT_PROBE` | [PresentSwapchain.java:945](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PresentSwapchain.java#L945>) |
| `FACET_SLOTDUMP` | [VulkanTextureRegistry.java:557](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L557>), [VulkanTextureRegistry.java:564](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L564>), [VulkanTextureRegistry.java:657](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L657>) |
| `FACET_SLOT_WAIT` | [FrameCoordinator.java:1023](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameCoordinator.java#L1023>) |
| `FACET_SMOKE_SLOT` | [ModelSmokeSlots.java:64](<../forge122/src/main/java/org/soutalab/facet/impl/model/ModelSmokeSlots.java#L64>) |
| `FACET_SPLASH_FLIP` | [Lane2ImmediateRecorder.java:16203](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L16203>) |
| `FACET_SPLASH_HANDLES` | [Lane2ImmediateRecorder.java:16316](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L16316>), [Lane2ImmediateRecorder.java:16321](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L16321>) |
| `FACET_SPLASH_HOOK` | [MinecraftMixin.java:361](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/MinecraftMixin.java#L361>), [MinecraftMixin.java:379](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/MinecraftMixin.java#L379>), [MinecraftMixin.java:395](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/MinecraftMixin.java#L395>), [MinecraftMixin.java:399](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/MinecraftMixin.java#L399>), [ValidationClient.java:9692](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L9692>) |
| `FACET_SPLASH_PAIRPOST` | [Lane2ImmediateRecorder.java:16229](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L16229>) |
| `FACET_SPLASH_PROBE` | [Lane2ImmediateRecorder.java:16383](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L16383>) |
| `FACET_SRC` | [VulkanGlTexture.java:4257](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L4257>), [VulkanGlTexture.java:4374](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L4374>) |
| `FACET_STAGE_DUMP` | [TextureCopyService.java:878](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TextureCopyService.java#L878>) |
| `FACET_STAGE_QUARANTINED` | [StageGate.java:195](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/StageGate.java#L195>) |
| `FACET_STAGING_RELEASED` | [VulkanGlTexture.java:5415](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L5415>) |
| `FACET_STALE_COLOR_TEXTURE` | [Lane2ImmediateRecorder.java:8981](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L8981>) |
| `FACET_STALL` | [FrameCoordinator.java:2104](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameCoordinator.java#L2104>) |
| `FACET_STATE_SPEC` | [PackSpirvCompiler.java:806](<../facet-vulkan/src/main/java/org/soutalab/facet/shader/compiler/PackSpirvCompiler.java#L806>), [PackSpirvCompiler.java:900](<../facet-vulkan/src/main/java/org/soutalab/facet/shader/compiler/PackSpirvCompiler.java#L900>) |
| `FACET_STREAM_SLICE_REFUSED` | [DirectGlDrawAssembler.java:2106](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/backend/DirectGlDrawAssembler.java#L2106>) |
| `FACET_SUBMIT_FAULT` | [VulkanSubmitFault.java:41](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSubmitFault.java#L41>) |
| `FACET_SURFACE_ANDROID` | [VulkanSwapchain.java:1410](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L1410>) |
| `FACET_SURFACE_WAYLAND` | [VulkanSwapchain.java:1204](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L1204>) |
| `FACET_SURFACE_WIN32` | [VulkanSwapchain.java:1145](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L1145>) |
| `FACET_SWAPCHAIN` | [VulkanSwapchain.java:4089](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L4089>) |
| `FACET_SWAPCHAIN_ACQUIRE_ABANDONED` | [VulkanSwapchain.java:3489](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L3489>) |
| `FACET_SWAPCHAIN_DRAIN_UNCONFIRMED` | [VulkanSwapchain.java:3561](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L3561>) |
| `FACET_SWAPCHAIN_FAILED` | [PresentSwapchain.java:395](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PresentSwapchain.java#L395>) |
| `FACET_SWAPCHAIN_IMAGE_INIT` | [VulkanSwapchain.java:4251](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L4251>), [VulkanSwapchain.java:4263](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L4263>), [VulkanSwapchain.java:4275](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L4275>) |
| `FACET_SWAPCHAIN_INIT` | [VulkanSwapchain.java:4145](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L4145>) |
| `FACET_SWAPPOINT` | [MinecraftMixin.java:677](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/MinecraftMixin.java#L677>) |
| `FACET_SWAPPOINT_EXCEPTION` | [VulkanBackendAdapter.java:1328](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanBackendAdapter.java#L1328>) |
| `FACET_TARGET_FORMAT` | [TargetFormatCensus.java:270](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TargetFormatCensus.java#L270>) |
| `FACET_TARGET_IMAGE` | [Lane2ImmediateRecorder.java:8746](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L8746>) |
| `FACET_TDS_COUNTS` | [TerrainDrawStage.java:1511](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/TerrainDrawStage.java#L1511>) |
| `FACET_TEARDOWN` | [VulkanBackendAdapter.java:1815](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanBackendAdapter.java#L1815>), [VulkanContext.java:4258](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L4258>), [VulkanContext.java:4342](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L4342>), [VulkanContext.java:4381](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L4381>) |
| `FACET_TERRAIN_CENSUS` | [FacetLogLimiter.java:105](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FacetLogLimiter.java#L105>), [FacetTerrainDriver.java:408](<../forge122/src/main/java/org/soutalab/facet/forge/terrain/FacetTerrainDriver.java#L408>), [FacetTerrainDriver.java:1199](<../forge122/src/main/java/org/soutalab/facet/forge/terrain/FacetTerrainDriver.java#L1199>) |
| `FACET_TERRAIN_DEPTH_TARGET_DRAW` | [Lane2ImmediateRecorder.java:20068](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L20068>) |
| `FACET_TERRAIN_STATS` | [TerrainStatisticsReport.java:173](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TerrainStatisticsReport.java#L173>) |
| `FACET_TEXTURE_DELETED` | [CaptureUploadContext.java:224](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/CaptureUploadContext.java#L224>) |
| `FACET_TEXTURE_DIAG` | [CopyReadSide.java:1424](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/CopyReadSide.java#L1424>) |
| `FACET_TEXTURE_FAULT` | [VulkanTextureFault.java:98](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureFault.java#L98>) |
| `FACET_TEXTURE_IMAGE` | [BackendDiagnostics.java:1232](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendDiagnostics.java#L1232>) |
| `FACET_TEXTURE_RESPECIFIED` | [CaptureUploadContext.java:116](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/CaptureUploadContext.java#L116>) |
| `FACET_TEXTURE_SITE` | [WorldVertexBufferUploaderMixin.java:942](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/WorldVertexBufferUploaderMixin.java#L942>) |
| `FACET_TEXUNIT_ANSWER` | [DirectGlCaptureEntry.java:1523](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java#L1523>) |
| `FACET_TEX_COPY` | [CaptureUploadContext.java:295](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/CaptureUploadContext.java#L295>) |
| `FACET_TEX_COPY_SERVED` | [TextureCopyService.java:809](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TextureCopyService.java#L809>) |
| `FACET_TEX_PARAM` | [TextureParameterRecord.java:156](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TextureParameterRecord.java#L156>) |
| `FACET_TEX_PARAM_QUERY` | [TextureParameterRecord.java:287](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TextureParameterRecord.java#L287>) |
| `FACET_TEX_VERTICES` | [BackendDiagnostics.java:1266](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendDiagnostics.java#L1266>) |
| `FACET_TICK_SPLIT` | [TickTimings.java:381](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TickTimings.java#L381>), [TickTimings.java:396](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TickTimings.java#L396>) |
| `FACET_TICK_SPLIT2` | [TickTimings.java:385](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TickTimings.java#L385>), [TickTimings.java:439](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TickTimings.java#L439>) |
| `FACET_TRANSFORM_CENSUS` | [FacetGllessHint.java:1656](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java#L1656>) |
| `FACET_U2_STAMP` | [PackFrameExecutor.java:1916](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackFrameExecutor.java#L1916>) |
| `FACET_UNIT_BIND` | [Lane2ImmediateState.java:1260](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/lane2/Lane2ImmediateState.java#L1260>) |
| `FACET_UNIT_SWITCH` | [Lane2ImmediateState.java:1435](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/lane2/Lane2ImmediateState.java#L1435>) |
| `FACET_UNKNOWN_IDENTITY_MIRROR` | [Lane2ImmediateRecorder.java:17143](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L17143>) |
| `FACET_UNKNOWN_SYMBOLS` | [DirectGlCaptureEntry.java:305](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java#L305>) |
| `FACET_UNMAPPED` | [Lane2ImmediateRecorder.java:11680](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L11680>), [WorldVertexBufferUploaderMixin.java:354](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/WorldVertexBufferUploaderMixin.java#L354>) |
| `FACET_UNMAPPED_LAYOUT` | [Lane2ImmediateRecorder.java:11681](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L11681>), [WorldVertexBufferUploaderMixin.java:796](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/WorldVertexBufferUploaderMixin.java#L796>) |
| `FACET_UNMAPPED_REFUSED` | [WorldVertexBufferUploaderMixin.java:556](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/WorldVertexBufferUploaderMixin.java#L556>) |
| `FACET_UNSUPPORTED_INSTANCED` | [FacetGllessHint.java:1785](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java#L1785>), [FacetGllessNativeTransformer.java:918](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessNativeTransformer.java#L918>) |
| `FACET_UPLOAD_CALLER` | [TextureUtilMixin.java:185](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/TextureUtilMixin.java#L185>) |
| `FACET_UPLOAD_EXTENT` | [VulkanGlTexture.java:5229](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L5229>) |
| `FACET_UPLOAD_FLUSH` | [VulkanContext.java:7324](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L7324>), [VulkanContext.java:7365](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L7365>) |
| `FACET_UPSTREAM` | [UpstreamArrivalCensus.java:144](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/UpstreamArrivalCensus.java#L144>) |
| `FACET_VALIDATION` | [ValidationSupport.java:97](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ValidationSupport.java#L97>) |
| `FACET_VALIDATION_UNAVAILABLE` | [VulkanContext.java:5090](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L5090>), [VulkanContext.java:5099](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L5099>) |
| `FACET_VERIFY` | [BackendReport.java:35](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendReport.java#L35>), [FacetF3Overlay.java:100](<../forge122/src/main/java/org/soutalab/facet/forge/ui/FacetF3Overlay.java#L100>) |
| `FACET_VERTEX_LIGHT` | [VertexLightCapture.java:101](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/VertexLightCapture.java#L101>) |
| `FACET_VERTEX_LIGHT_AGG` | [VertexLightCapture.java:111](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/VertexLightCapture.java#L111>) |
| `FACET_VERTEX_WRITE_PROBE` | [VertexWriteProbe.java:254](<../facet-core/src/harness/java/org/soutalab/facet/harness/VertexWriteProbe.java#L254>) |
| `FACET_VULKAN` | [FacetPackCompiler.java:987](<../facet-vulkan/src/main/java/org/soutalab/facet/shader/compiler/FacetPackCompiler.java#L987>) |
| `FACET_VULKAN_DEVICE_LOST` | [VulkanContext.java:3400](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L3400>), [VulkanContext.java:3591](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L3591>), [VulkanContext.java:4167](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L4167>), [VulkanContext.java:4179](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L4179>), [VulkanContext.java:4226](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L4226>), [VulkanContext.java:4234](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L4234>), [VulkanContext.java:4282](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L4282>), [VulkanContext.java:4287](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L4287>), [VulkanContext.java:4303](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L4303>), [VulkanContext.java:4311](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L4311>) |
| `FACET_WAIT_CENSUS` | [VulkanContext.java:4192](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L4192>), [VulkanContext.java:4215](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L4215>), [VulkanContext.java:4319](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L4319>) |
| `FACET_WARM_WINDOW` | [ValidationClient.java:4624](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L4624>), [ValidationClient.java:4628](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L4628>) |
| `FACET_WINDOW` | [FacetWindow.java:69](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FacetWindow.java#L69>), [FacetWindow.java:118](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FacetWindow.java#L118>), [FacetWindow.java:125](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FacetWindow.java#L125>) |
| `FACET_WINDOW_CENSUS` | [BackendDiagnostics.java:1301](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendDiagnostics.java#L1301>) |
| `FACET_WINDOW_DESCRIPTORS` | [BackendDiagnostics.java:1540](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendDiagnostics.java#L1540>) |
| `FACET_WINDOW_DRAW` | [BackendDiagnostics.java:1314](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendDiagnostics.java#L1314>), [Lane2ImmediateRecorder.java:18657](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L18657>) |
| `FACET_WINDOW_GL` | [FacetGllessHint.java:1564](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java#L1564>), [FacetGllessHint.java:1662](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java#L1662>) |
| `FACET_WINDOW_IMAGES` | [BackendDiagnostics.java:1538](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendDiagnostics.java#L1538>) |
| `FACET_WINDOW_IMAGE_MEANS` | [BackendDiagnostics.java:1536](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendDiagnostics.java#L1536>) |
| `FACET_WINDOW_ORDER` | [Lane2ImmediateRecorder.java:16113](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L16113>) |
| `FACET_WINDOW_PIPELINES` | [BackendDiagnostics.java:1576](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendDiagnostics.java#L1576>) |
| `FACET_WINDOW_RENDERER` | [MinecraftMixin.java:600](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/MinecraftMixin.java#L600>), [MinecraftMixin.java:606](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/MinecraftMixin.java#L606>), [MinecraftMixin.java:626](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/MinecraftMixin.java#L626>) |
| `FACET_WINDOW_SITE` | [Lane2ImmediateRecorder.java:22207](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L22207>) |
| `FACET_WINDOW_SIZE_CHANGED` | [ValidationClient.java:9423](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L9423>) |
| `FACET_WINDOW_SPLIT` | [Lane2ImmediateRecorder.java:10567](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L10567>) |
| `FACET_WINDOW_STATE` | [BackendDiagnostics.java:1608](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendDiagnostics.java#L1608>) |
| `FACET_WINDOW_TEXMATRIX` | [BackendDiagnostics.java:1518](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendDiagnostics.java#L1518>) |
| `FACET_WINDOW_TILE_OFFSETS` | [BackendDiagnostics.java:1498](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendDiagnostics.java#L1498>) |
| `FACET_WINDOW_VERTEX_ALPHA` | [BackendDiagnostics.java:1503](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendDiagnostics.java#L1503>) |
| `FACET_WINDOW_VERTICES` | [BackendDiagnostics.java:1499](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendDiagnostics.java#L1499>) |
| `FACET_WINHEAD_SLOW` | [WinHeadSlowTimings.java:130](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/WinHeadSlowTimings.java#L130>) |
| `FACET_WINHEAD_SLOW_SUMMARY` | [WinHeadSlowTimings.java:165](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/WinHeadSlowTimings.java#L165>) |
| `FACET_WORLD_ENTRY` | [FacetWorldEntryWatch.java:34](<../forge122/src/main/java/org/soutalab/facet/core/FacetWorldEntryWatch.java#L34>) |
| `FACET_WORLD_MATRIX` | [Lane2ImmediateRecorder.java:5138](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L5138>) |
| `FACET_WORLD_START` | [ValidationClient.java:9184](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L9184>) |
| `FACET_ZERO_HANDLE` | [VulkanGlTexture.java:3226](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L3226>) |
| `FACET_ZERO_VIEW_REFUSAL` | [VulkanImmediateItemRecordsPipeline.java:573](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanImmediateItemRecordsPipeline.java#L573>), [VulkanImmediateTextureRecordsPipeline.java:931](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanImmediateTextureRecordsPipeline.java#L931>), [VulkanImmediateTextureRecordsPipeline.java:1046](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanImmediateTextureRecordsPipeline.java#L1046>) |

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
| `bundle-mirror` | 2 | `facet.vulkan.mirrorDump` | プロパティ | [VulkanGlTexture.java:154](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L154>) |
| `bundle-mirror` | 2 | `FACET_MIRROR_SOURCE rows` | マーカー | [VulkanTextureRegistry.java:2504](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L2504>) |
| `bundle-mirror` | 2 | `facet.debug.mirrorSourceWatch` | プロパティ | [VulkanTextureRegistry.java:354](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L354>) |
| `bundle-verify-core` | 1 | `FACET_VERIFY terminal census` | マーカー | [BackendReport.java:35](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendReport.java#L35>), [FacetF3Overlay.java:100](<../forge122/src/main/java/org/soutalab/facet/forge/ui/FacetF3Overlay.java#L100>) |
| `bundle-verify-core` | 1 | `VUID` | 読み出し |  |
| `bundle-verify-core` | 1 | `facet-validation.json` | 読み出し |  |
