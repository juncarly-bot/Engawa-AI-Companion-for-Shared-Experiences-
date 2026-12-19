import os, subprocess
os.makedirs("/content/psm_teacher", exist_ok=True)
print(subprocess.run(["bash","-lc","free -h; nproc; df -h /content | tail -1"], capture_output=True, text=True).stdout)
print("DIR OK", os.path.isdir("/content/psm_teacher"))
