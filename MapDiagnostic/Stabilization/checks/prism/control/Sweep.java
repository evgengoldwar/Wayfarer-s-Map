package wfmlab;

import java.io.*;
import java.util.*;
import java.nio.file.*;
import java.lang.management.*;
import java.lang.ref.WeakReference;
import cpw.mods.fml.common.Loader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiMainMenu;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.server.MinecraftServer;

public final class Sweep implements Probe.Observer {
 final Minecraft m=Minecraft.func_71410_x();
 final String pid=ManagementFactory.getRuntimeMXBean().getName().split("@")[0];
 final File dir=new File("probe-runs","run-"+pid);
 final MemoryMXBean mem=ManagementFactory.getMemoryMXBean();
 final List<BufferPoolMXBean> pools=ManagementFactory.getPlatformMXBeans(BufferPoolMXBean.class);
 final List<WeakReference<Object>> worlds=new ArrayList<>(), ctrl=new ArrayList<>();
 volatile String id="WFM-Load";
 PrintWriter log,data;
 List<String> plan;
 volatile boolean move;
 volatile boolean dense;
 volatile double[] fly;
 double ox,oz,fx,fz;
 long startRoute;
 long tickStart;
 final Object counting=new Object();
 int tickCount;
 long tickNanos;
 boolean done;
 String phase="wait",action="idle";
 long start,wait,joined,last,frames;
 int idx;
 public Sweep()throws Exception{
  if(!new File(".wfm-load-test").isFile()||Loader.isModLoaded("wayfarmap"))throw new IllegalStateException("wrong profile");
  plan=Files.readAllLines(new File(dir,"plan.txt").toPath());
  log=new PrintWriter(new File(dir,"events.tsv"),"UTF-8");
  data=new PrintWriter(new File(dir,"telemetry.tsv"),"UTF-8");
  data.println("unix_ms\tstage\tinterval_ms\theap\tnonheap\tdirect\tmapped\tworldOpen\tclients\tcentralChunks\tcentralTileEntities\twidth\theight\tradius\tticks\ttick_ns\tframes");
  m.field_71474_y.field_82881_y=false;
  start=last=System.currentTimeMillis(); event("init "+pid+" "+System.getProperty("java.version")+" wayfarmap=false");
 }
 void event(String s){log.println(System.currentTimeMillis()+"\t"+phase+"\t"+s);log.flush();}
 int alive(List<WeakReference<Object>> xs){int n=0;for(WeakReference<Object> w:xs)if(w.get()!=null)n++;return n;}
 public void frame(){frames++;}
 boolean world(){return m.field_71441_e!=null&&m.field_71439_g!=null&&m.func_71401_C()!=null&&id.equals(m.func_71401_C().func_71270_I())&&m.func_71356_B();}
 public void server(boolean b){
  if(b){tickStart=System.nanoTime();return;}
  if(tickStart!=0){long dt=System.nanoTime()-tickStart;synchronized(counting){tickCount++;tickNanos+=dt;}}
  if(!move&&fly==null)return;
  MinecraftServer s=MinecraftServer.func_71276_C();
  if(s==null||s.func_71262_S()||!id.equals(s.func_71270_I())||s.func_71203_ab().field_72404_b.size()!=1)return;
  EntityPlayerMP p=(EntityPlayerMP)s.func_71203_ab().field_72404_b.get(0);
  if(p.field_71093_bK!=0)return;
  double[] route=fly;
  if(route!=null){
   double part=Math.min(1,Math.max(0,(System.currentTimeMillis()-startRoute)/route[2]));
   p.field_71135_a.func_147364_a(ox+(route[0]-ox)*part,278.0,oz+(route[1]-oz)*part,(float)(part*160.0),60);
   if(part>=1)fly=null;
   return;
  }
  p.func_71033_a(net.minecraft.world.WorldSettings.GameType.CREATIVE);
  p.field_71075_bZ.field_75101_c=true;p.field_71075_bZ.field_75100_b=true;p.field_71075_bZ.field_75102_a=true;p.func_71016_p();
  if(dense)p.field_71135_a.func_147364_a(-360.5,278,280.5,160,60);
  else p.field_71135_a.func_147364_a(-120.5,214,-216.5,20,62);
  move=false;
 }
 long pool(String n){for(BufferPoolMXBean p:pools)if(p.getName().equals(n))return p.getMemoryUsed();return 0;}
 Object fieldOf(Object a,String k)throws Exception{
  Class<?> c=a.getClass();
  for(;c!=null;c=c.getSuperclass()){
   try{java.lang.reflect.Field f=c.getDeclaredField(k);f.setAccessible(true);return f.get(a);}
   catch(NoSuchFieldException e){if(c.getSuperclass()==null)throw e;}
  }
  throw new IllegalStateException(k);
 }
 void poolInfo(){
  try{
   Object allocator=Class.forName("io.netty.buffer.PooledByteBufAllocator").getField("DEFAULT").get(null);
   Object[] arenas=(Object[])fieldOf(allocator,"directArenas");
   long capacity=0;int count=0;
   if(arenas!=null)for(Object arena:arenas){
    if(arena==null)continue;
    synchronized(arena){
     for(String q:new String[]{"qInit","q000","q025","q050","q075","q100"}){
      Object chunk=fieldOf(fieldOf(arena,q),"head");
      while(chunk!=null){
       if(++count>1024)throw new IllegalStateException("guard");
       capacity+=((java.nio.ByteBuffer)fieldOf(chunk,"memory")).capacity();
       chunk=fieldOf(chunk,"next");
      }
     }
    }
   }
   event("netty pooledDirect="+capacity+" chunks="+count+" arenas="+(arenas==null?0:arenas.length)+" directBytes="+pool("direct"));
  }catch(Exception e){event("netty-unknown "+e.getClass().getName());}
 }
 void sample(long t){
  int nc=0,nt=0;int tcount;long duration;
  synchronized(counting){tcount=tickCount;duration=tickNanos;tickCount=0;tickNanos=0;}
  int bx=world()?((int)Math.floor(m.field_71439_g.field_70165_t))>>4:0;
  int bz=world()?((int)Math.floor(m.field_71439_g.field_70161_v))>>4:0;
  if(world()&&m.field_71439_g.field_71093_bK==0)
   for(int x=bx-2;x<=bx+2;x++)for(int z=bz-2;z<=bz+2;z++){
    net.minecraft.world.chunk.Chunk ch=m.field_71441_e.func_72964_e(x,z);
    if(ch!=null&&!ch.func_76621_g()){nc++;nt+=ch.field_150816_i.size();}
   }
  data.println(t+"\t"+phase+"\t"+(t-last)+"\t"+mem.getHeapMemoryUsage().getUsed()+"\t"+mem.getNonHeapMemoryUsage().getUsed()+"\t"+pool("direct")+"\t"+pool("mapped")+"\t"+world()+"\t"+alive(worlds)+"\t"+nc+"\t"+nt+"\t"+m.field_71443_c+"\t"+m.field_71440_d+"\t"+m.field_71474_y.field_151451_c+"\t"+tcount+"\t"+duration+"\t"+frames);
  data.flush();last=t;
 }
 public void tick(){
  if(done)return;
  try{
   long t=System.currentTimeMillis(),age=t-start;
   if(t-last>=1000)sample(t);
   if(action.equals("flight")&&age>=wait){
    if(fly!=null||!world()||Math.abs(m.field_71439_g.field_70165_t-fx)>2||Math.abs(m.field_71439_g.field_70161_v-fz)>2){
     if(age>wait+90000)throw new IllegalStateException("flight timeout");return;
    }
    event("flight-position-ok");
   }
   if(action.equals("launch")||action.equals("move")){
    if(age>180000)throw new IllegalStateException("control timeout "+action);
    if(!world()||move)return;
    if(action.equals("move")&&(Math.abs(m.field_71439_g.field_70165_t+(dense?360.5:120.5))>2||Math.abs(m.field_71439_g.field_70161_v+(dense?-280.5:216.5))>2))return;
    if(joined==0){joined=t;event(action.equals("launch")?"joined dim=0":"position-ok");}
    age=t-joined;
   }
   if(age<wait||idx>=plan.size())return;
   sample(t);
   String[] fields=plan.get(idx++).split(" +");
   phase=fields[0];action=fields[1];wait=Long.parseLong(fields[2]);start=t;joined=0;
   event("start "+action+" duration="+wait+" frame="+frames);
   switch(action){
    case "launch":
     id="WFM-Load"+(fields.length>3?fields[3]:"");
     if(!id.matches("WFM-Load[23]?")||m.field_71441_e!=null||!new File("saves/"+id+"/level.dat").isFile())throw new IllegalStateException();
     m.func_71371_a(id,id,null);break;
    case "move":if(!world())throw new IllegalStateException();dense=phase.equals("x4-move");move=true;break;
    case "flight":
     if(!world())throw new IllegalStateException();
     ox=m.field_71439_g.field_70165_t;oz=m.field_71439_g.field_70161_v;
     fx=Double.parseDouble(fields[3]);fz=Double.parseDouble(fields[4]);startRoute=t;
     fly=new double[]{fx,fz,wait};break;
    case "gc":System.gc();event("gc-return");break;
    case "leave":if(!world())throw new IllegalStateException();
     worlds.add(new WeakReference<Object>(m.field_71441_e));ctrl.add(new WeakReference<Object>(new Object()));
     m.field_71441_e.func_72882_A();m.func_71403_a(null);m.func_147108_a(new GuiMainMenu());event("unloaded");break;
    case "refs":poolInfo();event("refs worlds="+alive(worlds)+"/"+worlds.size()+" ctrl="+alive(ctrl));break;
    case "quit":if(m.field_71441_e!=null)throw new IllegalStateException();event("shutdown");close();m.func_71400_g();break;
    case "idle":break;
    default:throw new IllegalArgumentException(action);
   }
  }catch(Throwable e){event("FAILED "+e);e.printStackTrace();done=true;}
 }
 public void close(){done=true;sample(System.currentTimeMillis());data.close();log.close();}
}
