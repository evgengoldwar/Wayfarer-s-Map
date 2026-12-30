package WayFarMap.client;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.Permission;
import java.util.Collections;
import java.util.Properties;
public final class MarkerProbe {
  private static void stage(Path root, String block) throws Exception {
    TestReport.prepare(root.toFile());
    Properties p = new Properties();
    p.setProperty("blocks", "minecraft:"+block);
    p.setProperty("game","false");
    TestSettings.from(p);
    Files.write(root.resolve(TestReport.NEW_LAYOUT),Collections.singletonList("2000\t2000\tminecraft\t"+block));
  }
  private static void bind(Path root) throws Exception {
    TestReport.bindPlan(root.toFile(),1280,720,2,Collections.singletonList(new AllBlocksTest.Shot("grid",2000,2000,45,8)));
  }
  public static void main(String[] args) throws Exception {
    for (String arm:new String[]{"resume-plan.sha256","screenshots","allblocks-layout.tsv","publish-marker"}) {
      Path root=Files.createTempDirectory(Paths.get(".").toAbsolutePath().normalize(),"plan-");
      Path plan=root.resolve("resume-plan.sha256");
      Path png=root.resolve("screenshots/ab-001-map-grid.png");
      stage(root,"stone");bind(root);
      Files.createDirectories(png.getParent());
      ShotSaver.write(new int[]{0xff334455},1,1,1,png.toFile());
      stage(root,"stone");bind(root);
      if(!TestReport.completeShot(png.toFile()))throw new AssertionError("same scene");
      stage(root,"glass");
      SecurityManager sm=new SecurityManager(){
        @Override public void checkPermission(Permission p){}
        @Override public void checkWrite(String path){
          Path q=Paths.get(path).toAbsolutePath().normalize();
          if(arm.equals("publish-marker")? q.equals(plan)&& !Files.exists(plan) : q.equals(root.resolve(arm)))throw new SecurityException("synthetic denial "+arm);
        }
      };
      boolean seen=false;
      System.setSecurityManager(sm);
      try {bind(root);} catch(SecurityException ex){seen=true;} finally{System.setSecurityManager(null);}
      if (!seen)throw new AssertionError("missed "+arm);
      stage(root,"glass"); bind(root);
      if (Files.exists(png) || Files.exists(root.resolve("DONE")))throw new AssertionError("resumed wrong shot or DONE "+arm);
      try (java.util.stream.Stream<Path> files=Files.walk(root)) {
        if (files.filter(f->f.endsWith("ab-001-map-grid.png") && TestReport.completeShot(f.toFile())).count()!=1)throw new AssertionError("lost previous evidence "+arm);
      }
      System.out.println("OK recovered "+arm);
    }
  }
}
