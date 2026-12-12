"""ESC-50 excerpt evaluation. No audio is saved. See AUDIO_EVALUATION.md for credits."""
import csv, io, wave, urllib.request, hashlib
import numpy as np
from ai_edge_litert.interpreter import Interpreter
import sys
BASE='https://raw.githubusercontent.com/karolpiczak/ESC-50/33c8ce9eb2cf0b1c2f8bcf322eb349b6be34dbb6/'
def fetch(path):
    with urllib.request.urlopen(BASE+path,timeout=30) as resp:return resp.read()

net=Interpreter(model_path=sys.argv[1],num_threads=1)
net.allocate_tensors()
groups={'laughing':range(13,19),'crying_baby':[19,20],'footsteps':[48],
        'clapping':[62],'dog':[67,68,69,81,103,106],'rain':[277,280,282,283,301]}
totals=[[0,0,0],[0,0,0]]
counts=dict.fromkeys(groups,0)
for row in csv.DictReader(fetch('meta/esc50.csv').decode().splitlines()):
    label=row['category']
    if row["fold"]!=(sys.argv[2] if len(sys.argv)>2 else "1"):continue
    if label not in groups or counts[label]>=3:continue
    raw=fetch('audio/'+row['filename'])
    with wave.open(io.BytesIO(raw)) as f:
        assert f.getnchannels()==1 and f.getsampwidth()==2
        signal=np.frombuffer(f.readframes(f.getnframes()),'<i2')/32768.
        pcm=np.interp(np.arange(80000)*f.getframerate()/16000,np.arange(len(signal)),signal).astype('float32')
    predictions=[set(),set()]
    history={}
    for end in range(16000,80001,16000):
        net.set_tensor(net.get_input_details()[0]['index'],pcm[end-15600:end])
        net.invoke()
        scores=net.get_tensor(net.get_output_details()[0]['index'])[0]
        for name,idx in groups.items():
            raw_score=max(scores[list(idx)])
            if raw_score<.16:
                history.pop(name,None)
                continue
            old=history.get(name)
            value=raw_score if old is None else old*.32+raw_score*.68
            for index,(single,continuous) in enumerate([(.56,.29),(.38,.21)]):
                if value>=single or old is not None and value>=continuous:predictions[index].add(name)
            history[name]=value
    for total,predicted in zip(totals,predictions):
        total[0]+=int(label in predicted)
        total[1]+=len(predicted-{label})
        total[2]+=int(label not in predicted)
    print(row['filename'],hashlib.sha256(raw).hexdigest(),label,[sorted(x) for x in predictions],flush=True)
    counts[label]+=1
print(counts,'TP FP FN',totals)
