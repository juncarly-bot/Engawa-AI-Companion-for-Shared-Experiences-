"""Offline, synthetic Japanese listening comparison. No user audio, no network."""
import argparse
import pathlib
import re
import subprocess
import tempfile
import time
import wave
import numpy as np
import pyopenjtalk
from scipy.signal import resample_poly


def distance(reference, decoded):
    row = list(range(len(decoded)+1))
    for i, a in enumerate(reference, 1):
        nxt = [i]
        for j, b in enumerate(decoded, 1):
            nxt.append(min(row[j]+1, nxt[-1]+1, row[j-1]+(a!=b)))
        row = nxt
    return row[-1]


def normalize(s):
    return re.sub(r"[\s、。！？!?,.]", "", s)


def sample(line, speed):
    audio, rate = pyopenjtalk.tts(line, speed=speed)
    return resample_poly(audio, 16000, rate).astype(np.float32)/32768


def clips():
    quiet=np.zeros(3200,dtype=np.float32)
    a="青い鍵は机の上にあります。"
    b="今度こそ勝てそうですね。"
    first,second=sample(a,1),sample(b,1.15)
    yield "clean",a,np.r_[quiet,first,quiet]
    yield "turns",a+b,np.r_[first,quiet,second]
    t=np.arange(len(second))/16000
    tones=sum(np.sin(t*2*np.pi*f) for f in (220,330,440))*.022
    yield "chord",b,np.r_[quiet,second+tones,quiet]
    yield "sad","少し寂しくなりますね。",sample("少し寂しくなりますね。",.96)
    yield "silence","",np.zeros(64000)
    yield "effect","",np.r_[quiet,np.random.default_rng(1).normal(0,.18,3200),quiet]


def main():
    p=argparse.ArgumentParser()
    p.add_argument("model",type=pathlib.Path)
    p.add_argument("--whisper",type=pathlib.Path)
    args=p.parse_args()
    if not args.whisper:
        import sherpa_onnx
        engine=sherpa_onnx.OfflineRecognizer.from_sense_voice(
            model=str(args.model/"model.int8.onnx"),tokens=str(args.model/"tokens.txt"),
            language="ja",num_threads=2)
    errors=chars=0
    for name,ref,pcm in clips():
        pcm=np.clip(pcm,-1,.9999).astype(np.float32)
        tag=""
        with tempfile.TemporaryDirectory() as d:
            path=d+"/clip.wav"
            with wave.open(path,"wb") as w:
                w.setparams((1,2,16000,0,"NONE",""))
                w.writeframes((pcm*32768).astype("<i2").tobytes())
            start=time.monotonic()
            if args.whisper:
                decoded=subprocess.check_output([str(args.whisper),"-m",str(args.model),
                    "-f",path,"-l","ja","-t","2","-nt","-np"],text=True).strip()
            else:
                stream=engine.create_stream()
                stream.accept_waveform(16000,pcm)
                engine.decode_stream(stream)
                decoded=stream.result.text
                tag=stream.result.event
            elapsed=time.monotonic()-start
        n=len(normalize(ref))
        edits=distance(normalize(ref),normalize(decoded))
        if n:
            errors+=edits
            chars+=n
        print(name,round(len(pcm)/16000,2),round(elapsed,3),tag,decoded,edits,n,flush=True)
    print("CER (speech cases only)",errors,chars,errors/chars)


if __name__=="__main__":
    main()
