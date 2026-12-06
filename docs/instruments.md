# Facet 計器索引（自動生成）

生成: `python3 scripts/instrument-index.py`。手で編集しない。

システムプロパティの読み取りキー **76 個**／文字列内マーカー **619 個**。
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
| [facet.shaderc](#group-facet-shaderc) | 1 |
| [facet.spirvCache](#group-facet-spirvCache) | 2 |
| [facet.terrain](#group-facet-terrain) | 1 |
| [facet.validation](#group-facet-validation) | 1 |
| [facet.vulkan](#group-facet-vulkan) | 21 |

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
| `facet.debug.bindlessSlotDump` | `System.getProperty` | [Lane2ImmediateRecorder.java:20929](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L20929>), [VulkanTextureRegistry.java:486](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L486>), [BindlessTextureBinding.java:60](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/bindless/BindlessTextureBinding.java#L60>) |
| `facet.debug.faceTableWatch` | `System.getProperty` | [FaceTableCensus.java:66](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FaceTableCensus.java#L66>) |
| `facet.debug.flickerArm` | `DebugProps.bool`, `System.getProperty` | [VulkanSwapchain.java:577](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L577>), [VulkanSwapchain.java:2545](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L2545>) |
| `facet.debug.flickerDump` | `DebugProps.bool` | [VulkanSwapchain.java:513](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L513>) |
| `facet.debug.flickerSample` | `DebugProps.bool` | [VulkanSwapchain.java:509](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L509>) |
| `facet.debug.glprobeDrawUv` | `DebugProps.bool` | [GlProbeDrawUvLog.java:40](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/backend/GlProbeDrawUvLog.java#L40>) |
| `facet.debug.groupCensus` | `DebugProps.bool` | [Lane2ImmediateRecorder.java:19440](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L19440>) |
| `facet.debug.guiDrawCensus` | `DebugProps.bool` | [GuiDrawCensus.java:94](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/GuiDrawCensus.java#L94>) |
| `facet.debug.indirectGateDump` | `DebugProps.bool` | [IndirectGateDump.java:60](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/backend/IndirectGateDump.java#L60>) |
| `facet.debug.indirectGateDumpLimit` | `Integer.getInteger` | [IndirectGateDump.java:49](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/backend/IndirectGateDump.java#L49>) |
| `facet.debug.lane1SinkTrace` | `System.getProperty` | [Lane1SinkTrace.java:59](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/Lane1SinkTrace.java#L59>), [Lane1SinkTrace.java:384](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/Lane1SinkTrace.java#L384>) |
| `facet.debug.lane4DisableBayerFade` | `DebugProps.bool` | [Lane4LodFrontend.java:214](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane4/Lane4LodFrontend.java#L214>) |
| `facet.debug.lane4DisableOverlapDiscard` | `DebugProps.bool` | [Lane4LodFrontend.java:219](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane4/Lane4LodFrontend.java#L219>) |
| `facet.debug.lightLevelDump` | `DebugProps.bool` | [LightLevelDump.java:95](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/backend/LightLevelDump.java#L95>) |
| `facet.debug.lightLevelDumpLimit` | `Integer.getInteger` | [LightLevelDump.java:72](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/backend/LightLevelDump.java#L72>) |
| `facet.debug.lineNoDepth` | `DebugProps.bool` | [Lane2ImmediateRecorder.java:575](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L575>) |
| `facet.debug.lineStreamDump` | `DebugProps.bool` | [LineStreamDump.java:39](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/LineStreamDump.java#L39>) |
| `facet.debug.logLinesPerTag` | `Integer.getInteger`, `System.getProperty` | [FacetLogLimiter.java:36](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FacetLogLimiter.java#L36>), [FacetLogLimiter.java:52](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FacetLogLimiter.java#L52>), [FacetLogLimiter.java:62](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FacetLogLimiter.java#L62>) |
| `facet.debug.ltCacheProbe` | `System.getProperty` | [LittleTilesTerrainAdapter.java:60](<../forge122/src/main/java/org/soutalab/facet/impl/compat/littletiles/LittleTilesTerrainAdapter.java#L60>) |
| `facet.debug.mirrorSourceLogLimit` | `Integer.getInteger` | [VulkanTextureRegistry.java:334](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L334>) |
| `facet.debug.mirrorSourceWatch` | `System.getProperty` | [VulkanTextureRegistry.java:344](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L344>) |
| `facet.debug.modelPerCommandDraw` | `DebugProps.bool` | [VulkanModelInstances.java:115](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanModelInstances.java#L115>) |
| `facet.debug.packAttachmentReadback` | `DebugProps.bool` | [PackAttachmentReadbackProbe.java:202](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackAttachmentReadbackProbe.java#L202>) |
| `facet.debug.packAttachmentReadbackDumpLimit` | `Integer.getInteger` | [PackAttachmentReadbackProbe.java:211](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackAttachmentReadbackProbe.java#L211>) |
| `facet.debug.packAttachmentReadbackFrame` | `Integer.getInteger` | [PackAttachmentReadbackProbe.java:209](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackAttachmentReadbackProbe.java#L209>) |
| `facet.debug.packAttachmentReadbackFrames` | `Integer.getInteger` | [PackAttachmentReadbackProbe.java:210](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackAttachmentReadbackProbe.java#L210>) |
| `facet.debug.packAttachmentReadbackPoints` | `System.getProperty` | [PackAttachmentReadbackProbe.java:208](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackAttachmentReadbackProbe.java#L208>) |
| `facet.debug.packAttachmentReadbackRegions` | `System.getProperty` | [PackAttachmentReadbackProbe.java:207](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackAttachmentReadbackProbe.java#L207>) |
| `facet.debug.packAttachmentReadbackTargets` | `System.getProperty` | [PackAttachmentReadbackProbe.java:206](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackAttachmentReadbackProbe.java#L206>) |
| `facet.debug.packRepackGrowthLog` | `DebugProps.bool` | [PackGpuVertexRepack.java:179](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackGpuVertexRepack.java#L179>) |
| `facet.debug.periodicLogs` | `DebugProps.bool`, `System.getProperty` | [PeriodicLog.java:14](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PeriodicLog.java#L14>), [PeriodicLog.java:34](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PeriodicLog.java#L34>) |
| `facet.debug.probes` | `System.getProperty` | [FacetDebugFlags.java:160](<../facet-core/src/main/java/org/soutalab/facet/core/FacetDebugFlags.java#L160>) |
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
| `facet.lane1.gpuCull` | `System.getProperty` | [Lane1TerrainFrontend.java:494](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/Lane1TerrainFrontend.java#L494>), [Lane1TerrainFrontend.java:498](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/Lane1TerrainFrontend.java#L498>) |
| `facet.lane1.hiZ` | `System.getProperty` | [Lane1TerrainFrontend.java:495](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/Lane1TerrainFrontend.java#L495>), [Lane1TerrainFrontend.java:500](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/Lane1TerrainFrontend.java#L500>), [Lane1TerrainFrontend.java:502](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/Lane1TerrainFrontend.java#L502>) |

<a id="group-facet-luxColoredLights"></a>
## `facet.luxColoredLights.*`

| キー | 読み取りAPI | 位置 |
|---|---|---|
| `facet.luxColoredLights` | `System.getProperty` | [LuxColoredLightFeed.java:61](<../forge122/src/main/java/org/soutalab/facet/forge/light/LuxColoredLightFeed.java#L61>) |

<a id="group-facet-pack"></a>
## `facet.pack.*`

| キー | 読み取りAPI | 位置 |
|---|---|---|
| `facet.pack.gpuVertexRepack` | `System.getProperty` | [PackGpuVertexRepack.java:174](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackGpuVertexRepack.java#L174>) |
| `facet.pack.repackCachePersistent` | `System.getProperty` | [PackRepackCache.java:96](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackRepackCache.java#L96>) |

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
| `facet.terrain.greedy` | `System.getProperty` | [FacetTerrainDriver.java:172](<../forge122/src/main/java/org/soutalab/facet/forge/terrain/FacetTerrainDriver.java#L172>), [MesherOptions.java:44](<../forge122/src/main/java/org/soutalab/facet/forge/terrain/MesherOptions.java#L44>) |

<a id="group-facet-validation"></a>
## `facet.validation.*`

| キー | 読み取りAPI | 位置 |
|---|---|---|
| `facet.validation` | `Boolean.getBoolean` | [HarnessConfig.java:70](<../facet-core/src/harness/java/org/soutalab/facet/harness/HarnessConfig.java#L70>) |

<a id="group-facet-vulkan"></a>
## `facet.vulkan.*`

| キー | 読み取りAPI | 位置 |
|---|---|---|
| `facet.vulkan.asyncPresent` | `System.getProperty` | [AsyncPresentSubmitter.java:42](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/AsyncPresentSubmitter.java#L42>) |
| `facet.vulkan.atlasReadback` | `System.getProperty` | [AtlasEstablishmentReadback.java:37](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/AtlasEstablishmentReadback.java#L37>) |
| `facet.vulkan.atlasWriteJournal` | `System.getProperty` | [AtlasWriteJournal.java:81](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/AtlasWriteJournal.java#L81>) |
| `facet.vulkan.bindless` | `System.getProperty` | [VulkanContext.java:6013](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L6013>) |
| `facet.vulkan.depthFormat` | `System.getProperty` | [VulkanDepthFormat.java:246](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanDepthFormat.java#L246>) |
| `facet.vulkan.diagnostics` | `DebugProps.bool`, `System.getProperty` | [VulkanDiagnostics.java:35](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanDiagnostics.java#L35>), [VulkanDiagnostics.java:59](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanDiagnostics.java#L59>) |
| `facet.vulkan.failFenceWait` | `DebugProps.bool` | [FrameCoordinator.java:2634](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameCoordinator.java#L2634>) |
| `facet.vulkan.fractionalPowGuard` | `System.getProperty` | [ModGlslTranslator.java:4414](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/shader/ModGlslTranslator.java#L4414>) |
| `facet.vulkan.frameSlots` | `Integer.getInteger` | [FrameSubmissionScheduler.java:43](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameSubmissionScheduler.java#L43>) |
| `facet.vulkan.hideExternalFdExtensions` | `DebugProps.bool` | [VulkanContext.java:112](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L112>) |
| `facet.vulkan.mirrorDump` | `System.getProperty` | [VulkanGlTexture.java:140](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L140>) |
| `facet.vulkan.paceToRefresh` | `System.getProperty` | [FacetFramePacing.java:48](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FacetFramePacing.java#L48>), [FacetFramePacing.java:63](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FacetFramePacing.java#L63>) |
| `facet.vulkan.packFaultInject` | `Integer.getInteger` | [ShaderPackRuntime.java:298](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/ShaderPackRuntime.java#L298>) |
| `facet.vulkan.packFinalPoison` | `System.getProperty` | [PackFinalPoison.java:83](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackFinalPoison.java#L83>) |
| `facet.vulkan.presentMarker` | `DebugProps.bool` | [VulkanSwapchain.java:464](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L464>) |
| `facet.vulkan.recordsDedicatedPool` | `DebugProps.bool` | [InstanceDataStore.java:376](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/InstanceDataStore.java#L376>) |
| `facet.vulkan.shadowCache` | `System.getProperty` | [ShadowMapReuseController.java:377](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/ShadowMapReuseController.java#L377>) |
| `facet.vulkan.shadowUpdateInterval` | `System.getProperty` | [ShadowMapReuseController.java:406](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/ShadowMapReuseController.java#L406>) |
| `facet.vulkan.swapchainImages` | `Integer.getInteger`, `System.getProperty` | [VulkanSwapchain.java:322](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L322>), [VulkanSwapchain.java:323](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L323>) |
| `facet.vulkan.terrainCensusLog` | `System.getProperty` | [FacetTerrainDriver.java:373](<../forge122/src/main/java/org/soutalab/facet/forge/terrain/FacetTerrainDriver.java#L373>) |
| `facet.vulkan.terrainToBoundTarget` | `System.getProperty` | [Lane2ImmediateRecorder.java:3504](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L3504>) |

## 文字列内マーカー

| マーカー | 位置 |
|---|---|
| `FACET_ACCEPTED` | [Lane2ImmediateRecorder.java:11525](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L11525>) |
| `FACET_ACCEPT_FLUSH` | [FramePassTimings.java:1173](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FramePassTimings.java#L1173>) |
| `FACET_ADOPT_PROBE` | [FramebufferMixin.java:237](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/FramebufferMixin.java#L237>) |
| `FACET_ALLOCATION_EXPERIMENT` | [VulkanContext.java:4122](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L4122>) |
| `FACET_ALLOCATION_FAULT` | [VulkanAllocationFault.java:46](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanAllocationFault.java#L46>), [VulkanAllocationFault.java:60](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanAllocationFault.java#L60>) |
| `FACET_ALL_BLOCKS` | [ValidationClient.java:4144](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L4144>) |
| `FACET_ANIM` | [Lane2ImmediateRecorder.java:5718](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L5718>) |
| `FACET_ANIMATION_BATCH_FAILURE` | [TextureAtlasMixin.java:188](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/features/textures/TextureAtlasMixin.java#L188>) |
| `FACET_ANIM_ANNOUNCE` | [Lane2ImmediateRecorder.java:5422](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L5422>) |
| `FACET_ANIM_TICK` | [TextureAtlasMixin.java:338](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/features/textures/TextureAtlasMixin.java#L338>) |
| `FACET_ANNOUNCE_EXTENT` | [VulkanTextureRegistry.java:1753](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L1753>) |
| `FACET_ARENA_FRAGMENTATION` | [VulkanArena.java:815](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanArena.java#L815>) |
| `FACET_ARENA_UPLOAD` | [VulkanArena.java:633](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanArena.java#L633>) |
| `FACET_ARENA_VERIFY` | [VulkanArena.java:848](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanArena.java#L848>), [VulkanArena.java:857](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanArena.java#L857>), [VulkanArena.java:868](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanArena.java#L868>) |
| `FACET_ARRIVALS` | [WorldVertexBufferUploaderMixin.java:350](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/WorldVertexBufferUploaderMixin.java#L350>) |
| `FACET_ASYNC_COMPUTE` | [VulkanContext.java:6148](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L6148>) |
| `FACET_ATLAS_POISON` | [AtlasWriteJournal.java:261](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/AtlasWriteJournal.java#L261>), [AtlasWriteJournal.java:268](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/AtlasWriteJournal.java#L268>) |
| `FACET_ATLAS_READBACK` | [AtlasEstablishmentReadback.java:84](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/AtlasEstablishmentReadback.java#L84>), [AtlasEstablishmentReadback.java:92](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/AtlasEstablishmentReadback.java#L92>) |
| `FACET_ATLAS_READBACK_CELL` | [AtlasEstablishmentReadback.java:185](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/AtlasEstablishmentReadback.java#L185>) |
| `FACET_ATLAS_READBACK_CELLS` | [AtlasEstablishmentReadback.java:163](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/AtlasEstablishmentReadback.java#L163>) |
| `FACET_ATLAS_READBACK_LEVEL` | [AtlasEstablishmentReadback.java:132](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/AtlasEstablishmentReadback.java#L132>) |
| `FACET_AXIS_CELL_ESCAPE_CENSUS` | [ForgeBlockFaceData.java:846](<../forge122/src/main/java/org/soutalab/facet/forge/terrain/ForgeBlockFaceData.java#L846>) |
| `FACET_BACKEND_CALLS` | [BackendCallCounters.java:290](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendCallCounters.java#L290>) |
| `FACET_BACKEND_DELETE` | [VulkanBackendAdapter.java:1527](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanBackendAdapter.java#L1527>) |
| `FACET_BAKE_CENSUS` | [ModelBakePolicy.java:127](<../forge122/src/main/java/org/soutalab/facet/impl/model/ModelBakePolicy.java#L127>) |
| `FACET_BATCH_ROUTE` | [Lane2ImmediateRecorder.java:22843](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L22843>) |
| `FACET_BATCH_SITE` | [Lane2ImmediateRecorder.java:10086](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L10086>) |
| `FACET_BELT_RESCUE_CENSUS` | [ForgeBlockFaceData.java:905](<../forge122/src/main/java/org/soutalab/facet/forge/terrain/ForgeBlockFaceData.java#L905>) |
| `FACET_BE_BAKE_CENSUS` | [StaticBlockEntityBake.java:214](<../facet-core/src/main/java/org/soutalab/facet/core/frame/StaticBlockEntityBake.java#L214>) |
| `FACET_BINDLESS_CAPABILITIES` | [VulkanContext.java:6019](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L6019>) |
| `FACET_BIND_ENTRY` | [Lane2ImmediateRecorder.java:8655](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L8655>) |
| `FACET_BIND_PENDING` | [Lane2ImmediateRecorder.java:8668](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L8668>) |
| `FACET_BLIT_DEPTH` | [DirectGlCaptureEntry.java:1570](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java#L1570>) |
| `FACET_BLIT_UNSERVED` | [DirectGlCaptureEntry.java:1522](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java#L1522>) |
| `FACET_BLOCKLAYER` | [RenderGlobalMixin.java:221](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/terrain/RenderGlobalMixin.java#L221>) |
| `FACET_BORROW_BYPASS` | [PresentSwapchain.java:449](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PresentSwapchain.java#L449>) |
| `FACET_BOUNDARY_SLOW` | [FrameCoordinator.java:2026](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameCoordinator.java#L2026>) |
| `FACET_BOUNDARY_SPLIT` | [FrameCoordinator.java:2090](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameCoordinator.java#L2090>) |
| `FACET_BOUND_TARGET_CENSUS` | [Lane2ImmediateRecorder.java:3540](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L3540>) |
| `FACET_BOX_PRE` | [Lane2ImmediateRecorder.java:14800](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L14800>) |
| `FACET_BOX_PROBE` | [TextureCopyService.java:947](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TextureCopyService.java#L947>) |
| `FACET_BUFFER_CENSUS` | [FrameStatsReport.java:151](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameStatsReport.java#L151>) |
| `FACET_BUFFER_RETIRED` | [VulkanContext.java:7095](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L7095>), [VulkanContext.java:7500](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L7500>) |
| `FACET_CAMERA_EVENT_PROBE` | [CameraEventProbe.java:26](<../validation/client/src/main/java/org/soutalab/facet/validation/CameraEventProbe.java#L26>) |
| `FACET_CANCEL_NOT_CANCELLABLE` | [GlStateManagerMixin.java:86](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/GlStateManagerMixin.java#L86>) |
| `FACET_CANCEL_STATE` | [GlStateManagerMixin.java:74](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/GlStateManagerMixin.java#L74>) |
| `FACET_CAPS_PROBE` | [FacetGllessHint.java:61](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java#L61>), [FacetGllessHint.java:76](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java#L76>) |
| `FACET_CAPTURE` | [Lane2ImmediateRecorder.java:20943](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L20943>) |
| `FACET_CAPTURED_UPLOAD` | [VulkanGlTexture.java:1709](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L1709>) |
| `FACET_CAPTURESPAN` | [CaptureSpanDump.java:434](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/backend/CaptureSpanDump.java#L434>) |
| `FACET_CAPTURESPAN_CAP` | [CaptureSpanDump.java:429](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/backend/CaptureSpanDump.java#L429>) |
| `FACET_CAPTURE_ENTITY_HOLD` | [ValidationClient.java:7833](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L7833>) |
| `FACET_CAPTURE_MISS` | [VulkanGlTexture.java:1730](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L1730>) |
| `FACET_CAPTURE_TRACE` | [ValidationClient.java:6546](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L6546>) |
| `FACET_CHAIN_CLEAR` | [Lane2ImmediateRecorder.java:4380](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L4380>) |
| `FACET_CHAIN_FRAME_DUMP` | [CopyReadSide.java:647](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/CopyReadSide.java#L647>), [CopyReadSide.java:677](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/CopyReadSide.java#L677>) |
| `FACET_CHAIN_INPUT_FLUSH` | [VulkanBackendAdapter.java:1103](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanBackendAdapter.java#L1103>) |
| `FACET_CHAIN_INPUT_FLUSH_FAILED` | [VulkanBackendAdapter.java:1079](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanBackendAdapter.java#L1079>) |
| `FACET_CHAIN_PAIR_CLEAR` | [Lane2ImmediateRecorder.java:16628](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L16628>) |
| `FACET_CHAIN_SKIP` | [ShaderGroupMixin.java:196](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/ShaderGroupMixin.java#L196>) |
| `FACET_CHANGE_DIM` | [EntityPlayerMPMixin.java:32](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/EntityPlayerMPMixin.java#L32>) |
| `FACET_CHURN` | [ValidationClient.java:13589](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L13589>) |
| `FACET_CLEANUP_RETIRED` | [VulkanContext.java:6928](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L6928>) |
| `FACET_CLEAR_LATCH` | [Lane2ImmediateRecorder.java:18851](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L18851>) |
| `FACET_CLIENT_CHUNKS` | [ValidationClient.java:5166](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L5166>) |
| `FACET_CLOUD_CELLS` | [ForgeCloudCellsMixin.java:184](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/ForgeCloudCellsMixin.java#L184>), [ForgeCloudCellsMixin.java:266](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/ForgeCloudCellsMixin.java#L266>) |
| `FACET_COMMAND_BUFFER_TARGETS` | [ValidationClient.java:3264](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L3264>) |
| `FACET_COMPACTED_BATCH` | [WorldVertexBufferUploaderMixin.java:429](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/WorldVertexBufferUploaderMixin.java#L429>) |
| `FACET_COMPOSITE_LAYOUT_REFUSED` | [WorldVertexBufferUploaderMixin.java:531](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/WorldVertexBufferUploaderMixin.java#L531>) |
| `FACET_COMPOSITE_REFUSED` | [NativeFramebufferCompositor.java:47](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/NativeFramebufferCompositor.java#L47>), [NativeFramebufferCompositor.java:97](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/NativeFramebufferCompositor.java#L97>), [WorldVertexBufferUploaderMixin.java:574](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/WorldVertexBufferUploaderMixin.java#L574>) |
| `FACET_COPY_CALLER` | [TextureCopyService.java:444](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TextureCopyService.java#L444>) |
| `FACET_COPY_IMAGE` | [CaptureUploadContext.java:338](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/CaptureUploadContext.java#L338>), [CaptureUploadContext.java:375](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/CaptureUploadContext.java#L375>) |
| `FACET_COPY_ORDER` | [TextureCopyService.java:585](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TextureCopyService.java#L585>) |
| `FACET_COPY_READ` | [TextureCopyService.java:1777](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TextureCopyService.java#L1777>) |
| `FACET_COPY_READ_FORMAT_REFUSED` | [TextureCopyService.java:1766](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TextureCopyService.java#L1766>) |
| `FACET_CRASH_BREADCRUMBS` | [CrashBreadcrumbs.java:247](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/CrashBreadcrumbs.java#L247>), [CrashBreadcrumbs.java:272](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/CrashBreadcrumbs.java#L272>), [FacetLogLimiter.java:82](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FacetLogLimiter.java#L82>) |
| `FACET_CRASH_CONTEXT` | [CrashBreadcrumbs.java:257](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/CrashBreadcrumbs.java#L257>) |
| `FACET_CRUMB` | [CrashBreadcrumbs.java:264](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/CrashBreadcrumbs.java#L264>), [FacetLogLimiter.java:82](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FacetLogLimiter.java#L82>) |
| `FACET_DEAD_TEXTURE_REFUSED` | [VulkanDescriptorWrites.java:50](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanDescriptorWrites.java#L50>) |
| `FACET_DEBUG_ANNOUNCE` | [Lane2ImmediateRecorder.java:20133](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L20133>), [Lane2ImmediateRecorder.java:20135](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L20135>), [Lane2ImmediateRecorder.java:20137](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L20137>) |
| `FACET_DEBUG_ATLAS_QUAD` | [Lane2ImmediateRecorder.java:20162](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L20162>), [Lane2ImmediateRecorder.java:20164](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L20164>) |
| `FACET_DEBUG_FULLSCREEN` | [PresentSwapchain.java:692](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PresentSwapchain.java#L692>) |
| `FACET_DEBUG_GROWTH` | [Lane2ImmediateRecorder.java:20112](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L20112>), [Lane2ImmediateRecorder.java:20115](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L20115>), [Lane2ImmediateRecorder.java:20117](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L20117>) |
| `FACET_DEBUG_MIRROR` | [Lane2ImmediateRecorder.java:20170](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L20170>), [Lane2ImmediateRecorder.java:20173](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L20173>), [Lane2ImmediateRecorder.java:20176](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L20176>), [Lane2ImmediateRecorder.java:20178](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L20178>) |
| `FACET_DEBUG_REPEAT` | [Lane2ImmediateRecorder.java:20090](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L20090>), [Lane2ImmediateRecorder.java:20093](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L20093>) |
| `FACET_DEBUG_RESIZE` | [Lane2ImmediateRecorder.java:3301](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L3301>) |
| `FACET_DELETE_SETTLED_SLOW` | [VulkanBackendAdapter.java:1487](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanBackendAdapter.java#L1487>) |
| `FACET_DEPTH_COPY` | [CopyReadSide.java:298](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/CopyReadSide.java#L298>) |
| `FACET_DEPTH_COPY_SKIPPED` | [FacetGllessHint.java:1702](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java#L1702>) |
| `FACET_DEPTH_END` | [TextureCopyService.java:680](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TextureCopyService.java#L680>) |
| `FACET_DEPTH_NOTE` | [Lane2ImmediateRecorder.java:6893](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L6893>) |
| `FACET_DEPTH_STAGE` | [TextureCopyService.java:914](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TextureCopyService.java#L914>) |
| `FACET_DESCRIPTOR_FAULT` | [VulkanDescriptorFault.java:56](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanDescriptorFault.java#L56>) |
| `FACET_DESCRIPTOR_VK_RESULT` | [VulkanImmediateTextureRecordsPipeline.java:889](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanImmediateTextureRecordsPipeline.java#L889>) |
| `FACET_DESC_LAYOUT_WRITE` | [VulkanDescriptorWrites.java:101](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanDescriptorWrites.java#L101>) |
| `FACET_DESC_POOL_DESTROYED_WHILE_RECORDING` | [VulkanContext.java:6857](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L6857>) |
| `FACET_DESC_WRITE` | [VulkanImmediateBlockRecordsPipeline.java:61](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanImmediateBlockRecordsPipeline.java#L61>), [VulkanImmediateItemRecordsPipeline.java:135](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanImmediateItemRecordsPipeline.java#L135>), [VulkanImmediateParticleRecordsPipeline.java:68](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanImmediateParticleRecordsPipeline.java#L68>), [VulkanImmediateTextureRecordsPipeline.java:69](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanImmediateTextureRecordsPipeline.java#L69>) |
| `FACET_DEVICE_CONTRACT` | [VulkanContext.java:5362](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L5362>) |
| `FACET_DEVICE_DESCRIPTOR_LIMITS` | [VulkanContext.java:5867](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L5867>) |
| `FACET_DEVICE_FEATURES` | [VulkanContext.java:6155](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L6155>) |
| `FACET_DEVICE_LOST` | [FrameCoordinator.java:3071](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameCoordinator.java#L3071>), [FrameCoordinator.java:3183](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameCoordinator.java#L3183>) |
| `FACET_DIM_ARRIVED` | [ValidationClient.java:4882](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L4882>) |
| `FACET_DIM_BACK_ARRIVED` | [ValidationClient.java:4899](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L4899>) |
| `FACET_DIM_CHANGE` | [ValidationClient.java:4979](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L4979>) |
| `FACET_DIM_GATE` | [ValidationClient.java:7713](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L7713>) |
| `FACET_DIM_GATE_WAIT` | [ValidationClient.java:7707](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L7707>) |
| `FACET_DIM_LEFT` | [ValidationClient.java:4990](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L4990>) |
| `FACET_DIM_PLACEMENT` | [ValidationClient.java:8926](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L8926>) |
| `FACET_DIM_PORTAL_ESCAPE` | [ValidationClient.java:5045](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L5045>) |
| `FACET_DIM_TRACE` | [ValidationClient.java:5001](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L5001>), [ValidationClient.java:8522](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L8522>) |
| `FACET_DIRECT_SUPPLY` | [Lane2ImmediateRecorder.java:5573](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L5573>) |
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
| `FACET_DRAW_BENCH` | [Lane2ImmediateRecorder.java:20199](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L20199>) |
| `FACET_DRAW_KEY_CENSUS` | [FrameStatsReport.java:179](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameStatsReport.java#L179>) |
| `FACET_DRAW_SITE` | [Lane2ImmediateRecorder.java:22771](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L22771>) |
| `FACET_DRAW_STATE` | [Lane2ImmediateRecorder.java:23206](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L23206>) |
| `FACET_DRIVER_INFO` | [VulkanContext.java:5518](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L5518>) |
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
| `FACET_ENTITY_REFUSED` | [Lane2ImmediateRecorder.java:11547](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L11547>) |
| `FACET_ENTITY_REFUSED_SITE` | [Lane2ImmediateRecorder.java:11555](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L11555>) |
| `FACET_EXTERNAL_DEPTH_IMAGE` | [VulkanTextureRegistry.java:878](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L878>) |
| `FACET_EXTERNAL_IMAGE` | [VulkanTextureRegistry.java:763](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L763>), [VulkanTextureRegistry.java:950](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L950>) |
| `FACET_EXT_ANSWER` | [FacetGllessHint.java:241](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java#L241>), [FacetGllessHint.java:1084](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java#L1084>) |
| `FACET_F3_EVENT` | [FacetF3Overlay.java:139](<../forge122/src/main/java/org/soutalab/facet/forge/ui/FacetF3Overlay.java#L139>) |
| `FACET_F3_SECTION` | [FacetF3Overlay.java:171](<../forge122/src/main/java/org/soutalab/facet/forge/ui/FacetF3Overlay.java#L171>) |
| `FACET_F3_SECTION_REBUILD` | [FacetF3Overlay.java:127](<../forge122/src/main/java/org/soutalab/facet/forge/ui/FacetF3Overlay.java#L127>) |
| `FACET_FBO_BIND` | [FramebufferMixin.java:157](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/FramebufferMixin.java#L157>) |
| `FACET_FBO_CENSUS` | [Lane2ImmediateRecorder.java:8136](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L8136>) |
| `FACET_FBO_DEPTH_PUBLISHED` | [Lane2ImmediateRecorder.java:8490](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L8490>) |
| `FACET_FBO_PUBLISH_REFUSED` | [Lane2ImmediateRecorder.java:8117](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L8117>), [Lane2ImmediateRecorder.java:8188](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L8188>), [Lane2ImmediateRecorder.java:8198](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L8198>), [Lane2ImmediateRecorder.java:8219](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L8219>), [Lane2ImmediateRecorder.java:8244](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L8244>), [Lane2ImmediateRecorder.java:8436](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L8436>), [Lane2ImmediateRecorder.java:8457](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L8457>), [Lane2ImmediateRecorder.java:8476](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L8476>), [Lane2ImmediateRecorder.java:8566](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L8566>), [Lane2ImmediateRecorder.java:8598](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L8598>) |
| `FACET_FBO_TARGET_ENSURED` | [Lane2ImmediateRecorder.java:8161](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L8161>) |
| `FACET_FBO_TEXTURE_PUBLISHED` | [Lane2ImmediateRecorder.java:8255](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L8255>), [Lane2ImmediateRecorder.java:8610](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L8610>) |
| `FACET_FENCE_TIMEOUT` | [FrameCoordinator.java:3062](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameCoordinator.java#L3062>), [FrameCoordinator.java:3098](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameCoordinator.java#L3098>), [FrameCoordinator.java:3175](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameCoordinator.java#L3175>), [FrameCoordinator.java:3207](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameCoordinator.java#L3207>) |
| `FACET_FIXTURE_FRAME` | [ValidationClient.java:7252](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L7252>), [ValidationClient.java:7266](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L7266>) |
| `FACET_FIXTURE_TICK` | [ValidationClient.java:4596](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L4596>) |
| `FACET_FLICKER` | [VulkanSwapchain.java:2594](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L2594>) |
| `FACET_FLICKER_ARMED` | [VulkanSwapchain.java:2554](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L2554>) |
| `FACET_FLUSH_REASONS` | [Lane2ImmediateRecorder.java:13214](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L13214>) |
| `FACET_FLUSH_SITES` | [Lane2ImmediateRecorder.java:17766](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L17766>) |
| `FACET_FLUSH_SOURCES` | [Lane2ImmediateRecorder.java:17778](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L17778>) |
| `FACET_FMT5_POS` | [Lane2ImmediateRecorder.java:10219](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L10219>) |
| `FACET_FMT5_SITE` | [Lane2ImmediateRecorder.java:10253](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L10253>) |
| `FACET_FMT5_VERTEX` | [Lane2ImmediateRecorder.java:10242](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L10242>) |
| `FACET_FN_CENSUS` | [DirectGlCaptureEntry.java:305](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java#L305>) |
| `FACET_FOG_CAPTURE` | [Lane2ImmediateRecorder.java:4967](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L4967>) |
| `FACET_FOG_FEED` | [ImmediateFogState.java:215](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ImmediateFogState.java#L215>) |
| `FACET_FOG_STATE` | [ImmediateFogState.java:355](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ImmediateFogState.java#L355>) |
| `FACET_FONTAPPEND` | [FontBatch.java:567](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FontBatch.java#L567>) |
| `FACET_FONT_FLUSH_REENTRY` | [FontBatch.java:910](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FontBatch.java#L910>) |
| `FACET_FONT_GLYPH` | [FacetFontGlyphCapture.java:1380](<../forge122/src/main/java/org/soutalab/facet/impl/font/FacetFontGlyphCapture.java#L1380>), [FacetFontGlyphCapture.java:1510](<../forge122/src/main/java/org/soutalab/facet/impl/font/FacetFontGlyphCapture.java#L1510>) |
| `FACET_FONT_GLYPH_CENSUS` | [Lane2ImmediateRecorder.java:9441](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L9441>), [Lane2ImmediateRecorder.java:9443](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L9443>) |
| `FACET_FONT_GLYPH_MATRIX` | [FacetFontGlyphCapture.java:1353](<../forge122/src/main/java/org/soutalab/facet/impl/font/FacetFontGlyphCapture.java#L1353>) |
| `FACET_FONT_GLYPH_REFUSED` | [FacetFontGlyphCapture.java:952](<../forge122/src/main/java/org/soutalab/facet/impl/font/FacetFontGlyphCapture.java#L952>), [FacetFontGlyphCapture.java:1492](<../forge122/src/main/java/org/soutalab/facet/impl/font/FacetFontGlyphCapture.java#L1492>) |
| `FACET_FONT_GLYPH_SUMMARY` | [FacetFontGlyphCapture.java:1592](<../forge122/src/main/java/org/soutalab/facet/impl/font/FacetFontGlyphCapture.java#L1592>) |
| `FACET_FONT_RETAINED_DROPPED` | [FontBatch.java:1043](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FontBatch.java#L1043>), [FontBatch.java:1083](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FontBatch.java#L1083>) |
| `FACET_FONT_RUN_CENSUS` | [Lane2ImmediateRecorder.java:9413](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L9413>) |
| `FACET_FONT_RUN_REFUSED` | [Lane2ImmediateRecorder.java:9329](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L9329>) |
| `FACET_FONT_STATE` | [FacetFontGlyphCapture.java:469](<../forge122/src/main/java/org/soutalab/facet/impl/font/FacetFontGlyphCapture.java#L469>), [FacetFontGlyphCapture.java:473](<../forge122/src/main/java/org/soutalab/facet/impl/font/FacetFontGlyphCapture.java#L473>) |
| `FACET_FONT_WITNESS_CENSUS` | [Lane2ImmediateRecorder.java:9425](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L9425>) |
| `FACET_FORMAT_SITE` | [WorldVertexBufferUploaderMixin.java:920](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/WorldVertexBufferUploaderMixin.java#L920>) |
| `FACET_FP16` | [PackSpirvCompiler.java:656](<../facet-vulkan/src/main/java/org/soutalab/facet/shader/compiler/PackSpirvCompiler.java#L656>) |
| `FACET_FRAMEBUFFER_HINT_FAILED` | [Lane2ImmediateRecorder.java:963](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L963>) |
| `FACET_FRAME_AT_WINDOW` | [Lane2ImmediateRecorder.java:14565](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L14565>) |
| `FACET_FRAME_BASE` | [Lane2ImmediateRecorder.java:9114](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L9114>) |
| `FACET_FRAME_BUDGET` | [FrameBudgetTimings.java:700](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameBudgetTimings.java#L700>) |
| `FACET_FRAME_BUDGET_SUMMARY` | [FrameBudgetTimings.java:755](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameBudgetTimings.java#L755>), [FrameBudgetTimings.java:759](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameBudgetTimings.java#L759>) |
| `FACET_FRAME_CENSUS` | [FacetFrameRelease.java:162](<../forge122/src/main/java/org/soutalab/facet/impl/FacetFrameRelease.java#L162>) |
| `FACET_FRAME_FORMAT_MOVED` | [VulkanContext.java:1382](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L1382>) |
| `FACET_FRAME_PASS_SPLIT` | [FramePassTimings.java:1169](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FramePassTimings.java#L1169>) |
| `FACET_FRAME_QUEUED` | [FrameCoordinator.java:1497](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameCoordinator.java#L1497>) |
| `FACET_FRAME_RELEASE` | [FacetFrameRelease.java:188](<../forge122/src/main/java/org/soutalab/facet/impl/FacetFrameRelease.java#L188>) |
| `FACET_FRAME_STATS` | [FrameStatsReport.java:215](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameStatsReport.java#L215>) |
| `FACET_FRAME_TAIL` | [GameLoopTiming.java:154](<../forge122/src/main/java/org/soutalab/facet/impl/profile/GameLoopTiming.java#L154>) |
| `FACET_FRAME_TARGET_DEFERRED` | [CopyReadSide.java:1150](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/CopyReadSide.java#L1150>) |
| `FACET_FRAME_TICK_CONSTANTS` | [FramePassTimings.java:599](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FramePassTimings.java#L599>) |
| `FACET_FRAME_TICK_PASSES` | [FramePassTimings.java:682](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FramePassTimings.java#L682>) |
| `FACET_FRAME_TICK_PERCENTILES` | [FramePassTimings.java:589](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FramePassTimings.java#L589>) |
| `FACET_FRAME_TICK_SPLIT` | [GameLoopTiming.java:190](<../forge122/src/main/java/org/soutalab/facet/impl/profile/GameLoopTiming.java#L190>) |
| `FACET_FRAME_TICK_TAIL` | [FramePassTimings.java:650](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FramePassTimings.java#L650>) |
| `FACET_FREE_MEMORY_SLOW` | [VulkanContext.java:4058](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L4058>) |
| `FACET_FUNNEL_FIRST_RAISE` | [FacetLightCache.java:342](<../forge122/src/main/java/org/soutalab/facet/impl/FacetLightCache.java#L342>) |
| `FACET_FUNNEL_FIRST_SOURCE_HIT` | [FacetLightCache.java:333](<../forge122/src/main/java/org/soutalab/facet/impl/FacetLightCache.java#L333>) |
| `FACET_FUNNEL_FIRST_SOURCE_QUERY` | [FacetLightCache.java:324](<../forge122/src/main/java/org/soutalab/facet/impl/FacetLightCache.java#L324>) |
| `FACET_FUNNEL_NO_RAISE_YET` | [FacetLightCache.java:351](<../forge122/src/main/java/org/soutalab/facet/impl/FacetLightCache.java#L351>) |
| `FACET_FUNNEL_SUMMARY` | [FacetLightCache.java:218](<../forge122/src/main/java/org/soutalab/facet/impl/FacetLightCache.java#L218>), [FacetLightCache.java:296](<../forge122/src/main/java/org/soutalab/facet/impl/FacetLightCache.java#L296>) |
| `FACET_GAME_CLEAR` | [Lane2ImmediateRecorder.java:18490](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L18490>) |
| `FACET_GAME_CLEAR_ROUTE` | [Lane2ImmediateRecorder.java:18619](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L18619>) |
| `FACET_GATHER_FIRST` | [MinecraftDynamicLightService.java:177](<../forge122/src/main/java/org/soutalab/facet/forge/light/MinecraftDynamicLightService.java#L177>) |
| `FACET_GET_TEX_IMAGE` | [TextureCopyService.java:1404](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TextureCopyService.java#L1404>) |
| `FACET_GLDRAW_WINDOW_CENSUS` | [GlDrawWindowCensus.java:153](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/GlDrawWindowCensus.java#L153>) |
| `FACET_GLESS_INVALIDATE` | [Lane2ImmediateRecorder.java:5777](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L5777>) |
| `FACET_GLPROBE_DRAW_UV` | [GlProbeDrawUvLog.java:69](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/backend/GlProbeDrawUvLog.java#L69>) |
| `FACET_GLPROBE_DRAW_UV_CAP` | [GlProbeDrawUvLog.java:64](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/backend/GlProbeDrawUvLog.java#L64>) |
| `FACET_GLPROBE_FFP_MATRIX` | [FfpMatrixDump.java:225](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/ffp/FfpMatrixDump.java#L225>) |
| `FACET_GLPROBE_FFP_MATRIX_CAP` | [FfpMatrixDump.java:197](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/ffp/FfpMatrixDump.java#L197>) |
| `FACET_GLPROBE_LIST_COMPILE` | [GlProbeDiscriminatorLog.java:90](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/backend/GlProbeDiscriminatorLog.java#L90>) |
| `FACET_GLPROBE_LIST_COMPILE_CAP` | [GlProbeDiscriminatorLog.java:85](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/backend/GlProbeDiscriminatorLog.java#L85>) |
| `FACET_GLPROBE_LIST_PLAYBACK` | [GlProbeDiscriminatorLog.java:119](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/backend/GlProbeDiscriminatorLog.java#L119>) |
| `FACET_GLPROBE_LIST_PLAYBACK_CAP` | [GlProbeDiscriminatorLog.java:107](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/backend/GlProbeDiscriminatorLog.java#L107>) |
| `FACET_GLSTUB` | [DirectGlCaptureEntry.java:404](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java#L404>), [DirectGlCaptureEntry.java:407](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java#L407>), [FacetGllessCapsFieldsTransformer.java:231](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessCapsFieldsTransformer.java#L231>), [FacetGllessHint.java:3742](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java#L3742>), [FacetGllessHint.java:3746](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java#L3746>), [FacetGllessNativeTransformer.java:152](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessNativeTransformer.java#L152>), [FacetGllessSdlSwapTransformer.java:49](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessSdlSwapTransformer.java#L49>), [FacetGllessSplashTransformer.java:81](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessSplashTransformer.java#L81>), [FacetGllessSplashTransformer.java:115](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessSplashTransformer.java#L115>), [FacetGllessWindowGlTransformer.java:125](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessWindowGlTransformer.java#L125>), [FacetGllessWindowTransformer.java:81](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessWindowTransformer.java#L81>), [FacetLoadingPlugin.java:79](<../forge122/src/main/java/org/soutalab/facet/core/FacetLoadingPlugin.java#L79>), [FacetLoadingPlugin.java:116](<../forge122/src/main/java/org/soutalab/facet/core/FacetLoadingPlugin.java#L116>), [FacetMixinPlugin.java:53](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/FacetMixinPlugin.java#L53>), [FacetMixinPlugin.java:55](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/FacetMixinPlugin.java#L55>), [MinecraftMixin.java:447](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/MinecraftMixin.java#L447>), [MinecraftMixin.java:453](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/MinecraftMixin.java#L453>) |
| `FACET_GLUPERSPECTIVE` | [Lane2ImmediateRecorder.java:6090](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L6090>) |
| `FACET_GLUPERSPECTIVE_SKIP` | [Lane2ImmediateRecorder.java:6119](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L6119>) |
| `FACET_GLYPH` | [FacetFontGlyphCapture.java:681](<../forge122/src/main/java/org/soutalab/facet/impl/font/FacetFontGlyphCapture.java#L681>), [FacetFontGlyphCapture.java:769](<../forge122/src/main/java/org/soutalab/facet/impl/font/FacetFontGlyphCapture.java#L769>) |
| `FACET_GLYPHEND` | [FacetFontGlyphCapture.java:1173](<../forge122/src/main/java/org/soutalab/facet/impl/font/FacetFontGlyphCapture.java#L1173>) |
| `FACET_GL_CALLERS` | [FacetGllessHint.java:1633](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java#L1633>) |
| `FACET_GL_CONTEXT_TERMS` | [FacetGllessContextTermsTransformer.java:88](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessContextTermsTransformer.java#L88>), [FacetGllessHint.java:3705](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java#L3705>), [FacetGllessHint.java:3712](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java#L3712>), [FacetGllessHint.java:3718](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java#L3718>) |
| `FACET_GL_DISPATCH_FAILURE` | [DirectGlCaptureEntry.java:604](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java#L604>) |
| `FACET_GL_SURFACE` | [FacetGllessNativeTransformer.java:840](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessNativeTransformer.java#L840>) |
| `FACET_GL_SURFACE_DRAWING` | [FacetGllessNativeTransformer.java:870](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessNativeTransformer.java#L870>) |
| `FACET_GL_SURFACE_NOOP` | [FacetGllessNativeTransformer.java:909](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessNativeTransformer.java#L909>) |
| `FACET_GPU_VERTEX` | [FrameCoordinator.java:3600](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameCoordinator.java#L3600>) |
| `FACET_GREGTECH_STAGE` | [ValidationClient.java:15424](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L15424>) |
| `FACET_GROUPS` | [Lane2ImmediateRecorder.java:5666](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L5666>) |
| `FACET_GROUP_BOUNDS` | [BackendDiagnostics.java:1764](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendDiagnostics.java#L1764>) |
| `FACET_GROUP_CLOSE` | [Lane2ImmediateRecorder.java:17454](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L17454>) |
| `FACET_GROUP_COMPOSITION` | [FrameStatsReport.java:174](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameStatsReport.java#L174>), [Lane2ImmediateRecorder.java:22836](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L22836>) |
| `FACET_GROUP_DECAY` | [GroupDecayCensus.java:84](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/GroupDecayCensus.java#L84>) |
| `FACET_GROUP_DETAIL` | [BackendDiagnostics.java:1259](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendDiagnostics.java#L1259>) |
| `FACET_GROUP_SCISSOR` | [Lane2ImmediateRecorder.java:23141](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L23141>) |
| `FACET_GROUP_VIEWPORT` | [Lane2ImmediateRecorder.java:23166](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L23166>) |
| `FACET_GUEST_MIP_LEVEL_REFUSED` | [VulkanGlTexture.java:2324](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L2324>) |
| `FACET_GUI_CLICK_FAILED` | [ValidationClient.java:10491](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L10491>) |
| `FACET_GUI_DRAW_CENSUS` | [GuiDrawCensus.java:195](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/GuiDrawCensus.java#L195>), [GuiDrawCensus.java:394](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/GuiDrawCensus.java#L394>), [GuiDrawCensus.java:413](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/GuiDrawCensus.java#L413>) |
| `FACET_GUI_DRAW_CENSUS_FRAME` | [GuiDrawCensus.java:506](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/GuiDrawCensus.java#L506>) |
| `FACET_GUI_DRAW_CENSUS_PART` | [GuiDrawCensus.java:278](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/GuiDrawCensus.java#L278>), [GuiDrawCensus.java:309](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/GuiDrawCensus.java#L309>) |
| `FACET_GUI_DRAW_CENSUS_STRIP` | [GuiDrawCensus.java:336](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/GuiDrawCensus.java#L336>) |
| `FACET_GVC_A4_PROBE` | [GvcA4Probe.java:38](<../validation/client/src/main/java/org/soutalab/facet/validation/GvcA4Probe.java#L38>), [GvcA4Probe.java:41](<../validation/client/src/main/java/org/soutalab/facet/validation/GvcA4Probe.java#L41>) |
| `FACET_HALFRES_PLAN` | [FacetPackCompiler.java:2909](<../facet-vulkan/src/main/java/org/soutalab/facet/shader/compiler/FacetPackCompiler.java#L2909>) |
| `FACET_HAND_TRACE_DRAW` | [PackFrameExecutor.java:4767](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackFrameExecutor.java#L4767>), [PackFrameExecutor.java:4789](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackFrameExecutor.java#L4789>) |
| `FACET_HAND_UV` | [ModelReplay.java:539](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ModelReplay.java#L539>) |
| `FACET_HINT_DISPLAY_LISTS` | [FacetGllessHint.java:1628](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java#L1628>) |
| `FACET_HINT_MATRIXMODE` | [FacetGllessHint.java:2355](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java#L2355>) |
| `FACET_HIZ_REDUCTION_GPU` | [HiZReductionTiming.java:87](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/HiZReductionTiming.java#L87>) |
| `FACET_HUD_CACHE` | [HudCacheRuntime.java:438](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/hud/HudCacheRuntime.java#L438>) |
| `FACET_HUD_CENSUS` | [HudCensus.java:237](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/HudCensus.java#L237>), [HudCensus.java:240](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/HudCensus.java#L240>) |
| `FACET_HUD_GROUP` | [Lane2ImmediateRecorder.java:7524](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L7524>) |
| `FACET_HUD_P0` | [Lane2ImmediateRecorder.java:7736](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L7736>) |
| `FACET_HUD_P0_SUMMARY` | [Lane2ImmediateRecorder.java:7760](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L7760>) |
| `FACET_HURT_SPAWNED` | [ValidationClient.java:4079](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L4079>) |
| `FACET_ICONIFY` | [ValidationClient.java:5156](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L5156>) |
| `FACET_IDLE_CAP` | [FacetFramePacing.java:134](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FacetFramePacing.java#L134>) |
| `FACET_IMAGE_RELEASED` | [VulkanGlTexture.java:3513](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L3513>) |
| `FACET_IMGUNIT_ANSWER` | [DirectGlCaptureEntry.java:1494](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java#L1494>), [FacetGllessHint.java:1091](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java#L1091>) |
| `FACET_IMMEDIATE_DESCRIPTORS` | [VulkanImmediateItemRecordsPipeline.java:736](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanImmediateItemRecordsPipeline.java#L736>), [VulkanImmediateTextureRecordsPipeline.java:1212](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanImmediateTextureRecordsPipeline.java#L1212>) |
| `FACET_IMMEDIATE_ENQ` | [Lane2ImmediateRecorder.java:17341](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L17341>) |
| `FACET_IMMEDIATE_FOG` | [ImmediateFogState.java:342](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ImmediateFogState.java#L342>) |
| `FACET_INCOMPLETE_TEXTURE_BLACK` | [Lane2ImmediateRecorder.java:10489](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L10489>) |
| `FACET_INDIRECT_GATE` | [IndirectGateDump.java:150](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/backend/IndirectGateDump.java#L150>) |
| `FACET_INDIRECT_GATE_CAP` | [IndirectGateDump.java:145](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/backend/IndirectGateDump.java#L145>) |
| `FACET_INDIRECT_READBACK` | [Lane1TerrainFrontend.java:1320](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/Lane1TerrainFrontend.java#L1320>) |
| `FACET_INDIRECT_READBACK_SUMMARY` | [Lane1TerrainFrontend.java:1282](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/Lane1TerrainFrontend.java#L1282>) |
| `FACET_INSTANCE_EXTENSIONS` | [VulkanContext.java:4494](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L4494>) |
| `FACET_INVALIDATE_ORIGIN` | [Lane2ImmediateRecorder.java:5490](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L5490>) |
| `FACET_ITEM_BIND` | [VulkanImmediateItemRecordsPipeline.java:115](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanImmediateItemRecordsPipeline.java#L115>) |
| `FACET_ITEM_DESC` | [VulkanImmediateItemRecordsPipeline.java:82](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanImmediateItemRecordsPipeline.java#L82>) |
| `FACET_ITEM_GROUP` | [Lane2ImmediateRecorder.java:22192](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L22192>) |
| `FACET_ITEM_MESH` | [RenderItemMixin.java:238](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/RenderItemMixin.java#L238>) |
| `FACET_ITEM_MESH_EMPTY` | [RenderItemMixin.java:336](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/RenderItemMixin.java#L336>) |
| `FACET_K6` | [WorldVertexBufferUploaderMixin.java:467](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/WorldVertexBufferUploaderMixin.java#L467>) |
| `FACET_LANE1_ATLAS_SAMPLER` | [Lane1TerrainFrontend.java:3913](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/Lane1TerrainFrontend.java#L3913>) |
| `FACET_LANE1_SETUP_STATS` | [FacetTerrainDriver.java:1010](<../forge122/src/main/java/org/soutalab/facet/forge/terrain/FacetTerrainDriver.java#L1010>) |
| `FACET_LANE1_SINK` | [Lane1SinkTrace.java:290](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/Lane1SinkTrace.java#L290>) |
| `FACET_LANE4_CENSUS` | [Lane4LodFrontend.java:663](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane4/Lane4LodFrontend.java#L663>) |
| `FACET_LANE4_DEBUG_KNOBS` | [Lane4LodFrontend.java:228](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane4/Lane4LodFrontend.java#L228>) |
| `FACET_LANE4_MASK_CENSUS` | [FacetLodDriver.java:512](<../forge122/src/main/java/org/soutalab/facet/forge/lod/FacetLodDriver.java#L512>) |
| `FACET_LARGE_MIRROR_REMOVED` | [VulkanTextureRegistry.java:3103](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L3103>) |
| `FACET_LARGE_WINDOWS` | [BackendDiagnostics.java:1293](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendDiagnostics.java#L1293>) |
| `FACET_LAYOUT_TRACE` | [VulkanGlTexture.java:5202](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L5202>), [VulkanGlTexture.java:5205](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L5205>), [VulkanGlTexture.java:5207](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L5207>) |
| `FACET_LIFECYCLE` | [VulkanTextureRegistry.java:1377](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L1377>), [VulkanTextureRegistry.java:2613](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L2613>) |
| `FACET_LIGHTCOORD` | [Lane2ImmediateRecorder.java:10222](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L10222>) |
| `FACET_LIGHTLEVEL` | [LightLevelDump.java:261](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/backend/LightLevelDump.java#L261>) |
| `FACET_LIGHTLEVEL_CAP` | [LightLevelDump.java:133](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/backend/LightLevelDump.java#L133>), [LightLevelDump.java:256](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/backend/LightLevelDump.java#L256>) |
| `FACET_LIGHTLEVEL_SHAPE` | [LightLevelDump.java:138](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/backend/LightLevelDump.java#L138>) |
| `FACET_LIGHTMAP` | [Lane2ImmediateRecorder.java:15115](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L15115>) |
| `FACET_LIGHTMAP_EXTENT` | [Lane2ImmediateRecorder.java:15105](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L15105>) |
| `FACET_LIGHTMAP_FAILURE` | [Lane2ImmediateRecorder.java:15194](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L15194>) |
| `FACET_LIGHTMAP_FALLBACK` | [Lane2ImmediateRecorder.java:15226](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L15226>) |
| `FACET_LIGHTMAP_STAGE` | [Lane2ImmediateRecorder.java:15260](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L15260>) |
| `FACET_LINE_NARROWED` | [Lane2ImmediateRecorder.java:10163](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L10163>) |
| `FACET_LINE_STREAM` | [LineStreamDump.java:61](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/LineStreamDump.java#L61>) |
| `FACET_LIT_FOG_SKIPPED` | [Lane2ImmediateRecorder.java:5100](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L5100>) |
| `FACET_LOADING_PROGRESS_CAPTURE` | [LoadingScreenRendererMixin.java:61](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/LoadingScreenRendererMixin.java#L61>), [ValidationClient.java:9602](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L9602>) |
| `FACET_LOADING_SCREEN` | [NativeLoadingScreen.java:237](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/NativeLoadingScreen.java#L237>), [FacetLoadingProgress.java:117](<../forge122/src/main/java/org/soutalab/facet/core/FacetLoadingProgress.java#L117>), [FacetLoadingProgress.java:155](<../forge122/src/main/java/org/soutalab/facet/core/FacetLoadingProgress.java#L155>), [FacetLoadingProgress.java:165](<../forge122/src/main/java/org/soutalab/facet/core/FacetLoadingProgress.java#L165>), [FacetLoadingProgress.java:187](<../forge122/src/main/java/org/soutalab/facet/core/FacetLoadingProgress.java#L187>), [ClsScreen.java:499](<../forge122/src/main/java/org/soutalab/facet/forge/splash/cls/ClsScreen.java#L499>), [ClsSplash.java:64](<../forge122/src/main/java/org/soutalab/facet/forge/splash/cls/ClsSplash.java#L64>), [ClsSplash.java:107](<../forge122/src/main/java/org/soutalab/facet/forge/splash/cls/ClsSplash.java#L107>) |
| `FACET_LOG_LIMIT` | [FacetLogLimiter.java:201](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FacetLogLimiter.java#L201>) |
| `FACET_LOOP_SPAN` | [FrameBudgetTimings.java:507](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameBudgetTimings.java#L507>) |
| `FACET_LOOP_SPAN_SUMMARY` | [FrameBudgetTimings.java:746](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameBudgetTimings.java#L746>) |
| `FACET_LOS_WALL` | [ValidationClient.java:3998](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L3998>), [ValidationClient.java:4018](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L4018>) |
| `FACET_LT_CACHE` | [LittleTilesTerrainAdapter.java:234](<../forge122/src/main/java/org/soutalab/facet/impl/compat/littletiles/LittleTilesTerrainAdapter.java#L234>), [LittleTilesTerrainAdapter.java:289](<../forge122/src/main/java/org/soutalab/facet/impl/compat/littletiles/LittleTilesTerrainAdapter.java#L289>) |
| `FACET_LT_DISABLED` | [LittleTilesTerrainAdapter.java:138](<../forge122/src/main/java/org/soutalab/facet/impl/compat/littletiles/LittleTilesTerrainAdapter.java#L138>), [LittleTilesTerrainAdapter.java:410](<../forge122/src/main/java/org/soutalab/facet/impl/compat/littletiles/LittleTilesTerrainAdapter.java#L410>) |
| `FACET_LT_QUAD` | [LittleTilesTerrainAdapter.java:429](<../forge122/src/main/java/org/soutalab/facet/impl/compat/littletiles/LittleTilesTerrainAdapter.java#L429>) |
| `FACET_LT_TRIGGER` | [LittleTilesTerrainAdapter.java:169](<../forge122/src/main/java/org/soutalab/facet/impl/compat/littletiles/LittleTilesTerrainAdapter.java#L169>) |
| `FACET_LUX_FEED` | [LuxColoredLightFeed.java:147](<../forge122/src/main/java/org/soutalab/facet/forge/light/LuxColoredLightFeed.java#L147>), [LuxColoredLightFeed.java:151](<../forge122/src/main/java/org/soutalab/facet/forge/light/LuxColoredLightFeed.java#L151>), [LuxColoredLightFeed.java:259](<../forge122/src/main/java/org/soutalab/facet/forge/light/LuxColoredLightFeed.java#L259>) |
| `FACET_MACHINE_GUI` | [ValidationClient.java:10324](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L10324>), [ValidationClient.java:10334](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L10334>), [ValidationClient.java:10340](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L10340>) |
| `FACET_MAP_RANGE_REFUSED` | [BufferStorageRecord.java:182](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BufferStorageRecord.java#L182>) |
| `FACET_MARK_CALLER` | [RenderGlobalMixin.java:307](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/terrain/RenderGlobalMixin.java#L307>) |
| `FACET_MARK_TRACE` | [RenderGlobalMixin.java:325](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/terrain/RenderGlobalMixin.java#L325>) |
| `FACET_MATRIX_DUMP` | [Lane2ImmediateRecorder.java:17325](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L17325>) |
| `FACET_MATRIX_NATIVE` | [FacetGllessHint.java:1345](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java#L1345>) |
| `FACET_MATRIX_TRACE` | [Lane2ImmediateRecorder.java:6210](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L6210>) |
| `FACET_MEMORY_BUDGET` | [MemoryBudgetReport.java:113](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/MemoryBudgetReport.java#L113>), [MemoryBudgetReport.java:119](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/MemoryBudgetReport.java#L119>), [MemoryBudgetReport.java:123](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/MemoryBudgetReport.java#L123>) |
| `FACET_MEMORY_PROFILE` | [VulkanContext.java:6137](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L6137>) |
| `FACET_MENU_GROUP` | [Lane2ImmediateRecorder.java:22200](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L22200>) |
| `FACET_MENU_REGION_GATE` | [ValidationClient.java:13027](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L13027>) |
| `FACET_MERGE_CENSUS` | [Lane2ImmediateRecorder.java:22856](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L22856>) |
| `FACET_MIRROR` | [VulkanGlTexture.java:1905](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L1905>) |
| `FACET_MIRROR_COVERAGE` | [VulkanGlTexture.java:2241](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L2241>) |
| `FACET_MIRROR_COVERAGE_PROGRESS` | [VulkanGlTexture.java:2589](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L2589>) |
| `FACET_MIRROR_DEFERRED` | [VulkanTextureRegistry.java:204](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L204>) |
| `FACET_MIRROR_DRAW` | [Lane2ImmediateRecorder.java:22210](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L22210>) |
| `FACET_MIRROR_DUMP` | [VulkanGlTexture.java:4092](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L4092>) |
| `FACET_MIRROR_LEVEL` | [VulkanGlTexture.java:4106](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L4106>) |
| `FACET_MIRROR_MATERIALIZED` | [VulkanTextureRegistry.java:1226](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L1226>) |
| `FACET_MIRROR_PATCH` | [VulkanTextureRegistry.java:2135](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L2135>) |
| `FACET_MIRROR_PATCH_BEYOND_MIRROR` | [VulkanGlTexture.java:2533](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L2533>) |
| `FACET_MIRROR_PATCH_REFUSED` | [VulkanGlTexture.java:2672](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L2672>) |
| `FACET_MIRROR_RECREATE` | [VulkanGlTexture.java:3640](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L3640>) |
| `FACET_MIRROR_SOURCE` | [VulkanTextureRegistry.java:2378](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L2378>) |
| `FACET_MIRROR_SOURCE_CAP` | [VulkanTextureRegistry.java:2366](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L2366>) |
| `FACET_MIRROR_UPLOAD` | [VulkanGlTexture.java:1804](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L1804>) |
| `FACET_MODELVIEW_EXACT` | [BackendDiagnostics.java:1552](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendDiagnostics.java#L1552>) |
| `FACET_MODEL_BOUNDS` | [ModelReplay.java:609](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ModelReplay.java#L609>) |
| `FACET_MODEL_BUILD` | [ModelGeometryCache.java:434](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ModelGeometryCache.java#L434>) |
| `FACET_MODEL_ENQ` | [ModelReplay.java:596](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ModelReplay.java#L596>) |
| `FACET_MODEL_ENTRY` | [ModelReplay.java:100](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ModelReplay.java#L100>) |
| `FACET_MODEL_FOG_TEST` | [ValidationClient.java:7231](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L7231>) |
| `FACET_MODEL_GROUPS` | [FacetModelBatchGroups.java:94](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FacetModelBatchGroups.java#L94>) |
| `FACET_MODEL_INSTANCES` | [ModelReplay.java:748](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ModelReplay.java#L748>), [ModelReplay.java:785](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ModelReplay.java#L785>) |
| `FACET_MODEL_LAYER` | [ModelReplay.java:298](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ModelReplay.java#L298>) |
| `FACET_MODEL_LIFECYCLE` | [ModelListLifecycleProbe.java:294](<../validation/client/src/main/java/org/soutalab/facet/validation/ModelListLifecycleProbe.java#L294>) |
| `FACET_MODEL_LIFECYCLE_SEQUENCE` | [ModelListLifecycleProbe.java:123](<../validation/client/src/main/java/org/soutalab/facet/validation/ModelListLifecycleProbe.java#L123>) |
| `FACET_MODEL_LIGHT` | [ModelReplay.java:821](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ModelReplay.java#L821>) |
| `FACET_MODEL_LIST_CLOSE` | [VulkanModelQuadCapture.java:370](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanModelQuadCapture.java#L370>) |
| `FACET_MODEL_LIST_OPEN` | [VulkanModelQuadCapture.java:348](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanModelQuadCapture.java#L348>) |
| `FACET_MODEL_MATRIX` | [ModelReplay.java:320](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ModelReplay.java#L320>) |
| `FACET_MODEL_MESH` | [VulkanDynamicMesh.java:1399](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanDynamicMesh.java#L1399>) |
| `FACET_MODEL_MESH_DISPLACED` | [VulkanDynamicMesh.java:1359](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanDynamicMesh.java#L1359>) |
| `FACET_MODEL_MISSING` | [ModelGeometryCache.java:355](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ModelGeometryCache.java#L355>), [ModelReplay.java:187](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ModelReplay.java#L187>) |
| `FACET_MODEL_OFFTARGET` | [ModelReplay.java:124](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ModelReplay.java#L124>) |
| `FACET_MODEL_OFFTARGET_BATCHES` | [ModelReplay.java:131](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ModelReplay.java#L131>) |
| `FACET_MODEL_OFFTARGET_FLUSH` | [ModelReplay.java:692](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ModelReplay.java#L692>) |
| `FACET_MODEL_PHASE` | [PatchGroups.java:233](<../facet-vulkan/src/main/java/org/soutalab/facet/patch/PatchGroups.java#L233>), [ModelPhaseTrace.java:175](<../forge122/src/main/java/org/soutalab/facet/impl/model/ModelPhaseTrace.java#L175>), [ModelPhaseTrace.java:177](<../forge122/src/main/java/org/soutalab/facet/impl/model/ModelPhaseTrace.java#L177>), [ModelPhaseTrace.java:179](<../forge122/src/main/java/org/soutalab/facet/impl/model/ModelPhaseTrace.java#L179>), [ModelPhaseTrace.java:181](<../forge122/src/main/java/org/soutalab/facet/impl/model/ModelPhaseTrace.java#L181>), [ModelPhaseTrace.java:183](<../forge122/src/main/java/org/soutalab/facet/impl/model/ModelPhaseTrace.java#L183>), [ModelPhaseTrace.java:185](<../forge122/src/main/java/org/soutalab/facet/impl/model/ModelPhaseTrace.java#L185>), [ModelPhaseTrace.java:187](<../forge122/src/main/java/org/soutalab/facet/impl/model/ModelPhaseTrace.java#L187>), [ModelPhaseTrace.java:191](<../forge122/src/main/java/org/soutalab/facet/impl/model/ModelPhaseTrace.java#L191>), [ModelPhaseTrace.java:193](<../forge122/src/main/java/org/soutalab/facet/impl/model/ModelPhaseTrace.java#L193>), [ModelPhaseTrace.java:195](<../forge122/src/main/java/org/soutalab/facet/impl/model/ModelPhaseTrace.java#L195>) |
| `FACET_MODEL_QUAD` | [VulkanModelQuadCapture.java:303](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanModelQuadCapture.java#L303>) |
| `FACET_MODEL_QUAD_REFUSALS` | [VulkanModelQuadCapture.java:485](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanModelQuadCapture.java#L485>) |
| `FACET_MODEL_QUAD_REFUSED` | [VulkanModelQuadCapture.java:478](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanModelQuadCapture.java#L478>) |
| `FACET_MODEL_QUAD_SOURCE` | [VulkanModelQuadCapture.java:498](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanModelQuadCapture.java#L498>) |
| `FACET_MODEL_RECORDED_REPLAY` | [ModelReplay.java:175](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ModelReplay.java#L175>) |
| `FACET_MODEL_RECORDS` | [VulkanModelInstances.java:404](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanModelInstances.java#L404>) |
| `FACET_MODEL_RECORDS_GROW` | [VulkanModelInstances.java:364](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanModelInstances.java#L364>) |
| `FACET_MODEL_RECORDS_GROW_FAILED` | [VulkanModelInstances.java:376](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanModelInstances.java#L376>) |
| `FACET_MODEL_STATE` | [ModelReplay.java:310](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ModelReplay.java#L310>) |
| `FACET_MOD_SHADERC_TIMEOUT` | [ModShaderCompiler.java:161](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/shader/ModShaderCompiler.java#L161>) |
| `FACET_MOUSEOVER` | [ValidationClient.java:15113](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L15113>) |
| `FACET_MULT_MATRIX` | [DirectGlCaptureEntry.java:2663](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java#L2663>) |
| `FACET_NATIVE_DEVICE` | [VulkanContext.java:4758](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L4758>) |
| `FACET_NATIVE_DRAW_NO_BACKEND` | [FacetNativeDraw.java:87](<../forge122/src/main/java/org/soutalab/facet/core/FacetNativeDraw.java#L87>) |
| `FACET_NATIVE_DRAW_REFUSED` | [FacetNativeDraw.java:130](<../forge122/src/main/java/org/soutalab/facet/core/FacetNativeDraw.java#L130>) |
| `FACET_NATIVE_PASS` | [NativePassRegistry.java:302](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/NativePassRegistry.java#L302>) |
| `FACET_NULLFORMAT` | [WorldVertexBufferUploaderMixin.java:368](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/WorldVertexBufferUploaderMixin.java#L368>), [WorldVertexBufferUploaderMixin.java:381](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/WorldVertexBufferUploaderMixin.java#L381>) |
| `FACET_NULL_RENDERER` | [NullRenderer.java:66](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/NullRenderer.java#L66>), [NullRenderer.java:75](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/NullRenderer.java#L75>) |
| `FACET_OCCLUDES_CENSUS` | [ForgeBlockFaceData.java:653](<../forge122/src/main/java/org/soutalab/facet/forge/terrain/ForgeBlockFaceData.java#L653>) |
| `FACET_OCCLUSION_CENSUS` | [OcclusionCullManager.java:180](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/OcclusionCullManager.java#L180>) |
| `FACET_OOD` | [Lane2ImmediateRecorder.java:8876](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L8876>) |
| `FACET_OPAQUE_COPY_PROBE` | [RawFboIdentityProbe.java:347](<../validation/client/src/main/java/org/soutalab/facet/validation/RawFboIdentityProbe.java#L347>) |
| `FACET_OPENGLYPH` | [FacetFontGlyphCapture.java:454](<../forge122/src/main/java/org/soutalab/facet/impl/font/FacetFontGlyphCapture.java#L454>) |
| `FACET_ORTHO` | [Lane2ImmediateRecorder.java:5912](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L5912>) |
| `FACET_OTHER_SPLIT` | [FrameBudgetTimings.java:652](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameBudgetTimings.java#L652>), [FrameBudgetTimings.java:667](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameBudgetTimings.java#L667>) |
| `FACET_OWNED_BUFFER` | [ClientArrayBufferOwnershipMixin.java:68](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/ClientArrayBufferOwnershipMixin.java#L68>), [ClientArrayBufferOwnershipMixin.java:80](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/ClientArrayBufferOwnershipMixin.java#L80>), [ClientArrayBufferOwnershipMixin.java:89](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/ClientArrayBufferOwnershipMixin.java#L89>) |
| `FACET_PACK_ATTACH_READBACK` | [PackAttachmentReadbackProbe.java:223](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackAttachmentReadbackProbe.java#L223>), [PackAttachmentReadbackProbe.java:603](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackAttachmentReadbackProbe.java#L603>), [PackAttachmentReadbackProbe.java:607](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackAttachmentReadbackProbe.java#L607>), [PackAttachmentReadbackProbe.java:620](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackAttachmentReadbackProbe.java#L620>) |
| `FACET_PACK_ATTACH_READBACK_PAIR` | [PackAttachmentReadbackProbe.java:694](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackAttachmentReadbackProbe.java#L694>) |
| `FACET_PACK_FRAME` | [PackFrameCorrespondence.java:104](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackFrameCorrespondence.java#L104>) |
| `FACET_PACK_PIPELINE_ENTRY` | [PackPipelineFactory.java:675](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackPipelineFactory.java#L675>), [PackPipelineFactory.java:724](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackPipelineFactory.java#L724>) |
| `FACET_PACK_PIPELINE_RETURN` | [PackPipelineFactory.java:651](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackPipelineFactory.java#L651>), [PackPipelineFactory.java:734](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackPipelineFactory.java#L734>) |
| `FACET_PACK_PLAN_OPTIMIZER` | [FacetPackCompiler.java:691](<../facet-vulkan/src/main/java/org/soutalab/facet/shader/compiler/FacetPackCompiler.java#L691>) |
| `FACET_PACK_REPACK_CACHE_MODE` | [PackRepackCache.java:104](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackRepackCache.java#L104>) |
| `FACET_PACK_REPACK_DESC_UPDATE` | [PackGpuVertexRepack.java:859](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackGpuVertexRepack.java#L859>) |
| `FACET_PACK_REPACK_GROWTH` | [PackGpuVertexRepack.java:846](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackGpuVertexRepack.java#L846>) |
| `FACET_PACK_REPACK_GROWTH_ARMED` | [PackGpuVertexRepack.java:838](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackGpuVertexRepack.java#L838>) |
| `FACET_PACK_STATE` | [ShaderPackRuntime.java:151](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/ShaderPackRuntime.java#L151>) |
| `FACET_PACK_TERRAIN_STATS` | [PackFrameExecutor.java:4968](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackFrameExecutor.java#L4968>) |
| `FACET_PACK_UNSUPPLIED_UNIFORMS` | [FacetPackCompiler.java:703](<../facet-vulkan/src/main/java/org/soutalab/facet/shader/compiler/FacetPackCompiler.java#L703>) |
| `FACET_PAIR_CLEAR_REFUSED` | [Lane2ImmediateRecorder.java:19007](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L19007>) |
| `FACET_PAIR_PROBE_CLEAR` | [Lane2ImmediateRecorder.java:16901](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L16901>) |
| `FACET_PAIR_SKIP` | [PresentSwapchain.java:1715](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PresentSwapchain.java#L1715>) |
| `FACET_PASS_GPU` | [GpuPassTimingReport.java:84](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/GpuPassTimingReport.java#L84>) |
| `FACET_PASS_GPU_MARKS` | [GpuPassTimingReport.java:87](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/GpuPassTimingReport.java#L87>) |
| `FACET_PASS_VERTICES` | [ShadowVertexCensus.java:139](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/ShadowVertexCensus.java#L139>) |
| `FACET_PATCH_ESSENTIAL` | [PatchErrorRecorder.java:98](<../facet-vulkan/src/main/java/org/soutalab/facet/patch/PatchErrorRecorder.java#L98>) |
| `FACET_PATCH_IGNORED` | [PatchLedger.java:178](<../facet-vulkan/src/main/java/org/soutalab/facet/patch/PatchLedger.java#L178>), [PatchLedger.java:182](<../facet-vulkan/src/main/java/org/soutalab/facet/patch/PatchLedger.java#L182>), [PatchLedger.java:185](<../facet-vulkan/src/main/java/org/soutalab/facet/patch/PatchLedger.java#L185>), [PatchLedger.java:202](<../facet-vulkan/src/main/java/org/soutalab/facet/patch/PatchLedger.java#L202>), [PatchLedger.java:208](<../facet-vulkan/src/main/java/org/soutalab/facet/patch/PatchLedger.java#L208>) |
| `FACET_PATCH_QUARANTINED` | [PatchErrorRecorder.java:110](<../facet-vulkan/src/main/java/org/soutalab/facet/patch/PatchErrorRecorder.java#L110>) |
| `FACET_PATCH_RECORD_FAILED` | [PatchErrorRecorder.java:114](<../facet-vulkan/src/main/java/org/soutalab/facet/patch/PatchErrorRecorder.java#L114>) |
| `FACET_PATCH_REGISTERED` | [FacetMixinPlugin.java:211](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/FacetMixinPlugin.java#L211>) |
| `FACET_PATCH_REJECTED` | [VulkanTextureRegistry.java:2158](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L2158>) |
| `FACET_PATCH_SKIPPED` | [PatchLedger.java:270](<../facet-vulkan/src/main/java/org/soutalab/facet/patch/PatchLedger.java#L270>), [PatchLedger.java:273](<../facet-vulkan/src/main/java/org/soutalab/facet/patch/PatchLedger.java#L273>), [PatchLedger.java:276](<../facet-vulkan/src/main/java/org/soutalab/facet/patch/PatchLedger.java#L276>) |
| `FACET_PATCH_TABLE` | [PatchLedger.java:306](<../facet-vulkan/src/main/java/org/soutalab/facet/patch/PatchLedger.java#L306>), [FacetMixinPlugin.java:166](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/FacetMixinPlugin.java#L166>), [FacetMixinPlugin.java:173](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/FacetMixinPlugin.java#L173>), [FacetMixinPlugin.java:219](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/FacetMixinPlugin.java#L219>) |
| `FACET_PBO_REFUSED` | [DirectGlCaptureEntry.java:1615](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java#L1615>), [TextureCaptureStore.java:1082](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TextureCaptureStore.java#L1082>) |
| `FACET_PBO_UPLOAD` | [TextureCaptureStore.java:880](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TextureCaptureStore.java#L880>) |
| `FACET_PBR_COMPANION_BUDGET_REFUSAL` | [AtlasPbrCompanionComposer.java:386](<../forge122/src/main/java/org/soutalab/facet/forge/terrain/AtlasPbrCompanionComposer.java#L386>) |
| `FACET_PBR_COMPANION_FAILURE` | [TextureAtlasMixin.java:107](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/features/textures/TextureAtlasMixin.java#L107>) |
| `FACET_PICTURE_IDENTITY` | [ValidationClient.java:9721](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L9721>), [ValidationClient.java:9865](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L9865>) |
| `FACET_PIPELINE_CACHE` | [VulkanContext.java:4171](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L4171>), [VulkanContext.java:4190](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L4190>), [VulkanContext.java:4226](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L4226>) |
| `FACET_PIPELINE_CREATE` | [FacetLogLimiter.java:82](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FacetLogLimiter.java#L82>), [VulkanContext.java:3916](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L3916>) |
| `FACET_PIPELINE_CREATE_CENSUS` | [PipelineCreateCensus.java:176](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PipelineCreateCensus.java#L176>) |
| `FACET_PIPELINE_DESTROYED_WHILE_RECORDING` | [VulkanContext.java:6830](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L6830>) |
| `FACET_PIPELINE_SLOW` | [VulkanContext.java:3926](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L3926>) |
| `FACET_POINT_NARROWED` | [Lane2ImmediateRecorder.java:10191](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L10191>) |
| `FACET_POOL_QUAD_CENSUS` | [ForgeBlockFaceData.java:1002](<../forge122/src/main/java/org/soutalab/facet/forge/terrain/ForgeBlockFaceData.java#L1002>), [ForgeBlockFaceData.java:1020](<../forge122/src/main/java/org/soutalab/facet/forge/terrain/ForgeBlockFaceData.java#L1020>), [ForgeBlockFaceData.java:1029](<../forge122/src/main/java/org/soutalab/facet/forge/terrain/ForgeBlockFaceData.java#L1029>) |
| `FACET_POOL_STATE_DUMP` | [FacetTerrainDriver.java:1234](<../forge122/src/main/java/org/soutalab/facet/forge/terrain/FacetTerrainDriver.java#L1234>) |
| `FACET_PORTAL_RING` | [PortalRingTrace.java:196](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PortalRingTrace.java#L196>), [PortalRingTrace.java:205](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PortalRingTrace.java#L205>), [PortalRingTrace.java:226](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PortalRingTrace.java#L226>), [PortalRingTrace.java:249](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PortalRingTrace.java#L249>), [PortalRingTrace.java:290](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PortalRingTrace.java#L290>), [PortalRingTrace.java:327](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PortalRingTrace.java#L327>), [PortalRingTrace.java:354](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PortalRingTrace.java#L354>), [PortalRingTrace.java:387](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PortalRingTrace.java#L387>), [PortalRingTrace.java:391](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PortalRingTrace.java#L391>) |
| `FACET_POSITIONTEX_REFUSED` | [WorldVertexBufferUploaderMixin.java:567](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/WorldVertexBufferUploaderMixin.java#L567>) |
| `FACET_POSITION_NORMAL_REFUSED` | [WorldVertexBufferUploaderMixin.java:548](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/WorldVertexBufferUploaderMixin.java#L548>) |
| `FACET_POSITION_REFUSED` | [WorldVertexBufferUploaderMixin.java:538](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/WorldVertexBufferUploaderMixin.java#L538>) |
| `FACET_POSTPROCESS` | [ValidationClient.java:6799](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L6799>) |
| `FACET_POW_GUARD_CENSUS` | [ModGlslTranslator.java:4466](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/shader/ModGlslTranslator.java#L4466>) |
| `FACET_PRESENT` | [FacetLogLimiter.java:82](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FacetLogLimiter.java#L82>), [PresentSwapchain.java:761](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PresentSwapchain.java#L761>) |
| `FACET_PRESENTED_DUMP_HELD` | [PresentSwapchain.java:123](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PresentSwapchain.java#L123>) |
| `FACET_PRESENTED_IMAGE` | [ValidationClient.java:12446](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L12446>) |
| `FACET_PRESENT_COUNTER_RESTART` | [ValidationClient.java:5275](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L5275>) |
| `FACET_PRESENT_DIAGNOSTICS_FAILED` | [VulkanSwapchain.java:2451](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L2451>) |
| `FACET_PRESENT_INTERVAL` | [FrameBudgetTimings.java:422](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameBudgetTimings.java#L422>) |
| `FACET_PRESENT_INTERVAL_SUMMARY` | [FrameBudgetTimings.java:738](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameBudgetTimings.java#L738>) |
| `FACET_PRESENT_MODE` | [VulkanSwapchain.java:3739](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L3739>) |
| `FACET_PRESENT_MODE_REQUEST` | [VulkanSwapchain.java:219](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L219>), [VulkanSwapchain.java:260](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L260>), [VulkanSwapchain.java:286](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L286>) |
| `FACET_PRESENT_PATCH` | [PresentSwapchain.java:881](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PresentSwapchain.java#L881>) |
| `FACET_PRESENT_SELECTION_REFUSED` | [VulkanContext.java:4609](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L4609>) |
| `FACET_PRESENT_SLOW` | [PresentSwapchain.java:730](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PresentSwapchain.java#L730>) |
| `FACET_PRESENT_TIMING` | [VulkanSwapchain.java:1837](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L1837>) |
| `FACET_PREWARM_TEARDOWN` | [VulkanContext.java:4289](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L4289>) |
| `FACET_PROBE_BORROW` | [HighlightProbe.java:166](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/HighlightProbe.java#L166>) |
| `FACET_PROBE_DRAW` | [HighlightProbe.java:128](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/HighlightProbe.java#L128>) |
| `FACET_PROBE_POISON` | [HighlightProbe.java:99](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/HighlightProbe.java#L99>) |
| `FACET_PROJ_PROBE` | [Lane2ImmediateRecorder.java:17284](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L17284>) |
| `FACET_PUBLISH_FRAME_DEPTH_TEXTURE_REFUSED` | [Lane2ImmediateRecorder.java:8515](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L8515>) |
| `FACET_PUBLISH_FRAME_TEXTURE_REFUSED` | [Lane2ImmediateRecorder.java:8328](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L8328>) |
| `FACET_PUBLISH_REGISTRY_REFUSED` | [Lane2ImmediateRecorder.java:8540](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L8540>) |
| `FACET_RAW_ATTACH` | [FacetGllessHint.java:2215](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java#L2215>) |
| `FACET_RAW_ATTACH_RELATCH` | [Lane2ImmediateRecorder.java:7026](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L7026>) |
| `FACET_RAW_BIND_GAME_FRAMEBUFFER` | [Lane2ImmediateRecorder.java:7083](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L7083>) |
| `FACET_RAW_BIND_REGISTER` | [Lane2ImmediateRecorder.java:7107](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L7107>) |
| `FACET_RAW_DEPTH_REGISTER` | [Lane2ImmediateRecorder.java:7182](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L7182>) |
| `FACET_RAW_FBO` | [DirectGlCaptureEntry.java:2759](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java#L2759>) |
| `FACET_RAW_FBO_ADOPTED` | [Lane2ImmediateRecorder.java:7950](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L7950>), [Lane2ImmediateRecorder.java:7977](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L7977>) |
| `FACET_RAW_FBO_DEPTH` | [DirectGlCaptureEntry.java:2726](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java#L2726>) |
| `FACET_RAW_FBO_ID_PROBE` | [RawFboIdentityProbe.java:38](<../validation/client/src/main/java/org/soutalab/facet/validation/RawFboIdentityProbe.java#L38>), [RawFboIdentityProbe.java:272](<../validation/client/src/main/java/org/soutalab/facet/validation/RawFboIdentityProbe.java#L272>) |
| `FACET_RAW_FBO_LEVEL` | [DirectGlCaptureEntry.java:2714](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java#L2714>) |
| `FACET_READBACK_PHASES` | [VulkanSwapchain.java:906](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L906>) |
| `FACET_READBACK_QUARANTINED` | [VulkanContext.java:298](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L298>) |
| `FACET_READ_PIXELS` | [DirectGlCaptureEntry.java:1597](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java#L1597>), [DirectGlCaptureEntry.java:1606](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java#L1606>), [DirectGlCaptureEntry.java:1653](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java#L1653>), [DirectGlCaptureEntry.java:1660](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java#L1660>), [TextureCopyService.java:1246](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TextureCopyService.java#L1246>) |
| `FACET_READ_PIXELS_ENTRY` | [DirectGlCaptureEntry.java:1582](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java#L1582>) |
| `FACET_READ_PIXELS_WINDOW` | [TextureCopyService.java:1238](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TextureCopyService.java#L1238>) |
| `FACET_READ_RESOLVE` | [TextureCopyService.java:1089](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TextureCopyService.java#L1089>) |
| `FACET_READ_VIRGIN_PAIR` | [TextureCopyService.java:1076](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TextureCopyService.java#L1076>) |
| `FACET_REALIMG` | [VulkanGlTexture.java:4145](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L4145>), [VulkanGlTexture.java:4155](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L4155>) |
| `FACET_RECORD` | [BackendDiagnostics.java:43](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendDiagnostics.java#L43>) |
| `FACET_REFUSALS_BY_FORMAT` | [WorldVertexBufferUploaderMixin.java:277](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/WorldVertexBufferUploaderMixin.java#L277>) |
| `FACET_REGISTRY_TEXTURE` | [VulkanImmediateTextureRecordsPipeline.java:861](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanImmediateTextureRecordsPipeline.java#L861>) |
| `FACET_RENDERENTITIES` | [RenderGlobalAnchorMixin.java:133](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/terrain/RenderGlobalAnchorMixin.java#L133>) |
| `FACET_RENDERERLESS_ENTITY_SPAWNED` | [ValidationClient.java:4107](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L4107>) |
| `FACET_REPLACE_DROP` | [Lane2ImmediateRecorder.java:14307](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L14307>) |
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
| `FACET_SAMPLED_TEXEL` | [SampledTexelCapture.java:192](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/SampledTexelCapture.java#L192>) |
| `FACET_SAMPLED_TEXEL_AGG` | [SampledTexelCapture.java:201](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/SampledTexelCapture.java#L201>) |
| `FACET_SAMPLED_TEXEL_PX` | [SampledTexelCapture.java:223](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/terrain/lane1/SampledTexelCapture.java#L223>) |
| `FACET_SAMPLER` | [VulkanGlTexture.java:3622](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L3622>) |
| `FACET_SAMPLER_ANISOTROPY` | [VulkanGlTexture.java:3156](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L3156>) |
| `FACET_SAMPLER_FILTER` | [VulkanGlTexture.java:3162](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L3162>) |
| `FACET_SAMPLER_REACH` | [VulkanGlTexture.java:3231](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L3231>), [VulkanGlTexture.java:3259](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L3259>) |
| `FACET_SDL_EVENT` | [FacetSdlEventTrace.java:37](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FacetSdlEventTrace.java#L37>), [FacetSdlEventTrace.java:42](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FacetSdlEventTrace.java#L42>) |
| `FACET_SDL_LOG` | [FacetSdlLogTransformer.java:70](<../forge122/src/main/java/org/soutalab/facet/core/FacetSdlLogTransformer.java#L70>), [FacetSdlLogTransformer.java:75](<../forge122/src/main/java/org/soutalab/facet/core/FacetSdlLogTransformer.java#L75>) |
| `FACET_SELECTION_MATRIX` | [SelectionMatrixDump.java:118](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/SelectionMatrixDump.java#L118>) |
| `FACET_SELECTION_MATRIX_MISSING` | [SelectionMatrixDump.java:106](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/SelectionMatrixDump.java#L106>) |
| `FACET_SHADER_MODULE` | [SpirvShaders.java:277](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/SpirvShaders.java#L277>) |
| `FACET_SHADER_PROGRAM_REFUSED` | [Lane2ImmediateRecorder.java:11564](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L11564>) |
| `FACET_SHADER_PROGRAM_REFUSED_SITE` | [Lane2ImmediateRecorder.java:11573](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L11573>) |
| `FACET_SHADOW_CACHE` | [PackFrameExecutor.java:1135](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackFrameExecutor.java#L1135>) |
| `FACET_SHADOW_STAGE` | [ValidationClient.java:15159](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L15159>) |
| `FACET_SHARED_DEPTH` | [Lane2ImmediateRecorder.java:16455](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L16455>) |
| `FACET_SHARED_DEPTH_CLEAR_REFUSED` | [Lane2ImmediateRecorder.java:18014](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L18014>) |
| `FACET_SHARED_LAYOUT` | [VulkanGlTexture.java:1498](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L1498>), [VulkanGlTexture.java:1538](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L1538>) |
| `FACET_SHARED_LAYOUT_ABANDON` | [VulkanGlTexture.java:713](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L713>), [VulkanGlTexture.java:805](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L805>) |
| `FACET_SHARED_LAYOUT_COMMIT` | [VulkanGlTexture.java:765](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L765>) |
| `FACET_SHARED_LAYOUT_DECLARED` | [VulkanGlTexture.java:838](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L838>) |
| `FACET_SHARED_LAYOUT_UNBOUND` | [VulkanGlTexture.java:981](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L981>) |
| `FACET_SIGN_TEXT_CACHE` | [SignTextCache.java:65](<../forge122/src/main/java/org/soutalab/facet/impl/render/producer/SignTextCache.java#L65>) |
| `FACET_SKIP_DECISION` | [VulkanTextureRegistry.java:1314](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L1314>) |
| `FACET_SKY_DRAW` | [Lane2ImmediateRecorder.java:22623](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L22623>) |
| `FACET_SKY_FAN` | [Lane2ImmediateRecorder.java:9007](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L9007>) |
| `FACET_SKY_FRAME` | [Lane2ImmediateRecorder.java:8994](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L8994>) |
| `FACET_SKY_FRAME_PROBE` | [Lane2ImmediateRecorder.java:8946](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L8946>) |
| `FACET_SKY_GROUP` | [Lane2ImmediateRecorder.java:9018](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L9018>) |
| `FACET_SKY_PRESENT_PROBE` | [PresentSwapchain.java:931](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PresentSwapchain.java#L931>) |
| `FACET_SLOTDUMP` | [VulkanTextureRegistry.java:502](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L502>), [VulkanTextureRegistry.java:509](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L509>), [VulkanTextureRegistry.java:602](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L602>) |
| `FACET_SLOT_WAIT` | [FrameCoordinator.java:923](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameCoordinator.java#L923>) |
| `FACET_SMOKE_SLOT` | [ModelSmokeSlots.java:64](<../forge122/src/main/java/org/soutalab/facet/impl/model/ModelSmokeSlots.java#L64>) |
| `FACET_SPLASH_FLIP` | [Lane2ImmediateRecorder.java:14587](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L14587>) |
| `FACET_SPLASH_HANDLES` | [Lane2ImmediateRecorder.java:14700](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L14700>), [Lane2ImmediateRecorder.java:14705](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L14705>) |
| `FACET_SPLASH_HOOK` | [MinecraftMixin.java:328](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/MinecraftMixin.java#L328>), [MinecraftMixin.java:346](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/MinecraftMixin.java#L346>), [MinecraftMixin.java:362](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/MinecraftMixin.java#L362>), [MinecraftMixin.java:366](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/MinecraftMixin.java#L366>), [ValidationClient.java:9510](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L9510>) |
| `FACET_SPLASH_PAIRPOST` | [Lane2ImmediateRecorder.java:14613](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L14613>) |
| `FACET_SPLASH_PROBE` | [Lane2ImmediateRecorder.java:14767](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L14767>) |
| `FACET_SRC` | [VulkanGlTexture.java:3929](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L3929>), [VulkanGlTexture.java:4046](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L4046>) |
| `FACET_STAGE_DUMP` | [TextureCopyService.java:878](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TextureCopyService.java#L878>) |
| `FACET_STAGE_QUARANTINED` | [StageGate.java:195](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/StageGate.java#L195>) |
| `FACET_STAGING_RELEASED` | [VulkanGlTexture.java:5081](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L5081>) |
| `FACET_STALE_COLOR_TEXTURE` | [Lane2ImmediateRecorder.java:8026](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L8026>) |
| `FACET_STALL` | [FrameCoordinator.java:1910](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FrameCoordinator.java#L1910>) |
| `FACET_STATE_SPEC` | [PackSpirvCompiler.java:778](<../facet-vulkan/src/main/java/org/soutalab/facet/shader/compiler/PackSpirvCompiler.java#L778>) |
| `FACET_STREAM_SLICE_REFUSED` | [DirectGlDrawAssembler.java:2039](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/backend/DirectGlDrawAssembler.java#L2039>) |
| `FACET_SUBMIT_FAULT` | [VulkanSubmitFault.java:41](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSubmitFault.java#L41>) |
| `FACET_SURFACE_ANDROID` | [VulkanSwapchain.java:1368](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L1368>) |
| `FACET_SURFACE_WAYLAND` | [VulkanSwapchain.java:1162](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L1162>) |
| `FACET_SURFACE_WIN32` | [VulkanSwapchain.java:1103](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L1103>) |
| `FACET_SWAPCHAIN` | [VulkanSwapchain.java:3860](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L3860>) |
| `FACET_SWAPCHAIN_ACQUIRE_ABANDONED` | [VulkanSwapchain.java:3277](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L3277>) |
| `FACET_SWAPCHAIN_DRAIN_UNCONFIRMED` | [VulkanSwapchain.java:3349](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L3349>) |
| `FACET_SWAPCHAIN_FAILED` | [PresentSwapchain.java:395](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/PresentSwapchain.java#L395>) |
| `FACET_SWAPCHAIN_IMAGE_INIT` | [VulkanSwapchain.java:4022](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L4022>), [VulkanSwapchain.java:4034](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L4034>), [VulkanSwapchain.java:4046](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L4046>) |
| `FACET_SWAPCHAIN_INIT` | [VulkanSwapchain.java:3916](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanSwapchain.java#L3916>) |
| `FACET_SWAPPOINT` | [MinecraftMixin.java:644](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/MinecraftMixin.java#L644>) |
| `FACET_SWAPPOINT_EXCEPTION` | [VulkanBackendAdapter.java:1155](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanBackendAdapter.java#L1155>) |
| `FACET_TARGET_FORMAT` | [TargetFormatCensus.java:270](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TargetFormatCensus.java#L270>) |
| `FACET_TARGET_IMAGE` | [Lane2ImmediateRecorder.java:7791](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L7791>) |
| `FACET_TEARDOWN` | [VulkanBackendAdapter.java:1642](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanBackendAdapter.java#L1642>), [VulkanContext.java:3633](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L3633>), [VulkanContext.java:3717](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L3717>), [VulkanContext.java:3756](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L3756>) |
| `FACET_TERRAIN_CENSUS` | [FacetLogLimiter.java:83](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FacetLogLimiter.java#L83>), [FacetTerrainDriver.java:377](<../forge122/src/main/java/org/soutalab/facet/forge/terrain/FacetTerrainDriver.java#L377>), [FacetTerrainDriver.java:984](<../forge122/src/main/java/org/soutalab/facet/forge/terrain/FacetTerrainDriver.java#L984>) |
| `FACET_TERRAIN_DEPTH_TARGET_DRAW` | [Lane2ImmediateRecorder.java:18260](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L18260>) |
| `FACET_TERRAIN_STATS` | [TerrainStatisticsReport.java:161](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TerrainStatisticsReport.java#L161>) |
| `FACET_TEXTURE_DELETED` | [CaptureUploadContext.java:224](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/CaptureUploadContext.java#L224>) |
| `FACET_TEXTURE_DIAG` | [CopyReadSide.java:1352](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/CopyReadSide.java#L1352>) |
| `FACET_TEXTURE_FAULT` | [VulkanTextureFault.java:98](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureFault.java#L98>) |
| `FACET_TEXTURE_IMAGE` | [BackendDiagnostics.java:1206](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendDiagnostics.java#L1206>) |
| `FACET_TEXTURE_RESPECIFIED` | [CaptureUploadContext.java:116](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/CaptureUploadContext.java#L116>) |
| `FACET_TEXTURE_SITE` | [WorldVertexBufferUploaderMixin.java:944](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/WorldVertexBufferUploaderMixin.java#L944>) |
| `FACET_TEXUNIT_ANSWER` | [DirectGlCaptureEntry.java:1486](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java#L1486>) |
| `FACET_TEX_COPY` | [CaptureUploadContext.java:295](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/CaptureUploadContext.java#L295>) |
| `FACET_TEX_COPY_SERVED` | [TextureCopyService.java:809](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TextureCopyService.java#L809>) |
| `FACET_TEX_PARAM` | [TextureParameterRecord.java:156](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TextureParameterRecord.java#L156>) |
| `FACET_TEX_PARAM_QUERY` | [TextureParameterRecord.java:287](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TextureParameterRecord.java#L287>) |
| `FACET_TEX_VERTICES` | [BackendDiagnostics.java:1240](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendDiagnostics.java#L1240>) |
| `FACET_TICK_SPLIT` | [TickTimings.java:361](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TickTimings.java#L361>), [TickTimings.java:376](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TickTimings.java#L376>) |
| `FACET_TICK_SPLIT2` | [TickTimings.java:365](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TickTimings.java#L365>), [TickTimings.java:419](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/TickTimings.java#L419>) |
| `FACET_TRANSFORM_CENSUS` | [FacetGllessHint.java:1630](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java#L1630>) |
| `FACET_U2_STAMP` | [PackFrameExecutor.java:1587](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/pack/PackFrameExecutor.java#L1587>) |
| `FACET_UNIT_BIND` | [Lane2ImmediateState.java:1011](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/lane2/Lane2ImmediateState.java#L1011>) |
| `FACET_UNIT_SWITCH` | [Lane2ImmediateState.java:1153](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/lane2/Lane2ImmediateState.java#L1153>) |
| `FACET_UNKNOWN_IDENTITY_MIRROR` | [Lane2ImmediateRecorder.java:15473](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L15473>) |
| `FACET_UNKNOWN_SYMBOLS` | [DirectGlCaptureEntry.java:303](<../facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java#L303>) |
| `FACET_UNMAPPED` | [Lane2ImmediateRecorder.java:10365](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L10365>), [WorldVertexBufferUploaderMixin.java:354](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/WorldVertexBufferUploaderMixin.java#L354>) |
| `FACET_UNMAPPED_LAYOUT` | [Lane2ImmediateRecorder.java:10366](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L10366>), [WorldVertexBufferUploaderMixin.java:798](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/WorldVertexBufferUploaderMixin.java#L798>) |
| `FACET_UNMAPPED_REFUSED` | [WorldVertexBufferUploaderMixin.java:558](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/WorldVertexBufferUploaderMixin.java#L558>) |
| `FACET_UNSUPPORTED_INSTANCED` | [FacetGllessHint.java:1759](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java#L1759>), [FacetGllessNativeTransformer.java:918](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessNativeTransformer.java#L918>) |
| `FACET_UPLOAD_CALLER` | [TextureUtilMixin.java:185](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/TextureUtilMixin.java#L185>) |
| `FACET_UPLOAD_EXTENT` | [VulkanGlTexture.java:4895](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L4895>) |
| `FACET_UPLOAD_FLUSH` | [VulkanContext.java:6761](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L6761>) |
| `FACET_UPSTREAM` | [UpstreamArrivalCensus.java:144](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/UpstreamArrivalCensus.java#L144>) |
| `FACET_VALIDATION` | [ValidationSupport.java:97](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/ValidationSupport.java#L97>) |
| `FACET_VALIDATION_UNAVAILABLE` | [VulkanContext.java:4460](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L4460>), [VulkanContext.java:4469](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L4469>) |
| `FACET_VERIFY` | [BackendReport.java:35](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendReport.java#L35>), [FacetF3Overlay.java:100](<../forge122/src/main/java/org/soutalab/facet/forge/ui/FacetF3Overlay.java#L100>) |
| `FACET_VERTEX_WRITE_PROBE` | [VertexWriteProbe.java:254](<../facet-core/src/harness/java/org/soutalab/facet/harness/VertexWriteProbe.java#L254>) |
| `FACET_VULKAN` | [FacetPackCompiler.java:809](<../facet-vulkan/src/main/java/org/soutalab/facet/shader/compiler/FacetPackCompiler.java#L809>) |
| `FACET_VULKAN_DEVICE_LOST` | [VulkanContext.java:2842](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L2842>), [VulkanContext.java:3012](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L3012>), [VulkanContext.java:3542](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L3542>), [VulkanContext.java:3554](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L3554>), [VulkanContext.java:3601](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L3601>), [VulkanContext.java:3609](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L3609>), [VulkanContext.java:3657](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L3657>), [VulkanContext.java:3662](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L3662>), [VulkanContext.java:3678](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L3678>), [VulkanContext.java:3686](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L3686>) |
| `FACET_WAIT_CENSUS` | [VulkanContext.java:3567](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L3567>), [VulkanContext.java:3590](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L3590>), [VulkanContext.java:3694](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanContext.java#L3694>) |
| `FACET_WARM_WINDOW` | [ValidationClient.java:4580](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L4580>), [ValidationClient.java:4584](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L4584>) |
| `FACET_WINDOW` | [FacetWindow.java:69](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FacetWindow.java#L69>), [FacetWindow.java:118](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FacetWindow.java#L118>), [FacetWindow.java:125](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/FacetWindow.java#L125>) |
| `FACET_WINDOW_CENSUS` | [BackendDiagnostics.java:1275](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendDiagnostics.java#L1275>) |
| `FACET_WINDOW_DESCRIPTORS` | [BackendDiagnostics.java:1514](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendDiagnostics.java#L1514>) |
| `FACET_WINDOW_DRAW` | [BackendDiagnostics.java:1288](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendDiagnostics.java#L1288>), [Lane2ImmediateRecorder.java:16861](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L16861>) |
| `FACET_WINDOW_GL` | [FacetGllessHint.java:1538](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java#L1538>), [FacetGllessHint.java:1636](<../forge122/src/main/java/org/soutalab/facet/core/FacetGllessHint.java#L1636>) |
| `FACET_WINDOW_IMAGES` | [BackendDiagnostics.java:1512](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendDiagnostics.java#L1512>) |
| `FACET_WINDOW_IMAGE_MEANS` | [BackendDiagnostics.java:1510](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendDiagnostics.java#L1510>) |
| `FACET_WINDOW_ORDER` | [Lane2ImmediateRecorder.java:14497](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L14497>) |
| `FACET_WINDOW_PIPELINES` | [BackendDiagnostics.java:1550](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendDiagnostics.java#L1550>) |
| `FACET_WINDOW_RENDERER` | [MinecraftMixin.java:567](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/MinecraftMixin.java#L567>), [MinecraftMixin.java:573](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/MinecraftMixin.java#L573>), [MinecraftMixin.java:593](<../forge122/src/main/java/org/soutalab/facet/forge/mixin/core/MinecraftMixin.java#L593>) |
| `FACET_WINDOW_SITE` | [Lane2ImmediateRecorder.java:20239](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L20239>) |
| `FACET_WINDOW_SIZE_CHANGED` | [ValidationClient.java:9241](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L9241>) |
| `FACET_WINDOW_SPLIT` | [Lane2ImmediateRecorder.java:9567](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L9567>) |
| `FACET_WINDOW_STATE` | [BackendDiagnostics.java:1582](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendDiagnostics.java#L1582>) |
| `FACET_WINDOW_TEXMATRIX` | [BackendDiagnostics.java:1492](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendDiagnostics.java#L1492>) |
| `FACET_WINDOW_TILE_OFFSETS` | [BackendDiagnostics.java:1472](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendDiagnostics.java#L1472>) |
| `FACET_WINDOW_VERTEX_ALPHA` | [BackendDiagnostics.java:1477](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendDiagnostics.java#L1477>) |
| `FACET_WINDOW_VERTICES` | [BackendDiagnostics.java:1473](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendDiagnostics.java#L1473>) |
| `FACET_WORLD_ENTRY` | [FacetWorldEntryWatch.java:34](<../forge122/src/main/java/org/soutalab/facet/core/FacetWorldEntryWatch.java#L34>) |
| `FACET_WORLD_MATRIX` | [Lane2ImmediateRecorder.java:5022](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/Lane2ImmediateRecorder.java#L5022>) |
| `FACET_WORLD_START` | [ValidationClient.java:9002](<../validation/client/src/main/java/org/soutalab/facet/validation/ValidationClient.java#L9002>) |
| `FACET_ZERO_HANDLE` | [VulkanGlTexture.java:2917](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanGlTexture.java#L2917>) |
| `FACET_ZERO_VIEW_REFUSAL` | [VulkanImmediateItemRecordsPipeline.java:536](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanImmediateItemRecordsPipeline.java#L536>), [VulkanImmediateTextureRecordsPipeline.java:910](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanImmediateTextureRecordsPipeline.java#L910>), [VulkanImmediateTextureRecordsPipeline.java:1025](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanImmediateTextureRecordsPipeline.java#L1025>) |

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
| `bundle-mirror` | 2 | `FACET_MIRROR_SOURCE rows` | マーカー | [VulkanTextureRegistry.java:2378](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L2378>) |
| `bundle-mirror` | 2 | `facet.debug.mirrorSourceWatch` | プロパティ | [VulkanTextureRegistry.java:344](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/VulkanTextureRegistry.java#L344>) |
| `bundle-verify-core` | 1 | `FACET_VERIFY terminal census` | マーカー | [BackendReport.java:35](<../facet-vulkan/src/main/java/org/soutalab/facet/vulkan/BackendReport.java#L35>), [FacetF3Overlay.java:100](<../forge122/src/main/java/org/soutalab/facet/forge/ui/FacetF3Overlay.java#L100>) |
| `bundle-verify-core` | 1 | `VUID` | 読み出し |  |
| `bundle-verify-core` | 1 | `facet-validation.json` | 読み出し |  |
