#!/usr/bin/env python3
"""Read one isolated JVM's saved files and write numeric, phase-aligned ZGC and memory TSVs."""
import argparse, csv, re
from bisect import bisect_right
from pathlib import Path
from statistics import median

M = 1024**2
STAMP = re.compile(r'^\[(\d+)ms\]\s*(?:\[[^\]]+\]\s*)*(.*)$')
CYCLE = re.compile(r'GC\((\d+)\) (Major|Minor) Collection \((.+?)\)(?: (\d+)M\(\d+%\)->(\d+)M\(\d+%\) ([\d.]+)s)?$')
PAUSE = re.compile(r'GC\((\d+)\) [yYoO]: Pause .+ ([\d.]+)ms$')
STALL = re.compile(r'Allocation Stall \((.*)\) ([\d.]+)ms$')
LABEL = re.compile(r'(?:menu|baseline|histo|histogram|hist|(?:p\d+-)?(?:entry|move|flat|first|check|orbit|back|depth|off|warm|confirm|shot|hud|save|heap|exit|menu|quit|cut|cycle|reload|close|end))$')
ACTIONS = 'refs export cancel flight pose dim idle launch waitworld move open orbit cut check close shot save gc cycle reload leave quit'.split()
MAP = {'pose','open','orbit','cut','cycle','check'}
ZERO = 'bufferNear bufferTiles cols nearKept backlog specialsQueue workers regions textureCount pendingIO broken'.split()

def rows(path):
    with path.open() as f:
        yield from csv.DictReader(f, delimiter='\t')

def write(path, records):
    with path.open('w') as f:
        writer = csv.DictWriter(f, fieldnames=records[0], delimiter='\t', lineterminator='\n')
        writer.writeheader()
        writer.writerows(records)

def trace(path):
    # Overlapping minor and major cycles require independent ID bookkeeping.
    starts, ended, explicit = {}, {}, set()
    pauses, stalls = [], []
    first, last = None, 0
    with path.open(errors='replace') as f:
        for line in f:
            match = STAMP.match(line.rstrip())
            if not match: continue
            t, msg = int(match[1]), match[2]
            if first is None: first = t
            last = max(last,t)
            if c := CYCLE.fullmatch(msg):
                k, kind, reason, before, after, secs = c.groups()
                if reason in ('System.gc()', 'Diagnostic Command', 'Heap Dump', 'Heap Inspection Initiated GC', 'Heap Dump Initiated GC'): explicit.add(k)
                if secs is None: starts[k] = t
                else:
                    ms = round(float(secs)*1000,3)
                    ended[k] = (t,kind,ms,int(after))
                    starts.setdefault(k,t-ms)
            elif p := PAUSE.fullmatch(msg): pauses.append((t,p[1],float(p[2])))
            elif s := STALL.fullmatch(msg): stalls.append((t,s[1]=='Client thread',float(s[2])))
    if not starts: raise ValueError('Expected JVM 25 ZGC with timemillis decorations and full GC records')
    windows = [(starts[k],ended[k][0] if k in ended else last) for k in explicit]
    return first,last,starts,ended,explicit,windows,pauses,stalls

def nmt_samples(directory):
    for p in sorted(directory.glob('*.txt')):
        if not p.stem.isdigit(): continue
        data = p.read_text(errors='replace')
        total = re.search(r'^Total: .*?committed=(\d+)KB', data, re.M)
        heap = re.search(r'^-\s+Java Heap .*?committed=(\d+)KB', data, re.M)
        if total and heap:
            yield int(p.stem), (int(total[1])-int(heap[1]))/1024

def pack(key,x):
    return {key+'_n':len(x),key+'_sum_ms':round(sum(x),3),key+'_max_ms':max(x,default=None)}

def summarize(base, out, gc=None, observer=None):
    pid = (base/'pid').read_text().strip()
    if not pid.isdigit(): raise ValueError('Expected numeric pid')
    obs = observer or base.parent.parent/'observer'/('run-'+pid)
    first, last, starts, ended, explicit, windows, pauses, stalls = trace(gc or base/'wfm-gc.log')
    ext = list(rows(base/'external.tsv'))
    tel = list(rows(obs/'telemetry.tsv'))
    nmt = list(nmt_samples(base/'nmt'))
    if not ext or not tel or last < int(ext[0]['unix_ms']) or first > int(ext[-1]['unix_ms']):
        raise ValueError('GC and observer samples must overlap this JVM')
    begin = [min(first,int(ext[0]['unix_ms']))]
    names, actions, returned = ['startup'], ['startup'], {}
    shutdown = False
    for line in (obs/'events.tsv').read_text().splitlines():
        bits = line.split('\t',2)
        if len(bits)!=3 or not bits[0].isdigit(): continue
        ts, name, event = int(bits[0]),bits[1],bits[2]
        if event.startswith('init ') and event.split()[1]!=pid: raise ValueError('Observer PID mismatch')
        if event.startswith('start '):
            action = event.split()[1]
            if action not in ACTIONS: raise ValueError('Unexpected plan action')
            names.append(name if re.fullmatch(r'[a-z0-9_-]{1,42}',name) else 'phase%03d'%len(names))
            actions.append(action)
            begin.append(ts)
        elif event=='gc-return': returned[len(begin)-1]=ts
        elif event=='shutdown': shutdown=True
    if begin!=sorted(begin): raise ValueError('Observer timestamps are not monotone')
    end = begin[1:] + [max(last,begin[-1],int(ext[-1]['unix_ms']),int(tel[-1]['unix_ms']))+1]
    def phase(t): return max(0,bisect_right(begin,t)-1)
    def overlap(t, dur): return any(t>=a and t-dur<b for a,b in windows)
    control = {i for i,a in enumerate(actions) if a=='gc' or names[i] in ('hist','histo','histogram') or names[i].endswith('-histo')}
    def metric(idx,label,action):
        allowed = idx - control
        cycles = [(k,c) for k,c in ended.items() if phase(c[0]) in idx]
        auto = [c for k,c in cycles if k not in explicit and phase(c[0]) in allowed]
        manual = [c for k,c in cycles if k in explicit]
        ps = [d for t,k,d in pauses if k not in explicit and phase(t) in allowed]
        ss = [(client,d) for t,client,d in stalls if phase(t) in allowed and not overlap(t,d)]
        return dict(phase=label,action=action,span_ms=sum(end[i]-begin[i] for i in idx),
            major=sum(c[1]=='Major' for c in auto),minor=sum(c[1]=='Minor' for c in auto),
            cycle_median_ms=median(c[2] for c in auto) if auto else None,
            cycle_max_ms=max((c[2] for c in auto),default=None),
            explicit_n=len(manual),explicit_after_mib=manual[-1][3] if len(idx)==1 and manual else None,
            **pack('stw',ps),**pack('stall',[d for _,d in ss]),**pack('client_stall',[d for client,d in ss if client]))
    perf = {i for i,a in enumerate(actions) if a not in {'startup','quit'}} - control
    groups = [(perf,'all_plan'),({i for i,a in enumerate(actions) if a in MAP},'map_only'),
              ({i for i,a in enumerate(actions) if a in {'launch','move','waitworld'}},'loading')]
    stats = [metric(ids,label,'aggregate') for ids,label in groups]
    memory = []
    for i,(lo,hi,name,act) in enumerate(zip(begin,end,names,actions)):
        row=metric({i},name,act)
        stats.append(row)
        e = [r for r in ext if lo<=int(r['unix_ms'])<hi]
        # The observer flushes the preceding interval precisely when the next stage begins.
        z = [r for r in tel if lo<int(r['unix_ms'])<=hi and int(r['unix_ms'])>=returned.get(i,lo)]
        rec = dict(phase=name,action=act,span_ms=hi-lo,gc_return=int(i in returned),
                   explicit_after_mib=row['explicit_after_mib'],external_n=len(e),observer_n=len(z))
        for key,factor in [('rss_kib',1024),('pss_kib',1024),('private_dirty_kib',1024),('vram_bytes',M),
                           ('swap_kib',1024),('threads',1),('fds',1)]:
            v=[round(int(r[key])/factor,2) for r in e if r.get(key) and (key!='vram_bytes' or r['gpu_state']=='ok')]
            k=key.removesuffix('_kib').removesuffix('_bytes')+('_mib' if factor>1 else '')
            rec[k+'_end']=v[-1] if v else None
            rec[k+'_peak']=max(v,default=None)
        points = [(t,v) for t,v in nmt if t<hi]
        rec['nmt_n']=sum(t>=lo for t,v in points)
        rec['nmt_ex_heap_prev_mib']=round(points[-1][1],2) if points else None
        rec['nmt_age_ms']=hi-points[-1][0] if points else None
        for key in ('heap','nonheap','direct','mapped','bufferNear','bufferTiles','cols','nearKept','backlog','specialsQueue','workers','mapThreads','regions','textureCount','pendingIO','broken'):
            size=key in ('heap','nonheap','direct','mapped','bufferNear','bufferTiles','cols')
            rec[key+('_mib' if size else '')]=round(int(z[-1][key])/(M if size else 1),2) if z and z[-1].get(key) else None
        rec['world_open']=int(z[-1]['worldOpen']=='true') if z else None
        rec['zero_counters']=int(all(z[-1].get(k)=='0' for k in ZERO)) if z else None
        memory.append(rec)
    out.mkdir(parents=True,exist_ok=True)
    write(out/'gc.tsv',stats)
    write(out/'memory.tsv',memory)
    # Compare observed cleanup and later collector passes separately from retained map counters.
    checks = []
    for i,r in enumerate(memory):
        if r['action']!='gc' or r['world_open']!=0 or not r['gc_return']: continue
        j = next((j for j in range(i+1,len(names)) if actions[j] not in ('idle','waitworld')),len(names))
        limit = end[j] if j<len(names) and actions[j]=='launch' else end[min(len(names)-1,j-1)]
        follow = [c[3] for k,c in ended.items() if k in explicit and end[i]<=c[0]<limit]
        checks.append(dict(phase=r['phase'],reset_observed=r['zero_counters'],
                           post_gc_mib=r['explicit_after_mib'],followup_gc_mib=follow[0] if follow else None,
                           map_threads=r['mapThreads'],vram_end_mib=r['vram_mib_end'],fds_end=r['fds_end']))
    with (out/'release.tsv').open('w') as f:
        keys = 'phase reset_observed post_gc_mib followup_gc_mib map_threads vram_end_mib fds_end'.split()
        writer = csv.DictWriter(f, fieldnames=keys, delimiter='\t', lineterminator='\n')
        writer.writeheader()
        writer.writerows(checks)
    totals = dict(shutdown=int(shutdown),cycles_complete=len(ended),cycles_unfinished=len(starts.keys()-ended.keys()),
                  explicit_complete=len(ended.keys()&explicit),all_stw_n=len(pauses),all_stall_n=len(stalls),
                  stalls_during_explicit=sum(overlap(t,d) for t,c,d in stalls),nmt_n=len(nmt),
                  nmt_ex_heap_peak_mib=round(max((x for _,x in nmt), default=0),2) if nmt else None,
                  vram_peak_mib=max((r['vram_mib_peak'] for r in memory if r['vram_mib_peak'] is not None),default=None))
    write(out/'coverage.tsv',[totals])
    for rec in [totals,*stats[:3]]: print(' '.join(f'{k}={v}' for k,v in rec.items() if v is not None))
    return stats,memory,totals

if __name__=='__main__':
    p=argparse.ArgumentParser(description=__doc__)
    p.add_argument('saved',type=Path)
    p.add_argument('--out',type=Path,required=True)
    p.add_argument('--gc',type=Path,help='Live or alternate timemillis log for this JVM only')
    p.add_argument('--observer',type=Path,help='Override derived run directory')
    args=p.parse_args()
    summarize(args.saved,args.out,args.gc,args.observer)
