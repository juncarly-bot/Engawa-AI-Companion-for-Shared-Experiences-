import os, subprocess, sys, time
print("parallel start", time.strftime("%H:%M:%S"), flush=True)
fa = open("/content/asr_run.log", "w")
p = subprocess.Popen([sys.executable, "/content/s7_asr.py"], stdout=fa, stderr=subprocess.STDOUT)
env = dict(os.environ); env["S7_INT_ONLY"] = "realtime"
fi = open("/content/int_rt_run.log", "w")
r = subprocess.run([sys.executable, "/content/s7_integrated.py"], env=env, stdout=fi, stderr=subprocess.STDOUT)
fi.close()
rc = p.wait(); fa.close()
print("PARALLEL DONE", time.strftime("%H:%M:%S"), "asr_rc", rc, "int_rt_rc", r.returncode, flush=True)
print("--- int rt tail ---"); print(open("/content/int_rt_run.log", encoding="utf-8", errors="ignore").read()[-1200:])
print("--- asr tail ---"); print(open("/content/asr_run.log", encoding="utf-8", errors="ignore").read()[-1500:])
