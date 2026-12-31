package wfmlab;
import java.io.*;
import java.net.*;
import java.nio.file.*;
import java.lang.management.*;
import cpw.mods.fml.common.*;
import cpw.mods.fml.common.event.FMLInitializationEvent;
import cpw.mods.fml.common.eventhandler.*;
import cpw.mods.fml.common.gameevent.TickEvent;
@Mod(modid="wfmlab",name="WFM Isolated Load Observer",version="1.0",acceptableRemoteVersions="*")
public final class Probe {
  public interface Observer { void frame(); void tick(); void server(boolean start); void close(); }
  static volatile Observer target;
  static File root;
  static int generation=-1;
  static boolean init;
  static void mark(String m) {
    try(PrintWriter p=new PrintWriter(new FileOutputStream("probe.log",true))) {p.println(System.currentTimeMillis()+" "+m);}
    catch(IOException x){x.printStackTrace();}
  }
  @Mod.EventHandler public void load(FMLInitializationEvent e)throws Exception{
    root=new File(".").getCanonicalFile();
    File guard=new File(root,".wfm-load-test");
    if (!guard.isFile() || !root.toString().equals(new String(Files.readAllBytes(guard.toPath()),"UTF-8"))) return;
    if(!new File(root,"saves/WFM-Load/level.dat").isFile()) return;
    mark("INIT "+ManagementFactory.getRuntimeMXBean().getName().split("@")[0]);
    FMLCommonHandler.instance().bus().register(this);
    init=true;
  }
  static int n;
  @SubscribeEvent(priority=EventPriority.LOWEST) public void client(TickEvent.ClientTickEvent e){
   if(e.phase!=TickEvent.Phase.END || !init)return;
   try{
    if(n++%20==0){
      File next=new File("probe-runs/"+(generation+1));
      if(generation<0 && n%400==1)mark("WAITING");
      if(new File(next,"ready").isFile()){
       generation++;
       Observer old=target;target=null;
       if(old!=null)old.close();
       mark("LOAD "+generation);
       URLClassLoader cl=new URLClassLoader(new URL[]{next.toURI().toURL()},Probe.class.getClassLoader());
       target=(Observer)cl.loadClass("wfmlab.Sweep").newInstance();
       mark("LOADED "+generation+" mods="+Loader.instance().getActiveModList().size());
      }
    }
    if(target!=null)target.tick();
   }catch(Throwable t){fail(t);}
  }
  static void fail(Throwable t){target=null;mark("ERROR "+t); t.printStackTrace();}
  @SubscribeEvent(priority=EventPriority.HIGHEST) public void frame(TickEvent.RenderTickEvent e){if(e.phase==TickEvent.Phase.START&&target!=null)try{target.frame();}catch(Throwable t){fail(t);}}
  @SubscribeEvent(priority=EventPriority.HIGHEST) public void begin(TickEvent.ServerTickEvent e){if(e.phase==TickEvent.Phase.START){Observer t=target;if(t!=null)t.server(true);}}
  @SubscribeEvent(priority=EventPriority.LOWEST) public void end(TickEvent.ServerTickEvent e){if(e.phase==TickEvent.Phase.END){Observer t=target;if(t!=null)t.server(false);}}
}
