from pathlib import Path
import sys,subprocess
for base in sys.argv[1:]:
 assert base and Path(base).name == base and base not in ('.','..')
 assert base and Path(base).name == base and base not in ('.','..')
 assert base and Path(base).name == base and base not in ('.','..')
 d=Path('meta'+base)
 subprocess.run(['git','clone','-q','--no-hardlinks',base,str(d)],check=True)
 a=next(d.glob('src/*/java/WayFarMap/client/AllBlocksTest.java'))
 p=d/'src/main/java/WayFarMap/client/PerfTicks.java'
 s=p.read_text()
 for key,method in [('frame','frame'),('serverTickStart','begin'),('serverTickEnd','end')]:
  s=s.replace('Perf.'+key+'();','Timing.'+method+'(); Perf.'+key+'();')
 p.write_text(s)
 (p.parent/'Timing.java').write_text('''package WayFarMap.client;
import java.lang.management.*;
final class Timing {
 static long start, last, tick, count, gc, writes, reads;
 static long[] frames=new long[500000], ticks=new long[20000];
 static volatile boolean active;
 static int nf, nt; static long peak, direct; static int threads;
 static long io(String key) {
  try { for(String s:java.nio.file.Files.readAllLines(java.nio.file.Paths.get("/proc/self/io")))
   if(s.startsWith(key+":"))return Long.parseLong(s.substring(s.indexOf(':')+1).trim());
  }catch(Exception e){e.printStackTrace();}return -1;
 }
 static long gc(boolean num){long n=0; for(GarbageCollectorMXBean b:ManagementFactory.getGarbageCollectorMXBeans())n+=num?b.getCollectionCount():b.getCollectionTime();return n;}
 static synchronized void start(){count=gc(true);gc=gc(false);writes=io("wchar");reads=io("rchar");start=System.nanoTime();active=true;}
 static void frame(){if(!active)return;long now=System.nanoTime();if(last!=0)frames[nf++]=now-last;last=now;
 if(nf%60==0){peak=Math.max(peak,Runtime.getRuntime().totalMemory()-Runtime.getRuntime().freeMemory());
 threads=Math.max(threads,ManagementFactory.getThreadMXBean().getThreadCount());
 for(BufferPoolMXBean b:ManagementFactory.getPlatformMXBeans(BufferPoolMXBean.class))if("direct".equals(b.getName()))direct=Math.max(direct,b.getMemoryUsed());}}
 static synchronized void begin(){if(active)tick=System.nanoTime();}
 static synchronized void end(){if(active&&tick!=0){ticks[nt++]=System.nanoTime()-tick;tick=0;}}
 static synchronized void stop(){if(!active)return;active=false;long duration=System.nanoTime()-start;
 try(java.io.PrintWriter w=new java.io.PrintWriter("timing.txt","UTF-8")){
 w.println(duration+" "+peak+" "+threads+" "+(gc(true)-count)+" "+(gc(false)-gc)+" "+(io("rchar")-reads)+" "+(io("wchar")-writes)+" "+direct);
 for(int i=0;i<nf;i++)w.println("f "+frames[i]);for(int i=0;i<nt;i++)w.println("t "+ticks[i]);}catch(Exception e){e.printStackTrace();}}
}
''')
 s=a.read_text().replace('log("built; area','Timing.start(); log("built; area').replace('case DONE:','case DONE: Timing.stop();')
 assert 'Timing.start()' in s and 'Timing.stop()' in s
 a.write_text(s)
