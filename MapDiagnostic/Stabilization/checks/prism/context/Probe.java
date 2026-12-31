package WayFarMap.client.map.iso;

import java.lang.reflect.*;
import net.minecraft.block.Block;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.World;
import net.minecraft.world.WorldSettings;
import net.minecraft.world.chunk.IChunkProvider;
import net.minecraft.entity.Entity;

/** Isolated, single-use Java 8 test process only. Replaces its own fake block registry. */
public class Probe {
    static final class TestWorld extends World {
        TileEntity te;
        TestWorld(TileEntity te) {
            super(null,"mock",null,new WorldSettings(42L, WorldSettings.GameType.SURVIVAL,false,false,null), null);
            this.te=te;
            this.isRemote=true;
        }
        @Override public TileEntity getTileEntity(int x,int y,int z){return te;}
        @Override protected IChunkProvider createChunkProvider() {return null;}
        @Override protected int func_152379_p(){return 0;}
        @Override public Entity getEntityByID(int id){return null;}
    }
    public static void main(String[] args) throws Exception {
        li.cil.oc.common.tileentity.Case oc=new li.cil.oc.common.tileentity.Case();
        TestWorld world=new TestWorld(oc);
        Class<?> around=Class.forName("WayFarMap.client.map.iso.ModelCache$Around");
        Constructor<?> ctor=around.getDeclaredConstructor(ModelCache.class, World.class, ChunkBlocks.class,int.class,int.class);
        ctor.setAccessible(true);
        ModelCache mc=new ModelCache();
        ChunkBlocks chunk=new ChunkBlocks(1,3,new int[3 * 256],null,null,null);
        Object observed=ctor.newInstance(mc,world,chunk,0,0);
        if (args.length == 0) {
            Field r = net.minecraft.util.RegistryNamespaced.class.getDeclaredField("underlyingIntegerMap");
            r.setAccessible(true);
            net.minecraft.util.ObjectIntIdentityMap map = new net.minecraft.util.ObjectIntIdentityMap();
            map.func_148746_a(new Block(net.minecraft.block.material.Material.air){},0);
            map.func_148746_a(new Block(net.minecraft.block.material.Material.iron){
                @Override public boolean hasTileEntity(int meta){return true;}
            },54);
            r.set(Block.blockRegistry,map);
            Method action=ModelCache.class.getDeclaredMethod("context",around,int.class,int.class,int.class,int.class);
            action.setAccessible(true);
            for (int i=0;i<27;i++) {
               java.util.Arrays.fill(chunk.cells,0);
               java.util.Arrays.fill(chunk.modelDataHashes,0);
               int x=4+i%3,z=4+(i/3)%3,y=i/9;
               chunk.cells[(y<<8)|(z<<4)|x]=54;
               long h=(long)action.invoke(mc,observed,2,5,2,5);
               if (i==0) System.out.println("first hash="+h+" saves="+oc.saves+" desc="+oc.descriptions);
               if (h != 0 || oc.descriptions != 0 || oc.saves != 0) throw new AssertionError("case at " + i);
            }
            System.out.println("all 27 slots saves="+oc.saves+" desc="+oc.descriptions);
            world.te=null;
            java.util.Arrays.fill(chunk.modelDataHashes,0);
            long missing=(long)action.invoke(mc,observed,2,5,2,5);
            System.out.println("missing tile hash="+missing);
            if (missing != -4215995326113162415L) throw new AssertionError("absent tile");
            java.util.Arrays.fill(chunk.cells,0);
            long plain=(long)action.invoke(mc,observed,2,5,2,5);
            System.out.println("plain hash="+plain);
            if (plain != 6899374775266898925L) throw new AssertionError("plain context");
            return;
        }
        Method mix=around.getDeclaredMethod("mixData",long.class,int.class,int.class,int.class);
        mix.setAccessible(true);
        for(int x:new int[]{0,0,-1,-1,16,16}){
            long h=(long)mix.invoke(observed,1024L,x,1,1);
            if(h!=0) throw new AssertionError(x);
        }
        if(oc.descriptions!=0 || oc.saves!=0) throw new AssertionError("case reached");
        world.te=null;
        if((long)mix.invoke(observed,1024L,0,1,1)!=ModelTagHash.mix(1024,0)) throw new AssertionError("missing");
        System.out.println("PASS in-chunk, adjacent and absent tile checks");
    }
}
