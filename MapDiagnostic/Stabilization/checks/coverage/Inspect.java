import java.nio.file.*;
import java.util.*;
import java.io.*;
import java.security.*;
import org.objectweb.asm.*;
import org.objectweb.asm.tree.*;
import org.jacoco.core.analysis.*;
import org.jacoco.core.tools.ExecFileLoader;
import org.jacoco.report.IReportVisitor;
import org.jacoco.report.xml.XMLFormatter;
class Inspect {
 static String hash(byte[] in)throws Exception{return Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-256").digest(in));}
 public static void main(String[] args)throws Exception{
 for(String dir:args){
  Path root=Paths.get(dir,"build/classes/java");
  ExecFileLoader loader=new ExecFileLoader();
  File ex=new File(dir+".exec");
  if(ex.exists())loader.load(ex);
  CoverageBuilder b=new CoverageBuilder();
  Analyzer z=new Analyzer(loader.getExecutionDataStore(),b);
  try(PrintWriter w=new PrintWriter(dir+".asm","UTF-8")){
   for(String set:Arrays.asList("main","dev")){
    Path path=root.resolve(set).resolve("WayFarMap");
    if(!Files.exists(path))continue;
    z.analyzeAll(path.toFile());
    for(Path p: (Iterable<Path>)Files.walk(path).filter(x->x.toString().endsWith(".class"))::iterator){
     ClassReader cr=new ClassReader(Files.readAllBytes(p)); ClassNode c=new ClassNode();
     cr.accept(c, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
     ClassWriter cw=new ClassWriter(0);c.accept(cw);
     w.println(c.name+"\t<class>\t"+c.access+"\t"+hash(cw.toByteArray()));
     for(MethodNode m:c.methods){ ClassWriter mw=new ClassWriter(0);mw.visit(52,c.access,c.name,null,c.superName,null);m.accept(mw);mw.visitEnd();
      w.println(c.name+"\t"+m.name+m.desc+"\t"+m.access+"\t"+hash(mw.toByteArray()));}
    }
   }
  }
  System.out.println(dir+" loaded classes "+b.getClasses().size()+" mismatched "+b.getNoMatchClasses().size());
  try(OutputStream o=new FileOutputStream(dir+".xml")){
   IReportVisitor v=new XMLFormatter().createVisitor(o);v.visitInfo(loader.getSessionInfoStore().getInfos(),loader.getExecutionDataStore().getContents());
   v.visitBundle(b.getBundle(dir),null);v.visitEnd();
  }
 }
 }
}
