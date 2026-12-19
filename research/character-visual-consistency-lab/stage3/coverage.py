import csv,json
from collections import Counter
clips=json.load(open('../../embodied-intelligence-lab/ANIMATION_CATALOG.json'))
assets={x['path']:x for x in csv.DictReader(open('../triage.csv'))}
frames=Counter(f['path'] for c in clips for f in c['frames'])
assert len({c['id'] for c in clips})==53 and sum(frames.values())==190
assert frames.keys()<=assets.keys()
with open('pose_audit.csv','w') as fp:
 w=csv.writer(fp,lineterminator='\n')
 w.writerow(('path','refs','region','occlusion','eligibility'))
 for path,meta in assets.items():
  frontal='/expressions/'in path
  w.writerow([path,frames[path],'226,153,390,266' if frontal else 'unknown',
    'baked' if frontal else meta['manualCheck'],'offline only' if frontal else 'original'])
print('53 unique IDs, 190 references,',len(frames),'distinct assets used')
