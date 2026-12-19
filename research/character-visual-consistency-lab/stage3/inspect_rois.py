from pathlib import Path
import numpy as np
from scipy.ndimage import label,find_objects
for p in sorted(Path('.build').glob('*.original')):
 a=np.fromfile(p,'uint8').reshape(512,512,4).astype(int)
 r,g,b=a[237:275,280:345,:3].transpose(2,0,1)
 ids,n=label((g<115)|((r-g>63)&(g<170)),np.ones((3,3)))
 print(p.stem,' '.join(f'{i.start+280},{j.start+237},{i.stop+280},{j.stop+237}' for j,i in find_objects(ids) if (i.stop-i.start)>4))
