"""Private loopback only. No account data, external servers, user worlds or interactive prompts."""
import hashlib, json, os, pathlib, re, runpy, shutil, signal, socket, subprocess, tempfile, time, uuid
from preflight import isolated
from diskcheck import verify_region, verify_local
from pathlib import Path

isolated()
base = Path(__file__).resolve().parent
repo = base.parent/'project'
rev = '366e5f5d7201ea03e67b84d5045e286a9128f834'
if subprocess.check_output(['git','-C',repo,'rev-parse','HEAD'],text=True).strip()!=rev:
    raise RuntimeError('Unexpected checkout')
if not __debug__: raise RuntimeError('Checks require Python assertions')
lab = Path(tempfile.mkdtemp(prefix='trial-',dir=base))
print('CHECK isolated',lab.name,'revision',rev[:8],flush=True)
origin = repo/'run/server/eula.txt'
def accepted(file):
    if file.is_symlink() or not file.is_file(): return False
    return [s.strip() for s in file.read_text().splitlines() if s.strip() and not s.strip().startswith('#')]==['eula=true']
assert accepted(origin), 'Existing acceptance not present'
port = 25684
network = runpy.run_path(str(base.parent/'test-server.py'))
for name in ['available','check_listener','status']: network[name].__globals__['port'] = port
actors = {}
started = time.monotonic()
def note(what,*args): print('CHECK +%.1fs'%(time.monotonic()-started),what,*args,flush=True)
def uuid_for(name):
    value = hashlib.md5(('OfflinePlayer:'+name).encode(),usedforsecurity=False).digest()
    return str(uuid.UUID(bytes=value,version=3))
names = ['MapAuditOne','MapAuditTwo']
allowed = [dict(name=name,uuid=uuid_for(name)) for name in names]
profile = lab/'hub'/'run'/'server'
world = profile/'WayFarMapNetTest'
surface = world/'wayfarmap/teams/everyone/dim0/surface'
def mkproject(role):
    target = lab/role
    subprocess.run(['git','clone','-q','--local','--no-hardlinks','--single-branch','--branch','3d-map-reports',repo,target],check=True)
    assert subprocess.check_output(['git','-C',target,'rev-parse','HEAD'],text=True).strip()==rev
    assert not (target/'run').exists()
    # Reuse only generated Forge build inputs from the identical clean development revision.
    for path in ('build/rfg','.gradle/9.3.1/executionHistory'):
        if (repo/path).is_dir(): shutil.copytree(repo/path,target/path)
    if role!='hub':
        client = target/'run/client'
        (client/'probe').mkdir(parents=True)
        (client/'options.txt').write_text('renderDistance:4\nmaxFps:30\nfancyGraphics:false\nsnooperEnabled:false\npauseOnLostFocus:false\nenableVsync:false\nmipmapLevels:0\n')
def prepare():
    mkproject('hub')
    (profile/'config/Wayfarmap').mkdir(parents=True)
    assert not (profile/'eula.txt').exists()
    shutil.copyfile(origin,profile/'eula.txt')
    (profile/'ops.json').write_text('[]')
    (profile/'whitelist.json').write_text(json.dumps(allowed,indent=2))
    (profile/'server.properties').write_text(
        'server-ip=127.0.0.1\nserver-port=25684\nlevel-name=WayFarMapNetTest\nlevel-type=FLAT\n'
        'generate-structures=false\nlevel-seed=314159265\nview-distance=4\nmotd=WayFarMap loopback probe\n'
        'white-list=true\nmax-players=2\nonline-mode=false\nenable-rcon=false\nenable-query=false\n'
        'snooper-enabled=false\nallow-flight=false\nenable-command-block=false\npvp=false\n'
        'spawn-monsters=false\nspawn-animals=false\nspawn-npcs=false\ndifficulty=0\n')
    (profile/'config/Wayfarmap/server.cfg').write_text('server {\n    B:shareMapWithEveryone=true\n    B:mergeTeamMapsIntoShared=false\n}\n')
    assert not world.exists()
def authorization():
    assert accepted(profile/'eula.txt') and (profile/'eula.txt').read_bytes()==origin.read_bytes()
    assert json.loads((profile/'ops.json').read_text())==[]
    white = json.loads((profile/'whitelist.json').read_text())
    assert len(white)==2 and {p['name']:p['uuid'] for p in white}=={p['name']:p['uuid'] for p in allowed}
    fields = dict(line.split('=',1) for line in (profile/'server.properties').read_text().splitlines() if line and not line.startswith('#'))
    assert all(fields[k]==v for k,v in [('server-ip','127.0.0.1'),('server-port',str(port)),('white-list','true'),
        ('online-mode','false'),('enable-query','false'),('enable-rcon','false'),('snooper-enabled','false'),('max-players','2')])
    note('whitelist verified for exactly two synthetic accounts with zero operators')
def launch(role, iteration=1):
    if role=='hub':
        authorization()
        network['available']()
    else:
        network['check_listener']()
        mkproject(role)
    log = lab/(role+'-'+str(iteration)+'.log')
    cmd = ['./gradlew','--offline','--no-daemon','--console=plain','--no-configuration-cache','--max-workers=2',
           '-Dorg.gradle.jvmargs=-Xmx1152m -XX:ActiveProcessorCount=4','-I',str(base/'probe.gradle'),
           'runServer25' if role=='hub' else 'runClient25']
    with log.open('x') as out:
        proc = subprocess.Popen(cmd,cwd=lab/role,stdin=subprocess.PIPE if role=='hub' else subprocess.DEVNULL,
            stdout=out,stderr=subprocess.STDOUT,text=True,start_new_session=True)
    actors[role] = (proc,log)
    note('launch',role,iteration)
def text(role): return actors[role][1].read_text(errors='replace')
def command(action):
    p = actors['hub'][0]
    p.stdin.write(action+'\n');p.stdin.flush()
def marks(role):
    return {p.name for p in (lab/role/'run/client/probe').iterdir()}
def wait(test,timeout,desc):
    until = time.monotonic()+timeout
    previous = None
    while True:
        for name,(proc,path) in actors.items():
            if proc.poll() is not None: raise RuntimeError(name+' exited before '+desc)
            if name!='hub' and 'disconnected' in marks(name): raise RuntimeError(name+' disconnected before '+desc)
        report = {name:sorted(marks(name)) for name in actors if name != 'hub'}
        if report!=previous and report: note('observed',report)
        previous=report
        if test(): return
        if time.monotonic()>until: raise TimeoutError(desc)
        time.sleep(0.7)
def ready():
    try: return network['status']()
    except (KeyError, TypeError, AssertionError, EOFError, OSError, ValueError):
        return False
def boot(i):
    launch('hub',i)
    wait(lambda:re.search(r'Done \([0-9.,]+s\)!',text('hub')),360,'server ready')
    network['check_listener']()
    wait(ready,25,'successful ping')
    assert 'Forge Mod Loader has successfully loaded 70 mods' in text('hub')
    authorization()
    command('help wf\nwhitelist list\nlist')
    note('server ready',i)
def end(role):
    proc,log = actors[role]
    if proc.poll() is None:
        if role=='hub':
            try: command('save-all\nstop')
            except BrokenPipeError: pass
        else: (lab/role/'run/client/probe/stop').touch()
        try: proc.wait(timeout=95)
        except subprocess.TimeoutExpired:
            note('timeout',role)
            os.killpg(proc.pid,signal.SIGTERM)
            proc.wait(timeout=40)
    contents = text(role)
    del actors[role]
    note('exit',role,proc.returncode)
    if proc.returncode != 0 or 'BUILD SUCCESSFUL' not in contents: raise RuntimeError(role+' failed')
    if role=='hub':
        assert 'Stopping server' in contents and 'Saving chunks for level' in contents
        assert (world/'level.dat').is_file()
        network['available']()
        authorization()
        note('server stopped and port released')
    else:
        assert 'closing' in marks(role) and 'disconnected' not in marks(role)
        assert 'Forge Mod Loader has successfully loaded 70 mods' in contents
        note('client shutdown clean',role)
def verify_bin(cols):
    for x in cols:
        f=surface/('r.%d.7.bin'%x)
        assert f.is_file() and f.stat().st_size>0
        verify_region(surface,x,allowed[int(x>0)]["uuid"])
    note('server region binaries',len(cols))
def local(role):
    for x in [-12,12]:
        mapped = verify_region(surface,x,allowed[int(x>0)]["uuid"])
        verify_local(lab/role/'run/client',x,mapped,role=='restore' or (x<0)!=(role=='one'))
    note('PNG, heights, timestamps and origins match on disk',role)
def stored():
    return {p.name:p.read_bytes() for p in [surface/'r.-12.7.bin',surface/'r.12.7.bin']}
def full():
    prepare()
    boot(1)
    common = {'initialized','loopback','active','hello6'}
    upload = common|{'seed','sent','ack','confirmed','cursor'}
    received = {'wire','applied'}
    launch('one')
    wait(lambda:upload<=marks('one'),330,'first upload and matching confirmation')
    verify_bin([-12])
    launch('two')
    wait(lambda:upload|received<=marks('two') and received<=marks('one'),330,'two-way map exchange')
    verify_bin([-12,12])
    wait(ready,25,'in-game ping')
    command('list\nsave-all')
    time.sleep(3)
    hub=text('hub')
    for name in names: assert re.search(re.escape(name)+r'\[[^\]]*127\.0\.0\.1:\d+\] logged in with entity id',hub)
    note('two simultaneous authorized clients received the exact peer chunk')
    end('two')
    end('one')
    end('hub')
    local('one')
    local('two')
    before=stored()
    boot(2)
    assert stored()==before
    launch('restore')
    wait(lambda:common|received|{'empty','wireSelf','appliedSelf'}<=marks('restore'),330,'fresh-account recovery')
    note('recovered both server regions on an empty second client after restart')
    wait(ready,25,'in-game ping')
    end('restore')
    end('hub')
    assert stored()==before
    local('restore')
    note('PASS normal Wire v6 map upload, ack, two recipients, restart, empty-profile restore, clean shutdown')
try: full()
finally:
    for role in ['restore','two','one','hub']:
        if role in actors:
            try: end(role)
            except Exception as exc: note('cleanup',role,type(exc).__name__)
