"""Isolated, sequential CPU probes. Supply the four pinned files in COG_DATA."""
import os, json, time, subprocess, wave, sys, threading
from pathlib import Path
data=Path(os.environ.get('COG_DATA','.'))
def yam():
    import numpy as np
    from ai_edge_litert.interpreter import Interpreter
    model=Interpreter(model_path=str(data/'yam.tflite'),num_threads=1)
    model.allocate_tensors()
    with wave.open(str(data/'ja.wav')) as w:
        assert (w.getframerate(),w.getnchannels(),w.getsampwidth())==(16000,1,2)
        pcm=np.frombuffer(w.readframes(w.getnframes()),dtype='<i2').astype('float32')/32768
    for name,signal in [('ja',pcm),('zero',np.zeros_like(pcm))]:
        values=[]
        for start in range(0,len(signal)-15599,15600):
            model.set_tensor(model.get_input_details()[0]['index'],signal[start:start+15600])
            before=time.monotonic()
            model.invoke()
            ms=(time.monotonic()-before)*1000
            scores=model.get_tensor(model.get_output_details()[0]['index'])[0]
            assert len(scores)==521
            values.append((round(float(scores[0]),3),round(ms,2)))
        print(name,'(speech score,ms)',values)

def compare():
    tests=[('爆発音だけ。映像なし','wait'),('画面に勝利、歓声。同時にユーザーが話している','react'),
           ('ユーザーが今の感想を聞いた。会話は止まった','speak')]
    for text,expected in tests:
        q='情報不足はwait、ユーザー発話中はreact、質問されたらspeak。次の場面の行動をJSON {"action":"選択肢"} だけで回答。'+text+' /no_think'
        if 'few' in sys.argv:
            q='Return one JSON object only. No markdown. Choose wait (insufficient evidence), react (viewer talking), speak (respond to a question).\n音のみ。不明 => {"action":"wait"}\n人が発話中 => {"action":"react"}\n感想を尋ねられた => {"action":"speak"}\n'+text+' => /no_think'
        prompt='<|im_start|>user\n'+q+'<|im_end|>\n<|im_start|>assistant\n<think>\n\n</think>\n\n'
        for engine,cmd in [
            ('llama',['llama-simple','-m',str(data/'qwen.gguf'),'-ngl','0','-n','64',prompt]),
            ('litert',['litert-lm','run',str(data/'qwen.litertlm'),'--backend','cpu','--cpu-thread-count','4','--no-template','--max-num-tokens','256','--top-k','1','--prompt',prompt])]:
            before=time.monotonic()
            p=subprocess.Popen(cmd,stdout=subprocess.PIPE,stderr=subprocess.DEVNULL,text=True)
            peak=[0]
            def sample():
                while p.poll() is None:
                    try:
                        for line in Path(f'/proc/{p.pid}/status').read_text().splitlines():
                            if line.startswith('VmRSS:'):peak[0]=max(peak[0],int(line.split()[1]))
                    except OSError:
                        break
                    time.sleep(.02)
            monitor=threading.Thread(target=sample)
            monitor.start()
            try:
                output=p.communicate(timeout=90)[0].removeprefix(prompt).strip()
            except subprocess.TimeoutExpired:
                p.kill();p.wait();output='timeout'
            monitor.join()
            try:
                action=json.loads(output)['action']
            except (ValueError,KeyError,TypeError):
                action=None
            print(engine,expected,p.returncode,round(time.monotonic()-before,3),peak[0],"KiB",action,repr(output[-140:]),flush=True)

if __name__=='__main__':
    if 'yam' in sys.argv:yam()
    if 'lm' in sys.argv:compare()
