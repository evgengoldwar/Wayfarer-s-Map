"""Independent checks for unmodified TeamFiles v2 and MapRegion sidecars in the development lab."""
import gzip, struct, uuid
from PIL import Image

def fixture(x):
    return tuple((0xffa30000 if x < 0 else 0xff3c0000) | (i%16 << 8) | (i//16) for i in range(256))

def unpack_region(data,x,owner):
    magic,version,newest,count,author,received,cx,cz,layer,mapped=struct.unpack_from('>4siqi16sqiibq',data)
    assert magic==b'WFMT' and version==2 and count==1
    assert newest==received and received>=mapped>0
    assert uuid.UUID(bytes=author)==uuid.UUID(owner)
    assert (cx,cz,layer)==(32*x,32*7,-1)
    assert struct.unpack_from('>256I',data,61)==fixture(x)
    assert data[1085:1341]==bytes([83])*256
    assert data[1341:]==b'\x00' or (len(data)==1598 and data[1341]==1)
    return mapped

def compressed(path,n):
    with gzip.open(path,'rb') as f: data=f.read(n+1)
    assert len(data)<=n
    return data

def verify_region(dir,x,owner):
    return unpack_region(compressed(dir/('r.%d.7.bin'%x),1598),x,owner)

def verify_local(client,x,mapped,shared):
    folders=list((client/'wayfarmap/multiplayer').glob('*/player-*/dim0'))
    assert len(folders)==1
    p=folders[0]/('r.%d.7.png'%x)
    assert not p.with_suffix('.png.pending').exists()
    with Image.open(p) as pic:
        assert pic.size==(512,512) and pic.mode=='RGBA'
        for i,col in enumerate(fixture(x)):
            assert pic.getpixel((i%16,i//16))==((col>>16)&255,(col>>8)&255,col&255,255)
    dat=compressed(p.with_suffix('.dat'),512*512)
    assert len(dat)==512*512
    assert all(dat[i*512:i*512+16]==bytes([83])*16 for i in range(16))
    times=compressed(p.with_suffix('.time'),8320)
    assert len(times)==8320 and struct.unpack_from('>q',times)[0]==mapped
    assert bool(struct.unpack_from('>Q',times,8192)[0]&1)==shared
