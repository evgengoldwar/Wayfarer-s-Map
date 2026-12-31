from pathlib import Path
import sys, gzip, struct, shutil, hashlib, json
from PIL import Image
root=Path(__file__).resolve().parent
uid='31c4910d-9b69-4725-8969-9ed53ac8a7dc'
account=Path(f'wayfarmap/singleplayer/wfall/player-{uid}')
def inspect(profile,expected):
    save=profile/'saves/wfall'
    data=gzip.decompress((save/'level.dat').read_bytes())
    assert b'LevelName\x00\x05wfall' in data
    assert b'generatorName\x00\x04flat' in data
    assert b'RandomSeed'+struct.pack('>q',1234) in data
    assert (save/'playerdata'/f'{uid}.dat').is_file()
    assert (profile/account/'world.txt').read_text().strip()=='1234'
    if not expected:
        assert b'e5c7dab91e' in data
        assert '2000\t2000\tminecraft\tminecraft:stone@0' in (profile/'wayfarmap/Test/allblocks-layout.tsv').read_text()
        assert 'CHECK 9 shots' in (profile/'wayfarmap/Test/allblocks.log').read_text()
    d=profile/account/'dim0'
    with Image.open(d/'r.3.3.png') as im:
        im.load()
        assert im.size==(512,512)
        im=im.convert('RGBA')
        assert im.getpixel((464,464))==(132,132,132,255)
        assert im.getpixel((3,3))==((51,17,expected,255) if expected else (0,0,0,0))
    assert (d/'blocks/r.3.3.wfb').read_bytes()[:4]==b'WFB1'
    assert not list(d.rglob('*.pending'))
    for suf in ('dat','light','time'):
        content=gzip.decompress((d/f'r.3.3.{suf}').read_bytes())
        assert len(content)>=8192
    print('PROFILE VERIFIED',profile.parent.parent.name,'gen',expected,'seed 1234 stone FF848484 WFB1',
          hashlib.sha256((d/'blocks/r.3.3.wfb').read_bytes()).hexdigest()[:16],flush=True)
def copy(source,target,current,stop):
    inspect(source,current)
    assert source.resolve()!=target.resolve() and not target.exists()
    target.mkdir(parents=True)
    for name in ['config','saves/wfall','wayfarmap/singleplayer/wfall']:
        src=source/name
        assert not src.is_symlink() and not any(p.is_symlink()for p in src.rglob('*'))
        shutil.copytree(src,target/name)
    (target/'wayfarmap/Test').mkdir(parents=True)
    (target/'wayfarmap/Test/ToggleTest.properties').write_text('test=false\n')
    (target/'.isolated-wfm-probe').write_text(f'wfall-1234-from-metaref\n{current}\n{stop}\n')
if __name__=='__main__':
    new=root/'candidate/run/client'
    old=root/'legacy/run/client'
    step=sys.argv[1]
    if step=='init':
        copy(root.parent/'metaref/run/client',new,0,2)
    elif step=='second':
        inspect(new,2)
        (new/'.isolated-wfm-probe').write_text('wfall-1234-from-metaref\n2\n3\n')
    elif step=='legacy':
        copy(new,old,3,4)
    elif step=='verify':
        inspect(old,4)
    else:
        raise ValueError(step)
