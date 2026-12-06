# 開発・検証手順（Linux / Cleanroom実instance）

**作業許可は最新の利用者指示で決まる。** この手順やGoalを読んだだけで開発・GPU実行を再開しない。
現在判定は [plan.md](<plan.md>)、製品の完成条件は [goal.md](<goal.md>)。

## 1. 最小の復元と調査

1. 依頼の範囲、`git status --short --branch`、必要な差分を確認する。文書/ツール修正ならGPUを起動しない。
2. 開発再開なら現在表から**一つの未完単位**を引き継ぐ。履歴全文を読む・branch/担当を毎round作る義務はない。
3. 「観測」「仮説」「次に判別できる条件」を短く分ける。実装のproducer/consumer/寿命と原典を読む。
   計器は [索引](<instruments.md>)から必要なキーだけ検索し、有効条件・出力先・上限をソースで確かめる。
4. 同じ失敗の無条件再実行・同じ仮説の言い換えは進捗ではない。実験を変えるか、不足条件を明示する。
   buildの `ClosedFileSystemException` は**同じ例外を確認した時だけ1回**再試行し、反復するならログを保全して原因調査する。

## 2. GPUを使わない手順検査

```sh
python3 -m unittest discover -s scripts/tests -p 'test_*.py'
python3 scripts/cpu-contract/shared_game_slot_check.py
python3 scripts/check_agent_docs.py
python3 scripts/instrument-index.py --check
scripts/cpu-contract/transformer-route-verify.sh
bash -n scripts/gv-leg.sh
```

これは検証ツール・文書契約の検査。ゲームの画質・FPS・Mod互換を受け入れるテストではない。

### 契約テストの書き方（issue #451 で明文化）

- **新規の契約テストは、本番コードを実実行して検証するのが原則。** モック／フェイク、または純粋ロジックの切り出し（デバイス不要の純粋関数化）で対象経路を通し、戻り値・状態・例外で合否を判定する。
- **`Files.readString` 等で本番ソースを読み、文字列の `contains` / `indexOf` の順序だけで合否を判定する「ソース文字列 grep テスト」を、新規契約テストの単独の検証手段としては禁止する。** ソース文字列はリファクタリングやコメント変更で壊れ、実経路の論理バグ（条件分岐の誤り・実行順序の破綻・例外時の状態リーク）を検出できない。
- 例外は**構造制約そのものが契約である場合**に限る: パッチ表・ルート表の網羅、禁止識別子（使ってはならない API／識別子）の不在検査、生成物・配布物への混入検査など、「コードの形」を直接規定する契約。この場合も、可能な範囲で実実行テストを併記し、grep が構造制約である理由をテストの冒頭コメントに書く。
- 既存の grep 契約テスト（`DeviceLostRobustnessTest`、`BugHunt6/7/10FixContractTest`、`Bh09LateScissorRemovalContractTest` 等）は段階的に実実行テストへ移行する。移行時は本番側の順序・所有権ロジックをデバイス不要の純粋な形へ切り出し、テストはその切り出しを実行して検証する。移行済みかどうかは各テストの冒頭コメントで宣言する。

## 3. buildとartifactの固定（開発の再開許可がある時）

JDK25でGradleを起動し、JDK21/8のtoolchain、glslangValidatorを用意する。
ローカルJDKパスは環境ごとに `-Porg.gradle.java.installations.paths=...` で渡す。ユーザー名付きの固定パスを正典にしない。

```sh
./gradlew -p build-1122 :forge122:packageJar :forge122:validationRemapJar --console=plain
```

**build成功を確認してから**今回生成したpackaged JARとvalidation JARを明示する。`ls | head`、mtimeだけ、古いglobの全コピーで選ばない。
以下の`<...>`は実在する今回の値に置換するテンプレートであり、そのまま実行しない。

```sh
JAR=build-1122/build/libs/<version>/facet-forge-mc1.12.2-<version>.jar
FIXTURE=forge122/build/libs/facet-validation-client-<version>.jar
python3 scripts/verify_forge_jar.py "$JAR"
python3 scripts/verify_version_consistency.py --jar "$JAR"
mkdir -p .gv-verify/jars
STAGE=.gv-verify/jars/<unique-tag>
mkdir "$STAGE" && cp -- "$JAR" "$FIXTURE" "$STAGE"/
sha256sum "$STAGE"/*.jar
```

hashはbytesの識別であり、単独では「そのHEADからbuildされた」証明ではない。build成功・差分・source revisionも紐づける。
stageにはそれぞれ正しいfamilyのJARを**ちょうど1個**置く。既存tagを使い回さない。

**stale JARの罠（2026-10-30 実測）**: `forge122` のmixin/modクラスを編集した後の `scripts/build.sh` が
「up-to-date」と表示して**旧クラスをpackagingした**ことが2回あった（Gradleのタスク入力判定がmixin sourceの
一部変更を拾わないことがある）。jar内の文字列で確認できる目印（例: 新しい `FramePassTimings.begin("...")` 名）を
`unzip -p "$JAR" <class> | strings | grep <marker>` で確かめるか、編集後は次を実行してからpackaged JARを採用する:

```sh
rm -rf forge122/build build-1122/build/libs facet-vulkan/build/libs
JAVA_HOME=/usr/lib/jvm/java-25-openjdk-amd64 scripts/build.sh
```

同じsourceからは同じhashになる（実測: 574dc59d を2回再現）。hashが変わらないときは、差分が実際にそのJARへ
入っていない可能性を先に疑う。

### 実行時のfastutilへリンクすること（2026-11-02 実測）

`facet-vulkan` は Minecraft 1.12.2 の **fastutil 7.1.0** にコンパイルするが、製品の実行環境である
Cleanroom 0.7 は **8.5.18** を積む。7.1.0 の primitive-key map には boxed キーの互換overload
（`get(Integer)`・`put(Integer, Long)`・`add(Integer)`）が残っており javac はそちらを優先するため、
8.5.18 には無いメソッドへリンクした JAR ができる。実測（leg `r9-supply`、AMD RX 6400、Supersymmetry）:
`Gui.func_73729_b` の GUI quad が即時描画経路で `Int2ObjectOpenHashMap.get(Integer)` の
`NoSuchMethodError` を投げ、全quadが `copy failed` で拒否された（= 描けない。色が違うのではない）。
`:facet-vulkan:test` の `FastutilLinkageTest` がコンパイル済みconstant poolを読み、boxed キーを渡す
fastutil 呼び出しがあれば失敗する。コンパイル先を 8.5.18 へ上げて差を隠さない（古い側でコンパイルするから
差が見える）。この検査は `scripts/cpu-contract/transformer-route-verify.sh` の対象外なので、
`scripts/build.sh :facet-vulkan:test` を回すこと。

## 4. freshなGPU leg

**この環境でAMD legは実行できる（2026-11-02実測）**。`facet-world-accept` は無いが、`plain`モードの
instanceは `FACET_INSTANCE_COHORT` で差し替えられる。実測した呼び出し（leg `r9-linkage`、AMD RX 6400、
`fixtureStatus` まで到達しvalidation 0）:

```sh
FACET_INSTANCE_COHORT=$HOME/.local/share/PrismLauncher/instances/Supersymmetry \
FACET_LEG_SEED_OPTIONS=$PWD/.facet-work/options/guiScale3.txt \
scripts/gv-leg.sh <fresh-leg> <stage-dir> plain amd 200
```

`<stage-dir>` には packaged JAR とvalidation JARを**ちょうど1個ずつ**置く。結果は `.gv-verify/<leg>-result.json`、
ログは `.gv-verify/run-<leg>/logs/latest.log`。fixtureの判定行（`FACET_PRESENTED_IMAGE` など）は
`presentedBlackFraction` のような数値ごと読む。同じlegを2回回して差分を語る場合は、stageのfixtureを
固定すること（rendererだけを変える）。

### 最小インスタンス（pack不要の leg）

pack の無い素の Cleanroom インスタンスでも `plain` leg は通る。2026-11-09 に再構築した環境で
`r7mini` が **PASSED**（AMD RX 6400、`fixtureStatus=PASSED`、48 秒）。作り方:

```sh
cd ~/.local/share/PrismLauncher/instances
mkdir -p facet-mini/minecraft/{mods,config}
cp Supersymmetry/mmc-pack.json facet-mini/
cp Supersymmetry/minecraft/config/relauncher.json facet-mini/minecraft/config/
cp "Supersymmetry/minecraft/mods/!cleanroom-relauncher-1.3.0.jar" facet-mini/minecraft/mods/
printf '[General]\nname=facet-mini\nInstanceType=OneSix\nOverrideJava=true\nJavaPath=%s\nOverrideMemory=true\nMaxMemAlloc=4096\nMinMemAlloc=1024\n' \
  "$HOME/.gradle/jdks/temurin-8-amd64-linux.2/bin/java" > facet-mini/instance.cfg
FACET_INSTANCE_COHORT=$PWD/../../.local/share/PrismLauncher/instances/facet-mini \
  scripts/gv-leg.sh <leg> .gv-verify/jars/<stage> plain amd 180
```

`relauncher.json` の `selectedVersion` は `0.7.14-alpha`、`targetJavaVersion` は 25。ランチャー JVM は Java 8
（`launchwrapper` が URLClassLoader を要求する）、ゲーム JVM は relauncher が用意する Zulu 25。
`plain` は平坦な受け入れ scene なので pack も save も要らない。

### pack インスタンスを素の CurseForge zip から作る場合の注意（2026-11-09）

Prism の GUI を使わずに pack を展開すると、**公開 pack は Cleanroom 0.7.14 でそのまま動かない**ものが多い。
実測した停止点:

- **jar 名**: `{projectID}-{fileID}.jar` にすると FML の classpath 順が変わり、複数の mod が同梱する
  `kotlin-reflect` の勝者が変わる。Forgelin-Continuous の `KotlinAdapter` が `getObjectInstance()` で null を
  受け取り `IllegalAccessException` で落ちた。CurseForge の実ファイル名に戻すと 155 個が直り、mod 構築が進んだ。
- **`!cleanroom-relauncher` の二重化**: pack 同梱の 1.1.4 と手動の 1.3.0 を両方置くと衝突する。1.3.0 だけ残す。
- **Supersymmetry**: `dropt` が `com.cleanroommc.hackery.ReflectionHackery` を要求するが、Cleanroom 0.7.11/0.7.14
  のどちらの profile にも `hackery` は無い。`dropt` を外すと `pyrotech` が要求する。
- **PO3**: `EnderCoreTransformer` が ASM 9 で `Class versions V1_5 or less must use F_NEW frames` を投げる
  （pack 側の古い ASM 使用）。Cleanroom 0.7.11/0.7.14 とも ASM 9.10.1 なので version 差ではない。

したがって pack leg の前に [modpacks.md](<modpacks.md>) の「Substitutions per pack」を適用する必要がある。

正典は [gv-leg.sh](<../scripts/gv-leg.sh>) → [gv_leg.py](<../scripts/gv_leg.py>) → [prism_validation.py](<../scripts/prism_validation.py>)。
未追跡の `.gv-verify/` 内の古いrunner/harnessは使わない。CLIは `scripts/gv-leg.sh --help`。

前提: Linux x86_64、Sway/swaymsg/Xwayland、対応するrender nodeとVulkan validation layer、**LWJGL 3.4.3** の Vulkan binding JAR（natives も 3.4.3 で揃える）、
**Cleanroom 0.7.11-alpha**（GLFW ではなく **SDL3**、ゲーム JVM は **Java 27**）の Prism profileとlibrary/asset cache。source instanceは読み取り専用で、隔離copyを使う。
既定のGPU名・PCI path・instance配置はこの検証機向けであり、他環境でそのまま動作する保証ではない。

```sh
scripts/gv-leg.sh <unique-leg> .gv-verify/jars/<tag> cohort amd 900
scripts/gv-leg.sh <different-leg> .gv-verify/jars/<tag> cohort intel 900
```

- mode: `plain` / `cohort` / `world` / `e2e` / `recipe`。recipeはRLCraft移行profileでresources/structures/scriptsも要求する。
  profileの内容が完全かは別途確認し、mode名・mod数だけで完全pack互換を主張しない。
- ウィンドウ方式は既定 X11。実プレイの native Wayland を再現する時は `FACET_LEG_WINDOW_SYSTEM=wayland`。
  manifest の要求値に加え、実ログの `FACET_SURFACE_WAYLAND` で確認する。
- 実設定を再現する時は `FACET_LEG_SEED_OPTIONS=/absolute/path/options.txt`。
  source は変更せず、隔離先へ初期値としてコピーし、manifest に source hash を保存する。
  後から `unicodeFont=true` にするだけでは、初期化時の言語・資源名割当順まで再現しない。
- **`world` は実プレイ標準**（2026-10-19の利用者指示で平坦fixtureから移行）。配布ワールド
  QMAGNET's Test Map（CurseForge project 71679 / file 2467609、`.facet-work/worlds/` に展開・来歴は同dirのREADME）を
  save `qmagnet` として持つclone instanceで走り、fixtureの `scene=world` がマップのspawnポーズ・描画距離18で撮影し、
  同マップのGL参照runから測った床で判定する（`facet$worldMapGate`）。instanceが無ければ
  `FACET_INSTANCE_COHORT` のcloneを作り `.facet-work/worlds/qmagnet` を `minecraft/saves/qmagnet` へコピーする。
- `FACET_ROOT` / `FACET_INSTANCE_COHORT` / `FACET_INSTANCE_WORLD` / `FACET_INSTANCE_E2E` / `FACET_INSTANCE_RECIPE`でcheckout/instanceを差し替える。
- **E2E-E 1.87.3（E2Eの上位集合）**: `FACET_E2E_PACK=e2ee scripts/gv-leg.sh <leg> <jars> e2e <gpu> 2400`。instance・staged jar・除外（FermiumBooterのjar名は先頭がbacktick）を一括で選ぶ（`gv_leg.py`の`E2E_PACKS`）。instanceの`mods`がほぼ空なのは正常: pack jarはleg時にstagedから入る。
- **sceneの前提を壊すpack modは隔離コピーから外せる**: `FACET_LEG_EXCLUDE_INSTANCE_MODS="'TipTheScales-*'"`
  （globをshell quoteで並べる）。隔離先からのみ外し、元instanceは変更しない。manifestの `instanceModExclusions` に残る。
  2026-11-02実測: SupersymmetryのTipTheScalesがVideo Settingsボタンに自前の画面
  （`com.blamejared.tipthescales.client.GuiNewVideoSettings`）を返し、fixtureの `videoSettings` sceneが前提
  （`GuiVideoSettings` であること）で落ちてGUI stageが判定不能だった。外すと scene が通り、判定が返る。
- **packの内容ディレクトリは必要なlegだけ運ぶ**: `FACET_LEG_COPY_PACK_DIRS=resources`（空白区切り、`scripts` /
  `schematics` / `structures` / `resources` のみ。既定では `recipe` だけが resources/structures/scripts を運ぶ）。
  `resources/` は ResourceLoader 系modがリソースパックとして読むフォルダで、packのGUI/メニュー画像・lang・ブロック
  テクスチャ上書きが入る。source instanceに無いディレクトリやharnessが知らない名前は起動前に拒否し、runが実際に
  運んだ数を result の `copyPackDirs` に残す（要求と実態の食い違いを合格にしない）。
  2026-11-02実測: 運ばないrun（leg `r10-gui3`）は `supersymmetry:menu_background/gui.png` の読込に失敗し、
  CustomBackgrounds が `GuiScreen.OPTIONS_BACKGROUND` をその画像へ差し替えているため、GuiVideoSettings の背景が
  ミッシングテクスチャの市松（48px）になった。rendererの拒否ではない。
- **Cleanroom Relauncher 構成（2026-10-29・テスターと同条件）**: 実プレイ報告の環境は「CurseForgeのForge profile +
  `!cleanroom-relauncher-*.jar`」。ForgeのcoremodがCleanroomを用意し、**2つ目のJVM**をCleanroomのclasspathで起動する。
  検証時の要点:
  - Prismが取り込んだだけのprofileは `patches/` を持たず、メタはlauncherの `meta/` にある。ハーネスは両方を解決し、未取得の
    ライブラリは `--fetch-missing-libraries` でprofile記録のSHA-1付きURLから取得する
  - **親（Forge）はJava 8**（launchwrapperがURLClassLoaderへキャストするため9+では即死）。子はrelauncherが
    `config/relauncher.json` の `targetJavaVersion` で用意する。Relauncherは0.7.14のMMC zipレイアウトに1.2.0以降が必要
  - `-Xmx` は親から子へ転送される。**`-D` の転送はRelauncherの版依存**（1.3.0では届かなかった）。ハーネスは隔離copyの
    `config/relauncher.json` の `args` に `-D` を書いて子へ届ける（原instanceは変更しない）。ヒープは `--memory` で
    明示する（既定は instance.cfg の MaxMemAlloc。旧固定2Gは10G要求のpackでload時OOMになり描画不良に見えた）
  - `selectedVersion` が0.6.xだとFacetは0.7系（SDL3/LWJGL 3.4.3）を要求して拒否する。ハーネスは実行前に警告する
  - launcher同梱JREが壊れている（`server/libjvm.so`欠落）とRelauncherのJava探索が例外で落ちる。`java/` の外へ退避してから実行する
- IntelはrunnerがMesaの `DRI_PRIME=pci-0000_00_02_0!` を設定する。それでも結果のnative device行とGPU gateを読む。
- 追加JVM引数は秒数の**後**へ1引数ずつ渡す（空白を含む値はquote）。同じキーを複数回書いた時の有効値も記録する。
- **ゲームは同時に1つ**。ハーネスのworktree共通 `game-slot/owner.pid` が直列化する。旧 `gpu.lock` のmkdir待ちを重ねない。
  `gv-leg.sh` が枠を待つのは `SLOT_WAIT`（`gv_leg.py`）秒までで、超えると `--slot-wait … expired` で失敗する。
  複数legを並べるときは枠待ちに任せず、前のjob/scriptの終了を待ってから次を起動する（2026-11-06 l13xaero-ref）。
  自分が起動していないゲームがある時は起動しない。lockを消して割り込まない。
- 同名legの出力が存在すれば拒否する。古い失敗を消さず別名で実行する。長いjobは管理ツールのbackground jobとしてIDを保持する。

## 5. 何をもって受入とするか

run内のprocess/fixture JSON・native device・提示PNG・artifact hashを**合わせて**読む。
wrapperのexit 0は、当該legについて実装された受入条件をすべて通った時だけ。**未較正はexit 2で、成功ではない**。
失敗・timeout・欠測・wrong GPU・hash不一致も成功ではない。全scene・全modの受入まで意味を広げない。

| 証拠 | 位置 |
|---|---|
| source/helper/JAR hash・argv/env・依存source | `.gv-verify/<leg>-manifest.json` |
| wrapperのaccepted・exitCode・問題 | `.gv-verify/<leg>-result.json` |
| runtimeのmod hash・effective JVM args・profile | `.gv-verify/<leg>-lock.json` |
| raw JVM exit / fixture / GPU / validation exit | `.gv-verify/run-<leg>/validation-process.json` |
| scene・camera・較正・画像verdict・計器 | `.gv-verify/run-<leg>/logs/facet-validation.json` |
| device行を含むconsole / 全logs / 画像 | `.gv-verify/run-<leg>/validation-console.log`, `logs/`, `screenshots/` |
| device bootstrapの全内容（status・reasons・extends・queue） | `.gv-verify/run-<leg>/logs/facet-vulkan-device.json` |

**device provenance（2026-11-18、item 375）**: probe退役で `logs/facet-capabilities.json` のwriterは消えた。
validation legのdevice記録は、同じrunが書く `logs/facet-vulkan-device.json` から読む（fixtureがtick 100で
`/facet vulkan` を実行し、reportとlive backendの一致を検査する）。`prism_validation.py` の `driver` は
`matched` / `openGl` / `loaderVersion` を報告書と同じ名前で写し、bootstrapが測らない `driverVersion` と
`vulkanDeviceCount` は `notInSource` で欠落と明示する。旧読み手は `deviceUUID` を探していたが、
bootstrapの綴りは `deviceUuid` で、UUID照合は成立していなかった。device列挙表はbenchmarkレポートに無い
（benchのrunはそのfileを書かない）。benchのdevice identityは `FACET_NATIVE_DEVICE`（name/uuid/GL UUID一致）・
同じ行のharness側parser（`nativeDeviceFromLauncher`。同じ証拠の別parserなので不一致が見える）・fixtureのGL renderer
文字列・pinned JAR hashで、driver **version** は取得できないので主張しない。

**profileを取るleg（JFR）はdumpを切る**。picture dumpは1枚あたり~340ms（1280x720の**GPU sync＋per-pixel変換＋PNG**）かかり、
1 legで13枚≈4.2秒＝client threadサンプルの**15%**を占めます（`readBackBlock`が最大のleafになる）。
これはレンダラのworkではなく証拠作成のコストなので、**JFR/profileのlegはハーネスファイルに `dumpPresentedImage=false` を書いて走らせ、
そのlegの`presentedImageVerdict`がFAILEDなのは想定どおり**と扱います。KPI/性能比較のlegはdumpを残してよい
（比較は**arm別中央値**で行い、数十枚のspikeは中央値を動かさない。平均は動くので使わない）。

**JFRは `-XX:StartFlightRecording` ではなく `FACET_LEG_JFR` で取る**（2026-11-03 実測）。
`-XX:` はJava 8 launcherとCleanroom relauncherの**両方**に届き、両方が同じファイルに書きます。launcherが最後に終了するので
**ゲームの記録をlauncherの記録（idle 2スレッド・Javaサンプル0）が上書き**します。leg `r45a-accept` の実測: 1031サンプルが
すべて `AWT-XAWT`/`process reaper`、`jdk.ExecutionSample` は0（client threadが描画中でも）。同じlegをattachで取り直した
`r45b-accept` は45秒で**client thread 1824サンプル**。使い方:

```sh
FACET_LEG_JFR="delay=120,duration=45,path=$PWD/.facet-work/<leg>.jfr" \
FACET_LEG_SEED_OPTIONS=$PWD/.facet-work/options/guiScale3.txt \
scripts/gv-leg.sh <fresh> .gv-verify/jars/<stage> world amd 240 <flags>
# 結果は .gv-verify/<leg>-result.json の jfrAttach（started/pid/command/output）に残る。
python3 .facet-work/jfr-top.py .facet-work/<leg>.jfr "Client thread" 1 40
```

`delay` はleg開始からの秒（fixtureのtick 400は約110秒、600は約167秒）。attachは`jcmd`をゲームJVMの`java`と同じディレクトリから
引くので、JDKを選ばない。記録できなかった場合は`jfrAttach.started=false`と理由が残り、空ファイルを「何も動いていなかった」と
読み違えません。

**warm窓だけをasync-profilerで取る**（2026-11-05、4回の空振りから）: 素の `world` legはtick 400前に終わるので、KPIと同じ
ハーネスファイルに `warmFromTick=400`・`warmToTick=600`・`holdUntilTick=620` を書く（gv-leg経由なら旧来の `-D` 形で渡しても翻訳される）。
fixtureが `FACET_WARM_WINDOW begin/end` を出すので、beginの行を待ってから `asprof -e itimer -i 1ms -d 10` を当てる
（`perf_event_paranoid=2` では `-e cpu` は空）。対象は**run dirをcwdに持つjavaのうちRSS最大**（relauncherが起こすJava 25の子。
Java 8の親や短命のhelperを拾うと空か `Process exited`）。実体は `scripts/warm-profile.sh LEG STAGE [gpu] [flags]`（参照側は `FACET_LEG_REFERENCE_RENDERER`）。

**world profileの`duration`は240秒が下限**（2026-11-03実測）: 188 modsの起動に約100秒かかり、240秒でようやく
`worldTicksAtEnd` 338–351。150秒ではharnessが `harnessExitCode=124` で落ちる（leg `r46a-gateoff`）。
warm窓（tick 400–600）のKPIを取るにはさらに長い`duration`が要る（240秒では`frameIntervalWarmP50Ms=-1`）。

**Intel**は `FACET_NATIVE_DEVICE name="Intel(R) UHD Graphics 630 (CFL GT2)"` と `gpuRequirementMet=true`。
`fixtureStatus=PASSED`でもVulkan validationが失敗すれば受入失敗。古いIntel resize legはまさにその例。
`validationClean=true`だけでも正しい絵は証明しない。図の対照・画像gateの適用範囲は [検証の罠](<verification-traps.md>)。

### loadingを観測する場合

- ハーネスファイルの `dumpLoadingProgress=true` はworld起動を要求した後、実際の`LoadingScreenRenderer`のswap直前で最大8回captureを要求する。
  `loading-progress-N`のproducer値と`pictureIdentity_loading-progress-N`のPNG・frame束縛・completionErrorを読む。要求だけで欠測を成功にしない。
- `probeLoadingProgress=true` を併用すると、world起動の直前に**制御された50%バー**も描く。
  `controlledProbe=true`の画像は自然なworld生成の数値進捗ではない。通常の起動は`progress=-1`でバーを要求しない。
- 前述captureを有効にして `resizeDuringLoading=true` を併用すると、自然な非空タイトルの最初のframeを対照として残し、2回目に一度だけresizeを要求する。
  サイズとcompositorへの要求は既存の`resizeTo` / `resizeViaCompositor`を使う。MC・GLFWサイズ、GUI scale、loadingScreenのidentity、実PNGを合わせて読む。
  成功した最終terrain画像だけで、途中のloading画像やresize過渡frameまで成功にしない。
- `dumpPresentedWorldLoadTick`は旧来の起動後client-tick sample。同期的world起動の内部はそのhandlerから観測できない。
  `currentScreen=GuiMainMenu`や`loadingScreen != null`だけでは、どのproducerが描画しているか分からない。
- これらは**追加の診断画像**で、terrain主gateのPASSEDとは別に評価する。loading中resizeやForge起動進捗の受入まで広げない。


## 6. 性能測定は画像受入と区別する

正典は **`scripts/gv-kpi.sh` → `scripts/gv_kpi.py`**（paired・hash固定・warm区間）。
`FACET_KPI_JARS`（そのHEADのbuildをstageしたディレクトリ、`build-provenance.json`必須）と
`FACET_KPI_REFERENCE`（対照JAR）を明示する。CLIは `gv-kpi.sh TAG [SECONDS=240] [共有-D...] [-- Facet専用-D...]`。

```sh
FACET_KPI_JARS=.gv-verify/jars/<tag> FACET_KPI_REFERENCE=<celeritas.jar> \
  FACET_KPI_REPS=3 scripts/gv-kpi.sh <unique-tag> 240
```

判定は `frameIntervalWarmP50Ms`（worldTicks 400..600）。fixtureは通常約200tickで終了するため、
**`holdUntilTick=620` を渡さないとwarm区間は空**（スクリプトが自動で付ける）。以下は自動で拒否される:
provenance/sha不一致、`warmSampleCount<50`、`worldTicksAtEnd<600`、両armのscene/camera/解像度/雲/pacing差、
3ペア未満、Facet専用flag（`--`以降）、fps上限・vsync。終了コードは 0=NOT_SLOWER / 1=SLOWER / 2=NO_SPEED_VERDICT。

**テスト系フラグは2026-11-20に単一化された**: 起動面は `-Dfacet.validation=true` のみ。細かいノブは
ゲームディレクトリの `facet-harness.properties` を `HarnessConfig` が読む（gv-leg の extra は旧 `-D` 形でも
書け、翻訳されてファイルに入る。prism_validation.py には `--harness-file` がある）。

周期presented dumpを止めるキーは **ハーネスファイルの `presentedDumpEvery=0`**。
`facet.validation.presentedDumpEvery`は（旧体系でも）実装されていない。旧`gv-notax-*`のeffective argsにもこの誤指定がある。
さらにframeDumpDir経由のdumpは別経路なので、必要なら **`frameDumpEvery=0`** も書く。
それでもfixtureの要求capture、presentReadback、validation、計器、world生成などの負荷が残る。**「全fixture税を除去」とは呼ばない**。

- **2つのビルドを比べるときは制御armを使う**（2026-10-21 追加）。`FACET_KPI_CONTROL_JARS=<固定ビルドのstage>` を渡すと、各repetitionが **candidate → celeritas → control** の順（偶数repは逆順）で走り、`medianControlRatio` が**同一arm・同一窓**の比として出る。参照armとの比は「Celeritasからどれだけ離れているか」を答えるが、**マシンドリフトは相殺しない**（別レンダラなので負荷応答が違う）。ビルド同士の優劣は control 比で判定する。control側のfixtureは再ビルドでbytesが変わるため同一性は要求せず、**窓の契約（warmFrom/To・サンプル数・完走）**で検証し、差は `inputs.controlFixtureDiffers` に記録する。
- **`java.util.function` のlambdaは確保されているとは限らない**（2026-10-21 実測）。`facet$mirror(b -> ...)` 形式の
  ホット変換を専用呼び出しに置き換えても比が動かなかったので単体で測った: lambda経由 0.6-1.2ns/call、
  直接呼び出し 0-0.2ns/call。**HotSpotのescape analysisが非脱出のlambdaを消しており、確保は起きていない**。
  JFRがそのlambdaフレームを数%と表示しても、それは**インラインした本体がそこで走っていた**という意味で、
  確保のコストではない。プロファイルの数%を見て「確保を消す」変更を入れ、比が動かない場合はこれを先に疑う。
- **分解能は負荷で変わる**（2026-10-21 追記）: 静穏時の3回は1.4ppだったが、負荷が動く時間帯の1回は**ペア内ばらつき4.5pp**だった。1.4ppは「静穏時の上限」であって保証ではない。負荷が動いたrunの中央値の差（2pp程度）は**判定不能**として扱い、変更の構造（仕事が増えたか減ったか）と併記する。
- **分解能の実測**（2026-10-21、同条件の3回の3ペア測定）: ペア内の比のばらつきは 1.4 / 2.5 / 4.8pp、
  3ペア中央値のrun間ばらつきは **1.4pp**（1.4928 / 1.4789 / 1.4811）。⇒ **中央値で約1-1.5%の差まで判別できる**。
  それ未満の改善は「測れない」ので、1%未満を狙う変更は**複数回の測定か、より大きな構造変更と同じ便に載せる**。
  逆に、JFRや自作bracketが示す数%の「ホットスポット」を修正して比が動かない場合、それは**その計器の分解能・帰属の問題**を
  先に疑う（このセッションで3件連続そうだった）。
- `FACET_KPI_LOAD_LIMIT`（既定2.0）は**下げて測定しない**。上げる場合は結果JSONに
  `environment.initialLoadAverage`/`loadLimit`/`guardBypassed` が残るので、その数値を根拠と一緒に書く。
  常駐負荷（ブラウザ等）はpaired交互順で両armから相殺されるが、**絶対msは床を引きずる**。絶対値の断定に使わない。
- 高速化の効果は同一jarの再測定では出ない。**変更前後で別stageを作り、同じ条件で測る**。
- warm/cold・tick/frame範囲・サンプル数を揃え、全frame interval、render bracket、tick、CPU/GPUを分ける。
- 平均・p50からp99を説明しない。別区間のGPU debug値をCPU p50から引き算しない。
- whole-runのtick合計にはstartupが含まれる。warm costやどのmod由来かは別に判別する。
- 画像受入を黙って無効化して性能を成功扱いしない。測定条件の異なるrunは明示的に別用途とする。

### フレームの先行深度（frames in flight）

facet は1つの queue に提出し、フレームの先行深度を**2つの独立な上限**で決める。

1. **コマンドスロット = 4**（`FrameSubmissionScheduler.FRAME_SLOTS`）。記録は常に次のスロットを取り、
   **そのスロット自身の前回提出が未完了の時だけ** `vkWaitForFences` で待つ。他のスロットは実行中でよい。
   資源の解放は「スロットのリセット」で行い、デバイス全体の待ちは通常フレーム経路に置かない。
   なおフレーム提出の fence は**スロット専用ではなく batch 共有 fence** で、スロット待ちはその batch に
   同居した非フレーム提出（upload バッチ等）の完了まで含む。深度を語るときは「4フレーム分のスロット」ではなく
   「4本のスロットと、そのスロットが指す batch の完了」と言うのが正確。
2. **swapchain 画像 = max(ドライバの最小, 3)**。`vkAcquireNextImageKHR` は空き画像が無い間ブロックするので、
   ここが実効的な流速制御になる。提示モードが MAILBOX/IMMEDIATE の時は `vkQueuePresentKHR` は待たず、
   FIFO の時は表示レートで待つ。

**フレーム画像（色・深度）は複製しない。** per-slot に複製するのはコマンドバッファ、fence、uniform の
スロット別オフセットとディスクリプタセット、frame arena、model segment である。
フレーム N と N+1 が同じ画像を書く順序は、**単一 queue の提出順**だけで担保されている。
したがって (a) 複数 queue に提出を分けた時点で、この前提は per-slot の画像複製を要求する。
(b) フレーム内セマフォ（`facet.vulkan.frameSemaphores`）は既定 off であり、有効化は順序の担保を
セマフォ側へ移す操作であって、深度を増やす操作ではない。

**async presenter**（`facet.vulkan.asyncPresent`、Windows は `HardwareProfileGates` が既定 off）は
バッチ提出・present blit・`vkQueuePresentKHR` をワーカーへ移し、ゲームスレッドは次の queue アクセスで join する。
買うのは「present のドライバ時間と次フレームの記録の重なり」であり、深度は増えない。

**深度は計測で決める。** 律速しているかを言う計器は `FACET_FRAME_BUDGET` の `slot` 列、
`FACET_VERIFY` の `frameSlotReuseWaits` / `slotWaitConfirms`、`FACET_BOUNDARY_SPLIT` の
`slotWaitMillisPerFrame`。**「slot が 0」は、同じビルドで深度を落とした対照脚が待ちを出す時にだけ
「待っていない」の証拠になる**（正の対照のない 0 は計器の不作動と区別できない）。

**入力遅延は測っていない。** 遅延を測る計器は存在しない（`FACET_FRAME_BUDGET` は CPU/GPU 分割のみ）。
深度の議論から入力遅延の主張はしない。必要になったら遅延計器を別項目として切る。

**深度の測定ノブ（項目393）。** 深度を振る A/B のためだけに2つのプロパティがある:
`facet.vulkan.frameSlots`（コマンドスロット数、1..4、既定 4）と
`facet.vulkan.swapchainImages`（swapchain 画像の希望数、1..4、既定 3。surface の min/max がなお優先する）。
どちらも未指定なら出荷構成と完全一致する。製品の既定を変えるためのものではない。

## 7. 終了と保全

自分のjobは結果を回収し、不要なら管理ツールで停止して終了を確認する。全javaをkillせず、他人のlockを消さない。
runnerは所有process groupの停止を扱うが、強制終了やネイティブcrash後は残存を確認する。

[gv-prune.py](<../scripts/gv-prune.py>)は**既定dry-run**。完了・較正・成功・provenanceと、別の原本のhashが揃った依存JARだけを整理する。
logs・crash・screenshots・framedump・config・options・worldは証拠/再現条件として残す。不明なrun、失敗run、sourceがない依存は触らない。

```sh
python3 scripts/gv-prune.py
# 表示と保存先を確認した後だけ:
python3 scripts/gv-prune.py --apply
```

ディスク空きがあるなら今回の監査のためだけに削除しない。古いpruneで失われた資料を「復元済み」とは主張しない。

## 効果の可視計測（影など、明るさの集計では見えないもの）

影の有無を「暗い画素の割合」で判定しない: 元から暗いテクスチャでは×0.2にしても閾値を跨がず、**効果があっても数字が動かない**（round 207で実際に誤判定した）。代わりに**効果そのものを可視化して数える**:

- フラグメントで係数を色として出力する（例: `fragColor.rgb = vec3(1.0 - shadow, 0.0, shadow)` ＝ lit=青 / shadowed=赤）
- 1 leg回して、画面の地形ピクセル数と shadowed 数を数える（実測例: 可視地形 48,319 (lit) + 5,048 (shadowed) ＝ **9.46%**、ライト設定により 16.4% も観測）
- デバッグ出力は**計測専用**であり、受入用jarには含めない（戻したことを`grep -c DEBUG`で確認してからビルドする）

この方式は「validation clean・カウンタが出る」とは独立に**効果が画面に出ているか**を測れる。

## 影の視覚受入と構図（round 210の知見）

qmagnetの標準view（壁面支配・yaw180/pitch10）では、**太陽の影が画面内の面に落ちにくい**ため、通常描画のスクリーンショットで影を明瞭に示せない（実測: 地形の9.46%は実際にshadowedだが、その大半は画面外/自己影）。構図を変えるにはハーネスファイルの `cameraX/Y/Z/Yaw/Pitch` が使えるが、**画像gateは基準pose専用**のため、poseを変えたlegは `INCONCLUSIVE`（判定不能）になる — つまり「見せるための構図」と「受入のgate」は両立しない。

そのため影の**機能有効性**は次の2点で示す:
1. **デバッグパレット**（係数を色で出力）で可視地形のうち何%がshadowedか（実測 9.46%、light設定により16.4%）
2. validation clean のまま**両GPU**で動くこと（AMD/Intel）+ コスト測定（p50 +10%）

通常描画での見栄えの受入は、**床が広く太陽が斜めの専用シーン**を用意してから行う（qmagnetの標準viewでは不可）。

### Prism からの手動起動（Cleanroom 0.7.11 + LWJGL 3.4.3）

1.12.2 のメタコンポーネント `org.lwjgl3 3.3.1` は依存として残り、Prism の画面からは削除できない。これを残したまま起動すると、
**3.3.1 の natives と 3.4.3 のクラス**が混ざり `MemoryUtil.ngetPageSize()` の `UnsatisfiedLinkError` で即死する（2026-10-22 実測）。

回避は **natives を 3.4.3 に固定する**こと。`~/.local/share/PrismLauncher/libraries/org/lwjgl/*/3.4.3/*-natives-linux*.jar`
を展開したディレクトリを作り、インスタンスの `instance.cfg` に次を入れる（Prism の UI なら「Java → JVM の引数」でも同じ）:

```
OverrideJavaArgs=true
JvmArgs=-Dorg.lwjgl.librarypath=<instance>/natives-3.4.3
```

`org.lwjgl.librarypath` は LWJGL が最初に探す場所なので、クラスパス上の 3.3.1 natives は読まれない。
検証ハーネス（`scripts/gv-leg.sh`）は自前でこの引数と `FACET_LEG_LWJGL_VULKAN` を渡すため、この設定に依存しない。

#### 手動起動で白画面になる場合（実測 2026-10-22）

`FACET_WINDOW_RENDERER failed: ... NoClassDefFoundError: org/lwjgl/vulkan/VkDebugUtilsMessengerCallbackEXTI` が出て
白画面になるのは、Prism の classpath に **LWJGL Vulkan モジュールが入っていない**ため（検証ハーネスは `FACET_LEG_LWJGL_VULKAN`
で自前に入れるので気づかない）。インスタンス側の `java-facet.sh` が `-cp` の値に `libs/lwjgl-vulkan-3.4.3.jar` を
追記し、`-Dorg.lwjgl.librarypath` で 3.4.3 natives を指す。Prism の「Javaのパス」にこのスクリプトを指定する。


これより後ろにあった 2026-10-22〜11-04 の調査日誌（Wayland/SDL のクラッシュ解析、fullscreen、fps300 KPI の内訳、
JFR・frame budget の各回の数値）は 2026-11-06 に削除した。結論は現行コードと [plan.md](<plan.md>) にあり、
生の記録は git 履歴（`git log -- docs/development.md`）にある。現在の判定として読み戻さない。
