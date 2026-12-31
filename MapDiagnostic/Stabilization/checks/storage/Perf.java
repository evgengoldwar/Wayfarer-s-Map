package WayFarMap.client.map;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
import java.lang.management.*;
public class Perf {
 static long gc(){long ms=0; for(GarbageCollectorMXBean gc: ManagementFactory.getGarbageCollectorMXBeans()) ms+=gc.getCollectionTime(); return ms;}
 static void time(String phase,long[] a){ Arrays.sort(a);System.out.printf(Locale.US,"%s n=%d p50=%.3f p95=%.3f p99=%.3f max=%.3f ms%n",phase,a.length,a[a.length/2]/1e6,a[(int)(.95*a.length)]/1e6,a[(int)(.99*a.length)]/1e6,a[a.length-1]/1e6); }
 public static void main(String[] args) throws Exception {
   Path dir=Files.createTempDirectory(Paths.get("."),"perf-"); MapRegion r=new MapRegion(1,-2); Random random=new Random(129);
   for(int z=0;z<512;z++)for(int x=0;x<512;x++){ r.setPixel(x,z,0xFF000000|random.nextInt(1<<24),1+random.nextInt(128));r.setLight(x,z,random.nextInt(16)); }
   long[] wr=new long[40],rd=wr.clone(),lod=wr.clone(); long g=gc(); java.io.File file=MapRegion.getFile(dir.toFile(),1,-2);
   for(int i=0;i<41;i++){
     long t=System.nanoTime(); MapRegion.write(file,r.snapshotForSave(),new MapRegion.IoTrace());long t1=System.nanoTime();
     MapRegion read=MapRegion.read(file,1,-2); long t2=System.nanoTime();LodTile tile=new LodTile();tile.update(read); long t3=System.nanoTime();
     if(!tile.hasLight() || read.getPixel(i,0)!=r.getPixel(i,0)) throw new AssertionError();
     if(i==0){System.out.printf(Locale.US,"first %.3f %.3f %.3f ms%n",(t1-t)/1e6,(t2-t1)/1e6,(t3-t2)/1e6);}
     else {wr[i-1]=t1-t;rd[i-1]=t2-t1;lod[i-1]=t3-t2;}
   }
   time("write",wr); time("read",rd); time("lod",lod);
   System.out.println("gc-ms="+(gc()-g)+" threads="+Thread.activeCount()+" heap-used="+ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed()+" bytes="+Arrays.stream(dir.toFile().listFiles()).mapToLong(java.io.File::length).sum());
 }
}
