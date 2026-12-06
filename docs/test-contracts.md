# テスト契約方針（issue #451）

## 原則

新規の契約テストは、本番コードを**実行して**合否を判定する形を既定とする
（純粋関数の呼び出し、状態機械・カウンタ・深度カウンタ等の実オブジェクト操作、
モック／フェイク越しの呼び出し）。ソース文字列の `contains` / `indexOf` だけで
合否を判定する grep テストを新規に書かない。

## grep が許される例外（構造制約のみ）

次に限ってソース形状のピンを残してよい。その場合、テストのコメントに
「なぜ実行では検証できないか」を書くこと。

- パッチ表・禁止識別子の不在など、**構造そのものが契約**である検査
- デバイス／ワールドが無いと到達できない呼び出し席の**配線順序**のピン
  （到達可能な部分は実行テストに切り出すこと）

## 移行の進め方

- 重要契約（DeviceLost 系・BugHunt 系・Bh09 等）から段階的に移行する。
- 移行したテストは、旧 grep ピンのうち実行で置き換えた部分を削除し、
  残した構造ピンは例外として明示する。
- 実績: `BugHunt10FixContractTest` の BH10-2/BH10-5 信号は
  `FramePassTimings` のブラケットを実際に開閉して検証する形へ移行済み
  （2026-12-06）。`DeviceLostRobustnessTest` の settle 規則と
  `Bh09LateScissorRemovalContractTest` のカウンタは元から実行テストであり、
  残りは配線順序の構造ピンとして上記例外に分類する。
- 実績（第2段、2026-12-06）: `Bh09LateScissorRemovalContractTest` の draw
  適用席は、席が委譲する純粋関数 `Lane2ImmediateRecorder.facet$viewportScissorRect`
  を直接実行する形へ移行（scissor 無効で開いたグループは無クリップで届く等）。
  席から関数へグループ自身のキャプチャを渡す配線だけが構造ピンとして残る
  （席は実フレームのコマンドバッファへ vkCmd を発行するためデバイス必須）。
  `BugHunt7FixContractTest` は BH7-3 の fan-out ヘルパ
  `FacetTerrainDriver.requeueFaceNeighbours` と census 行を素のドライバで
  実実行化し、BH7-2 の例外ガードの grep ピンは行動テストが既に担うため削除。
  fill 席と vanish/appear 分岐は実 World 必須のため構造例外（理由はテスト側に
  明記）。`BugHunt6FixContractTest` は rollback ヘルパ `closePartlyBuilt` を
  実実行化し、残りは VkDevice 上の生成呼び出しの失敗そのものが対象のため
  構造例外。`DeviceLostRobustnessTest` の no-backend 席は forge122 の
  `FacetNativeDrawNoBackendTest` が実実行済みで、stall／live-refusal 分岐は
  実 `VulkanBackendAdapter`（デバイス必須）を要するため構造例外のまま。
