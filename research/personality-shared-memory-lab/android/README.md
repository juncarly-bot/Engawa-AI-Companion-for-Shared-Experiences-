# android/ — 純 Java 17 移植候補（研究用・製品未接続）

`src/dev/engawa/psm/` に Android 統合準備のための純 Java 候補を置く。外部依存なし、JDK 17 標準ライブラリのみ、Android の API 34+ で利用可能な API のみ。

- `MemoryCard.java`: L0–L6 レコードとメタデータ、ピン不変条件
- `ForgettingPolicy.java`: hybrid adaptive retention、層別 archive、pinned 保護、`touch()` は confidence を変えない
- `DeletionGuard.java`: 削除世代 + tombstone（ID/event/本文ハッシュのみ）+ replay 拒否
- `HumorGuard.java`: 安全ゲート、内輪ネタ状態、7 日クールダウン/14 日休止、沈黙=unknown、明示拒否、削除フック
- `BoundedEmotion.java`: 高速/低速 2 層 + 飽和インパルス + 有界減衰、既存身体キュー語彙
- `PrototypeSelfTest.java`: 依存ゼロ自己テスト 25 checks

## 実行

```powershell
$OUT = "$env:LOCALAPPDATA\Temp\opencode\psm-java-classes"
New-Item -ItemType Directory -Force $OUT | Out-Null
$files = Get-ChildItem src -Recurse -Filter *.java | ForEach-Object FullName
& "$env:JAVA_HOME\bin\javac.exe" -encoding UTF-8 -d $OUT $files
& "$env:JAVA_HOME\bin\java.exe" -cp $OUT dev.engawa.psm.PrototypeSelfTest
# => ALL JAVA PROTOTYPE TESTS PASSED (25 checks)
```

詳細な製品クラスとの対応・フラグ・削除契約は `../ANDROID_INTEGRATION_HANDOFF.md` を参照。生成物（`.class`）はコミットしない。
