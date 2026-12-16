# Engawa 自律人格エンジン研究 ランタイム切断後の復元・再開手順

Colab ランタイムが切断・リセットされた場合、以下の手順で Google Drive の最新世代バックアップから完全に研究環境を復元できます。

## 1. Google Drive のマウント（Colab セル）

```python
from google.colab import drive
drive.mount('/content/drive')
```

## 2. 最新世代バックアップの確認

```bash
ls -lt /content/drive/MyDrive/engawa_research_backup/
tail -n 5 /content/drive/MyDrive/engawa_research_backup/BACKUP_INDEX.jsonl
```

## 3. SHA-256 整合性検証と Git Bundle からの完全復元

`<GEN_DIR>` を最新世代ディレクトリ（例：`phase3_v3_20261215T160000Z_<sha>`）に置き換えて実行します。

```bash
GEN_DIR="/content/drive/MyDrive/engawa_research_backup/<GEN_DIR>"

# 1) SHA-256 整合性検証
python3 - << 'EOF'
import hashlib, json
from pathlib import Path
import os

gen_dir = Path(os.environ["GEN_DIR"])
manifest = json.loads((gen_dir / "manifest_sha256.json").read_text(encoding="utf-8"))
for fname, info in manifest["artifacts"].items():
    h = hashlib.sha256((gen_dir / fname).read_bytes()).hexdigest()
    assert h == info["sha256"], f"MISMATCH: {fname}"
    print(f"OK {fname}: {h[:16]}... ({info['size_bytes']:,} bytes)")
EOF

# 2) Git bundle からローカルリポジトリを再構築
BUNDLE=$(ls "$GEN_DIR"/*.bundle | head -n 1)
rm -rf /content/engawa
git clone -b research/autonomous-engine "$BUNDLE" /content/engawa
cd /content/engawa
git remote set-url origin https://github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-.git
git log -n 5 --oneline
```

## 4. 未コミット中間成果（長時間実験チェックポイント等）の復元

最適化途中データ（Optuna SQLite DB 等）は `/content/drive/MyDrive/engawa_research_backup/live_checkpoints/` にリアルタイム保存されます。必要に応じて研究ディレクトリへコピーして再開してください。

```bash
cp -r /content/drive/MyDrive/engawa_research_backup/live_checkpoints/* \
  /content/engawa/research/autonomous-engine/results/ 2>/dev/null || true
```

## 5. GitHub への Push（GITHUB_TOKEN が Colab Secrets にある場合）

トークンを画面・ログ・ファイルに出力せず、環境変数または Colab Secrets 経由でのみ認証してください。

```python
from google.colab import userdata
import subprocess

tok = userdata.get("GITHUB_TOKEN").strip()
url = f"https://x-access-token:{tok}@github.com/kizoku777/Engawa-AI-Companion-for-Shared-Experiences-.git"
subprocess.run(["git", "-C", "/content/engawa", "push", url, "research/autonomous-engine"], check=True)
```
