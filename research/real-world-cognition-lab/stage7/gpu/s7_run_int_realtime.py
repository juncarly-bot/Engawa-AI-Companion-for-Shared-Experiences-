import os, sys
os.environ["S7_INT_ONLY"] = "realtime"
src = open("/content/s7_integrated.py", encoding="utf-8").read()
exec(compile(src, "/content/s7_integrated.py", "exec"), {"__name__": "__main__", "__file__": "/content/s7_integrated.py"})
