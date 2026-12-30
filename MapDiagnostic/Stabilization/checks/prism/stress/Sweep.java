package wfmlab;

import java.io.*;
import java.util.*;
import java.nio.file.*;
import java.lang.management.*;
import java.lang.reflect.*;
import java.util.concurrent.atomic.*;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.*;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.ScreenShotHelper;
import WayFarMap.client.gui.GuiWorldMap;
import WayFarMap.client.map.MapManager;
import WayFarMap.client.map.FlatExport;
import WayFarMap.client.map.export.*;
import WayFarMap.client.map.iso.*;
import java.lang.ref.WeakReference;
import WayFarMap.client.map.iso.FreeView;

public final class Sweep implements Probe.Observer {
 final Minecraft m=Minecraft.func_71410_x();
 final FreeView v=FreeView.INSTANCE;
 final boolean legacy=legacyLayout();
 private static boolean legacyLayout(){
  try{FreeView.class.getDeclaredField("session");return false;}
  catch(NoSuchFieldException noSession){return true;}
 }
 volatile String id="WFM-Load";
 final String pid=ManagementFactory.getRuntimeMXBean().getName().split("@")[0];
 final File dir=new File("probe-runs","run-"+pid+"-stress");
 final File plan=new File(dir,"plan.txt");
 final MemoryMXBean memory=ManagementFactory.getMemoryMXBean();
 final List<BufferPoolMXBean> pools=ManagementFactory.getPlatformMXBeans(BufferPoolMXBean.class);
 PrintWriter data,log,raw;
 long last,phaseAt,waitUntil,phaseLength,reading,frameT,nFrames,readyAt;
 volatile long tickT;
 volatile boolean finished;
 long[] frames=new long[16000],ticks=new long[6000];
 int nf,nt,idx,sweep,opened,closed,step,cycleTicks;
 String name="wait",action="idle";
 String[] a;
 double cx=-120.5,cz=-216.5,cy=114;
 volatile double[] target;
 volatile int travel=Integer.MIN_VALUE;
 ArrayList<WeakReference<Object>> worlds=new ArrayList<>(), sessions=new ArrayList<>(), caches=new ArrayList<>(), screens=new ArrayList<>();
 volatile boolean cancelling;
 Object exported;
 long cancelTime;
 int worldCount;
 ArrayList<WeakReference<Object>> controls=new ArrayList<>();
 volatile double[] fly;
 long flight0;
 double ox,oz;
 double playerHeight=214.0;
 boolean dimensionReady(int id){
  return world()&&m.field_71439_g.field_71093_bK==id&&m.field_71441_e.field_73011_w.field_76574_g==id&&MapManager.INSTANCE.getSurfaceMap()!=null&&MapManager.INSTANCE.getSurfaceMap().dimensionId==id;
 }
 boolean onRoute(){
  return dimensionReady(0)&&Math.abs(m.field_71439_g.field_70165_t-cx)<2&&Math.abs(m.field_71439_g.field_70161_v-cz)<2&&Math.abs(m.field_71439_g.field_70163_u-playerHeight)<3&&m.field_71439_g.field_71075_bZ.field_75100_b;
 }
 void identity(String phase)throws Exception{
  event(phase+" cache="+System.identityHashCode(stat(BlockModels.class,"cache"))+" session="+System.identityHashCode(get(v,"session")));
 }
 String buffer(Object object){
  if(object==null)return "0";
  java.nio.Buffer b=(java.nio.Buffer)object;
  int width=b instanceof java.nio.ByteBuffer?1:4;
  return String.valueOf((long)b.capacity()*width)+"@"+System.identityHashCode(b);
 }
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
 void direct()throws Exception{
  StringBuilder line=new StringBuilder("buffers");
  for(BufferPoolMXBean p:pools)if("direct".equals(p.getName()))line.append(" directCount="+p.getCount()+" capacity="+p.getTotalCapacity()+" reserved="+p.getMemoryUsed());
  if(!name.equals("s0-start")){
   String c="WayFarMap.client.";
   Object mesh=stat(Class.forName(c+"DioramaRenderer"),"MESH");
   line.append(" scratch="+buffer(stat(Class.forName(c+"map.iso.FreeMeshes"),"scratch")));
   line.append(" feedback="+buffer(stat(Class.forName(c+"map.iso.ModelRecorder"),"feedbackBuffer")));
   line.append(" lid="+buffer(get(get(v,"lid"),"quads")));
   line.append(" flat="+buffer(get(get(mesh,"flat"),"vertices")));
   line.append(" texture="+buffer(get(get(mesh,"textured"),"vertices")));
   line.append(" pollution="+buffer(stat(Class.forName(c+"integration.PollutionLayer"),"smoothBuffer")));
   line.append(" shots="+buffer(get(stat(FreeShots.class,"INSTANCE"),"read")));
  }
  event(line.toString());
 }
 void details()throws Exception{
  Object cache=stat(BlockModels.class,"cache");
  StringBuilder line=new StringBuilder("weak seeds="+((Collection)get(cache,"seedsCache")).size()+" ctrlAlive="+alive(controls));
  Object listened=get(cache,"listened");
  for(int i=0;i<worlds.size();i++){Object w=worlds.get(i).get();line.append(" world").append(i+1).append("=").append(w==null?"collected":(listened==w?"attached":"live"));}
  ThreadMXBean tm=ManagementFactory.getThreadMXBean();
  for(ThreadInfo thr:tm.getThreadInfo(tm.getAllThreadIds(),0))if(thr!=null&&thr.getThreadName().toLowerCase(Locale.ROOT).startsWith("wayfarmap"))line.append(" [").append(thr.getThreadName().replaceAll("[0-9]+","#")).append(" ").append(thr.getThreadState()).append("]");
  event(line.toString());
 }
 static int alive(List<WeakReference<Object>> refs){int n=0;for(WeakReference<Object> r:refs)if(r.get()!=null)n++;return n;}
 static Object stat(Class<?> cl,String key)throws Exception{Field f=cl.getDeclaredField(key);f.setAccessible(true);return f.get(null);}
 void refs()throws Exception{
  Object cache=stat(BlockModels.class,"cache");
  event("refs worlds="+alive(worlds)+"/"+worlds.size()+" sessions="+alive(sessions)+"/"+sessions.size()+" caches="+alive(caches)+"/"+caches.size()+" screens="+alive(screens)+"/"+screens.size()+" listened="+(get(cache,"listened")!=null)+" manager="+(MapManager.INSTANCE.getWorldDirectory()!=null));
 }
 void export(String type,int quality)throws Exception{
  requireWorld();hide();
  if(MapExport.running())throw new IllegalStateException("Still busy");
  TilePyramid.Info info=new TilePyramid.Info();info.title="GTNH";info.mode=type;
  TilePyramid.Source source;
  if(type.equals("3d")){
    IsoExport iso=IsoExport.of(0,1,quality,false);
    if(iso==null)throw new IllegalStateException("no 3D map");
    info.pixelsPerBlock=iso.pixelsPerBlock();source=iso;
  }else{
    info.pixelsPerBlock=quality;source=new FlatExport(MapManager.INSTANCE.getSurfaceMap(),quality);
  }
  info.maxZoom=32;MapExport.start(source,info,name,false);exported=stat(MapExport.class,"batch");
  cancelling=false;cancelTime=0;
 }
 volatile String serverNote="";
 boolean firstGui,firstDraw,firstReady;int openDraws,stable;long openNanos;
 int mode=1,readyFrames,waitFrames,depth=-1,holes=-1,draws;
 boolean checking,started;
 int[] beforeCheck;
 GuiWorldMap map;
 public Sweep()throws Exception{
  if(!new File("saves/"+id+"/level.dat").isFile()||!new File(".wfm-load-test").isFile())throw new IOException("isolation");
  dir.mkdirs();
  log=new PrintWriter(new FileOutputStream(new File(dir,"events.tsv"),true),true);
  data=new PrintWriter(new FileOutputStream(new File(dir,"telemetry.tsv"),true),true);
  raw=new PrintWriter(new BufferedWriter(new FileWriter(new File(dir,"time.tsv"),true)));
  data.println("unix_ms\tstage\tinterval_ms\tframes\tticks\theap\tcommitted\tmax\tnonheap\tdirect\tmapped\tthreads\tx\ty\tz\tdim\tchunks\tclientTileEntities\tentities\tscreen\twidth\theight\tradius\tviewDim\tbufferNear\tbufferTiles\tnearKept\tcols\tqueued\tbacklog\tspecialsQueue\tbroken\tdrawnNear\tdrawnTiles\tlevel\treadyFrames\tpendingFrames\tincomplete\tmapDraws\topened\tclosed\tregions\ttextureCount\tpendingIO\tpause\tworkers\tdropped\tworldOpen\tcentralChunks\tcentralTileEntities\tbuiltNear\tbuiltTiles\tbuiltColumns\tmapThreads");
  event("init "+pid+" "+System.getProperty("java.version")+" max="+Runtime.getRuntime().maxMemory());
  m.field_71474_y.field_82881_y=false;
  last=System.currentTimeMillis();phaseAt=last;
 }
 static Field field(Object t,String k)throws Exception{Field f=t.getClass().getDeclaredField(k);f.setAccessible(true);return f;}
 static Object get(Object t,String k)throws Exception{return field(t,k).get(t);}
 static Object call(Object t,String k,Class<?>[] sig,Object... args)throws Exception{
  Method f=t.getClass().getDeclaredMethod(k,sig);f.setAccessible(true);return f.invoke(t,args);
 }
 static int counter(Object t,String k)throws Exception{return t==null?0:(Integer)call(t,k,new Class[0]);}
 void event(String msg){log.println(System.currentTimeMillis()+"\t"+name+"\t"+msg);}
 String screen(){return m.field_71462_r==null?"-":m.field_71462_r.getClass().getSimpleName();}
 boolean world(){return m.field_71441_e!=null&&m.field_71439_g!=null&&m.func_71401_C()!=null&&id.equals(m.func_71401_C().func_71270_I())&&m.func_71356_B();}
 void requireWorld(){if(!world())throw new IllegalStateException("Only local WFM-Load");}
 void view(double yaw,double pitch,int cut,double scale,double x,double y,double z)throws Exception{
  if(legacy){
   call(map,"syncIsoAngles",new Class[0]);
   // Mirrors the camera setup in master's AllBlocksTest.apply with the pilot's Y.
   field(map,"welcome").setBoolean(map,false);
   field(map,"welcomeWindowClosed").setBoolean(map,true);
   field(map,"isoYaw").setDouble(null,yaw);
   field(map,"isoPitch").setDouble(null,pitch);
   field(map,"isoCut").setInt(null,cut);
   field(map,"scale").setDouble(map,scale);
   field(map,"zooming").setBoolean(map,false);
   field(map,"followPaused").setBoolean(map,true);
   field(map,"glideYaw").setDouble(map,Double.NaN);
   call(map,"centerOn",new Class[]{double.class,double.class,double.class},x,y,z);
   return;
  }
  call(map,"applyTestView",new Class[]{double.class,double.class,int.class,double.class,double.class,double.class,double.class,double.class},yaw,pitch,cut,scale,x,y,z,pitch);
 }
 void show(int val)throws Exception{
  requireWorld();
  boolean opening=map==null||m.field_71462_r!=map;
  openDraws=v.stats.frames;openNanos=System.nanoTime(); firstGui=firstDraw=firstReady=false;stable=0;
  if(opening){map=new GuiWorldMap();screens.add(new WeakReference<Object>(map));m.func_147108_a(map);if(m.field_71462_r!=map)throw new IllegalStateException("Failed open "+screen());opened++;}
  if(opening||val!=mode)call(map,"setMode",new Class[]{int.class},val);
  mode=val; view(35,35,Integer.MAX_VALUE,4,cx,cy,cz);
 }
 void hide(){
  if(m.field_71462_r instanceof GuiWorldMap){m.func_147108_a(null);closed++;}
  map=null;
 }
 public void frame(){
   if(finished)return;
   long t=System.nanoTime();
   if(frameT>0&&nf<frames.length)frames[nf++]=t-frameT;
   frameT=t;nFrames++;
   if(map!=null&&m.field_71462_r==map){
    if(!firstGui){firstGui=true;event("first-frame-us="+((t-openNanos)/1000)+" mode="+mode);}
    if(mode==1 && v.stats.frames>openDraws && v.stats.near+v.stats.tiles>0){
     if(!firstDraw){firstDraw=true;event("first-draw-us="+((t-openNanos)/1000));}
     if(!firstReady&&v.settled()&&v.stats.near>10){
      if(++stable>=5){firstReady=true;event("five-ready-us="+((t-openNanos)/1000)+" near="+v.stats.near);}
     }else stable=0;
    }
   }
   if(m.field_71462_r instanceof GuiWorldMap&&mode==1){
    if(v.settled())readyFrames++;else waitFrames++;
   }
 }
 public void server(boolean b){
  if(finished)return;
  if(b){tickT=System.nanoTime();return;}
  if(tickT!=0){long dt=System.nanoTime()-tickT;synchronized(ticks){if(nt<ticks.length)ticks[nt++]=dt;}}
  double[] dest=target;
  if(dest==null&&travel==Integer.MIN_VALUE&&fly==null)return;
  MinecraftServer s=MinecraftServer.func_71276_C();
  if(s==null||s.func_71262_S()||!id.equals(s.func_71270_I())||s.func_71203_ab().field_72404_b.size()!=1)return;
  EntityPlayerMP p=(EntityPlayerMP)s.func_71203_ab().field_72404_b.get(0);
  if(fly!=null&&p.field_71093_bK==0){
   double[] path=fly;
   if(path==null)return;
   double part=Math.min(1,Math.max(0,(System.currentTimeMillis()-flight0)/path[3]));
   if(part>=1){fly=null;serverNote="flight-arrived";}
   p.field_71135_a.func_147364_a(ox+(path[0]-ox)*part,path[1],oz+(path[2]-oz)*part,(float)(part*160.0),60);return;
  }
  if(travel!=Integer.MIN_VALUE){
   int d=travel;travel=Integer.MIN_VALUE;
   try{if(p.field_71093_bK!=d)p.func_71027_c(d);serverNote="dimension="+p.field_71093_bK;}
   catch(Throwable ex){serverNote="dimension fail "+ex.getClass().getName();ex.printStackTrace();}
   return;
  }
  if(p.field_71093_bK!=0){target=null;serverNote="wrong-dimension";return;}
  target=null;
  p.func_71033_a(net.minecraft.world.WorldSettings.GameType.CREATIVE);
  p.field_71075_bZ.field_75101_c=true;p.field_71075_bZ.field_75100_b=true;p.field_71075_bZ.field_75102_a=true;p.func_71016_p();
  p.field_71135_a.func_147364_a(dest[0],dest[1],dest[2],20,62);
  serverNote="arrived";
 }
 long pool(String n){for(BufferPoolMXBean p:pools)if(p.getName().equals(n))return p.getMemoryUsed();return 0;}
 void sample(long t)throws Exception{
  if(t==last)return;
  MemoryUsage h=memory.getHeapMemoryUsage();
  boolean w=world();
  Object session=legacy?v:get(v,"session"),pipe=get(session,"pipeline"),surface=MapManager.INSTANCE.getSurfaceMap();
  int ts;
  synchronized(ticks){ts=nt;for(int i=0;i<nt;i++)raw.println(t+"\t"+name+"\tt\t"+ticks[i]);nt=0;}
  for(int i=0;i<nf;i++)raw.println(t+"\t"+name+"\tf\t"+frames[i]);raw.flush();
  FreeView.Stats st=v.stats;
  int cc=0,ct=0,mt=0;
  if(w){
    int bx=((int)Math.floor(m.field_71439_g.field_70165_t))>>4,bz=((int)Math.floor(m.field_71439_g.field_70161_v))>>4;
    for(int x=bx-2;x<=bx+2;x++)for(int z=bz-2;z<=bz+2;z++){
     net.minecraft.world.chunk.Chunk ch=m.field_71441_e.func_72964_e(x,z);
     if(ch!=null&&!ch.func_76621_g()){
      cc++;ct+=ch.field_150816_i.size();
     }
    }
  }
  ThreadMXBean tm=ManagementFactory.getThreadMXBean();
  for(ThreadInfo thr:tm.getThreadInfo(tm.getAllThreadIds(),0))if(thr!=null&&thr.getThreadName().toLowerCase(Locale.ROOT).startsWith("wayfarmap"))mt++;
  AtomicLong[] built=pipe==null?null:(AtomicLong[])get(pipe,"built");
  Object[] row={t,name,t-last,nf,ts,h.getUsed(),h.getCommitted(),h.getMax(),memory.getNonHeapMemoryUsage().getUsed(),pool("direct"),pool("mapped"),ManagementFactory.getThreadMXBean().getThreadCount(),
    w?(int)m.field_71439_g.field_70165_t:0,w?(int)m.field_71439_g.field_70163_u:0,w?(int)m.field_71439_g.field_70161_v:0,w?m.field_71439_g.field_71093_bK:-999,
    w?m.field_71441_e.func_72863_F().func_73152_e():0,w?m.field_71441_e.field_147482_g.size():0,w?m.field_71441_e.field_72996_f.size():0,screen(),m.field_71443_c,m.field_71440_d,m.field_71474_y.field_151451_c,
    get(session,"dimension"),get(session,"nearBytes"),get(session,"tileBytes"),((Map)get(session,"nears")).size(),
    pipe==null?0:call(get(pipe,"columns"),"bytes",new Class[0]),legacy?"":(Object)(pipe==null?0L:((AtomicLong)get(pipe,"queuedBytes")).get()),v.backlog(),
    ((Collection)get(session,"specialsQueue")).size(),((Set)get(session,"broken")).size(),st.near,st.tiles,st.level,readyFrames,waitFrames,legacy?"":get(v,"incomplete"),st.frames-draws,opened,closed,
    counter(surface,"regionCount"),counter(surface,"textureCount"),counter(surface,"pendingCount"),m.func_147113_T(),pipe==null?0:counter(pipe,"workers"),
    pipe==null?0:((AtomicLong)get(pipe,"dropped")).get(),w,cc,ct,built==null?0:built[0].get(),built==null?0:built[1].get(),built==null?0:built[2].get(),mt};
  StringBuilder sb=new StringBuilder();for(Object o:row){if(sb.length()>0)sb.append('\t');sb.append(o);} data.println(sb);
  last=t;nf=0;readyFrames=waitFrames=0;draws=st.frames;
 }
 void begin(long t,String cmd)throws Exception{
   sample(t);a=cmd.split(" +");name=a[0];action=a[1];phaseAt=t;phaseLength=Long.parseLong(a[2]);step=0;readyAt=0;frameT=0;
   event("start "+action+" duration="+phaseLength+" frame="+nFrames+" screen="+screen());
   switch(action){
    case "launch":
     id="WFM-Load"+(a.length>3?a[3]:"");if(!id.matches("WFM-Load[23]?"))throw new IllegalStateException();
     if(m.field_71441_e!=null||!new File("saves/"+id+"/level.dat").isFile())throw new IllegalStateException();
     m.func_71371_a(id,id,null);break;
    case "move":
     requireWorld();hide();cx=Double.parseDouble(a[3]);cz=Double.parseDouble(a[5]);cy=Double.parseDouble(a[6]);
     playerHeight=Double.parseDouble(a[4]);target=new double[]{cx,playerHeight,cz};break;
    case "open":case "orbit":case "cut":
     show(Integer.parseInt(a[3]));break;
    case "close":hide();break;
    case "cycle":requireWorld();hide();sweep=0;cycleTicks=0;break;
    case "reload":requireWorld();identity("beforeReload");
     sessions.add(new WeakReference<Object>(get(v,"session")));caches.add(new WeakReference<Object>(stat(BlockModels.class,"cache")));
     m.func_110436_a();identity("afterReload");event("reload-ended ms="+(System.currentTimeMillis()-t));break;
    case "dim":
     requireWorld();hide();sessions.add(new WeakReference<Object>(get(v,"session")));controls.add(new WeakReference<Object>(new Object()));worlds.add(new WeakReference<Object>(m.field_71441_e));
     caches.add(new WeakReference<Object>(stat(BlockModels.class,"cache")));identity("beforeTravel");
     travel=Integer.parseInt(a[3]);break;
    case "export":case "cancel":export(a[3],Integer.parseInt(a[4]));break;
    case "refs":refs();details();direct();poolInfo();break;
    case "flight":requireWorld();hide();ox=m.field_71439_g.field_70165_t;oz=m.field_71439_g.field_70161_v;
      cx=Double.parseDouble(a[3]);cz=Double.parseDouble(a[4]);cy=Double.parseDouble(a[5]);
      flight0=t;playerHeight=278;fly=new double[]{cx,278.0,cz,phaseLength};break;
    case "pose":
     show(1);view(Double.parseDouble(a[3]),Double.parseDouble(a[4]),Integer.parseInt(a[5]),Double.parseDouble(a[6]),cx,cy,cz);break;
    case "check":
     requireWorld(); if(m.field_71462_r!=map||map==null||mode!=1)throw new IllegalStateException("not 3D");
     beforeCheck=v.lastCheck;checking=true;v.askCheck();break;
    case "shot":
     requireWorld();ScreenShotHelper.func_148259_a(dir,"map-"+name+".png",m.field_71443_c,m.field_71440_d,m.func_147110_a());break;
    case "leave":requireWorld();hide();
     if(MapExport.running())throw new IllegalStateException("export still running");
     controls.add(new WeakReference<Object>(new Object()));worlds.add(new WeakReference<Object>(m.field_71441_e));sessions.add(new WeakReference<Object>(get(v,"session")));
     caches.add(new WeakReference<Object>(stat(BlockModels.class,"cache")));identity("beforeLeave");m.field_71441_e.func_72882_A();m.func_71403_a(null);m.func_147108_a(new GuiMainMenu());identity("afterLeave");event("unloaded");break;
    case "gc":System.gc();event("gc-return");break;
    case "save":
     requireWorld(); saving=MapManager.INSTANCE.saveAll();event("save-count="+saving.size());break;
    case "quit":if(m.field_71441_e!=null)throw new IllegalStateException("world open");event("shutdown");close();m.func_71400_g();break;
    case "idle":case "waitworld":break;
    default:throw new IllegalArgumentException(action);
   }
 }
 public void tick(){
  if(finished)return;
  try{
   long t=System.currentTimeMillis();
   if(!serverNote.isEmpty()){event(serverNote);serverNote="";}
   if(t-last>=1000)sample(t);
   long age=t-phaseAt;
   if(checking&&v.lastCheck!=beforeCheck){checking=false;depth=v.lastCheck[0];holes=v.lastCheck[1];event("depth "+depth+" holes="+holes+" ready="+v.settled());}
   if(action.equals("waitworld")||action.equals("launch")){
    if(!world()||MapManager.INSTANCE.getSurfaceMap()==null){if(age>180000)throw new IllegalStateException("world-timeout "+screen());return;}
    if(readyAt==0){readyAt=t;event("joined dim="+m.field_71439_g.field_71093_bK);}
    age=t-readyAt;
   }
   if(action.equals("flight")&&age>=phaseLength){
    if(fly!=null||!onRoute()){if(age>phaseLength+60000)throw new IllegalStateException("flight-timeout");return;}
    event("flight-position-ok");
   }
   if(action.equals("dim")){
    if(travel!=Integer.MIN_VALUE||!dimensionReady(Integer.parseInt(a[3]))){if(age>95000)throw new IllegalStateException("dimension-timeout");return;}
    if(readyAt==0){readyAt=t;cx=m.field_71439_g.field_70165_t;cy=m.field_71439_g.field_70163_u;cz=m.field_71439_g.field_70161_v;identity("afterTravel");event("dimension-ok="+m.field_71439_g.field_71093_bK);}age=t-readyAt;
   }
   if(exported!=null){
    boolean over=(Boolean)get(exported,"over");
    if(!over){
     Object job=get(exported,"job");
     boolean waiting=(Boolean)get(exported,"waitingForSave");
     boolean busy=false;
     if(!waiting && job!=null && action.equals("cancel")){
       Method busyMethod=FreeShots.class.getDeclaredMethod("busy");busyMethod.setAccessible(true);
       busy=(Boolean)busyMethod.invoke(null);
     }
     if(!cancelling && ((busy&&age>=Long.parseLong(a[5]))||age>120000)){
       event("cancel-state rendering="+busy+" waiting="+waiting+" job="+(job!=null)+" done="+(job==null?-1:get(job,"done"))+" total="+(job==null?-1:get(job,"total")));
       MapExport.cancel();cancelTime=t;cancelling=true;event("cancel-request ms="+age+" progress="+MapExport.progress());
     }
     if(age>145000)throw new IllegalStateException("timeout in export");
     return;
    }
    Object job=get(exported,"job");
    if(job==null){event("EXPORT-FAIL no job cancelled="+get(exported,"cancelled"));}
    else{
     File f=(File)get(job,"folder");
     String result=String.valueOf(get(job,"result"));
     event("export-result="+(result.equals("done")||result.equals("cancelled")?result:"error")+" incomplete="+get(job,"incomplete")+" elapsed="+age+" after-cancel="+(cancelTime==0?0:t-cancelTime)+" bytes="+(f.isFile()?f.length():0)+" exists="+f.exists()+" file="+f.isFile()+" failed="+get(job,"failed"));
     if(action.equals("cancel")?(!result.equals("cancelled")||f.exists()||cancelTime==0):
       (!result.equals("done")||!f.isFile()||f.length()==0||(Boolean)get(job,"failed")))event("EXPORT-FAIL");
     if(((Integer)get(job,"incomplete"))!=0)event("INCOMPLETE");
     if(f.isFile())event("target="+f.getName());
    }
    exported=null;
   }
   if(action.equals("move")){
    if(target!=null||!onRoute()){if(age>90000)throw new IllegalStateException("move-timeout");return;}
    if(readyAt==0){readyAt=t;event("position-ok");}age=t-readyAt;
   }
   if(action.equals("cycle")){
    if(++cycleTicks>=3&&nFrames>waitFramesAtSwitch){
      cycleTicks=0;waitFramesAtSwitch=nFrames;
      if(step%2==0){show(sweep%2==0?1:0);}
      else{if(m.field_71462_r!=map)throw new IllegalStateException("screen changed");hide();sweep++;if(sweep%25==0)event("cycles="+sweep+" opened="+opened+" closed="+closed);}
      step++;
    }
    if(sweep<Integer.parseInt(a[3])){if(age>240000)throw new IllegalStateException("cycles-timeout");return;}
   }
   if((action.equals("orbit")||action.equals("cut"))&&age<phaseLength){
     double r=age*2*Math.PI/phaseLength;
     int cut=action.equals("cut")?(int)(cy+40*Math.sin(r)):Integer.MAX_VALUE;
     view(35+Math.toDegrees(r),40+19*Math.sin(r),cut,Math.pow(2,1.3+2.6*Math.cos(2*r)),cx+60*Math.sin(r),cy,cz+60*Math.sin(2*r));
   }
   if(saving!=null){
    for(java.util.concurrent.Future<?> future:saving){
     if(!future.isDone()){if(age>60000)throw new IOException("save-timeout");return;}
     future.get();
    }
    event("saved-ms="+age);saving=null;
   }
   if(age<phaseLength)return;
   if(action.equals("check")&&checking){if(age<5000)return;checking=false;event("NO-DEPTH");}
   if(!plan.isFile()||t-reading<100)return;
   reading=t;
   List<String> all=Files.readAllLines(plan.toPath());
   if(idx<all.size()){String line=all.get(idx++).trim();if(!line.isEmpty())begin(t,line);}
  }catch(Throwable e){event("FAILED "+e);e.printStackTrace();finished=true;raw.flush();}
 }
 long waitFramesAtSwitch;java.util.List<java.util.concurrent.Future<?>> saving;
 public void close(){finished=true;try{sample(System.currentTimeMillis());}catch(Exception e){e.printStackTrace();}raw.close();data.close();log.close();}
}
