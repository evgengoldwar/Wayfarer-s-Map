"""Run from the root of a clean build. Input is the reobfuscated mod JAR."""
from pathlib import Path
from collections import Counter
import hashlib
import json
import sys
import zipfile

jar = Path(sys.argv[1])
dev = Path("build/classes/java/dev")
dev_types = {str(f.relative_to(dev)) for f in dev.rglob("*.class")}
assert dev_types, "Build devClasses first"
with zipfile.ZipFile(jar) as archive:
    assert not archive.testzip()
    entries = set(archive.namelist())
    types = {f for f in entries if f.endswith(".class")}
    versions = Counter(int.from_bytes(archive.read(f)[6:8], "big") for f in types)
    assert versions.keys() == {52}
    assert dev_types.isdisjoint(entries), sorted(dev_types & entries)
    assert "WayFarMap/Development.class" in types
    assert "WayFarMap/WayFarMap.class" in types
    for resource in ("mcmod.info", "mixins.wayfarmap.json", "mixins.wayfarmap.late.json", "mixins.wayfarmap.refmap.json"):
        assert json.loads(archive.read(resource))
    for language in ("en_US", "uk_UA", "ru_RU", "zh_CN"):
        assert archive.read("assets/wayfarmap/lang/" + language + ".lang").decode("utf-8")
    print(jar.name, jar.stat().st_size, hashlib.sha256(jar.read_bytes()).hexdigest())
    print("CRC OK. Class versions", dict(versions), "dev classes excluded", len(dev_types))
