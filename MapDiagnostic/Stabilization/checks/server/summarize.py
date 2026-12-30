from pathlib import Path
import gzip, re, struct,collections
def tag(content,name):
    header=b'\x04'+struct.pack('>H', len(name))+name.encode('ascii')
    assert content.count(header)==1, name
    return struct.unpack('>q',content.split(header,1)[1][:8])[0]
def metadata(path):
    payload=gzip.decompress(Path(path).read_bytes())
    assert b'WayFarMapTest' in payload
    return [tag(payload,k) for k in ('RandomSeed','Time','DayTime','LastPlayed')]
def inspect(logfile):
    s=Path(logfile).read_text(errors='replace')
    errors=collections.Counter()
    for line in s.splitlines():
        if '/ERROR]' in line or '/FATAL]' in line:
            match=re.search(r'/(?:ERROR|FATAL)\] \[([^\]]+)\]', line)
            errors[match[1] if match else 'other']+=1
    print(logfile,'errors by logger',sorted(errors.items()))
    print('WayFarMap stack frames',len(re.findall(r'(?:at |/)WayFarMap\.',s)))
    print('WayFarMap warnings/errors',sum(1 for line in s.splitlines() if re.search(r'/(?:WARN|ERROR|FATAL)\]',line) and 'wayfarmap' in line.lower()))
    for pattern in [r'WayFarMap version [\w.\-+]+',r'Starting Minecraft server on 127\.0\.0\.1:\d+',r'Done \([0-9.,]+s\)!',r'Forge Mod Loader has successfully loaded \d+ mods',r'There are 0/1 players online',r'Saved the world',r'Stopping server',r'Saving worlds',r'BUILD SUCCESSFUL in [\dms ]+']:
        found=re.search(pattern,s)
        if found: print(found[0])
    print('loaded',re.findall(r'Loading dimension (-?\d+) \(WayFarMapTest\)',s))
    print('unloaded',re.findall(r'Unloading dimension (-?\d+)',s))
for ix in [1,2]: inspect('run-%d.log'%ix)
before=metadata('first.dat')
after=metadata('project/run/server/WayFarMapTest/level.dat')
print('same test world seed',before[0]==after[0]==314159265,'time',before[1],after[1],'day',before[2],after[2],'LastPlayed increased',after[3]>before[3])
assert before[0]==after[0]==314159265 and before[1]<after[1] and before[3]<after[3]

payload=gzip.decompress(Path('project/run/server/WayFarMapTest/data/wayfarmap_chunkload.dat').read_bytes())
assert payload[:3]==b"\x0a\x00\x00" and payload[3:10]==b"\x09\x00\x04jobs" and payload[11:16]==b"\x00"*5
print("Chunk cache jobs empty and valid NBT")
