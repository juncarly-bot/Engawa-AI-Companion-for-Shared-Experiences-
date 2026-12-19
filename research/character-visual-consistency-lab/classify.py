import csv
from pathlib import Path
entries=list(csv.DictReader(open('assets.csv')))
with open('triage.csv','w') as f:
 w=csv.writer(f,lineterminator='\n')
 w.writerow(['path','use','exactDuplicateOf','manualCheck'])
 seen={}
 for e in entries:
  p=e['path'];n=Path(p).stem
  if '/layers/' in p:
   mode='effect-only'
   if n in ('blink','talk_large','talk_small','body_lean_back','body_lean_forward'):mode='whole-figure'
   if n in ('eyes_normal','angry_brow','smile_eyes','tear_eyes','surprise_eyes'):mode='contains-hair'
   if n.startswith('pupil_'):mode='registration-required'
   if n.startswith(('ear_','hair_','arm_')):mode='check-seam'
  elif '/expressions/' in p:
   mode='base' if n=='idle' else 'static-proof' if n in 'angry blink curious confused pout smug talk_large talk_small'.split() else 'pending'
  else:mode='keep-original'
  risk='edge-contact' if int(e['edgePx']) else 'check-profile' if n in ('hide_edge','peek_edge','peek','skeptical') else 'occlusion' if n in ('cover_eyes','hide','peek_fingers','wipe_tears','tea_sip') else 'review'
  w.writerow([p,mode,seen.get(e['sha256'],''),risk])
  seen.setdefault(e['sha256'],p)
