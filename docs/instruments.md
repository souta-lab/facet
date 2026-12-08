# Facet 計器索引（自動生成）

生成: `python3 scripts/instrument-index.py`。手で編集しない。

システムプロパティの読み取りキー **80 個**／文字列内マーカー **640 個**。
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
| `facet.debug.bindlessSlotDump` | `System.getProperty` | [Lane2ImmediateRecorder.java:21835](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L21835>), [VulkanTextureRegistry.java:541](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L541>), [BindlessTextureBinding.java:60](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/bindless/BindlessTextureBinding.java#L60>) |
| `facet.debug.faceTableWatch` | `System.getProperty` | [FaceTableCensus.java:66](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FaceTableCensus.java#L66>) |
| `facet.debug.flickerArm` | `DebugProps.bool`, `System.getProperty` | [VulkanSwapchain.java:619](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L619>), [VulkanSwapchain.java:2715](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L2715>) |
| `facet.debug.flickerDump` | `DebugProps.bool` | [VulkanSwapchain.java:555](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L555>) |
| `facet.debug.flickerSample` | `DebugProps.bool` | [VulkanSwapchain.java:551](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L551>) |
| `facet.debug.glprobeDrawUv` | `DebugProps.bool` | [GlProbeDrawUvLog.java:40](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/backend/GlProbeDrawUvLog.java#L40>) |
| `facet.debug.groupCensus` | `DebugProps.bool` | [Lane2ImmediateRecorder.java:20298](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L20298>) |
| `facet.debug.guiDrawCensus` | `DebugProps.bool` | [GuiDrawCensus.java:94](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/GuiDrawCensus.java#L94>) |
| `facet.debug.indirectGateDump` | `DebugProps.bool` | [IndirectGateDump.java:60](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/backend/IndirectGateDump.java#L60>) |
| `facet.debug.indirectGateDumpLimit` | `Integer.getInteger` | [IndirectGateDump.java:49](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/backend/IndirectGateDump.java#L49>) |
| `facet.debug.lane1SinkTrace` | `System.getProperty` | [Lane1SinkTrace.java:59](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/Lane1SinkTrace.java#L59>), [Lane1SinkTrace.java:384](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/Lane1SinkTrace.java#L384>) |
| `facet.debug.lane4DisableBayerFade` | `DebugProps.bool` | [Lane4LodFrontend.java:216](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane4/Lane4LodFrontend.java#L216>) |
| `facet.debug.lane4DisableOverlapDiscard` | `DebugProps.bool` | [Lane4LodFrontend.java:221](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane4/Lane4LodFrontend.java#L221>) |
| `facet.debug.lightLevelDump` | `DebugProps.bool` | [LightLevelDump.java:95](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/backend/LightLevelDump.java#L95>) |
| `facet.debug.lightLevelDumpLimit` | `Integer.getInteger` | [LightLevelDump.java:72](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/backend/LightLevelDump.java#L72>) |
| `facet.debug.lineNoDepth` | `DebugProps.bool` | [Lane2ImmediateRecorder.java:572](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L572>) |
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
| `facet.debug.packRepackGrowthLog` | `DebugProps.bool` | [PackGpuVertexRepack.java:446](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackGpuVertexRepack.java#L446>) |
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
| `facet.lane1.gpuCull` | `System.getProperty` | [Lane1TerrainFrontend.java:525](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/Lane1TerrainFrontend.java#L525>), [Lane1TerrainFrontend.java:529](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/Lane1TerrainFrontend.java#L529>) |
| `facet.lane1.hiZ` | `System.getProperty` | [Lane1TerrainFrontend.java:526](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/Lane1TerrainFrontend.java#L526>), [Lane1TerrainFrontend.java:531](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/Lane1TerrainFrontend.java#L531>), [Lane1TerrainFrontend.java:533](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/Lane1TerrainFrontend.java#L533>) |

<a id="group-facet-luxColoredLights"></a>
## `facet.luxColoredLights.*`

| キー | 読み取りAPI | 位置 |
|---|---|---|
| `facet.luxColoredLights` | `System.getProperty` | [LuxColoredLightFeed.java:61](<../forge122/src/main/java/org/soutalab/facet/forge/light/LuxColoredLightFeed.java#L61>) |

<a id="group-facet-pack"></a>
## `facet.pack.*`

| キー | 読み取りAPI | 位置 |
|---|---|---|
| `facet.pack.gpuVertexRepack` | `System.getProperty` | [PackGpuVertexRepack.java:441](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackGpuVertexRepack.java#L441>) |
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
| `facet.terrain.greedy` | `System.getProperty` | [FacetTerrainDriver.java:172](<../forge122/src/main/java/org/soutalab/facet/forge/terrain/FacetTerrainDriver.java#L172>), [MesherOptions.java:44](<../forge122/src/main/java/org/soutalab/facet/forge/terrain/MesherOptions.java#L44>) |

<a id="group-facet-validation"></a>
## `facet.validation.*`

| キー | 読み取りAPI | 位置 |
|---|---|---|
| `facet.validation` | `Boolean.getBoolean`, `System.getProperty` | [HarnessConfig.java:70](<../facet-core/src/harness/java/org/soutalab/facet/harness/HarnessConfig.java#L70>), [FramePassTimings.java:605](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FramePassTimings.java#L605>) |

<a id="group-facet-vulkan"></a>
## `facet.vulkan.*`

| キー | 読み取りAPI | 位置 |
|---|---|---|
| `facet.vulkan.asyncPresent` | `System.getProperty` | [AsyncPresentSubmitter.java:67](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/AsyncPresentSubmitter.java#L67>) |
| `facet.vulkan.asyncPresentWaitBoundMillis` | `Long.getLong` | [AsyncPresentSubmitter.java:105](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/AsyncPresentSubmitter.java#L105>) |
| `facet.vulkan.atlasReadback` | `System.getProperty` | [AtlasEstablishmentReadback.java:37](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/AtlasEstablishmentReadback.java#L37>) |
| `facet.vulkan.atlasWriteJournal` | `System.getProperty` | [AtlasWriteJournal.java:81](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/AtlasWriteJournal.java#L81>) |
| `facet.vulkan.bindless` | `System.getProperty` | [VulkanContext.java:6080](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L6080>) |
| `facet.vulkan.depthFormat` | `System.getProperty` | [VulkanDepthFormat.java:246](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanDepthFormat.java#L246>) |
| `facet.vulkan.diagnostics` | `DebugProps.bool`, `System.getProperty` | [VulkanDiagnostics.java:35](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanDiagnostics.java#L35>), [VulkanDiagnostics.java:59](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanDiagnostics.java#L59>) |
| `facet.vulkan.failFenceWait` | `DebugProps.bool` | [FrameCoordinator.java:2719](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameCoordinator.java#L2719>) |
| `facet.vulkan.fractionalPowGuard` | `System.getProperty` | [ModGlslTranslator.java:4414](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/shader/ModGlslTranslator.java#L4414>) |
| `facet.vulkan.frameSlots` | `Integer.getInteger` | [FrameSubmissionScheduler.java:43](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameSubmissionScheduler.java#L43>) |
| `facet.vulkan.hideExternalFdExtensions` | `DebugProps.bool` | [VulkanContext.java:112](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L112>) |
| `facet.vulkan.mirrorDump` | `System.getProperty` | [VulkanGlTexture.java:154](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L154>) |
| `facet.vulkan.paceToRefresh` | `System.getProperty` | [FacetFramePacing.java:48](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FacetFramePacing.java#L48>), [FacetFramePacing.java:88](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FacetFramePacing.java#L88>) |
| `facet.vulkan.packFaultInject` | `Integer.getInteger` | [ShaderPackRuntime.java:298](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/ShaderPackRuntime.java#L298>) |
| `facet.vulkan.packFinalPoison` | `System.getProperty` | [PackFinalPoison.java:83](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackFinalPoison.java#L83>) |
| `facet.vulkan.packShadowRebuildBudget` | `System.getProperty` | [ShadowMapReuseController.java:443](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/ShadowMapReuseController.java#L443>) |
| `facet.vulkan.presentMarker` | `DebugProps.bool` | [VulkanSwapchain.java:501](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L501>) |
| `facet.vulkan.presentTransferOnly` | `System.getProperty` | [VulkanSwapchain.java:95](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L95>) |
| `facet.vulkan.recordsDedicatedPool` | `DebugProps.bool` | [InstanceDataStore.java:376](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/InstanceDataStore.java#L376>) |
| `facet.vulkan.shadowCache` | `System.getProperty` | [ShadowMapReuseController.java:405](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/ShadowMapReuseController.java#L405>) |
| `facet.vulkan.shadowUpdateInterval` | `System.getProperty` | [ShadowMapReuseController.java:434](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/ShadowMapReuseController.java#L434>) |
| `facet.vulkan.swapchainImages` | `Integer.getInteger`, `System.getProperty` | [VulkanSwapchain.java:359](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L359>), [VulkanSwapchain.java:360](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L360>) |
| `facet.vulkan.terrainCensusLog` | `System.getProperty` | [FacetTerrainDriver.java:385](<../forge122/src/main/java/org/soutalab/facet/forge/terrain/FacetTerrainDriver.java#L385>) |
| `facet.vulkan.terrainToBoundTarget` | `System.getProperty` | [Lane2ImmediateRecorder.java:3512](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L3512>) |

## 文字列内マーカー

| マーカー | 位置 |
|---|---|
| `FACET_ACCEPTED` | [Lane2ImmediateRecorder.java:12313](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L12313>) |
| `FACET_ACCEPT_FLUSH` | [FramePassTimings.java:1355](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FramePassTimings.java#L1355>) |
| `FACET_ADOPT_PROBE` | [FramebufferMixin.java:237](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/FramebufferMixin.java#L237>) |
| `FACET_ALLOCATION_EXPERIMENT` | [VulkanContext.java:4189](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L4189>) |
| `FACET_ALLOCATION_FAULT` | [VulkanAllocationFault.java:46](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanAllocationFault.java#L46>), [VulkanAllocationFault.java:60](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanAllocationFault.java#L60>) |
| `FACET_ALL_BLOCKS` | [ValidationClient.java:4142](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L4142>) |
| `FACET_ANIM` | [Lane2ImmediateRecorder.java:5745](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L5745>) |
| `FACET_ANIMATION_BATCH_FAILURE` | [TextureAtlasMixin.java:188](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/features/textures/TextureAtlasMixin.java#L188>) |
| `FACET_ANIM_ANNOUNCE` | [Lane2ImmediateRecorder.java:5435](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L5435>) |
| `FACET_ANIM_TICK` | [TextureAtlasMixin.java:338](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/features/textures/TextureAtlasMixin.java#L338>) |
| `FACET_ANNOUNCE_EXTENT` | [VulkanTextureRegistry.java:1811](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L1811>) |
| `FACET_ARENA_FRAGMENTATION` | [VulkanArena.java:815](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanArena.java#L815>) |
| `FACET_ARENA_UPLOAD` | [VulkanArena.java:633](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanArena.java#L633>) |
| `FACET_ARENA_VERIFY` | [VulkanArena.java:848](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanArena.java#L848>), [VulkanArena.java:857](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanArena.java#L857>), [VulkanArena.java:868](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanArena.java#L868>) |
| `FACET_ARRIVALS` | [WorldVertexBufferUploaderMixin.java:350](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/WorldVertexBufferUploaderMixin.java#L350>) |
| `FACET_ASYNC_COMPUTE` | [VulkanContext.java:6215](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L6215>) |
| `FACET_ATLAS_POISON` | [AtlasWriteJournal.java:261](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/AtlasWriteJournal.java#L261>), [AtlasWriteJournal.java:268](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/AtlasWriteJournal.java#L268>) |
| `FACET_ATLAS_READBACK` | [AtlasEstablishmentReadback.java:84](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/AtlasEstablishmentReadback.java#L84>), [AtlasEstablishmentReadback.java:92](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/AtlasEstablishmentReadback.java#L92>) |
| `FACET_ATLAS_READBACK_CELL` | [AtlasEstablishmentReadback.java:185](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/AtlasEstablishmentReadback.java#L185>) |
| `FACET_ATLAS_READBACK_CELLS` | [AtlasEstablishmentReadback.java:163](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/AtlasEstablishmentReadback.java#L163>) |
| `FACET_ATLAS_READBACK_LEVEL` | [AtlasEstablishmentReadback.java:132](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/AtlasEstablishmentReadback.java#L132>) |
| `FACET_AXIS_CELL_ESCAPE_CENSUS` | [ForgeBlockFaceData.java:1010](<../forge122/src/main/java/org/soutalab/facet/forge/terrain/ForgeBlockFaceData.java#L1010>) |
| `FACET_BACKEND_CALLS` | [BackendCallCounters.java:443](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendCallCounters.java#L443>) |
| `FACET_BACKEND_DELETE` | [VulkanBackendAdapter.java:1614](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanBackendAdapter.java#L1614>) |
| `FACET_BAKE_CENSUS` | [ModelBakePolicy.java:127](<../forge122/src/main/java/org/soutalab/facet/impl/model/ModelBakePolicy.java#L127>) |
| `FACET_BATCH_ROUTE` | [Lane2ImmediateRecorder.java:23809](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L23809>) |
| `FACET_BATCH_SITE` | [Lane2ImmediateRecorder.java:10857](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L10857>) |
| `FACET_BELT_RESCUE_CENSUS` | [ForgeBlockFaceData.java:1069](<../forge122/src/main/java/org/soutalab/facet/forge/terrain/ForgeBlockFaceData.java#L1069>) |
| `FACET_BE_BAKE_CENSUS` | [StaticBlockEntityBake.java:214](<../facet-core/src/main/java/org/soutalab/facet/core/frame/StaticBlockEntityBake.java#L214>) |
| `FACET_BINDLESS_CAPABILITIES` | [VulkanContext.java:6086](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L6086>) |
| `FACET_BIND_ENTRY` | [Lane2ImmediateRecorder.java:9413](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L9413>) |
| `FACET_BIND_PENDING` | [Lane2ImmediateRecorder.java:9426](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L9426>) |
| `FACET_BLIT_DEPTH` | [DirectGlCaptureEntry.java:1593](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java#L1593>) |
| `FACET_BLIT_UNSERVED` | [DirectGlCaptureEntry.java:1545](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java#L1545>) |
| `FACET_BLOCKLAYER` | [RenderGlobalMixin.java:221](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/terrain/RenderGlobalMixin.java#L221>) |
| `FACET_BORROW_BYPASS` | [PresentSwapchain.java:449](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PresentSwapchain.java#L449>) |
| `FACET_BOUNDARY_SLOW` | [FrameCoordinator.java:2085](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameCoordinator.java#L2085>) |
| `FACET_BOUNDARY_SPLIT` | [FrameCoordinator.java:2149](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameCoordinator.java#L2149>) |
| `FACET_BOUND_TARGET_CENSUS` | [Lane2ImmediateRecorder.java:3548](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L3548>) |
| `FACET_BOX_PRE` | [Lane2ImmediateRecorder.java:15621](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L15621>) |
| `FACET_BOX_PROBE` | [TextureCopyService.java:947](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TextureCopyService.java#L947>) |
| `FACET_BUFFER_CENSUS` | [FrameStatsReport.java:151](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameStatsReport.java#L151>) |
| `FACET_BUFFER_RETIRED` | [VulkanContext.java:7162](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L7162>), [VulkanContext.java:7567](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L7567>) |
| `FACET_CAMERA_EVENT_PROBE` | [CameraEventProbe.java:26](<../validation/client/src/main/java/org/soutalab/facet/validation/CameraEventProbe.java#L26>) |
| `FACET_CANCEL_NOT_CANCELLABLE` | [GlStateManagerMixin.java:86](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/GlStateManagerMixin.java#L86>) |
| `FACET_CANCEL_STATE` | [GlStateManagerMixin.java:74](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/GlStateManagerMixin.java#L74>) |
| `FACET_CAPS_PROBE` | [FacetGllessHint.java:61](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java#L61>), [FacetGllessHint.java:76](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java#L76>) |
| `FACET_CAPTURE` | [Lane2ImmediateRecorder.java:21849](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L21849>) |
| `FACET_CAPTURED_UPLOAD` | [VulkanGlTexture.java:1751](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L1751>) |
| `FACET_CAPTURESPAN` | [CaptureSpanDump.java:434](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/backend/CaptureSpanDump.java#L434>) |
| `FACET_CAPTURESPAN_CAP` | [CaptureSpanDump.java:429](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/backend/CaptureSpanDump.java#L429>) |
| `FACET_CAPTURE_ENTITY_HOLD` | [ValidationClient.java:7894](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L7894>) |
| `FACET_CAPTURE_MISS` | [VulkanGlTexture.java:1772](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L1772>) |
| `FACET_CAPTURE_PROBE` | [ValidationClient.java:5185](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L5185>) |
| `FACET_CAPTURE_TRACE` | [ValidationClient.java:6596](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L6596>) |
| `FACET_CHAIN_CLEAR` | [Lane2ImmediateRecorder.java:4388](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L4388>) |
| `FACET_CHAIN_FRAME_DUMP` | [CopyReadSide.java:652](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/CopyReadSide.java#L652>), [CopyReadSide.java:682](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/CopyReadSide.java#L682>) |
| `FACET_CHAIN_INPUT_FLUSH` | [VulkanBackendAdapter.java:1190](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanBackendAdapter.java#L1190>) |
| `FACET_CHAIN_INPUT_FLUSH_FAILED` | [VulkanBackendAdapter.java:1166](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanBackendAdapter.java#L1166>) |
| `FACET_CHAIN_PAIR_CLEAR` | [Lane2ImmediateRecorder.java:17466](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L17466>) |
| `FACET_CHAIN_SKIP` | [ShaderGroupMixin.java:196](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/ShaderGroupMixin.java#L196>) |
| `FACET_CHANGE_DIM` | [EntityPlayerMPMixin.java:32](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/EntityPlayerMPMixin.java#L32>) |
| `FACET_CHURN` | [ValidationClient.java:13650](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L13650>) |
| `FACET_CLEANUP_RETIRED` | [VulkanContext.java:6995](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L6995>) |
| `FACET_CLEAR_LATCH` | [Lane2ImmediateRecorder.java:19698](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L19698>) |
| `FACET_CLIENT_CHUNKS` | [ValidationClient.java:5193](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L5193>) |
| `FACET_CLOUD_CELLS` | [ForgeCloudCellsMixin.java:208](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/ForgeCloudCellsMixin.java#L208>), [ForgeCloudCellsMixin.java:319](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/ForgeCloudCellsMixin.java#L319>) |
| `FACET_COMMAND_BUFFER_TARGETS` | [ValidationClient.java:3264](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L3264>) |
| `FACET_COMPACTED_BATCH` | [WorldVertexBufferUploaderMixin.java:429](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/WorldVertexBufferUploaderMixin.java#L429>) |
| `FACET_COMPOSITE_LAYOUT_REFUSED` | [WorldVertexBufferUploaderMixin.java:529](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/WorldVertexBufferUploaderMixin.java#L529>) |
| `FACET_COMPOSITE_REFUSED` | [NativeFramebufferCompositor.java:47](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/NativeFramebufferCompositor.java#L47>), [NativeFramebufferCompositor.java:97](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/NativeFramebufferCompositor.java#L97>), [WorldVertexBufferUploaderMixin.java:572](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/WorldVertexBufferUploaderMixin.java#L572>) |
| `FACET_COPY_CALLER` | [TextureCopyService.java:444](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TextureCopyService.java#L444>) |
| `FACET_COPY_IMAGE` | [CaptureUploadContext.java:338](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/CaptureUploadContext.java#L338>), [CaptureUploadContext.java:375](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/CaptureUploadContext.java#L375>) |
| `FACET_COPY_ORDER` | [TextureCopyService.java:585](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TextureCopyService.java#L585>) |
| `FACET_COPY_READ` | [TextureCopyService.java:1908](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TextureCopyService.java#L1908>) |
| `FACET_COPY_READ_FORMAT_REFUSED` | [TextureCopyService.java:1897](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TextureCopyService.java#L1897>) |
| `FACET_CRASH_BREADCRUMBS` | [CrashBreadcrumbs.java:247](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/CrashBreadcrumbs.java#L247>), [CrashBreadcrumbs.java:272](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/CrashBreadcrumbs.java#L272>), [FacetLogLimiter.java:104](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FacetLogLimiter.java#L104>) |
| `FACET_CRASH_CONTEXT` | [CrashBreadcrumbs.java:257](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/CrashBreadcrumbs.java#L257>) |
| `FACET_CRUMB` | [CrashBreadcrumbs.java:264](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/CrashBreadcrumbs.java#L264>), [FacetLogLimiter.java:104](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FacetLogLimiter.java#L104>) |
| `FACET_DEAD_TEXTURE_REFUSED` | [VulkanDescriptorWrites.java:50](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanDescriptorWrites.java#L50>) |
| `FACET_DEBUG_ANNOUNCE` | [Lane2ImmediateRecorder.java:21022](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L21022>), [Lane2ImmediateRecorder.java:21024](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L21024>), [Lane2ImmediateRecorder.java:21026](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L21026>) |
| `FACET_DEBUG_ATLAS_QUAD` | [Lane2ImmediateRecorder.java:21051](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L21051>), [Lane2ImmediateRecorder.java:21053](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L21053>) |
| `FACET_DEBUG_FULLSCREEN` | [PresentSwapchain.java:706](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PresentSwapchain.java#L706>) |
| `FACET_DEBUG_GROWTH` | [Lane2ImmediateRecorder.java:21001](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L21001>), [Lane2ImmediateRecorder.java:21004](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L21004>), [Lane2ImmediateRecorder.java:21006](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L21006>) |
| `FACET_DEBUG_MIRROR` | [Lane2ImmediateRecorder.java:21059](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L21059>), [Lane2ImmediateRecorder.java:21062](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L21062>), [Lane2ImmediateRecorder.java:21065](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L21065>), [Lane2ImmediateRecorder.java:21067](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L21067>) |
| `FACET_DEBUG_REPEAT` | [Lane2ImmediateRecorder.java:20979](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L20979>), [Lane2ImmediateRecorder.java:20982](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L20982>) |
| `FACET_DEBUG_RESIZE` | [Lane2ImmediateRecorder.java:3298](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L3298>) |
| `FACET_DELETE_SETTLED_SLOW` | [VulkanBackendAdapter.java:1574](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanBackendAdapter.java#L1574>) |
| `FACET_DEPTH_CLEAR_APPLY` | [GllessFrameTarget.java:1225](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/GllessFrameTarget.java#L1225>) |
| `FACET_DEPTH_CLEAR_ROUTE` | [Lane2ImmediateRecorder.java:6763](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L6763>) |
| `FACET_DEPTH_COPY` | [CopyReadSide.java:303](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/CopyReadSide.java#L303>) |
| `FACET_DEPTH_COPY_SKIPPED` | [FacetGllessHint.java:1728](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java#L1728>) |
| `FACET_DEPTH_END` | [TextureCopyService.java:680](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TextureCopyService.java#L680>) |
| `FACET_DEPTH_NOTE` | [Lane2ImmediateRecorder.java:7625](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L7625>) |
| `FACET_DEPTH_STAGE` | [TextureCopyService.java:914](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TextureCopyService.java#L914>) |
| `FACET_DESCRIPTOR_FAULT` | [VulkanDescriptorFault.java:56](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanDescriptorFault.java#L56>) |
| `FACET_DESCRIPTOR_VK_RESULT` | [VulkanImmediateTextureRecordsPipeline.java:910](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanImmediateTextureRecordsPipeline.java#L910>) |
| `FACET_DESC_LAYOUT_WRITE` | [VulkanDescriptorWrites.java:101](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanDescriptorWrites.java#L101>) |
| `FACET_DESC_POOL_DESTROYED_WHILE_RECORDING` | [VulkanContext.java:6924](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L6924>) |
| `FACET_DESC_WRITE` | [VulkanImmediateBlockRecordsPipeline.java:61](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanImmediateBlockRecordsPipeline.java#L61>), [VulkanImmediateItemRecordsPipeline.java:135](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanImmediateItemRecordsPipeline.java#L135>), [VulkanImmediateParticleRecordsPipeline.java:68](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanImmediateParticleRecordsPipeline.java#L68>), [VulkanImmediateTextureRecordsPipeline.java:69](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanImmediateTextureRecordsPipeline.java#L69>) |
| `FACET_DEVICE_CONTRACT` | [VulkanContext.java:5429](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L5429>) |
| `FACET_DEVICE_DESCRIPTOR_LIMITS` | [VulkanContext.java:5934](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L5934>) |
| `FACET_DEVICE_FEATURES` | [VulkanContext.java:6222](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L6222>) |
| `FACET_DEVICE_LOST` | [FrameCoordinator.java:3167](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameCoordinator.java#L3167>), [FrameCoordinator.java:3279](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameCoordinator.java#L3279>) |
| `FACET_DIM_ARRIVED` | [ValidationClient.java:4880](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L4880>) |
| `FACET_DIM_BACK_ARRIVED` | [ValidationClient.java:4897](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L4897>) |
| `FACET_DIM_CHANGE` | [ValidationClient.java:4977](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L4977>) |
| `FACET_DIM_GATE` | [ValidationClient.java:7774](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L7774>) |
| `FACET_DIM_GATE_WAIT` | [ValidationClient.java:7768](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L7768>) |
| `FACET_DIM_LEFT` | [ValidationClient.java:4988](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L4988>) |
| `FACET_DIM_PLACEMENT` | [ValidationClient.java:8987](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L8987>) |
| `FACET_DIM_PORTAL_ESCAPE` | [ValidationClient.java:5043](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L5043>) |
| `FACET_DIM_TRACE` | [ValidationClient.java:4999](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L4999>), [ValidationClient.java:8583](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L8583>) |
| `FACET_DIRECT_SUPPLY` | [Lane2ImmediateRecorder.java:5599](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L5599>) |
| `FACET_DISPLAYLIST_COMPILED` | [DisplayListLegacyScreen.java:540](<../validation/client/src/main/java/org/soutalab/facet/validation/DisplayListLegacyScreen.java#L540>) |
| `FACET_DISPLAY_LIST` | [VulkanDisplayListCensus.java:447](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanDisplayListCensus.java#L447>) |
| `FACET_DISPLAY_LIST_CANCELLED` | [VulkanDisplayListCensus.java:372](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanDisplayListCensus.java#L372>) |
| `FACET_DISPLAY_LIST_COMPILE_TEXTURE` | [VulkanDisplayListCensus.java:196](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanDisplayListCensus.java#L196>) |
| `FACET_DISPLAY_LIST_ORIGIN` | [VulkanDisplayListCensus.java:155](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanDisplayListCensus.java#L155>) |
| `FACET_DISPLAY_LIST_ORIGIN_UNKNOWN` | [VulkanDisplayListCensus.java:171](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanDisplayListCensus.java#L171>) |
| `FACET_DISPLAY_LIST_REPLAY` | [VulkanDisplayListCensus.java:503](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanDisplayListCensus.java#L503>) |
| `FACET_DISPLAY_LIST_TEXTURE_UNKNOWN` | [VulkanDisplayListCensus.java:475](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanDisplayListCensus.java#L475>) |
| `FACET_DISPLAY_LIST_UNKNOWN` | [VulkanDisplayListCensus.java:421](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanDisplayListCensus.java#L421>) |
| `FACET_DLREC_EMPTY` | [DisplayListManager.java:992](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/DisplayListManager.java#L992>) |
| `FACET_DLREC_FORMAT` | [DisplayListManager.java:1015](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/DisplayListManager.java#L1015>) |
| `FACET_DRAWS` | [DrawCounters.java:103](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/DrawCounters.java#L103>) |
| `FACET_DRAW_BENCH` | [Lane2ImmediateRecorder.java:21088](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L21088>) |
| `FACET_DRAW_KEY_CENSUS` | [FrameStatsReport.java:179](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameStatsReport.java#L179>) |
| `FACET_DRAW_SITE` | [Lane2ImmediateRecorder.java:23737](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L23737>) |
| `FACET_DRAW_STATE` | [Lane2ImmediateRecorder.java:24172](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L24172>) |
| `FACET_DRIVER_INFO` | [VulkanContext.java:5585](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L5585>) |
| `FACET_DUMP_WRITE` | [VulkanSwapchain.java:766](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L766>) |
| `FACET_DYNAMIC_LIGHT_ITEM_SPAWNED` | [ValidationClient.java:4048](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L4048>) |
| `FACET_EFFECT_PAIR_SPAWNED` | [ValidationClient.java:3971](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L3971>) |
| `FACET_EMPTY_UPLOAD` | [WorldVertexBufferUploaderMixin.java:174](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/WorldVertexBufferUploaderMixin.java#L174>) |
| `FACET_ENTITIES_SPAWNED` | [ValidationClient.java:3898](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L3898>) |
| `FACET_ENTITIES_SPAWNED_AFTER_TRANSFER` | [ValidationClient.java:4936](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L4936>) |
| `FACET_ENTITIES_SPAWN_DEFERRED` | [ValidationClient.java:4946](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L4946>), [ValidationClient.java:5684](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L5684>) |
| `FACET_ENTITY_CACHE_MISMATCH` | [EntityGatherCensus.java:93](<../forge122/src/main/java/org/soutalab/facet/impl/render/entity/EntityGatherCensus.java#L93>) |
| `FACET_ENTITY_GATHER` | [EntityGatherCensus.java:99](<../forge122/src/main/java/org/soutalab/facet/impl/render/entity/EntityGatherCensus.java#L99>) |
| `FACET_ENTITY_INDEX_MISMATCH` | [EntityGatherCensus.java:62](<../forge122/src/main/java/org/soutalab/facet/impl/render/entity/EntityGatherCensus.java#L62>) |
| `FACET_ENTITY_REFUSED` | [Lane2ImmediateRecorder.java:12335](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L12335>) |
| `FACET_ENTITY_REFUSED_SITE` | [Lane2ImmediateRecorder.java:12343](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L12343>) |
| `FACET_EXTERNAL_DEPTH_IMAGE` | [VulkanTextureRegistry.java:933](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L933>) |
| `FACET_EXTERNAL_IMAGE` | [VulkanTextureRegistry.java:818](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L818>), [VulkanTextureRegistry.java:1005](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L1005>) |
| `FACET_EXT_ANSWER` | [FacetGllessHint.java:241](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java#L241>), [FacetGllessHint.java:1110](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java#L1110>) |
| `FACET_F3_EVENT` | [FacetF3Overlay.java:139](<../forge122/src/main/java/org/soutalab/facet/forge/ui/FacetF3Overlay.java#L139>) |
| `FACET_F3_SECTION` | [FacetF3Overlay.java:171](<../forge122/src/main/java/org/soutalab/facet/forge/ui/FacetF3Overlay.java#L171>) |
| `FACET_F3_SECTION_REBUILD` | [FacetF3Overlay.java:127](<../forge122/src/main/java/org/soutalab/facet/forge/ui/FacetF3Overlay.java#L127>) |
| `FACET_FBO_BIND` | [FramebufferMixin.java:157](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/FramebufferMixin.java#L157>) |
| `FACET_FBO_CENSUS` | [Lane2ImmediateRecorder.java:8893](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L8893>) |
| `FACET_FBO_DEPTH_PUBLISHED` | [Lane2ImmediateRecorder.java:9247](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L9247>) |
| `FACET_FBO_PUBLISH_REFUSED` | [Lane2ImmediateRecorder.java:8874](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L8874>), [Lane2ImmediateRecorder.java:8945](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L8945>), [Lane2ImmediateRecorder.java:8955](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L8955>), [Lane2ImmediateRecorder.java:8976](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L8976>), [Lane2ImmediateRecorder.java:9001](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L9001>), [Lane2ImmediateRecorder.java:9193](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L9193>), [Lane2ImmediateRecorder.java:9214](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L9214>), [Lane2ImmediateRecorder.java:9233](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L9233>), [Lane2ImmediateRecorder.java:9323](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L9323>), [Lane2ImmediateRecorder.java:9355](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L9355>) |
| `FACET_FBO_TARGET_ENSURED` | [Lane2ImmediateRecorder.java:8918](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L8918>) |
| `FACET_FBO_TEXTURE_PUBLISHED` | [Lane2ImmediateRecorder.java:9012](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L9012>), [Lane2ImmediateRecorder.java:9367](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L9367>) |
| `FACET_FENCE_TIMEOUT` | [FrameCoordinator.java:3158](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameCoordinator.java#L3158>), [FrameCoordinator.java:3194](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameCoordinator.java#L3194>), [FrameCoordinator.java:3271](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameCoordinator.java#L3271>), [FrameCoordinator.java:3303](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameCoordinator.java#L3303>) |
| `FACET_FIXTURE_FRAME` | [ValidationClient.java:7313](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L7313>), [ValidationClient.java:7327](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L7327>) |
| `FACET_FIXTURE_TICK` | [ValidationClient.java:4594](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L4594>) |
| `FACET_FLICKER` | [VulkanSwapchain.java:2764](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L2764>) |
| `FACET_FLICKER_ARMED` | [VulkanSwapchain.java:2724](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L2724>) |
| `FACET_FLUSH_REASONS` | [Lane2ImmediateRecorder.java:14007](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L14007>) |
| `FACET_FLUSH_SITES` | [Lane2ImmediateRecorder.java:18609](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L18609>) |
| `FACET_FLUSH_SOURCES` | [Lane2ImmediateRecorder.java:18621](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L18621>) |
| `FACET_FMT5_POS` | [Lane2ImmediateRecorder.java:10990](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L10990>) |
| `FACET_FMT5_SITE` | [Lane2ImmediateRecorder.java:11024](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L11024>) |
| `FACET_FMT5_VERTEX` | [Lane2ImmediateRecorder.java:11013](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L11013>) |
| `FACET_FN_CENSUS` | [DirectGlCaptureEntry.java:307](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java#L307>) |
| `FACET_FOG_CAPTURE` | [Lane2ImmediateRecorder.java:4975](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L4975>) |
| `FACET_FOG_FEED` | [ImmediateFogState.java:215](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ImmediateFogState.java#L215>) |
| `FACET_FOG_STATE` | [ImmediateFogState.java:355](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ImmediateFogState.java#L355>) |
| `FACET_FONTAPPEND` | [FontBatch.java:567](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FontBatch.java#L567>) |
| `FACET_FONT_FLUSH_REENTRY` | [FontBatch.java:910](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FontBatch.java#L910>) |
| `FACET_FONT_GLYPH` | [FacetFontGlyphCapture.java:1398](<../forge122/src/main/java/org/soutalab/facet/impl/font/FacetFontGlyphCapture.java#L1398>), [FacetFontGlyphCapture.java:1528](<../forge122/src/main/java/org/soutalab/facet/impl/font/FacetFontGlyphCapture.java#L1528>) |
| `FACET_FONT_GLYPH_CENSUS` | [Lane2ImmediateRecorder.java:10212](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L10212>), [Lane2ImmediateRecorder.java:10214](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L10214>) |
| `FACET_FONT_GLYPH_MATRIX` | [FacetFontGlyphCapture.java:1371](<../forge122/src/main/java/org/soutalab/facet/impl/font/FacetFontGlyphCapture.java#L1371>) |
| `FACET_FONT_GLYPH_REFUSED` | [FacetFontGlyphCapture.java:970](<../forge122/src/main/java/org/soutalab/facet/impl/font/FacetFontGlyphCapture.java#L970>), [FacetFontGlyphCapture.java:1510](<../forge122/src/main/java/org/soutalab/facet/impl/font/FacetFontGlyphCapture.java#L1510>) |
| `FACET_FONT_GLYPH_SUMMARY` | [FacetFontGlyphCapture.java:1610](<../forge122/src/main/java/org/soutalab/facet/impl/font/FacetFontGlyphCapture.java#L1610>) |
| `FACET_FONT_RETAINED_DROPPED` | [FontBatch.java:1043](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FontBatch.java#L1043>), [FontBatch.java:1083](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FontBatch.java#L1083>) |
| `FACET_FONT_RUN_CENSUS` | [Lane2ImmediateRecorder.java:10184](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L10184>) |
| `FACET_FONT_RUN_REFUSED` | [Lane2ImmediateRecorder.java:10100](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L10100>) |
| `FACET_FONT_STATE` | [FacetFontGlyphCapture.java:469](<../forge122/src/main/java/org/soutalab/facet/impl/font/FacetFontGlyphCapture.java#L469>), [FacetFontGlyphCapture.java:473](<../forge122/src/main/java/org/soutalab/facet/impl/font/FacetFontGlyphCapture.java#L473>) |
| `FACET_FONT_WITNESS_CENSUS` | [Lane2ImmediateRecorder.java:10196](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L10196>) |
| `FACET_FORMAT_SITE` | [WorldVertexBufferUploaderMixin.java:918](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/WorldVertexBufferUploaderMixin.java#L918>) |
| `FACET_FP16` | [PackSpirvCompiler.java:782](<../facet-vulkan/src/main/java/org/soutalab/facet/shader/compiler/PackSpirvCompiler.java#L782>) |
| `FACET_FRAMEBUFFER_HINT_FAILED` | [Lane2ImmediateRecorder.java:960](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L960>) |
| `FACET_FRAME_AT_WINDOW` | [Lane2ImmediateRecorder.java:15386](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L15386>) |
| `FACET_FRAME_BASE` | [Lane2ImmediateRecorder.java:9885](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L9885>) |
| `FACET_FRAME_BUDGET` | [FrameBudgetTimings.java:813](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameBudgetTimings.java#L813>) |
| `FACET_FRAME_BUDGET_SUMMARY` | [FrameBudgetTimings.java:872](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameBudgetTimings.java#L872>), [FrameBudgetTimings.java:876](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameBudgetTimings.java#L876>) |
| `FACET_FRAME_CENSUS` | [FacetFrameRelease.java:162](<../forge122/src/main/java/org/soutalab/facet/impl/FacetFrameRelease.java#L162>) |
| `FACET_FRAME_FORMAT_MOVED` | [VulkanContext.java:1382](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L1382>) |
| `FACET_FRAME_PASS_SPLIT` | [FramePassTimings.java:1351](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FramePassTimings.java#L1351>) |
| `FACET_FRAME_QUEUED` | [FrameCoordinator.java:1514](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameCoordinator.java#L1514>) |
| `FACET_FRAME_RELEASE` | [FacetFrameRelease.java:188](<../forge122/src/main/java/org/soutalab/facet/impl/FacetFrameRelease.java#L188>) |
| `FACET_FRAME_STATS` | [FrameStatsReport.java:215](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameStatsReport.java#L215>) |
| `FACET_FRAME_TAIL` | [GameLoopTiming.java:154](<../forge122/src/main/java/org/soutalab/facet/impl/profile/GameLoopTiming.java#L154>) |
| `FACET_FRAME_TARGET_DEFERRED` | [CopyReadSide.java:1177](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/CopyReadSide.java#L1177>) |
| `FACET_FRAME_TICK_CONSTANTS` | [FramePassTimings.java:748](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FramePassTimings.java#L748>) |
| `FACET_FRAME_TICK_PASSES` | [FramePassTimings.java:831](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FramePassTimings.java#L831>) |
| `FACET_FRAME_TICK_PERCENTILES` | [FramePassTimings.java:738](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FramePassTimings.java#L738>) |
| `FACET_FRAME_TICK_SPLIT` | [GameLoopTiming.java:190](<../forge122/src/main/java/org/soutalab/facet/impl/profile/GameLoopTiming.java#L190>) |
| `FACET_FRAME_TICK_TAIL` | [FramePassTimings.java:799](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FramePassTimings.java#L799>) |
| `FACET_FREE_MEMORY_SLOW` | [VulkanContext.java:4125](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L4125>) |
| `FACET_FUNNEL_FIRST_RAISE` | [FacetLightCache.java:342](<../forge122/src/main/java/org/soutalab/facet/impl/FacetLightCache.java#L342>) |
| `FACET_FUNNEL_FIRST_SOURCE_HIT` | [FacetLightCache.java:333](<../forge122/src/main/java/org/soutalab/facet/impl/FacetLightCache.java#L333>) |
| `FACET_FUNNEL_FIRST_SOURCE_QUERY` | [FacetLightCache.java:324](<../forge122/src/main/java/org/soutalab/facet/impl/FacetLightCache.java#L324>) |
| `FACET_FUNNEL_NO_RAISE_YET` | [FacetLightCache.java:351](<../forge122/src/main/java/org/soutalab/facet/impl/FacetLightCache.java#L351>) |
| `FACET_FUNNEL_SUMMARY` | [FacetLightCache.java:218](<../forge122/src/main/java/org/soutalab/facet/impl/FacetLightCache.java#L218>), [FacetLightCache.java:296](<../forge122/src/main/java/org/soutalab/facet/impl/FacetLightCache.java#L296>) |
| `FACET_GAME_CLEAR` | [Lane2ImmediateRecorder.java:19333](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L19333>) |
| `FACET_GAME_CLEAR_ROUTE` | [Lane2ImmediateRecorder.java:19462](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L19462>) |
| `FACET_GATHER_FIRST` | [MinecraftDynamicLightService.java:177](<../forge122/src/main/java/org/soutalab/facet/forge/light/MinecraftDynamicLightService.java#L177>) |
| `FACET_GET_TEX_IMAGE` | [TextureCopyService.java:1492](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TextureCopyService.java#L1492>) |
| `FACET_GET_TEX_IMAGE_REFUSED` | [TextureCopyService.java:1523](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TextureCopyService.java#L1523>) |
| `FACET_GET_TEX_IMAGE_UNSERVED` | [DirectGlCaptureEntry.java:2721](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java#L2721>) |
| `FACET_GET_TEX_IMAGE_WINDOW` | [TextureCopyService.java:1377](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TextureCopyService.java#L1377>) |
| `FACET_GLDRAW_WINDOW_CENSUS` | [GlDrawWindowCensus.java:153](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/GlDrawWindowCensus.java#L153>) |
| `FACET_GLESS_INVALIDATE` | [Lane2ImmediateRecorder.java:5804](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L5804>) |
| `FACET_GLPROBE_DRAW_UV` | [GlProbeDrawUvLog.java:69](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/backend/GlProbeDrawUvLog.java#L69>) |
| `FACET_GLPROBE_DRAW_UV_CAP` | [GlProbeDrawUvLog.java:64](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/backend/GlProbeDrawUvLog.java#L64>) |
| `FACET_GLPROBE_FFP_MATRIX` | [FfpMatrixDump.java:225](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/ffp/FfpMatrixDump.java#L225>) |
| `FACET_GLPROBE_FFP_MATRIX_CAP` | [FfpMatrixDump.java:197](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/ffp/FfpMatrixDump.java#L197>) |
| `FACET_GLPROBE_LIST_COMPILE` | [GlProbeDiscriminatorLog.java:90](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/backend/GlProbeDiscriminatorLog.java#L90>) |
| `FACET_GLPROBE_LIST_COMPILE_CAP` | [GlProbeDiscriminatorLog.java:85](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/backend/GlProbeDiscriminatorLog.java#L85>) |
| `FACET_GLPROBE_LIST_PLAYBACK` | [GlProbeDiscriminatorLog.java:119](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/backend/GlProbeDiscriminatorLog.java#L119>) |
| `FACET_GLPROBE_LIST_PLAYBACK_CAP` | [GlProbeDiscriminatorLog.java:107](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/backend/GlProbeDiscriminatorLog.java#L107>) |
| `FACET_GLSTUB` | [DirectGlCaptureEntry.java:417](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java#L417>), [DirectGlCaptureEntry.java:420](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java#L420>), [FacetGllessCapsFieldsTransformer.java:231](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessCapsFieldsTransformer.java#L231>), [FacetGllessHint.java:3768](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java#L3768>), [FacetGllessHint.java:3772](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java#L3772>), [FacetGllessNativeTransformer.java:152](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessNativeTransformer.java#L152>), [FacetGllessSdlSwapTransformer.java:49](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessSdlSwapTransformer.java#L49>), [FacetGllessSplashTransformer.java:81](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessSplashTransformer.java#L81>), [FacetGllessSplashTransformer.java:115](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessSplashTransformer.java#L115>), [FacetGllessWindowGlTransformer.java:125](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessWindowGlTransformer.java#L125>), [FacetGllessWindowTransformer.java:81](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessWindowTransformer.java#L81>), [FacetLoadingPlugin.java:79](<../forge122/src/main/java/org/soutalab/facet/core/FacetLoadingPlugin.java#L79>), [FacetLoadingPlugin.java:116](<../forge122/src/main/java/org/soutalab/facet/core/FacetLoadingPlugin.java#L116>), [FacetMixinPlugin.java:53](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/FacetMixinPlugin.java#L53>), [FacetMixinPlugin.java:55](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/FacetMixinPlugin.java#L55>), [MinecraftMixin.java:447](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/MinecraftMixin.java#L447>), [MinecraftMixin.java:453](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/MinecraftMixin.java#L453>) |
| `FACET_GLUPERSPECTIVE` | [Lane2ImmediateRecorder.java:6117](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L6117>) |
| `FACET_GLUPERSPECTIVE_SKIP` | [Lane2ImmediateRecorder.java:6146](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L6146>) |
| `FACET_GLYPH` | [FacetFontGlyphCapture.java:689](<../forge122/src/main/java/org/soutalab/facet/impl/font/FacetFontGlyphCapture.java#L689>), [FacetFontGlyphCapture.java:787](<../forge122/src/main/java/org/soutalab/facet/impl/font/FacetFontGlyphCapture.java#L787>) |
| `FACET_GLYPHEND` | [FacetFontGlyphCapture.java:1191](<../forge122/src/main/java/org/soutalab/facet/impl/font/FacetFontGlyphCapture.java#L1191>) |
| `FACET_GL_CALLERS` | [FacetGllessHint.java:1659](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java#L1659>) |
| `FACET_GL_CONTEXT_TERMS` | [FacetGllessContextTermsTransformer.java:88](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessContextTermsTransformer.java#L88>), [FacetGllessHint.java:3731](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java#L3731>), [FacetGllessHint.java:3738](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java#L3738>), [FacetGllessHint.java:3744](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java#L3744>) |
| `FACET_GL_DISPATCH_FAILURE` | [DirectGlCaptureEntry.java:617](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java#L617>) |
| `FACET_GL_SURFACE` | [FacetGllessNativeTransformer.java:840](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessNativeTransformer.java#L840>) |
| `FACET_GL_SURFACE_DRAWING` | [FacetGllessNativeTransformer.java:870](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessNativeTransformer.java#L870>) |
| `FACET_GL_SURFACE_NOOP` | [FacetGllessNativeTransformer.java:909](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessNativeTransformer.java#L909>) |
| `FACET_GPU_VERTEX` | [FrameCoordinator.java:3696](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameCoordinator.java#L3696>) |
| `FACET_GREGTECH_STAGE` | [ValidationClient.java:15485](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L15485>) |
| `FACET_GROUPS` | [Lane2ImmediateRecorder.java:5693](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L5693>) |
| `FACET_GROUP_BOUNDS` | [BackendDiagnostics.java:1783](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendDiagnostics.java#L1783>) |
| `FACET_GROUP_CLOSE` | [Lane2ImmediateRecorder.java:18297](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L18297>) |
| `FACET_GROUP_COMPOSITION` | [FrameStatsReport.java:174](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameStatsReport.java#L174>), [Lane2ImmediateRecorder.java:23802](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L23802>) |
| `FACET_GROUP_DECAY` | [GroupDecayCensus.java:84](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/GroupDecayCensus.java#L84>) |
| `FACET_GROUP_DETAIL` | [BackendDiagnostics.java:1278](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendDiagnostics.java#L1278>) |
| `FACET_GROUP_SCISSOR` | [Lane2ImmediateRecorder.java:24107](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L24107>) |
| `FACET_GROUP_VIEWPORT` | [Lane2ImmediateRecorder.java:24132](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L24132>) |
| `FACET_GUEST_MIP_LEVEL_REFUSED` | [VulkanGlTexture.java:2471](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L2471>) |
| `FACET_GUI_CLICK_FAILED` | [ValidationClient.java:10552](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L10552>) |
| `FACET_GUI_DRAW_CENSUS` | [GuiDrawCensus.java:195](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/GuiDrawCensus.java#L195>), [GuiDrawCensus.java:394](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/GuiDrawCensus.java#L394>), [GuiDrawCensus.java:413](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/GuiDrawCensus.java#L413>) |
| `FACET_GUI_DRAW_CENSUS_FRAME` | [GuiDrawCensus.java:506](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/GuiDrawCensus.java#L506>) |
| `FACET_GUI_DRAW_CENSUS_PART` | [GuiDrawCensus.java:278](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/GuiDrawCensus.java#L278>), [GuiDrawCensus.java:309](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/GuiDrawCensus.java#L309>) |
| `FACET_GUI_DRAW_CENSUS_STRIP` | [GuiDrawCensus.java:336](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/GuiDrawCensus.java#L336>) |
| `FACET_GVC_A4_PROBE` | [GvcA4Probe.java:38](<../validation/client/src/main/java/org/soutalab/facet/validation/GvcA4Probe.java#L38>), [GvcA4Probe.java:41](<../validation/client/src/main/java/org/soutalab/facet/validation/GvcA4Probe.java#L41>) |
| `FACET_HALFRES_PLAN` | [FacetPackCompiler.java:3270](<../facet-vulkan/src/main/java/org/soutalab/facet/shader/compiler/FacetPackCompiler.java#L3270>) |
| `FACET_HAND_CLEAR` | [Lane2ImmediateRecorder.java:6903](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L6903>) |
| `FACET_HAND_TRACE_DRAW` | [PackFrameExecutor.java:5615](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackFrameExecutor.java#L5615>), [PackFrameExecutor.java:5651](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackFrameExecutor.java#L5651>) |
| `FACET_HAND_UV` | [ModelReplay.java:554](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ModelReplay.java#L554>) |
| `FACET_HINT_DISPLAY_LISTS` | [FacetGllessHint.java:1654](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java#L1654>) |
| `FACET_HINT_MATRIXMODE` | [FacetGllessHint.java:2381](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java#L2381>) |
| `FACET_HIZ_REDUCTION_GPU` | [HiZReductionTiming.java:87](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/HiZReductionTiming.java#L87>) |
| `FACET_HUD_CACHE` | [HudCacheRuntime.java:438](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/hud/HudCacheRuntime.java#L438>) |
| `FACET_HUD_CENSUS` | [HudCensus.java:237](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/HudCensus.java#L237>), [HudCensus.java:240](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/HudCensus.java#L240>) |
| `FACET_HUD_GROUP` | [Lane2ImmediateRecorder.java:8256](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L8256>) |
| `FACET_HUD_P0` | [Lane2ImmediateRecorder.java:8493](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L8493>) |
| `FACET_HUD_P0_SUMMARY` | [Lane2ImmediateRecorder.java:8517](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L8517>) |
| `FACET_HURT_SPAWNED` | [ValidationClient.java:4077](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L4077>) |
| `FACET_ICONIFY` | [ValidationClient.java:5154](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L5154>) |
| `FACET_IDLE_CAP` | [FacetFramePacing.java:171](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FacetFramePacing.java#L171>) |
| `FACET_IMAGE_RELEASED` | [VulkanGlTexture.java:3700](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L3700>) |
| `FACET_IMGUNIT_ANSWER` | [DirectGlCaptureEntry.java:1517](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java#L1517>), [FacetGllessHint.java:1117](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java#L1117>) |
| `FACET_IMMEDIATE_DESCRIPTORS` | [VulkanImmediateItemRecordsPipeline.java:751](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanImmediateItemRecordsPipeline.java#L751>), [VulkanImmediateTextureRecordsPipeline.java:1233](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanImmediateTextureRecordsPipeline.java#L1233>) |
| `FACET_IMMEDIATE_ENQ` | [Lane2ImmediateRecorder.java:18180](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L18180>) |
| `FACET_IMMEDIATE_FOG` | [ImmediateFogState.java:342](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ImmediateFogState.java#L342>) |
| `FACET_INCOMPLETE_TEXTURE_BLACK` | [Lane2ImmediateRecorder.java:11260](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L11260>) |
| `FACET_INDIRECT_GATE` | [IndirectGateDump.java:150](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/backend/IndirectGateDump.java#L150>) |
| `FACET_INDIRECT_GATE_CAP` | [IndirectGateDump.java:145](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/backend/IndirectGateDump.java#L145>) |
| `FACET_INDIRECT_READBACK` | [Lane1TerrainFrontend.java:1411](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/Lane1TerrainFrontend.java#L1411>) |
| `FACET_INDIRECT_READBACK_SUMMARY` | [Lane1TerrainFrontend.java:1372](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/Lane1TerrainFrontend.java#L1372>) |
| `FACET_INSTANCE_EXTENSIONS` | [VulkanContext.java:4561](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L4561>) |
| `FACET_INVALIDATE_ORIGIN` | [Lane2ImmediateRecorder.java:5503](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L5503>) |
| `FACET_ITEM_BIND` | [VulkanImmediateItemRecordsPipeline.java:115](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanImmediateItemRecordsPipeline.java#L115>) |
| `FACET_ITEM_DESC` | [VulkanImmediateItemRecordsPipeline.java:82](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanImmediateItemRecordsPipeline.java#L82>) |
| `FACET_ITEM_GROUP` | [Lane2ImmediateRecorder.java:23131](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L23131>) |
| `FACET_ITEM_MESH` | [RenderItemMixin.java:245](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/RenderItemMixin.java#L245>) |
| `FACET_ITEM_MESH_EMPTY` | [RenderItemMixin.java:314](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/RenderItemMixin.java#L314>) |
| `FACET_JM_DEPTH` | [Lane2ImmediateRecorder.java:7074](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L7074>) |
| `FACET_JM_DRAW` | [Lane2ImmediateRecorder.java:7169](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L7169>) |
| `FACET_JM_GROUP` | [Lane2ImmediateRecorder.java:7030](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L7030>) |
| `FACET_JM_WINDOW` | [Lane2ImmediateRecorder.java:7098](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L7098>) |
| `FACET_K6` | [WorldVertexBufferUploaderMixin.java:466](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/WorldVertexBufferUploaderMixin.java#L466>) |
| `FACET_LANE1_ATLAS_SAMPLER` | [Lane1TerrainFrontend.java:4170](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/Lane1TerrainFrontend.java#L4170>) |
| `FACET_LANE1_SETUP_STATS` | [FacetTerrainDriver.java:1052](<../forge122/src/main/java/org/soutalab/facet/forge/terrain/FacetTerrainDriver.java#L1052>) |
| `FACET_LANE1_SINK` | [Lane1SinkTrace.java:290](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/Lane1SinkTrace.java#L290>) |
| `FACET_LANE4_CENSUS` | [Lane4LodFrontend.java:696](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane4/Lane4LodFrontend.java#L696>) |
| `FACET_LANE4_DEBUG_KNOBS` | [Lane4LodFrontend.java:230](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane4/Lane4LodFrontend.java#L230>) |
| `FACET_LANE4_MASK_CENSUS` | [FacetLodDriver.java:532](<../forge122/src/main/java/org/soutalab/facet/forge/lod/FacetLodDriver.java#L532>) |
| `FACET_LANE4_UPLOAD_DROPPED` | [FacetLodDriver.java:222](<../forge122/src/main/java/org/soutalab/facet/forge/lod/FacetLodDriver.java#L222>) |
| `FACET_LARGE_MIRROR_REMOVED` | [VulkanTextureRegistry.java:3210](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L3210>) |
| `FACET_LARGE_WINDOWS` | [BackendDiagnostics.java:1312](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendDiagnostics.java#L1312>) |
| `FACET_LAYOUT_TRACE` | [VulkanGlTexture.java:5389](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L5389>), [VulkanGlTexture.java:5392](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L5392>), [VulkanGlTexture.java:5394](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L5394>) |
| `FACET_LIFECYCLE` | [VulkanTextureRegistry.java:1435](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L1435>), [VulkanTextureRegistry.java:2717](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L2717>) |
| `FACET_LIGHTCOORD` | [Lane2ImmediateRecorder.java:10993](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L10993>) |
| `FACET_LIGHTLEVEL` | [LightLevelDump.java:261](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/backend/LightLevelDump.java#L261>) |
| `FACET_LIGHTLEVEL_CAP` | [LightLevelDump.java:133](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/backend/LightLevelDump.java#L133>), [LightLevelDump.java:256](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/backend/LightLevelDump.java#L256>) |
| `FACET_LIGHTLEVEL_SHAPE` | [LightLevelDump.java:138](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/backend/LightLevelDump.java#L138>) |
| `FACET_LIGHTMAP` | [Lane2ImmediateRecorder.java:15936](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L15936>) |
| `FACET_LIGHTMAP_EXTENT` | [Lane2ImmediateRecorder.java:15926](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L15926>) |
| `FACET_LIGHTMAP_FAILURE` | [Lane2ImmediateRecorder.java:16015](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L16015>) |
| `FACET_LIGHTMAP_FALLBACK` | [Lane2ImmediateRecorder.java:16047](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L16047>) |
| `FACET_LIGHTMAP_STAGE` | [Lane2ImmediateRecorder.java:16081](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L16081>) |
| `FACET_LINE_NARROWED` | [Lane2ImmediateRecorder.java:10934](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L10934>) |
| `FACET_LINE_STREAM` | [LineStreamDump.java:61](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/LineStreamDump.java#L61>) |
| `FACET_LIT_FOG_SKIPPED` | [Lane2ImmediateRecorder.java:5108](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L5108>) |
| `FACET_LOADING_PROGRESS_CAPTURE` | [LoadingScreenRendererMixin.java:61](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/LoadingScreenRendererMixin.java#L61>), [ValidationClient.java:9663](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L9663>) |
| `FACET_LOADING_SCREEN` | [NativeLoadingScreen.java:237](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/NativeLoadingScreen.java#L237>), [FacetLoadingProgress.java:117](<../forge122/src/main/java/org/soutalab/facet/core/FacetLoadingProgress.java#L117>), [FacetLoadingProgress.java:155](<../forge122/src/main/java/org/soutalab/facet/core/FacetLoadingProgress.java#L155>), [FacetLoadingProgress.java:165](<../forge122/src/main/java/org/soutalab/facet/core/FacetLoadingProgress.java#L165>), [FacetLoadingProgress.java:187](<../forge122/src/main/java/org/soutalab/facet/core/FacetLoadingProgress.java#L187>), [ClsScreen.java:499](<../forge122/src/main/java/org/soutalab/facet/forge/splash/cls/ClsScreen.java#L499>), [ClsSplash.java:64](<../forge122/src/main/java/org/soutalab/facet/forge/splash/cls/ClsSplash.java#L64>), [ClsSplash.java:107](<../forge122/src/main/java/org/soutalab/facet/forge/splash/cls/ClsSplash.java#L107>) |
| `FACET_LOD_FOG` | [Lane4LodFrontend.java:662](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane4/Lane4LodFrontend.java#L662>) |
| `FACET_LOG_LIMIT` | [FacetLogLimiter.java:223](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FacetLogLimiter.java#L223>) |
| `FACET_LOOP_SPAN` | [FrameBudgetTimings.java:616](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameBudgetTimings.java#L616>) |
| `FACET_LOOP_SPAN_SUMMARY` | [FrameBudgetTimings.java:859](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameBudgetTimings.java#L859>) |
| `FACET_LOS_WALL` | [ValidationClient.java:3996](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L3996>), [ValidationClient.java:4016](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L4016>) |
| `FACET_LT_CACHE` | [LittleTilesTerrainAdapter.java:234](<../forge122/src/main/java/org/soutalab/facet/impl/compat/littletiles/LittleTilesTerrainAdapter.java#L234>), [LittleTilesTerrainAdapter.java:289](<../forge122/src/main/java/org/soutalab/facet/impl/compat/littletiles/LittleTilesTerrainAdapter.java#L289>) |
| `FACET_LT_DISABLED` | [LittleTilesTerrainAdapter.java:138](<../forge122/src/main/java/org/soutalab/facet/impl/compat/littletiles/LittleTilesTerrainAdapter.java#L138>), [LittleTilesTerrainAdapter.java:410](<../forge122/src/main/java/org/soutalab/facet/impl/compat/littletiles/LittleTilesTerrainAdapter.java#L410>) |
| `FACET_LT_QUAD` | [LittleTilesTerrainAdapter.java:429](<../forge122/src/main/java/org/soutalab/facet/impl/compat/littletiles/LittleTilesTerrainAdapter.java#L429>) |
| `FACET_LT_TRIGGER` | [LittleTilesTerrainAdapter.java:169](<../forge122/src/main/java/org/soutalab/facet/impl/compat/littletiles/LittleTilesTerrainAdapter.java#L169>) |
| `FACET_LUX_FEED` | [LuxColoredLightFeed.java:147](<../forge122/src/main/java/org/soutalab/facet/forge/light/LuxColoredLightFeed.java#L147>), [LuxColoredLightFeed.java:151](<../forge122/src/main/java/org/soutalab/facet/forge/light/LuxColoredLightFeed.java#L151>), [LuxColoredLightFeed.java:259](<../forge122/src/main/java/org/soutalab/facet/forge/light/LuxColoredLightFeed.java#L259>) |
| `FACET_MACHINE_GUI` | [ValidationClient.java:10385](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L10385>), [ValidationClient.java:10395](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L10395>), [ValidationClient.java:10401](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L10401>) |
| `FACET_MAP_RANGE_REFUSED` | [BufferStorageRecord.java:182](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BufferStorageRecord.java#L182>) |
| `FACET_MARK_CALLER` | [RenderGlobalMixin.java:307](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/terrain/RenderGlobalMixin.java#L307>) |
| `FACET_MARK_TRACE` | [RenderGlobalMixin.java:325](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/terrain/RenderGlobalMixin.java#L325>) |
| `FACET_MATRIX_DUMP` | [Lane2ImmediateRecorder.java:18164](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L18164>) |
| `FACET_MATRIX_NATIVE` | [FacetGllessHint.java:1371](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java#L1371>) |
| `FACET_MATRIX_TRACE` | [Lane2ImmediateRecorder.java:6237](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L6237>) |
| `FACET_MEMORY_BUDGET` | [MemoryBudgetReport.java:113](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/MemoryBudgetReport.java#L113>), [MemoryBudgetReport.java:119](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/MemoryBudgetReport.java#L119>), [MemoryBudgetReport.java:123](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/MemoryBudgetReport.java#L123>) |
| `FACET_MEMORY_PROFILE` | [VulkanContext.java:6204](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L6204>) |
| `FACET_MENU_GROUP` | [FacetLogLimiter.java:82](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FacetLogLimiter.java#L82>), [Lane2ImmediateRecorder.java:23139](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L23139>) |
| `FACET_MENU_REGION_GATE` | [ValidationClient.java:13088](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L13088>) |
| `FACET_MERGE_CENSUS` | [Lane2ImmediateRecorder.java:23822](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L23822>) |
| `FACET_MIRROR` | [VulkanGlTexture.java:2051](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L2051>) |
| `FACET_MIRROR_COVERAGE` | [VulkanGlTexture.java:2388](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L2388>) |
| `FACET_MIRROR_COVERAGE_PROGRESS` | [VulkanGlTexture.java:2756](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L2756>) |
| `FACET_MIRROR_DEFERRED` | [VulkanTextureRegistry.java:214](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L214>) |
| `FACET_MIRROR_DRAW` | [Lane2ImmediateRecorder.java:23149](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L23149>) |
| `FACET_MIRROR_DUMP` | [VulkanGlTexture.java:4279](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L4279>) |
| `FACET_MIRROR_LEVEL` | [VulkanGlTexture.java:4293](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L4293>) |
| `FACET_MIRROR_MATERIALIZED` | [VulkanTextureRegistry.java:1284](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L1284>) |
| `FACET_MIRROR_PATCH` | [VulkanTextureRegistry.java:2193](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L2193>) |
| `FACET_MIRROR_PATCH_BEYOND_MIRROR` | [VulkanGlTexture.java:2680](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L2680>) |
| `FACET_MIRROR_PATCH_REFUSED` | [VulkanGlTexture.java:2839](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L2839>) |
| `FACET_MIRROR_RECREATE` | [VulkanGlTexture.java:3827](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L3827>) |
| `FACET_MIRROR_SOURCE` | [VulkanTextureRegistry.java:2436](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L2436>) |
| `FACET_MIRROR_SOURCE_CAP` | [VulkanTextureRegistry.java:2424](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L2424>) |
| `FACET_MIRROR_UPLOAD` | [VulkanGlTexture.java:1899](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L1899>) |
| `FACET_MODELVIEW_EXACT` | [BackendDiagnostics.java:1571](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendDiagnostics.java#L1571>) |
| `FACET_MODEL_BOUNDS` | [ModelReplay.java:624](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ModelReplay.java#L624>) |
| `FACET_MODEL_BUILD` | [ModelGeometryCache.java:434](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ModelGeometryCache.java#L434>) |
| `FACET_MODEL_ENQ` | [ModelReplay.java:611](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ModelReplay.java#L611>) |
| `FACET_MODEL_ENTRY` | [ModelReplay.java:100](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ModelReplay.java#L100>) |
| `FACET_MODEL_FOG_TEST` | [ValidationClient.java:7292](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L7292>) |
| `FACET_MODEL_GROUPS` | [FacetModelBatchGroups.java:94](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FacetModelBatchGroups.java#L94>) |
| `FACET_MODEL_INSTANCES` | [ModelReplay.java:763](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ModelReplay.java#L763>), [ModelReplay.java:800](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ModelReplay.java#L800>) |
| `FACET_MODEL_LAYER` | [ModelReplay.java:298](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ModelReplay.java#L298>) |
| `FACET_MODEL_LIFECYCLE` | [ModelListLifecycleProbe.java:294](<../validation/client/src/main/java/org/soutalab/facet/validation/ModelListLifecycleProbe.java#L294>) |
| `FACET_MODEL_LIFECYCLE_SEQUENCE` | [ModelListLifecycleProbe.java:123](<../validation/client/src/main/java/org/soutalab/facet/validation/ModelListLifecycleProbe.java#L123>) |
| `FACET_MODEL_LIGHT` | [ModelReplay.java:836](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ModelReplay.java#L836>) |
| `FACET_MODEL_LIST_CLOSE` | [VulkanModelQuadCapture.java:370](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanModelQuadCapture.java#L370>) |
| `FACET_MODEL_LIST_OPEN` | [VulkanModelQuadCapture.java:348](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanModelQuadCapture.java#L348>) |
| `FACET_MODEL_MATRIX` | [ModelReplay.java:320](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ModelReplay.java#L320>) |
| `FACET_MODEL_MESH` | [VulkanDynamicMesh.java:1399](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanDynamicMesh.java#L1399>) |
| `FACET_MODEL_MESH_DISPLACED` | [VulkanDynamicMesh.java:1359](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanDynamicMesh.java#L1359>) |
| `FACET_MODEL_MISSING` | [ModelGeometryCache.java:355](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ModelGeometryCache.java#L355>), [ModelReplay.java:187](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ModelReplay.java#L187>) |
| `FACET_MODEL_OFFTARGET` | [ModelReplay.java:124](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ModelReplay.java#L124>) |
| `FACET_MODEL_OFFTARGET_BATCHES` | [ModelReplay.java:131](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ModelReplay.java#L131>) |
| `FACET_MODEL_OFFTARGET_FLUSH` | [ModelReplay.java:707](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ModelReplay.java#L707>) |
| `FACET_MODEL_PHASE` | [PatchGroups.java:233](<../facet-vulkan/src/main/java/org/soutalab/facet/patch/PatchGroups.java#L233>), [ModelPhaseTrace.java:175](<../forge122/src/main/java/org/soutalab/facet/impl/model/ModelPhaseTrace.java#L175>), [ModelPhaseTrace.java:177](<../forge122/src/main/java/org/soutalab/facet/impl/model/ModelPhaseTrace.java#L177>), [ModelPhaseTrace.java:179](<../forge122/src/main/java/org/soutalab/facet/impl/model/ModelPhaseTrace.java#L179>), [ModelPhaseTrace.java:181](<../forge122/src/main/java/org/soutalab/facet/impl/model/ModelPhaseTrace.java#L181>), [ModelPhaseTrace.java:183](<../forge122/src/main/java/org/soutalab/facet/impl/model/ModelPhaseTrace.java#L183>), [ModelPhaseTrace.java:185](<../forge122/src/main/java/org/soutalab/facet/impl/model/ModelPhaseTrace.java#L185>), [ModelPhaseTrace.java:187](<../forge122/src/main/java/org/soutalab/facet/impl/model/ModelPhaseTrace.java#L187>), [ModelPhaseTrace.java:191](<../forge122/src/main/java/org/soutalab/facet/impl/model/ModelPhaseTrace.java#L191>), [ModelPhaseTrace.java:193](<../forge122/src/main/java/org/soutalab/facet/impl/model/ModelPhaseTrace.java#L193>), [ModelPhaseTrace.java:195](<../forge122/src/main/java/org/soutalab/facet/impl/model/ModelPhaseTrace.java#L195>) |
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
| `FACET_MOUSEOVER` | [ValidationClient.java:15174](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L15174>) |
| `FACET_MULT_MATRIX` | [DirectGlCaptureEntry.java:2686](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java#L2686>) |
| `FACET_NATIVE_DEVICE` | [VulkanContext.java:4825](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L4825>) |
| `FACET_NATIVE_DRAW_NO_BACKEND` | [FacetNativeDraw.java:87](<../forge122/src/main/java/org/soutalab/facet/core/FacetNativeDraw.java#L87>) |
| `FACET_NATIVE_DRAW_REFUSED` | [FacetNativeDraw.java:130](<../forge122/src/main/java/org/soutalab/facet/core/FacetNativeDraw.java#L130>) |
| `FACET_NATIVE_PASS` | [NativePassRegistry.java:302](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/NativePassRegistry.java#L302>) |
| `FACET_NULLFORMAT` | [WorldVertexBufferUploaderMixin.java:368](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/WorldVertexBufferUploaderMixin.java#L368>), [WorldVertexBufferUploaderMixin.java:381](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/WorldVertexBufferUploaderMixin.java#L381>) |
| `FACET_NULL_RENDERER` | [NullRenderer.java:66](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/NullRenderer.java#L66>), [NullRenderer.java:75](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/NullRenderer.java#L75>) |
| `FACET_OCCLUDES_CENSUS` | [ForgeBlockFaceData.java:817](<../forge122/src/main/java/org/soutalab/facet/forge/terrain/ForgeBlockFaceData.java#L817>) |
| `FACET_OCCLUSION_CENSUS` | [OcclusionCullManager.java:224](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/OcclusionCullManager.java#L224>) |
| `FACET_OOD` | [Lane2ImmediateRecorder.java:9634](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L9634>) |
| `FACET_OPAQUE_COPY_PROBE` | [RawFboIdentityProbe.java:347](<../validation/client/src/main/java/org/soutalab/facet/validation/RawFboIdentityProbe.java#L347>) |
| `FACET_OPENGLYPH` | [FacetFontGlyphCapture.java:454](<../forge122/src/main/java/org/soutalab/facet/impl/font/FacetFontGlyphCapture.java#L454>) |
| `FACET_ORTHO` | [Lane2ImmediateRecorder.java:5939](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L5939>) |
| `FACET_OTHER_SPLIT` | [FrameBudgetTimings.java:765](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameBudgetTimings.java#L765>), [FrameBudgetTimings.java:780](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameBudgetTimings.java#L780>) |
| `FACET_OWNED_BUFFER` | [ClientArrayBufferOwnershipMixin.java:68](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/ClientArrayBufferOwnershipMixin.java#L68>), [ClientArrayBufferOwnershipMixin.java:80](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/ClientArrayBufferOwnershipMixin.java#L80>), [ClientArrayBufferOwnershipMixin.java:89](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/ClientArrayBufferOwnershipMixin.java#L89>) |
| `FACET_PACK_ATTACH_READBACK` | [PackAttachmentReadbackProbe.java:223](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackAttachmentReadbackProbe.java#L223>), [PackAttachmentReadbackProbe.java:603](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackAttachmentReadbackProbe.java#L603>), [PackAttachmentReadbackProbe.java:607](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackAttachmentReadbackProbe.java#L607>), [PackAttachmentReadbackProbe.java:620](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackAttachmentReadbackProbe.java#L620>) |
| `FACET_PACK_ATTACH_READBACK_PAIR` | [PackAttachmentReadbackProbe.java:694](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackAttachmentReadbackProbe.java#L694>) |
| `FACET_PACK_FRAME` | [PackFrameCorrespondence.java:191](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackFrameCorrespondence.java#L191>) |
| `FACET_PACK_PIPELINE_ENTRY` | [PackPipelineFactory.java:675](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackPipelineFactory.java#L675>), [PackPipelineFactory.java:724](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackPipelineFactory.java#L724>) |
| `FACET_PACK_PIPELINE_RETURN` | [PackPipelineFactory.java:651](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackPipelineFactory.java#L651>), [PackPipelineFactory.java:734](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackPipelineFactory.java#L734>) |
| `FACET_PACK_PLAN_OPTIMIZER` | [FacetPackCompiler.java:790](<../facet-vulkan/src/main/java/org/soutalab/facet/shader/compiler/FacetPackCompiler.java#L790>) |
| `FACET_PACK_REPACK_CACHE_MODE` | [PackRepackCache.java:105](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackRepackCache.java#L105>) |
| `FACET_PACK_REPACK_DESC_UPDATE` | [PackGpuVertexRepack.java:1264](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackGpuVertexRepack.java#L1264>) |
| `FACET_PACK_REPACK_GROWTH` | [PackGpuVertexRepack.java:1251](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackGpuVertexRepack.java#L1251>) |
| `FACET_PACK_REPACK_GROWTH_ARMED` | [PackGpuVertexRepack.java:1243](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackGpuVertexRepack.java#L1243>) |
| `FACET_PACK_STATE` | [ShaderPackRuntime.java:151](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/ShaderPackRuntime.java#L151>) |
| `FACET_PACK_TERRAIN_STATS` | [PackFrameExecutor.java:5920](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackFrameExecutor.java#L5920>) |
| `FACET_PACK_UNSUPPLIED_UNIFORMS` | [FacetPackCompiler.java:802](<../facet-vulkan/src/main/java/org/soutalab/facet/shader/compiler/FacetPackCompiler.java#L802>) |
| `FACET_PAIR_CLEAR_REFUSED` | [Lane2ImmediateRecorder.java:19854](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L19854>) |
| `FACET_PAIR_PROBE_CLEAR` | [Lane2ImmediateRecorder.java:17740](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L17740>) |
| `FACET_PAIR_SKIP` | [PresentSwapchain.java:1813](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PresentSwapchain.java#L1813>) |
| `FACET_PASS_GPU` | [GpuPassTimingReport.java:125](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/GpuPassTimingReport.java#L125>) |
| `FACET_PASS_GPU_MARKS` | [GpuPassTimingReport.java:128](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/GpuPassTimingReport.java#L128>) |
| `FACET_PASS_VERTICES` | [ShadowVertexCensus.java:344](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/ShadowVertexCensus.java#L344>) |
| `FACET_PATCH_ESSENTIAL` | [PatchErrorRecorder.java:98](<../facet-vulkan/src/main/java/org/soutalab/facet/patch/PatchErrorRecorder.java#L98>) |
| `FACET_PATCH_IGNORED` | [PatchLedger.java:178](<../facet-vulkan/src/main/java/org/soutalab/facet/patch/PatchLedger.java#L178>), [PatchLedger.java:182](<../facet-vulkan/src/main/java/org/soutalab/facet/patch/PatchLedger.java#L182>), [PatchLedger.java:185](<../facet-vulkan/src/main/java/org/soutalab/facet/patch/PatchLedger.java#L185>), [PatchLedger.java:202](<../facet-vulkan/src/main/java/org/soutalab/facet/patch/PatchLedger.java#L202>), [PatchLedger.java:208](<../facet-vulkan/src/main/java/org/soutalab/facet/patch/PatchLedger.java#L208>) |
| `FACET_PATCH_QUARANTINED` | [PatchErrorRecorder.java:110](<../facet-vulkan/src/main/java/org/soutalab/facet/patch/PatchErrorRecorder.java#L110>) |
| `FACET_PATCH_RECORD_FAILED` | [PatchErrorRecorder.java:114](<../facet-vulkan/src/main/java/org/soutalab/facet/patch/PatchErrorRecorder.java#L114>) |
| `FACET_PATCH_REGISTERED` | [FacetMixinPlugin.java:211](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/FacetMixinPlugin.java#L211>) |
| `FACET_PATCH_REJECTED` | [VulkanTextureRegistry.java:2216](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L2216>) |
| `FACET_PATCH_SKIPPED` | [PatchLedger.java:270](<../facet-vulkan/src/main/java/org/soutalab/facet/patch/PatchLedger.java#L270>), [PatchLedger.java:273](<../facet-vulkan/src/main/java/org/soutalab/facet/patch/PatchLedger.java#L273>), [PatchLedger.java:276](<../facet-vulkan/src/main/java/org/soutalab/facet/patch/PatchLedger.java#L276>) |
| `FACET_PATCH_TABLE` | [PatchLedger.java:306](<../facet-vulkan/src/main/java/org/soutalab/facet/patch/PatchLedger.java#L306>), [FacetMixinPlugin.java:166](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/FacetMixinPlugin.java#L166>), [FacetMixinPlugin.java:173](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/FacetMixinPlugin.java#L173>), [FacetMixinPlugin.java:219](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/FacetMixinPlugin.java#L219>) |
| `FACET_PBO_REFUSED` | [DirectGlCaptureEntry.java:1638](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java#L1638>), [TextureCaptureStore.java:1133](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TextureCaptureStore.java#L1133>) |
| `FACET_PBO_UPLOAD` | [TextureCaptureStore.java:919](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TextureCaptureStore.java#L919>) |
| `FACET_PBR_COMPANION_BUDGET_REFUSAL` | [AtlasPbrCompanionComposer.java:386](<../forge122/src/main/java/org/soutalab/facet/forge/terrain/AtlasPbrCompanionComposer.java#L386>) |
| `FACET_PBR_COMPANION_FAILURE` | [TextureAtlasMixin.java:107](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/features/textures/TextureAtlasMixin.java#L107>) |
| `FACET_PICTURE_IDENTITY` | [ValidationClient.java:9782](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L9782>), [ValidationClient.java:9926](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L9926>) |
| `FACET_PIPELINE_CACHE` | [VulkanContext.java:4238](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L4238>), [VulkanContext.java:4257](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L4257>), [VulkanContext.java:4293](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L4293>) |
| `FACET_PIPELINE_CREATE` | [FacetLogLimiter.java:104](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FacetLogLimiter.java#L104>), [VulkanContext.java:3983](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L3983>) |
| `FACET_PIPELINE_CREATE_CENSUS` | [PipelineCreateCensus.java:176](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PipelineCreateCensus.java#L176>) |
| `FACET_PIPELINE_DESTROYED_WHILE_RECORDING` | [VulkanContext.java:6897](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L6897>) |
| `FACET_PIPELINE_SLOW` | [VulkanContext.java:3993](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L3993>) |
| `FACET_POINT_NARROWED` | [Lane2ImmediateRecorder.java:10962](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L10962>) |
| `FACET_POOL_QUAD_CENSUS` | [ForgeBlockFaceData.java:1166](<../forge122/src/main/java/org/soutalab/facet/forge/terrain/ForgeBlockFaceData.java#L1166>), [ForgeBlockFaceData.java:1184](<../forge122/src/main/java/org/soutalab/facet/forge/terrain/ForgeBlockFaceData.java#L1184>), [ForgeBlockFaceData.java:1193](<../forge122/src/main/java/org/soutalab/facet/forge/terrain/ForgeBlockFaceData.java#L1193>) |
| `FACET_POOL_STATE_DUMP` | [FacetTerrainDriver.java:1276](<../forge122/src/main/java/org/soutalab/facet/forge/terrain/FacetTerrainDriver.java#L1276>) |
| `FACET_PORTAL_RING` | [PortalRingTrace.java:196](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PortalRingTrace.java#L196>), [PortalRingTrace.java:205](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PortalRingTrace.java#L205>), [PortalRingTrace.java:226](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PortalRingTrace.java#L226>), [PortalRingTrace.java:249](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PortalRingTrace.java#L249>), [PortalRingTrace.java:290](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PortalRingTrace.java#L290>), [PortalRingTrace.java:327](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PortalRingTrace.java#L327>), [PortalRingTrace.java:354](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PortalRingTrace.java#L354>), [PortalRingTrace.java:387](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PortalRingTrace.java#L387>), [PortalRingTrace.java:391](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PortalRingTrace.java#L391>) |
| `FACET_POSITIONTEX_REFUSED` | [WorldVertexBufferUploaderMixin.java:565](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/WorldVertexBufferUploaderMixin.java#L565>) |
| `FACET_POSITION_NORMAL_REFUSED` | [WorldVertexBufferUploaderMixin.java:546](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/WorldVertexBufferUploaderMixin.java#L546>) |
| `FACET_POSITION_REFUSED` | [WorldVertexBufferUploaderMixin.java:536](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/WorldVertexBufferUploaderMixin.java#L536>) |
| `FACET_POSTPROCESS` | [ValidationClient.java:6849](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L6849>) |
| `FACET_POW_GUARD_CENSUS` | [ModGlslTranslator.java:4466](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/shader/ModGlslTranslator.java#L4466>) |
| `FACET_PRESENT` | [FacetLogLimiter.java:104](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FacetLogLimiter.java#L104>), [PresentSwapchain.java:775](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PresentSwapchain.java#L775>) |
| `FACET_PRESENTED_DUMP_HELD` | [PresentSwapchain.java:123](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PresentSwapchain.java#L123>) |
| `FACET_PRESENTED_IMAGE` | [ValidationClient.java:12507](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L12507>) |
| `FACET_PRESENT_COUNTER_RESTART` | [ValidationClient.java:5302](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L5302>) |
| `FACET_PRESENT_DIAGNOSTICS_FAILED` | [VulkanSwapchain.java:2621](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L2621>) |
| `FACET_PRESENT_INTERVAL` | [FrameBudgetTimings.java:460](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameBudgetTimings.java#L460>) |
| `FACET_PRESENT_INTERVAL_SUMMARY` | [FrameBudgetTimings.java:851](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameBudgetTimings.java#L851>) |
| `FACET_PRESENT_MODE` | [VulkanSwapchain.java:3939](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L3939>) |
| `FACET_PRESENT_MODE_REQUEST` | [VulkanSwapchain.java:256](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L256>), [VulkanSwapchain.java:297](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L297>), [VulkanSwapchain.java:323](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L323>) |
| `FACET_PRESENT_PATCH` | [PresentSwapchain.java:895](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PresentSwapchain.java#L895>) |
| `FACET_PRESENT_SELECTION_REFUSED` | [VulkanContext.java:4676](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L4676>) |
| `FACET_PRESENT_SLOW` | [PresentSwapchain.java:744](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PresentSwapchain.java#L744>) |
| `FACET_PRESENT_STALE_DROPPED` | [AsyncPresentSubmitter.java:510](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/AsyncPresentSubmitter.java#L510>) |
| `FACET_PRESENT_STALL` | [AsyncPresentSubmitter.java:369](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/AsyncPresentSubmitter.java#L369>) |
| `FACET_PRESENT_TIMING` | [VulkanSwapchain.java:1953](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L1953>) |
| `FACET_PRESENT_WAIT_SLOW` | [AsyncPresentSubmitter.java:385](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/AsyncPresentSubmitter.java#L385>) |
| `FACET_PREWARM_TEARDOWN` | [VulkanContext.java:4356](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L4356>) |
| `FACET_PROBE_BORROW` | [HighlightProbe.java:166](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/HighlightProbe.java#L166>) |
| `FACET_PROBE_DRAW` | [HighlightProbe.java:128](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/HighlightProbe.java#L128>) |
| `FACET_PROBE_POISON` | [HighlightProbe.java:99](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/HighlightProbe.java#L99>) |
| `FACET_PROJ_PROBE` | [Lane2ImmediateRecorder.java:18123](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L18123>) |
| `FACET_PUBLISH_FRAME_DEPTH_TEXTURE_REFUSED` | [Lane2ImmediateRecorder.java:9272](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L9272>) |
| `FACET_PUBLISH_FRAME_TEXTURE_REFUSED` | [Lane2ImmediateRecorder.java:9085](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L9085>) |
| `FACET_PUBLISH_REGISTRY_REFUSED` | [Lane2ImmediateRecorder.java:9297](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L9297>) |
| `FACET_RAW_ATTACH` | [FacetGllessHint.java:2241](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java#L2241>) |
| `FACET_RAW_ATTACH_RELATCH` | [Lane2ImmediateRecorder.java:7758](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L7758>) |
| `FACET_RAW_BIND_GAME_FRAMEBUFFER` | [Lane2ImmediateRecorder.java:7815](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L7815>) |
| `FACET_RAW_BIND_REGISTER` | [Lane2ImmediateRecorder.java:7839](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L7839>) |
| `FACET_RAW_DEPTH_REGISTER` | [Lane2ImmediateRecorder.java:7914](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L7914>) |
| `FACET_RAW_FBO` | [DirectGlCaptureEntry.java:2795](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java#L2795>) |
| `FACET_RAW_FBO_ADOPTED` | [Lane2ImmediateRecorder.java:8707](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L8707>), [Lane2ImmediateRecorder.java:8734](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L8734>) |
| `FACET_RAW_FBO_DEPTH` | [DirectGlCaptureEntry.java:2762](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java#L2762>) |
| `FACET_RAW_FBO_ID_PROBE` | [RawFboIdentityProbe.java:38](<../validation/client/src/main/java/org/soutalab/facet/validation/RawFboIdentityProbe.java#L38>), [RawFboIdentityProbe.java:272](<../validation/client/src/main/java/org/soutalab/facet/validation/RawFboIdentityProbe.java#L272>) |
| `FACET_RAW_FBO_LEVEL` | [DirectGlCaptureEntry.java:2750](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java#L2750>) |
| `FACET_READBACK_PHASES` | [VulkanSwapchain.java:948](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L948>) |
| `FACET_READBACK_QUARANTINED` | [VulkanContext.java:298](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L298>) |
| `FACET_READ_PIXELS` | [DirectGlCaptureEntry.java:1620](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java#L1620>), [DirectGlCaptureEntry.java:1629](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java#L1629>), [DirectGlCaptureEntry.java:1676](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java#L1676>), [DirectGlCaptureEntry.java:1683](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java#L1683>), [TextureCopyService.java:1260](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TextureCopyService.java#L1260>) |
| `FACET_READ_PIXELS_ENTRY` | [DirectGlCaptureEntry.java:1605](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java#L1605>) |
| `FACET_READ_PIXELS_WINDOW` | [TextureCopyService.java:1252](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TextureCopyService.java#L1252>) |
| `FACET_READ_RESOLVE` | [TextureCopyService.java:1103](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TextureCopyService.java#L1103>) |
| `FACET_READ_VIRGIN_PAIR` | [TextureCopyService.java:1090](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TextureCopyService.java#L1090>) |
| `FACET_REALIMG` | [VulkanGlTexture.java:4332](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L4332>), [VulkanGlTexture.java:4342](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L4342>) |
| `FACET_RECORD` | [BackendDiagnostics.java:43](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendDiagnostics.java#L43>) |
| `FACET_REFUSALS_BY_FORMAT` | [WorldVertexBufferUploaderMixin.java:277](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/WorldVertexBufferUploaderMixin.java#L277>) |
| `FACET_REGISTRY_TEXTURE` | [VulkanImmediateTextureRecordsPipeline.java:882](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanImmediateTextureRecordsPipeline.java#L882>) |
| `FACET_RENDERENTITIES` | [RenderGlobalAnchorMixin.java:133](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/terrain/RenderGlobalAnchorMixin.java#L133>) |
| `FACET_RENDERERLESS_ENTITY_SPAWNED` | [ValidationClient.java:4105](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L4105>) |
| `FACET_REPLACE_DROP` | [Lane2ImmediateRecorder.java:15125](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L15125>) |
| `FACET_RESIDENT_ERROR` | [ValidationClient.java:13887](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L13887>), [ValidationClient.java:14259](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L14259>), [ValidationClient.java:14275](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L14275>), [ValidationClient.java:14484](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L14484>), [ValidationClient.java:14516](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L14516>), [ValidationClient.java:14529](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L14529>) |
| `FACET_RESIDENT_FAIL_IGNORED` | [ValidationClient.java:8483](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L8483>) |
| `FACET_RESIDENT_JOB_DONE` | [ValidationClient.java:14481](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L14481>), [ValidationClient.java:14996](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L14996>) |
| `FACET_RESIDENT_JOB_FAILED` | [ValidationClient.java:15038](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L15038>) |
| `FACET_RESIDENT_JOB_REFUSED` | [ValidationClient.java:14378](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L14378>) |
| `FACET_RESIDENT_JOB_START` | [ValidationClient.java:14669](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L14669>) |
| `FACET_RESIDENT_PACK` | [ValidationClient.java:14352](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L14352>) |
| `FACET_RESIDENT_PRISTINE` | [ValidationClient.java:14255](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L14255>) |
| `FACET_RESIDENT_PRISTINE_RESTORED` | [ValidationClient.java:14272](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L14272>) |
| `FACET_RESIDENT_SESSION` | [ValidationClient.java:13923](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L13923>) |
| `FACET_RESIDENT_SHUTDOWN` | [ValidationClient.java:14604](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L14604>) |
| `FACET_RESIZE` | [ValidationClient.java:9089](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L9089>) |
| `FACET_RESIZE_COMPOSITOR` | [ValidationClient.java:9236](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L9236>), [ValidationClient.java:9237](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L9237>) |
| `FACET_RESIZE_FAILED` | [ValidationClient.java:9178](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L9178>), [ValidationClient.java:9212](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L9212>) |
| `FACET_RESIZE_OBSERVED` | [ValidationClient.java:9339](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L9339>) |
| `FACET_RESIZE_REQUEST` | [ValidationClient.java:9239](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L9239>), [ValidationClient.java:9241](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L9241>) |
| `FACET_RESOURCE_RELOAD` | [ValidationClient.java:5126](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L5126>) |
| `FACET_RESOURCE_RELOAD_FAILED` | [ValidationClient.java:5131](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L5131>) |
| `FACET_RETAINED_CENSUS` | [FrameStatsReport.java:199](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameStatsReport.java#L199>) |
| `FACET_SAMPLED_TEXEL` | [SampledTexelCapture.java:192](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/SampledTexelCapture.java#L192>) |
| `FACET_SAMPLED_TEXEL_AGG` | [SampledTexelCapture.java:201](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/SampledTexelCapture.java#L201>) |
| `FACET_SAMPLED_TEXEL_PX` | [SampledTexelCapture.java:223](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/SampledTexelCapture.java#L223>) |
| `FACET_SAMPLER` | [VulkanGlTexture.java:3809](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L3809>) |
| `FACET_SAMPLER_ANISOTROPY` | [VulkanGlTexture.java:3343](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L3343>) |
| `FACET_SAMPLER_FILTER` | [VulkanGlTexture.java:3349](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L3349>) |
| `FACET_SAMPLER_REACH` | [VulkanGlTexture.java:3418](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L3418>), [VulkanGlTexture.java:3446](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L3446>) |
| `FACET_SDL_EVENT` | [FacetSdlEventTrace.java:37](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FacetSdlEventTrace.java#L37>), [FacetSdlEventTrace.java:42](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FacetSdlEventTrace.java#L42>) |
| `FACET_SDL_LOG` | [FacetSdlLogTransformer.java:70](<../forge122/src/main/java/org/soutalab/facet/core/FacetSdlLogTransformer.java#L70>), [FacetSdlLogTransformer.java:75](<../forge122/src/main/java/org/soutalab/facet/core/FacetSdlLogTransformer.java#L75>) |
| `FACET_SELECTION_MATRIX` | [SelectionMatrixDump.java:118](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/SelectionMatrixDump.java#L118>) |
| `FACET_SELECTION_MATRIX_MISSING` | [SelectionMatrixDump.java:106](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/SelectionMatrixDump.java#L106>) |
| `FACET_SHADER_MODULE` | [SpirvShaders.java:293](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/SpirvShaders.java#L293>) |
| `FACET_SHADER_PROGRAM_REFUSED` | [Lane2ImmediateRecorder.java:12352](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L12352>) |
| `FACET_SHADER_PROGRAM_REFUSED_SITE` | [Lane2ImmediateRecorder.java:12361](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L12361>) |
| `FACET_SHADOW_CACHE` | [PackFrameExecutor.java:1301](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackFrameExecutor.java#L1301>) |
| `FACET_SHADOW_PASS` | [ShadowVertexCensus.java:320](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/ShadowVertexCensus.java#L320>) |
| `FACET_SHADOW_STAGE` | [ValidationClient.java:15220](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L15220>) |
| `FACET_SHARED_DEPTH` | [Lane2ImmediateRecorder.java:17293](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L17293>) |
| `FACET_SHARED_DEPTH_CLEAR_REFUSED` | [Lane2ImmediateRecorder.java:18857](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L18857>) |
| `FACET_SHARED_LAYOUT` | [VulkanGlTexture.java:1532](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L1532>), [VulkanGlTexture.java:1572](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L1572>) |
| `FACET_SHARED_LAYOUT_ABANDON` | [VulkanGlTexture.java:730](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L730>), [VulkanGlTexture.java:826](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L826>) |
| `FACET_SHARED_LAYOUT_COMMIT` | [VulkanGlTexture.java:785](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L785>) |
| `FACET_SHARED_LAYOUT_DECLARED` | [VulkanGlTexture.java:860](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L860>) |
| `FACET_SHARED_LAYOUT_UNBOUND` | [VulkanGlTexture.java:1004](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L1004>) |
| `FACET_SIGN_TEXT_CACHE` | [SignTextCache.java:65](<../forge122/src/main/java/org/soutalab/facet/impl/render/producer/SignTextCache.java#L65>) |
| `FACET_SKIP_DECISION` | [VulkanTextureRegistry.java:1372](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L1372>) |
| `FACET_SKY_DRAW` | [Lane2ImmediateRecorder.java:23586](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L23586>) |
| `FACET_SKY_FAN` | [Lane2ImmediateRecorder.java:9778](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L9778>) |
| `FACET_SKY_FRAME` | [Lane2ImmediateRecorder.java:9765](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L9765>) |
| `FACET_SKY_FRAME_PROBE` | [Lane2ImmediateRecorder.java:9704](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L9704>) |
| `FACET_SKY_GROUP` | [Lane2ImmediateRecorder.java:9789](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L9789>) |
| `FACET_SKY_PRESENT_PROBE` | [PresentSwapchain.java:945](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PresentSwapchain.java#L945>) |
| `FACET_SLOTDUMP` | [VulkanTextureRegistry.java:557](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L557>), [VulkanTextureRegistry.java:564](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L564>), [VulkanTextureRegistry.java:657](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L657>) |
| `FACET_SLOT_WAIT` | [FrameCoordinator.java:946](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameCoordinator.java#L946>) |
| `FACET_SMOKE_SLOT` | [ModelSmokeSlots.java:64](<../forge122/src/main/java/org/soutalab/facet/impl/model/ModelSmokeSlots.java#L64>) |
| `FACET_SPLASH_FLIP` | [Lane2ImmediateRecorder.java:15408](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L15408>) |
| `FACET_SPLASH_HANDLES` | [Lane2ImmediateRecorder.java:15521](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L15521>), [Lane2ImmediateRecorder.java:15526](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L15526>) |
| `FACET_SPLASH_HOOK` | [MinecraftMixin.java:328](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/MinecraftMixin.java#L328>), [MinecraftMixin.java:346](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/MinecraftMixin.java#L346>), [MinecraftMixin.java:362](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/MinecraftMixin.java#L362>), [MinecraftMixin.java:366](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/MinecraftMixin.java#L366>), [ValidationClient.java:9571](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L9571>) |
| `FACET_SPLASH_PAIRPOST` | [Lane2ImmediateRecorder.java:15434](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L15434>) |
| `FACET_SPLASH_PROBE` | [Lane2ImmediateRecorder.java:15588](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L15588>) |
| `FACET_SRC` | [VulkanGlTexture.java:4116](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L4116>), [VulkanGlTexture.java:4233](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L4233>) |
| `FACET_STAGE_DUMP` | [TextureCopyService.java:878](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TextureCopyService.java#L878>) |
| `FACET_STAGE_QUARANTINED` | [StageGate.java:195](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/StageGate.java#L195>) |
| `FACET_STAGING_RELEASED` | [VulkanGlTexture.java:5268](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L5268>) |
| `FACET_STALE_COLOR_TEXTURE` | [Lane2ImmediateRecorder.java:8783](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L8783>) |
| `FACET_STALL` | [FrameCoordinator.java:1969](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameCoordinator.java#L1969>) |
| `FACET_STATE_SPEC` | [PackSpirvCompiler.java:806](<../facet-vulkan/src/main/java/org/soutalab/facet/shader/compiler/PackSpirvCompiler.java#L806>), [PackSpirvCompiler.java:900](<../facet-vulkan/src/main/java/org/soutalab/facet/shader/compiler/PackSpirvCompiler.java#L900>) |
| `FACET_STREAM_SLICE_REFUSED` | [DirectGlDrawAssembler.java:2106](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/backend/DirectGlDrawAssembler.java#L2106>) |
| `FACET_SUBMIT_FAULT` | [VulkanSubmitFault.java:41](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSubmitFault.java#L41>) |
| `FACET_SURFACE_ANDROID` | [VulkanSwapchain.java:1410](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L1410>) |
| `FACET_SURFACE_WAYLAND` | [VulkanSwapchain.java:1204](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L1204>) |
| `FACET_SURFACE_WIN32` | [VulkanSwapchain.java:1145](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L1145>) |
| `FACET_SWAPCHAIN` | [VulkanSwapchain.java:4064](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L4064>) |
| `FACET_SWAPCHAIN_ACQUIRE_ABANDONED` | [VulkanSwapchain.java:3464](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L3464>) |
| `FACET_SWAPCHAIN_DRAIN_UNCONFIRMED` | [VulkanSwapchain.java:3536](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L3536>) |
| `FACET_SWAPCHAIN_FAILED` | [PresentSwapchain.java:395](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PresentSwapchain.java#L395>) |
| `FACET_SWAPCHAIN_IMAGE_INIT` | [VulkanSwapchain.java:4226](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L4226>), [VulkanSwapchain.java:4238](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L4238>), [VulkanSwapchain.java:4250](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L4250>) |
| `FACET_SWAPCHAIN_INIT` | [VulkanSwapchain.java:4120](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L4120>) |
| `FACET_SWAPPOINT` | [MinecraftMixin.java:644](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/MinecraftMixin.java#L644>) |
| `FACET_SWAPPOINT_EXCEPTION` | [VulkanBackendAdapter.java:1242](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanBackendAdapter.java#L1242>) |
| `FACET_TARGET_FORMAT` | [TargetFormatCensus.java:270](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TargetFormatCensus.java#L270>) |
| `FACET_TARGET_IMAGE` | [Lane2ImmediateRecorder.java:8548](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L8548>) |
| `FACET_TDS_COUNTS` | [TerrainDrawStage.java:1380](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/TerrainDrawStage.java#L1380>) |
| `FACET_TEARDOWN` | [VulkanBackendAdapter.java:1729](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanBackendAdapter.java#L1729>), [VulkanContext.java:3700](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L3700>), [VulkanContext.java:3784](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L3784>), [VulkanContext.java:3823](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L3823>) |
| `FACET_TERRAIN_CENSUS` | [FacetLogLimiter.java:105](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FacetLogLimiter.java#L105>), [FacetTerrainDriver.java:389](<../forge122/src/main/java/org/soutalab/facet/forge/terrain/FacetTerrainDriver.java#L389>), [FacetTerrainDriver.java:1026](<../forge122/src/main/java/org/soutalab/facet/forge/terrain/FacetTerrainDriver.java#L1026>) |
| `FACET_TERRAIN_DEPTH_TARGET_DRAW` | [Lane2ImmediateRecorder.java:19103](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L19103>) |
| `FACET_TERRAIN_STATS` | [TerrainStatisticsReport.java:173](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TerrainStatisticsReport.java#L173>) |
| `FACET_TEXTURE_DELETED` | [CaptureUploadContext.java:224](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/CaptureUploadContext.java#L224>) |
| `FACET_TEXTURE_DIAG` | [CopyReadSide.java:1414](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/CopyReadSide.java#L1414>) |
| `FACET_TEXTURE_FAULT` | [VulkanTextureFault.java:98](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureFault.java#L98>) |
| `FACET_TEXTURE_IMAGE` | [BackendDiagnostics.java:1225](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendDiagnostics.java#L1225>) |
| `FACET_TEXTURE_RESPECIFIED` | [CaptureUploadContext.java:116](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/CaptureUploadContext.java#L116>) |
| `FACET_TEXTURE_SITE` | [WorldVertexBufferUploaderMixin.java:942](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/WorldVertexBufferUploaderMixin.java#L942>) |
| `FACET_TEXUNIT_ANSWER` | [DirectGlCaptureEntry.java:1509](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java#L1509>) |
| `FACET_TEX_COPY` | [CaptureUploadContext.java:295](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/CaptureUploadContext.java#L295>) |
| `FACET_TEX_COPY_SERVED` | [TextureCopyService.java:809](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TextureCopyService.java#L809>) |
| `FACET_TEX_PARAM` | [TextureParameterRecord.java:156](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TextureParameterRecord.java#L156>) |
| `FACET_TEX_PARAM_QUERY` | [TextureParameterRecord.java:287](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TextureParameterRecord.java#L287>) |
| `FACET_TEX_VERTICES` | [BackendDiagnostics.java:1259](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendDiagnostics.java#L1259>) |
| `FACET_TICK_SPLIT` | [TickTimings.java:361](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TickTimings.java#L361>), [TickTimings.java:376](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TickTimings.java#L376>) |
| `FACET_TICK_SPLIT2` | [TickTimings.java:365](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TickTimings.java#L365>), [TickTimings.java:419](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TickTimings.java#L419>) |
| `FACET_TRANSFORM_CENSUS` | [FacetGllessHint.java:1656](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java#L1656>) |
| `FACET_U2_STAMP` | [PackFrameExecutor.java:1790](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackFrameExecutor.java#L1790>) |
| `FACET_UNIT_BIND` | [Lane2ImmediateState.java:1011](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/lane2/Lane2ImmediateState.java#L1011>) |
| `FACET_UNIT_SWITCH` | [Lane2ImmediateState.java:1153](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/lane2/Lane2ImmediateState.java#L1153>) |
| `FACET_UNKNOWN_IDENTITY_MIRROR` | [Lane2ImmediateRecorder.java:16294](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L16294>) |
| `FACET_UNKNOWN_SYMBOLS` | [DirectGlCaptureEntry.java:305](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java#L305>) |
| `FACET_UNMAPPED` | [Lane2ImmediateRecorder.java:11136](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L11136>), [WorldVertexBufferUploaderMixin.java:354](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/WorldVertexBufferUploaderMixin.java#L354>) |
| `FACET_UNMAPPED_LAYOUT` | [Lane2ImmediateRecorder.java:11137](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L11137>), [WorldVertexBufferUploaderMixin.java:796](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/WorldVertexBufferUploaderMixin.java#L796>) |
| `FACET_UNMAPPED_REFUSED` | [WorldVertexBufferUploaderMixin.java:556](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/WorldVertexBufferUploaderMixin.java#L556>) |
| `FACET_UNSUPPORTED_INSTANCED` | [FacetGllessHint.java:1785](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java#L1785>), [FacetGllessNativeTransformer.java:918](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessNativeTransformer.java#L918>) |
| `FACET_UPLOAD_CALLER` | [TextureUtilMixin.java:185](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/TextureUtilMixin.java#L185>) |
| `FACET_UPLOAD_EXTENT` | [VulkanGlTexture.java:5082](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L5082>) |
| `FACET_UPLOAD_FLUSH` | [VulkanContext.java:6828](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L6828>) |
| `FACET_UPSTREAM` | [UpstreamArrivalCensus.java:144](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/UpstreamArrivalCensus.java#L144>) |
| `FACET_VALIDATION` | [ValidationSupport.java:97](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ValidationSupport.java#L97>) |
| `FACET_VALIDATION_UNAVAILABLE` | [VulkanContext.java:4527](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L4527>), [VulkanContext.java:4536](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L4536>) |
| `FACET_VERIFY` | [BackendReport.java:35](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendReport.java#L35>), [FacetF3Overlay.java:100](<../forge122/src/main/java/org/soutalab/facet/forge/ui/FacetF3Overlay.java#L100>) |
| `FACET_VERTEX_WRITE_PROBE` | [VertexWriteProbe.java:254](<../facet-core/src/harness/java/org/soutalab/facet/harness/VertexWriteProbe.java#L254>) |
| `FACET_VULKAN` | [FacetPackCompiler.java:979](<../facet-vulkan/src/main/java/org/soutalab/facet/shader/compiler/FacetPackCompiler.java#L979>) |
| `FACET_VULKAN_DEVICE_LOST` | [VulkanContext.java:2909](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L2909>), [VulkanContext.java:3079](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L3079>), [VulkanContext.java:3609](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L3609>), [VulkanContext.java:3621](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L3621>), [VulkanContext.java:3668](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L3668>), [VulkanContext.java:3676](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L3676>), [VulkanContext.java:3724](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L3724>), [VulkanContext.java:3729](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L3729>), [VulkanContext.java:3745](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L3745>), [VulkanContext.java:3753](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L3753>) |
| `FACET_WAIT_CENSUS` | [VulkanContext.java:3634](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L3634>), [VulkanContext.java:3657](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L3657>), [VulkanContext.java:3761](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L3761>) |
| `FACET_WARM_WINDOW` | [ValidationClient.java:4578](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L4578>), [ValidationClient.java:4582](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L4582>) |
| `FACET_WINDOW` | [FacetWindow.java:69](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FacetWindow.java#L69>), [FacetWindow.java:118](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FacetWindow.java#L118>), [FacetWindow.java:125](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FacetWindow.java#L125>) |
| `FACET_WINDOW_CENSUS` | [BackendDiagnostics.java:1294](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendDiagnostics.java#L1294>) |
| `FACET_WINDOW_DESCRIPTORS` | [BackendDiagnostics.java:1533](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendDiagnostics.java#L1533>) |
| `FACET_WINDOW_DRAW` | [BackendDiagnostics.java:1307](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendDiagnostics.java#L1307>), [Lane2ImmediateRecorder.java:17700](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L17700>) |
| `FACET_WINDOW_GL` | [FacetGllessHint.java:1564](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java#L1564>), [FacetGllessHint.java:1662](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java#L1662>) |
| `FACET_WINDOW_IMAGES` | [BackendDiagnostics.java:1531](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendDiagnostics.java#L1531>) |
| `FACET_WINDOW_IMAGE_MEANS` | [BackendDiagnostics.java:1529](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendDiagnostics.java#L1529>) |
| `FACET_WINDOW_ORDER` | [Lane2ImmediateRecorder.java:15318](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L15318>) |
| `FACET_WINDOW_PIPELINES` | [BackendDiagnostics.java:1569](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendDiagnostics.java#L1569>) |
| `FACET_WINDOW_RENDERER` | [MinecraftMixin.java:567](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/MinecraftMixin.java#L567>), [MinecraftMixin.java:573](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/MinecraftMixin.java#L573>), [MinecraftMixin.java:593](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/MinecraftMixin.java#L593>) |
| `FACET_WINDOW_SITE` | [Lane2ImmediateRecorder.java:21128](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L21128>) |
| `FACET_WINDOW_SIZE_CHANGED` | [ValidationClient.java:9302](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L9302>) |
| `FACET_WINDOW_SPLIT` | [Lane2ImmediateRecorder.java:10338](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L10338>) |
| `FACET_WINDOW_STATE` | [BackendDiagnostics.java:1601](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendDiagnostics.java#L1601>) |
| `FACET_WINDOW_TEXMATRIX` | [BackendDiagnostics.java:1511](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendDiagnostics.java#L1511>) |
| `FACET_WINDOW_TILE_OFFSETS` | [BackendDiagnostics.java:1491](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendDiagnostics.java#L1491>) |
| `FACET_WINDOW_VERTEX_ALPHA` | [BackendDiagnostics.java:1496](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendDiagnostics.java#L1496>) |
| `FACET_WINDOW_VERTICES` | [BackendDiagnostics.java:1492](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendDiagnostics.java#L1492>) |
| `FACET_WORLD_ENTRY` | [FacetWorldEntryWatch.java:34](<../forge122/src/main/java/org/soutalab/facet/core/FacetWorldEntryWatch.java#L34>) |
| `FACET_WORLD_MATRIX` | [Lane2ImmediateRecorder.java:5030](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L5030>) |
| `FACET_WORLD_START` | [ValidationClient.java:9063](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L9063>) |
| `FACET_ZERO_HANDLE` | [VulkanGlTexture.java:3085](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L3085>) |
| `FACET_ZERO_VIEW_REFUSAL` | [VulkanImmediateItemRecordsPipeline.java:551](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanImmediateItemRecordsPipeline.java#L551>), [VulkanImmediateTextureRecordsPipeline.java:931](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanImmediateTextureRecordsPipeline.java#L931>), [VulkanImmediateTextureRecordsPipeline.java:1046](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanImmediateTextureRecordsPipeline.java#L1046>) |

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
| `bundle-mirror` | 2 | `FACET_MIRROR_SOURCE rows` | マーカー | [VulkanTextureRegistry.java:2436](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L2436>) |
| `bundle-mirror` | 2 | `facet.debug.mirrorSourceWatch` | プロパティ | [VulkanTextureRegistry.java:354](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L354>) |
| `bundle-verify-core` | 1 | `FACET_VERIFY terminal census` | マーカー | [BackendReport.java:35](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendReport.java#L35>), [FacetF3Overlay.java:100](<../forge122/src/main/java/org/soutalab/facet/forge/ui/FacetF3Overlay.java#L100>) |
| `bundle-verify-core` | 1 | `VUID` | 読み出し |  |
| `bundle-verify-core` | 1 | `facet-validation.json` | 読み出し |  |
