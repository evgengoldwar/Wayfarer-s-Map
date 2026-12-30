package WayFarMap.client.map;
import java.io.*;
public class DataCompat {
 public static void main(String[] args)throws Exception{
  File f=MapRegion.getFile(new File(args[0]),-2,1);
  int expected=Integer.parseInt(args[1]);
  MapRegion r=expected==0?new MapRegion(-2,1): MapRegion.read(f,-2,1);
  if(expected>0) {
   for(int z=0;z<512;z++)for(int x=0;x<512;x++) if(r.getPixel(x,z)!=(0xff000000|(x<<16)|z*37+expected)||r.getLight(x,z)!=((x+z+expected)&15)||r.getExtra(x,z)!=expected)throw new AssertionError(x+" "+z+" "+r.getPixel(x,z)+" "+r.getExtra(x,z)+" "+r.getLight(x,z));
   for(int i=0;i<32;i++)if(r.getChunkTime(i,i)!=12345+i+expected||r.isFromTeammate(i,i)!=(i%2==1))throw new AssertionError("time "+i);
   System.out.println("OK gen "+expected);
  }
  if(args.length>2){int j=Integer.parseInt(args[2]);
    for(int z=0;z<512;z++)for(int x=0;x<512;x++){r.setPixel(x,z,0xff000000|(x<<16)|z*37+j,j);r.setLight(x,z,(x+z+j)&15);}
    for(int i=0;i<32;i++)r.setChunkTime(i,i,12345+i+j,i%2==1);
    MapRegion.write(f,r.snapshotForSave(),new MapRegion.IoTrace());
  }
 }
}
