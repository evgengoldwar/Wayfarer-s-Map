import ctypes, socket, subprocess

def isolated():
    if [name for _,name in socket.if_nameindex()] != ['lo']: raise RuntimeError('Expected only lo')
    for family in ['-4','-6']:
        if subprocess.check_output(['ip',family,'route','show','default']): raise RuntimeError('Default route exists')
    with socket.socket() as test:
        test.bind(('127.0.0.1',0))
    print('CHECK network namespace loopback only, no default route')
    display=ctypes.CDLL('libX11.so.6')
    display.XOpenDisplay.argtypes=[ctypes.c_char_p]
    display.XOpenDisplay.restype=ctypes.c_void_p
    connection=display.XOpenDisplay(None)
    if not connection: raise RuntimeError('No local display')
    display.XCloseDisplay.argtypes=[ctypes.c_void_p]
    display.XCloseDisplay(connection)
    print('CHECK local X11 display available')

if __name__=='__main__': isolated()

if __name__=='__main__':
    import sys, pathlib
    if 'files' in sys.argv:
        home=pathlib.Path.home()
        paths=['.gradle/caches/9.3.1','.gradle/jdks','.gradle/wrapper/dists','.jdks/ms-25.0.4/bin/java']
        for target in paths:
            assert (home/target).exists(),target
        assert pathlib.Path('../project/.git').is_dir() and pathlib.Path('../test-server.py').is_file()
        assert pathlib.Path('../project/run/server/eula.txt').is_file()
        assert not (home/'.minecraft').exists() and not (home/'.config/PrismLauncher').exists()
        assert not (home/'.gradle/daemon').exists()
        for name in ['caches','wrapper','jdks']:
            (home/'.gradle'/name/'.temporary-map-check').touch()
        print('CHECK project read-only, empty home, no host daemon, overlay caches available')
