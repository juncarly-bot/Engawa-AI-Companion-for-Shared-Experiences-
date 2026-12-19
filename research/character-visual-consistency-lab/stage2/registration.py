"""Coverage and exclusion register. No playback or motion synthesis."""
import csv,json
from pathlib import Path
clips=json.loads(Path('../../embodied-intelligence-lab/ANIMATION_CATALOG.json').read_text())
assert len(set(x['id'] for x in clips))==53
source={r['path']:r for r in csv.DictReader(open('../triage.csv'))}
with open('registration.csv','w') as f:
 w=csv.writer(f,lineterminator='\n')
 w.writerow(['id','pack','references','frontalReferences','unregisteredReferences','manualReview','status'])
 for clip in clips:
  frames=[z['path']for z in clip['frames']]
  front=[p for p in frames if p.startswith('webp512/expressions/')]
  unknown=[p for p in frames if p not in front]
  risks=sorted(set(source[p]['manualCheck'] for p in unknown))
  w.writerow([clip['id'],clip['pack'],len(frames),len(front),len(unknown),'|'.join(risks),'needs pose review' if unknown else 'frontal review'])
