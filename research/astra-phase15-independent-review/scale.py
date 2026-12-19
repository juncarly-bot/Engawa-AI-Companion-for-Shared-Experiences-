import subprocess,resource,sys
if len(sys.argv)>1:
 print(subprocess.check_output(['java','-Xmx2400m','-cp','.build/classes','Probe',sys.argv[1]],text=True).strip(),resource.getrusage(resource.RUSAGE_CHILDREN).ru_maxrss,sep=',')
else:
 print('insert_attempts,p50_ms,p95_ms,correct,wrong,hold,hot,cold,peak_RSS_KiB',flush=True)
 for n in (1000,10000,100000):subprocess.run([sys.executable,__file__,str(n)],check=True)
