#!/usr/bin/env python3
"""Sample one explicitly selected, same-owner HotSpot JVM. Never store command lines or file names."""
import argparse
import csv
import ctypes as C
import math
import os
from pathlib import Path
import shutil
import signal
import subprocess
import sys
import threading
import time

FIELDS = """unix_ms elapsed_s sample_ms rss_kib hwm_kib pss_kib private_dirty_kib
private_clean_kib swap_kib threads fds read_bytes write_bytes cancelled_write_bytes rchar wchar
user_cpu_ms system_cpu_ms vram_bytes gpu_state jstat_state jstat_age_ms jvm_uptime_s
heap_used_kib heap_capacity_kib metaspace_used_kib metaspace_capacity_kib compressed_class_kib
ygc ygct_ms fgc fgct_ms cgc cgct_ms gct_ms""".split()
HZ = os.sysconf('SC_CLK_TCK')
STOP = threading.Event()


def stat(root):
    # The comm field can contain spaces and parentheses. No command line is read.
    text = (root / "stat").read_text(errors="replace")
    f = text[text.rindex(')') + 2:].split()
    if f[0] in ('X', 'Z'):
        raise ProcessLookupError
    return int(f[19]), int(f[11]), int(f[12])  # starttime, utime, stime


def numbers(path, keys):
    out = {}
    try:
        with path.open(encoding='ascii', errors='replace') as stream:
            for line in stream:
                key, _, remainder = line.partition(':')
                if key in keys:
                    out[keys[key]] = int(remainder.split()[0])
    except (OSError, ValueError, IndexError):
        # Restricted /proc entries are unavailable, never reported as zero.
        return {}
    return out


class ProcessInfo(C.Structure):
    _fields_ = [('pid', C.c_uint), ('memory', C.c_ulonglong), ('gpuInstance', C.c_uint),
                ('computeInstance', C.c_uint)]


class GPU:
    """NVML query for graphics and, if available, compute contexts. No process names."""
    def __init__(self, pid, enabled):
        self.pid = pid
        self.devices, self.queries = [], []
        self.failure = 'unavailable' if enabled else 'disabled'
        self.active = False
        if not enabled:
            return
        try:
            self.lib = C.CDLL('libnvidia-ml.so.1')
            if self.lib.nvmlInit_v2() != 0:
                return
            self.active = True
            count = C.c_uint()
            if self.lib.nvmlDeviceGetCount_v2(C.byref(count)) != 0:
                return
            for i in range(count.value):
                d = C.c_void_p()
                if self.lib.nvmlDeviceGetHandleByIndex_v2(i, C.byref(d)) == 0:
                    self.devices.append(d)
            for ctx in ('Graphics', 'Compute'):
                for suffix in ('_v3', '_v2'):
                    fn = getattr(self.lib, 'nvmlDeviceGet' + ctx + 'RunningProcesses' + suffix, None)
                    if fn is not None:
                        fn.argtypes = [C.c_void_p, C.POINTER(C.c_uint), C.POINTER(ProcessInfo)]
                        self.queries.append(fn)
                        break
        except (OSError, AttributeError):
            self.queries = []

    def memory(self):
        if not (self.devices and self.queries):
            return '', self.failure
        total = None
        seen = False
        for device in self.devices:
            largest = None
            for query in self.queries:
                capacity = 32
                for attempt in range(3):
                    count = C.c_uint(capacity)
                    entries = (ProcessInfo * capacity)()
                    result = query(device, C.byref(count), entries)
                    if result == 7 and count.value < 65536:  # NVML_ERROR_INSUFFICIENT_SIZE
                        capacity = max(capacity * 2, count.value + 8)
                        continue
                    if result == 0:
                        seen = True
                        for i in range(min(count.value, capacity)):
                            if entries[i].pid == self.pid and entries[i].memory != (1 << 64) - 1:
                                largest = max(largest or 0, entries[i].memory)
                    break
            if largest is not None:
                # The same client may appear in both APIs. Its per-device memory is counted once.
                total = (total or 0) + largest
        if total is not None:
            return total, 'ok'
        return '', 'no_context' if seen else 'unavailable'

    def close(self):
        if self.active:
            self.lib.nvmlShutdown()


def decode_jstat(header, fields):
    if len(fields) != len(header):
        return None
    values = {}
    for key, raw in zip(header, fields):
        try:
            n = float(raw.replace(',', '.'))
            if math.isfinite(n) and n >= 0:
                values[key] = n
        except ValueError:
            continue
    if 'Timestamp' not in values:
        return None
    out = {'jvm_uptime_s': values['Timestamp']}
    for suffix, target in [('U', 'heap_used_kib'), ('C', 'heap_capacity_kib')]:
        # ZGC reports '-' for both survivor spaces. Do not invent a missing young or old measurement.
        if 'E' + suffix in values and 'O' + suffix in values:
            out[target] = round(sum(values.get(prefix + suffix, 0) for prefix in ('E', 'O', 'S0', 'S1')), 1)
    for source, target in [('MU', 'metaspace_used_kib'), ('MC', 'metaspace_capacity_kib'),
                           ('CCSU', 'compressed_class_kib')]:
        if source in values:
            out[target] = values[source]
    for key in ('YGC', 'FGC', 'CGC'):
        if key in values:
            out[key.lower()] = int(values[key])
    for key in ('YGCT', 'FGCT', 'CGCT', 'GCT'):
        if key in values:
            out[key.lower() + '_ms'] = round(values[key] * 1000, 3)
    return out


class Jstat:
    def __init__(self, program, pid, interval):
        self.program = program
        self.pid = pid
        self.interval = interval
        self.child = None
        self.data = None
        self.attempts = 0
        self.retry_after = 0
        self.state = 'disabled' if program is None else 'starting'

    def launch(self):
        if self.program is None or self.attempts >= 3 or time.monotonic() < self.retry_after:
            return
        self.attempts += 1
        self.retry_after = time.monotonic() + 4
        env = os.environ.copy()
        for key in ('_JAVA_OPTIONS', 'JAVA_TOOL_OPTIONS', 'JDK_JAVA_OPTIONS', 'CLASSPATH'):
            env.pop(key, None)
        env['LC_ALL'] = 'C'
        args = [self.program, '-J-Duser.language=en', '-J-Duser.country=US',
                '-J-Xms8m', '-J-Xmx48m', '-J-XX:+UseSerialGC',
                '-gc', '-t', str(self.pid), str(max(100, round(self.interval * 1000)))]
        try:
            child = subprocess.Popen(args, stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                                     env=env, text=True, errors='replace', bufsize=1)
        except OSError:
            self.state = 'unavailable'
            self.attempts = 3
            return
        self.child = child
        self.state = 'starting'
        threading.Thread(target=self.consume, args=(child,), daemon=True).start()

    def consume(self, child):
        header = None
        with child.stdout as stream:
            for line in stream:
                fields = line.split()
                if 'Timestamp' in fields and 'GCT' in fields:
                    header = fields
                elif header:
                    row = decode_jstat(header, fields)
                    if row and child is self.child:
                        self.data = (time.monotonic(), row)

    def sample(self):
        if self.child is not None and self.child.poll() is not None:
            if self.data is not None:
                # A reader that had been working may stop while the game is still running.
                # Retry it, but bound repeated unsuccessful starts and avoid a tight loop.
                self.attempts = 0
            self.state, self.child, self.data = 'unavailable', None, None
        if self.child is None:
            self.launch()
        data = self.data
        if not data:
            return {'jstat_state': self.state}
        age = time.monotonic() - data[0]
        if age > max(3 * self.interval, 3):
            return {'jstat_state': 'stale', 'jstat_age_ms': round(age * 1000)}
        return dict(data[1], jstat_state='ok', jstat_age_ms=round(age * 1000))

    def close(self):
        if self.child is not None:
            if self.child.poll() is None:
                self.child.terminate()
            try:
                self.child.wait(timeout=2)
            except subprocess.TimeoutExpired:
                self.child.kill()
                self.child.wait()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--pid', type=int, required=True)
    parser.add_argument('--out', required=True, help='New UTF-8 TSV file. Existing files are not overwritten.')
    parser.add_argument('--interval', type=float, default=1.0, help='Sampling period in seconds, at least 0.1')
    parser.add_argument('--duration', type=float, default=0, help='Seconds, or 0 to wait for JVM termination')
    parser.add_argument('--smaps-every', type=int, default=1, help='Read smaps_rollup every N samples. 0 disables it.')
    parser.add_argument('--no-gpu', action='store_true')
    j = parser.add_mutually_exclusive_group()
    j.add_argument('--jstat')
    j.add_argument('--no-jstat', action='store_true')
    args = parser.parse_args()
    if not (args.pid > 0 and math.isfinite(args.interval) and args.interval >= 0.1
            and math.isfinite(args.duration) and args.duration >= 0 and args.smaps_every >= 0):
        parser.error('Invalid PID or sample interval')
    root = Path('/proc') / str(args.pid)
    try:
        token = stat(root)[0]
        java = Path(os.readlink(root / 'exe'))
        if root.stat().st_uid != os.geteuid() or java.name not in ('java', 'javaw'):
            parser.error('Expected an explicitly selected java process of the current user')
    except OSError:
        parser.error('The selected process is unavailable')
    sibling = java.with_name('jstat')
    program = None if args.no_jstat else args.jstat or (str(sibling) if sibling.is_file() else shutil.which('jstat') or 'jstat')
    try:
        target = open(args.out, 'x', encoding='utf-8', newline='')
    except OSError:
        parser.error('Could not create the new output file. Check its directory and whether it already exists.')
    for sig in (signal.SIGTERM, signal.SIGINT):
        signal.signal(sig, lambda *_: STOP.set())
    gpu = GPU(args.pid, not args.no_gpu)
    sampler = Jstat(program, args.pid, args.interval)
    started = time.monotonic()
    n = 0
    due = started
    try:
        with target:
            writer = csv.DictWriter(target, fieldnames=FIELDS, delimiter='\t', lineterminator='\n')
            writer.writeheader()
            target.flush()
            while not STOP.is_set():
                now = time.monotonic()
                if args.duration and now - started >= args.duration:
                    break
                try:
                    current, user, system = stat(root)
                    if current != token:
                        break
                    row = {'unix_ms': time.time_ns() // 1000000, 'elapsed_s': round(now - started, 3),
                           'user_cpu_ms': round(1000 * user / HZ), 'system_cpu_ms': round(1000 * system / HZ)}
                    row.update(sampler.sample())
                    row.update(numbers(root / 'status', {'VmRSS':'rss_kib', 'VmHWM':'hwm_kib', 'VmSwap':'swap_kib',
                                                        'Threads':'threads'}))
                    if args.smaps_every and n % args.smaps_every == 0:
                        row.update(numbers(root / 'smaps_rollup', {'Rss':'rss_kib', 'Pss':'pss_kib',
                                                                  'Private_Dirty':'private_dirty_kib',
                                                                  'Private_Clean':'private_clean_kib'}))
                    io = ('read_bytes', 'write_bytes', 'cancelled_write_bytes', 'rchar', 'wchar')
                    row.update(numbers(root / 'io', {key:key for key in io}))
                    try:
                        row['fds'] = len(os.listdir(root / 'fd'))
                    except OSError:
                        row['fds'] = ''
                    row['vram_bytes'], row['gpu_state'] = gpu.memory()
                    if stat(root)[0] != token:
                        break
                except (FileNotFoundError, ProcessLookupError, PermissionError):
                    break
                row['sample_ms'] = round((time.monotonic() - now) * 1000, 3)
                writer.writerow(row)
                target.flush()
                n += 1
                due += args.interval
                now = time.monotonic()
                if due < now:
                    due += (int((now - due) / args.interval) + 1) * args.interval
                until = min(due, started + args.duration) if args.duration else due
                STOP.wait(max(0, until - now))
    finally:
        sampler.close()
        gpu.close()
    print('monitor rows=%d' % n, file=sys.stderr)
    return 0 if n else 1


if __name__ == '__main__':
    sys.exit(main())
