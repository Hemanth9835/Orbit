"""Summarize measured RAM for restricted ORBIT voice tests without exporting transcripts."""
import csv
import json
import statistics
import sys
from pathlib import Path

def summarize(folder):
    events=[json.loads(line) for line in (folder/'watch.jsonl').read_text().splitlines() if line.strip()]
    with (folder/'device_ram.csv').open() as f:
        device=[{k:float(v) for k,v in row.items() if v} for row in csv.DictReader(f)]
    rows=[]
    def window(name,start,end):
        def values(source,key):
            return [x[key] for x in source if start<=x['at_s']<end and key in x]
        pss=values(events,'pss_mib')
        rss=values(device,'VmRSS')
        avail=values(device,'MemAvailable')
        cpu=values(events,'cpu_pct')
        rows.append([name,round(start,2),round(end,2),len(pss),round(statistics.mean(pss),1) if pss else '',
                     max(pss,default=''),max(rss,default=''),min(avail,default=''),
                     round(statistics.mean(cpu),1) if cpu else ''])
    last=max(device[-1]['at_s'],events[-1]['at_s'])+.01
    active=None
    after=None
    route='unknown'
    turn=None
    for e in events:
        t=e['at_s']
        tag=e.get('tag')
        if tag=='VOICE_TEST_START':
            if active is None:
                start = device[0]['at_s'] if after is None else after
                if start < t: window('Idle' if after is None else 'Between sessions',start,t)
            turn=None
            route='unknown'
            active=t
        elif tag=='WHISPER_FINAL':
            turn=max(active or 0,t-float(e.get('audioSec',0))-float(e.get('decode','0').removesuffix('ms'))/1000)
        elif tag=='VOICE_ROUTE':
            route=e.get('kind','unknown')
        elif tag=='VOICE_PLAYBACK' and e.get('state')=='done' and turn is not None:
            window(route,turn,t)
            turn=None
        elif tag=='VOICE_TEST_END' and active is not None:
            window('Full session',active,t)
            active=None
            after=t
    if active is None and after is not None: window('After hangup',after,last)
    elif active is not None: window('In progress',active,last)
    with (folder/'ram_summary.csv').open('w',newline='') as f:
        csv.writer(f).writerows([['phase','start_s','end_s','pss_samples','mean_pss_MiB','peak_pss_MiB','peak_rss_MiB','min_device_available_MiB','mean_cpu_pct'],*rows])
    for row in rows: print(*row)

if __name__=='__main__':
    summarize(Path(sys.argv[1]))
