"""Two local-only starts, a Minecraft status reply and a clean console stop. Run from a fresh test directory."""
import os, pathlib, re, socket, struct, time, subprocess, json, sys
d=pathlib.Path(__file__).resolve().parent
p=d/'project'
dest=p/'run/server'
properties=dest/'server.properties'
world=dest/'WayFarMapTest'
host='127.0.0.1'
port=25679
def varint(n):
    out=[]
    while n>127:
        out.append((n&127)|128)
        n>>=7
    return bytes(out+[n])
def read(sock,n):
    if n<0 or n>1048576: raise ValueError('bad status length')
    buf=b""
    while len(buf)<n:
        data=sock.recv(n-len(buf))
        if not data: raise EOFError("connection closed")
        buf+=data
    return buf
def vint(sock):
    n=0
    for i in range(5):
        c=read(sock,1)[0]; n |= (c & 127) << (7*i)
        if c<128: return n
    raise ValueError("invalid varint")
def status():
    with socket.create_connection((host,port),timeout=7) as sock:
        h=host.encode('ascii')
        body=bytes((0,5))+varint(len(h))+h+struct.pack('>H',port)+bytes((1,))
        sock.sendall(varint(len(body))+body+bytes((1,0)))
        n=vint(sock)
        if not 3<=n<=1048576 or vint(sock)!=0: raise ValueError('bad server reply')
        data=json.loads(read(sock,vint(sock)).decode('utf-8'))
    if not isinstance(data,dict):
        print('CHECK not ready: status type',type(data).__name__,flush=True)
        return False
    names=[m['modid'].lower() for m in data.get('modinfo',{}).get('modList',[])]
    print("CHECK response version=%s protocol=%s online=%s mod_count=%d wayfarmap=%s" %
        (data['version']['name'],data['version']['protocol'],data['players']['online'],len(names),'wayfarmap' in names),flush=True)
    assert data['version']['protocol']==5 and 'wayfarmap' in names
    return True
def available():
    with socket.socket(socket.AF_INET,socket.SOCK_STREAM) as s:
        s.setsockopt(socket.SOL_SOCKET,socket.SO_REUSEADDR,1)
        s.bind((host,port))
def check_listener():
    output=subprocess.check_output(['ss','-H','-ltn','sport = :'+str(port)],text=True)
    rows=output.strip().splitlines()
    assert len(rows)==1 and rows[0].split()[3] in [host+':'+str(port),'[::ffff:'+host+']:'+str(port)],'Unexpected bind'
    print('CHECK only loopback listener on server port',flush=True)
def run(i):
    available()
    path=d/('run-%d.log'%i)
    checkpoint=world/'level.dat'
    if i==1:
        assert not world.exists()
    else:
        assert checkpoint.is_file()
        prior=checkpoint.stat()
    print('CHECK starting attempt',i,flush=True)
    with path.open('w') as stream:
        cmd=['./gradlew','--offline','--console=plain','--no-configuration-cache','--max-workers=3','-I','../verify.gradle','runServer25']
        proc=subprocess.Popen(cmd,cwd=p,stdin=subprocess.PIPE,stdout=stream,stderr=subprocess.STDOUT,text=True)
        started=time.monotonic()
        try:
            while proc.poll() is None:
                text=path.read_text(errors='replace')
                if 'Do you accept the minecraft EULA?' in text:
                    raise RuntimeError('The launch task does not see the existing EULA file')
                if re.search(r'Done \([0-9.,]+s\)!',text): break
                if time.monotonic()-started>420: raise TimeoutError('No Done within 420 seconds')
                time.sleep(0.5)
            if proc.poll() is not None: raise RuntimeError('Server exited before Done, status '+str(proc.returncode))
            print('CHECK Done after %.1f s including build'%(time.monotonic()-started),flush=True)
            check_listener()
            ready_by=time.monotonic()+20
            while not status():
                if time.monotonic()>ready_by: raise TimeoutError('No valid status after Done')
                time.sleep(.5)
            proc.stdin.write('help wf\nlist\nsave-all\n')
            proc.stdin.flush()
            time.sleep(2)
        finally:
            if proc.poll() is None:
                try:
                    proc.stdin.write('stop\n');proc.stdin.flush()
                except BrokenPipeError:
                    pass
                try: proc.wait(timeout=100)
                except subprocess.TimeoutExpired:
                    proc.terminate();proc.wait(timeout=30)
    text=path.read_text(errors='replace')
    data={'build':proc.returncode==0 and 'BUILD SUCCESSFUL' in text,'stopped':'Stopping server' in text,
          'saved':'Saving worlds' in text or 'Saving chunks for level' in text,'level':checkpoint.is_file()}
    print('CHECK',i,data,flush=True)
    if not all(data.values()): raise RuntimeError('Incomplete stop or save')
    if i>1: assert checkpoint.stat().st_mtime_ns>prior.st_mtime_ns
    available()
    print('CHECK listener released, level.dat bytes',checkpoint.stat().st_size,flush=True)
if __name__ == '__main__':
    for i in [1,2]:
        run(i)
        if i==1:
            (d/'first.dat').write_bytes((world/'level.dat').read_bytes())
