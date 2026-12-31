"""Verify final-client test archives, with the old DONE-in-archive order reported for reference builds."""
from collections import Counter
import csv, io, re, statistics, sys, zipfile
from pathlib import PurePosixPath, Path
from PIL import Image

def time_summary(values):
    times=sorted(int(v)/1e6 for v in values)
    return dict(median_ms=round(statistics.median(times),2), p95_ms=round(times[int(len(times)*.95)-1],2), max_ms=round(times[-1],2))

def inspect(file):
    print(Path(file).name)
    with zipfile.ZipFile(file) as z:
        names=z.namelist()
        assert len(names)==len(set(names)), "duplicate entry"
        assert not z.testzip(), "CRC"
        get=lambda name:z.read(next(n for n in names if n.endswith("/"+name))).decode("utf-8")
        log=get("allblocks.log")
        expected=int(re.findall(r"planned (\d+) shots",log)[-1])
        table=list(csv.DictReader(io.StringIO(get("checks.tsv")),delimiter="\t"))
        ndata=[r for r in table if int(r["points"])>0]
        print("CRC OK, entries",len(names),"DONE inside ZIP",any(n.endswith("/DONE") for n in names))
        print("maps planned",expected,"evaluated",len(ndata),"holes",sum(int(r["holes"]) for r in table),"settled=false",log.count("settled=false"),"game fixed timeout",log.count("not seen drawn"))
        if "nature: four" in log:
            print(next(line for line in log.splitlines() if "nature: four" in line))
        files=[n for n in names if "/screenshots/" in n and n.endswith(".png")]
        maps=[n for n in files if "-map-" in n and "/ab-" in n]
        assert len(maps)==expected,(len(maps),expected)
        shots={PurePosixPath(n).name for n in files if "/sweep-" in n}
        sizes=Counter()
        for n in files:
            with Image.open(io.BytesIO(z.read(n))) as im:
                im.load()
                sizes[im.size]+=1
                assert not all(a==b for a,b in im.convert("RGB").getextrema()), "constant image "+n
        print("PNG decoded",len(files),dict(sizes),"maps",len(maps),"game",sum("-game-" in n for n in files),"diagnostic",sum("-diagnostic-" in n for n in files),"sweep",len(shots))
        if shots or "HUD_SWEEP" in log:
            assert shots=={f"sweep-{i:02}-{kind}.png" for i in range(27) for kind in ("hud","map")},shots
            rows=list(csv.DictReader(io.StringIO(get("hud-sweep.tsv")),delimiter="\t"))
            assert [int(r["step"]) for r in rows]==list(range(200))
            modes={r["view"] for r in rows[:54]}
            assert {"flat","bare","biomes","caves","topo"}<=modes
            assert len({(r["shape"],r["size"],r["zoom"]) for r in rows[:54:2]})==27
            assert all(int(r["frames"])>= (10 if int(r["step"])<54 else 2) for r in rows)
            print(next(line for line in log.splitlines() if "HUD_SWEEP" in line))
            print("modes",sorted(modes),"reload ms",[round(int(r["reloadNs"])/1e6,2) for r in rows if int(r["reloadNs"])])
            for i,kind in enumerate(("hud","map")):
                print(kind,"first frame",time_summary([r["firstFrameNs"] for r in rows[i::2]]))
for file in sys.argv[1:]:
    inspect(file)
