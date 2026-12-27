"""Sample Android available memory alongside an active orbit_stt --watch session."""
import csv
import json
import re
import subprocess
import sys
import time
from datetime import datetime
from pathlib import Path

def fields(text):
    return {key: round(int(kb)/1024,1) for key,kb in re.findall(
        r"(?m)^(MemTotal|MemAvailable|SwapTotal|SwapFree|VmRSS):\s+(\d+) kB",text)}

def main(folder,adb,serial):
    out=Path(folder)
    session=json.loads((out/"session.json").read_text())
    pid=int(session["pid"])
    started=datetime.fromisoformat(session["started"]).timestamp()
    with (out/"device_ram.csv").open("x",newline="") as stream:
        writer=csv.DictWriter(stream,fieldnames=["at_s","MemTotal","MemAvailable","SwapTotal","SwapFree","VmRSS"])
        writer.writeheader()
        while not (out/"STOP").exists() and time.time()-started<1800:
            sample=subprocess.run([adb,"-s",serial,"shell",f"cat /proc/meminfo /proc/{pid}/status"],
                capture_output=True,timeout=8,text=True)
            row=fields(sample.stdout)
            if "MemAvailable" not in row:
                break
            writer.writerow(dict(at_s=round(time.time()-started,2),**row))
            stream.flush()
            time.sleep(1)

if __name__=="__main__":
    main(*sys.argv[1:])
