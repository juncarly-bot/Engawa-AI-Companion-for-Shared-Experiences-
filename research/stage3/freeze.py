"""Hash a self-contained, offline model submission. Keep the receipt outside it."""
import hashlib,json,sys
from pathlib import Path
def receipt(root):
    root=Path(root)
    if root.is_symlink() or not root.is_dir():raise ValueError('real directory required')
    files={}
    for p in sorted(root.rglob('*')):
        if p.is_symlink() or not(p.is_dir() or p.is_file()):raise ValueError('special file')
        if p.is_file():
            with p.open('rb') as f:files[p.relative_to(root).as_posix()]=hashlib.file_digest(f,'sha256').hexdigest()
    if not {'config.json','run.sh','requirements.lock'}<=files.keys():raise ValueError('missing entry point/config/lock')
    payload=json.dumps(files,sort_keys=True,separators=(',',':')).encode()
    return dict(sha256=hashlib.sha256(payload).hexdigest(),files=files)
if __name__=='__main__':
    r=receipt(sys.argv[1])
    if len(sys.argv)==3:
        if r!=json.loads(Path(sys.argv[2]).read_text()):raise SystemExit('submission differs')
        print('verified',r['sha256'])
    else:print(json.dumps(r,indent=2))
