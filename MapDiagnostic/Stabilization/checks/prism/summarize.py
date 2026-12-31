"""Decode the per-second Forge and external samples. Never import game classes or account files."""
from pathlib import Path
import math,csv,statistics as st,sys,re,collections,subprocess
root=Path(__file__).parent.resolve()
def records(fn):
 with fn.open() as f:return list(csv.DictReader(f,delimiter='\t'))
M=1024**2
def q(arr,n):
 if not arr:return None
 return sorted(arr)[max(0,math.ceil(n*len(arr))-1)]
def rounded(n):return round(n,3) if isinstance(n,float) else n
def med(arr):
 arr=[float(v) for v in arr if v!=None and v!='']
 return st.median(arr) if arr else None
def tbl(f,data):
 if not data:return
 f.parent.mkdir(exist_ok=True,parents=True)
 with f.open('w') as fo:
  w=csv.writer(fo,delimiter='\t',lineterminator='\n');w.writerow(data[0])
  for row in data:w.writerow([rounded(row.get(k)) for k in data[0]])
def spans(label,extra='',where=None):
 base=root/'saved'/label
 folder=where or root/'results'/(label+extra)
 folder.mkdir(exist_ok=True,parents=True)
 pid=(base/'pid').read_text().strip()
 rd=root/'observer'/('run-'+pid+extra)
 tel=records(rd/'telemetry.tsv');oslog=records(base/'external.tsv')
 events=[line.split('\t',2) for line in (rd/'events.tsv').read_text().splitlines() if '\t' in line]
 timed=collections.defaultdict(list);tick=collections.defaultdict(list)
 with (rd/'time.tsv').open() as f:
  for row in f:
   tm,phase,what,ns=row.split()
   (timed if what=='f' else tick)[phase].append(int(ns)/1e6)
 def get_event(s,n,fac=1):
  for t,p,l in events:
   match=re.search(n+'([0-9]+)',l)
   if p==s and match:return int(match[1])/fac
  return None
 def flux(k,lo,hi):
  if not oslog:return None
  a,b=[min(oslog,key=lambda x:abs(int(x['unix_ms'])-end)) for end in (lo,hi)]
  return (int(b[k])-int(a[k]))/M if a[k] and b[k] else None
 checkpoints={}
 chain=[]
 for t,p,l in events:
  m=re.search(r'^start (\w+) duration=\d+ frame=(\d+)',l)
  if m:chain.append((p,int(t),int(m[2])))
 for (p,t,n),(p2,t2,n2) in zip(chain,chain[1:]):
  if t2>t and n2>=n:checkpoints[p]=(t2-t,n2-n)
 grouped=collections.defaultdict(list)
 for r in tel:
  if r['stage']!='wait': grouped[r['stage']].append(r)
 table=[]
 prev=None
 for name,s in grouped.items():
  ft=timed[name];tt=tick[name];s0=s[0];end=s[-1]
  secs=sum(int(r['interval_ms']) for r in s)*.001
  hi=int(end['unix_ms']);lo=hi-round(secs*1000)
  ext=[r for r in oslog if lo<=int(r['unix_ms'])<hi]
  def peak(key,den=1,a=s):return max([int(r[key])/den for r in a if r.get(key)] or [None])
  def vlow(v):return 1000/st.mean(sorted(ft,reverse=True)[:max(1,math.ceil(v*len(ft)))]) if ft else None
  def diff(key):return max(int(e[key]) for e in s)-min(int(e[key]) for e in s)
  def addms(k):return get_event(name,k+'-us=',1000)
  g=re.fullmatch(r'p(\d+)-(.+)',name)
  elapsed,drawn=checkpoints.get(name,(0,0))
  near=None
  if prev and elapsed and end['workers']!='0' and end['viewDim']==prev['viewDim'] and prev['workers']==end['workers']:
   change=int(end['builtNear']) - int(prev['builtNear'])
   if change>=0 and all(int(row['builtNear'])>=int(prev['builtNear']) for row in s): near=change*1000/elapsed
  stable_end=0
  if name.endswith(('-first','-warm')) or name.endswith(('-gt','-ae3d','-view')):
   for item in reversed(s):
    if int(item['pendingFrames'])>0 or int(item['readyFrames'])<1 or int(item['drawnNear'])<=10:break
    stable_end+=int(item['interval_ms'])
  prev=end
  table.append(dict(version=label+extra,rep=g[1] if g else '',phase=g[2] if g else name,seconds=secs,intervals=len(ft),
    fps=1000/st.mean(ft) if ft else None,min_fps=1000/max(ft) if ft else None,low_1=vlow(.01),low_01=vlow(.001),
    mean_ms=st.mean(ft) if ft else None,p50_ms=q(ft,.5),p95_ms=q(ft,.95),p99_ms=q(ft,.99),max_ms=max(ft or [None]),
    tps=len(tt)/secs if secs else None,ticks=len(tt),mspt=st.mean(tt) if tt else None,tick99_ms=q(tt,.99),
    first_frame_ms=addms('first-frame'),first_draw_ms=addms('first-draw'),ready_5_ms=addms('five-ready'),
    save_observed_ms=get_event(name,'saved-ms='),depth_n=get_event(name,'depth '),holes=get_event(name,'holes='),
    heap_peak_mib=peak('heap',M),heap_end_mib=int(end['heap'])/M,direct_peak_mib=peak('direct',M),nonheap_peak_mib=peak('nonheap',M),
    rss_peak_mib=peak('rss_kib',1024,ext),vram_peak_mib=peak('vram_bytes',M,ext),threads_peak=peak('threads',1,ext),
    near_peak_mib=peak('bufferNear',M),tile_peak_mib=peak('bufferTiles',M),cols_peak_mib=peak('cols',M),queue_peak_mib=peak('queued',M),
    backlog_peak=peak('backlog'),queue_end_mib=int(end['queued'])/M if end['queued'] else None,worker_peak=peak('workers'),
    map_threads_end=end['mapThreads'],new_near_after_sample_per_s=(diff('builtNear')/((hi-int(s0['unix_ms']))*.001)) if hi>int(s0['unix_ms']) and end['workers']!='0' else None,
    final_stable_ms=stable_end if name.endswith(('-first','-warm','-gt','-ae3d','-view')) else None,
    steady_upper_ms=max(0,elapsed-stable_end) if stable_end>=1000 and elapsed else None,
    wall_fps=drawn*1000/elapsed if elapsed>0 else None,new_near_full_per_s=near,
    map_draws=sum(int(r['mapDraws']) for r in s),pending_frames=sum(int(r['pendingFrames']) for r in s),
    regions_peak=peak('regions'),textures_peak=peak('textureCount'),chunks_peak=peak('chunks'),tile_entities_center=peak('centralTileEntities'),
    rchar_mib=flux('rchar',lo,hi),wchar_mib=flux('wchar',lo,hi),read_mib=flux('read_bytes',lo,hi),write_mib=flux('write_bytes',lo,hi)))
 tbl(folder/'phases.tsv',table)
 byname=collections.defaultdict(list)
 for row in table:
  if row['rep']:byname[row['phase']].append(row)
 medians=[]
 for name,rows in byname.items():
  item={k:med([r[k] for r in rows]) if k not in ('version','rep','phase') else rows[0][k] for k in rows[0]};item['rep']=len(rows);medians.append(item)
 tbl(folder/'median.tsv',medians)
 if (base/'wfm-gc.log').exists():subprocess.run([sys.executable,root/'gc_report.py',base,'--observer',rd,'--out',folder/'gc'],check=True,stdout=subprocess.DEVNULL)
 print(label+extra,len(table),'phases',len(tel),'slices',len(oslog),'samples',sum(len(v)for v in timed.values()),'intervals')
 for r in medians:
  if r['phase'] in ['first','warm','orbit','move','save','menu']:
   print(r['phase'],r['rep'],*(rounded(r[k])for k in ('fps','p99_ms','tps','mspt','ready_5_ms','save_observed_ms','heap_end_mib','vram_peak_mib','queue_peak_mib')))
 return table
if __name__=='__main__':
 for name in sys.argv[1:]:
  if name.endswith('-stress'):spans(name[:-7],'-stress')
  else:spans(name)
