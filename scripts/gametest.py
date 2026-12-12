#!/usr/bin/env python3
"""Run headless 26.3 GameTests: build once with Gradle, then start every selected target as its own JVM.

  python3 scripts/gametest.py 'monster_*'            baseline tests matching a glob; the usual run while iterating
  python3 scripts/gametest.py                        the baseline: every fixture that needs no dedicated runtime
  python3 scripts/gametest.py lobbyRuntime           a dedicated suite (--list names them)
  python3 scripts/gametest.py personalHunt=storage   a suite's fault scenario
  python3 scripts/gametest.py baseline lobbyRuntime  several targets, side by side as the machine allows (--jobs)
  python3 scripts/gametest.py --all                  the baseline, every dedicated suite and every fault scenario

Each run owns a fresh directory below .local/, removed again once it passes; a failing run keeps it with its log.
The watchdog stops a run that exceeds --timeout or writes more than 300 MB of log. Java is this script's own child,
so stopping a run never signals anything else.

Every result says where its time went: starting the server, running the tests, shutting down. A run of several tests
also names its slowest ones, and several targets end with the sum over their JVMs.

Several targets run side by side, as many as the machine has processors and memory for: one JVM per four processors
but at least two, and no more than one per 4 GB of memory (see capacity()). Side by side, each JVM compiles with two
JIT threads and sees at most its share of the processors, so that its own background threads do not crowd out the
others. Every checkout on this machine shares the same limit on GameTest JVMs (or ROR_GAMETEST_SLOTS). A run that
finds them all busy prints WAIT and starts when another one ends, so tests launched from several checkouts at once queue
instead of exhausting the host's memory together. Waiting is normal; do not start the JVM some other way to skip it.
"""
from pathlib import Path
import argparse
import fcntl
import json
import os
import re
import shutil
import signal
import subprocess
import sys
import time
import uuid
import xml.etree.ElementTree as ElementTree

ROOT = Path(__file__).resolve().parents[1]
LAUNCH_SPEC = ROOT / 'platforms/mc263/build/gametest-launch.json'
LAUNCH_SPEC_COMMAND = [str(ROOT / 'gradlew'), ':platforms:mc263:writeGameTestLaunchSpec', '--console=plain']
# Only a suite that loads mods of gradle/test-server-mods.lock.json needs them downloaded; the launch merely names them.
LOCKED_MODS_COMMAND = [str(ROOT / 'gradlew'), ':platforms:mc263:downloadLockedMods', '--console=plain']
BASELINE = 'baseline'
LOG_LIMIT = 300 * 1024 * 1024
STALE_SECONDS = 3600
TEST_GLOB = re.compile(r'[a-z0-9_*?]+')
RUNNING = re.compile(r'\d+ tests are now running at position')
COMPLETE = re.compile(r'=+ (\d+) GAME TESTS COMPLETE IN')
CLOCK = re.compile(r'\[(\d\d):(\d\d):(\d\d)\]')
REQUIRED_FAILED = re.compile(r'(\d+) required tests failed')
NOTHING_SELECTED = ') found no tests'
RUN_DIRECTORY = re.compile(r'[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}')
# dev.rushorrot.gametest.TestReport writes every test's running time there, relative to the run's own directory.
REPORT = 'gametest-report.xml'
REPORT_ARG = '-Dror.test.report='
SLOWEST = 5
SLOT_COUNT_VARIABLE = 'ROR_GAMETEST_SLOTS'
# Measured on a 4-processor, 15 GB machine (#128): one JVM alone keeps about 3.3 processors busy, yet two side by side
# finish --all in three quarters of the time, since each spends much of its run starting, shutting down or waiting.
# A third gained 5 % for 1.7 GB more memory and more timing failures.
PROCESSORS_PER_JVM = 4
# The heap is capped at 3 GB; a baseline JVM peaks at about 2.5 GB resident, and the machine needs some for itself.
MEMORY_PER_JVM = 4 * 2**30
# Side by side, the JIT's own threads were what used the most processor time; two of them took 10 % off --all.
SIDE_BY_SIDE_JVM_ARGS = ['-XX:CICompilerCount=2']


def processors():
    """Processors this process may run on."""
    try:
        return len(os.sched_getaffinity(0))
    except AttributeError:  # Not on Linux.
        return os.cpu_count() or 1


def memory():
    """The machine's physical memory in bytes."""
    return os.sysconf('SC_PAGE_SIZE') * os.sysconf('SC_PHYS_PAGES')


def capacity(processor_count=None, memory_bytes=None):
    """GameTest JVMs this machine runs side by side: one per PROCESSORS_PER_JVM processors, at least two, and no
    more than its memory holds."""
    processor_count = processors() if processor_count is None else processor_count
    memory_bytes = memory() if memory_bytes is None else memory_bytes
    return max(1, min(max(2, processor_count // PROCESSORS_PER_JVM), memory_bytes // MEMORY_PER_JVM))


def side_by_side_args(jobs, processor_count=None):
    """What each of `jobs` JVMs running together adds to its launch: fewer JIT threads, and no more processors than
    its share (or PROCESSORS_PER_JVM), which also bounds the threads the JVM and Minecraft size by them."""
    if jobs < 2:
        return []
    processor_count = processors() if processor_count is None else processor_count
    return [*SIDE_BY_SIDE_JVM_ARGS, f'-XX:ActiveProcessorCount={max(PROCESSORS_PER_JVM, processor_count // jobs)}']


class Slots:
    """The machine-wide limit on GameTest JVMs. --jobs only bounds one invocation; several checkouts testing at once
    used to add their JVMs together until the host ran out of memory. A slot is a locked file below the user's cache
    directory, and the lock is handed to the JVM itself: it is free again the moment that JVM is gone, however its
    runner ended."""

    def __init__(self, directory=None, count=None):
        cache = Path(os.environ.get('XDG_CACHE_HOME') or Path.home() / '.cache')
        self.directory = Path(directory or cache / 'rush_or_rot/gametest-slots')
        try:
            configured = os.environ.get(SLOT_COUNT_VARIABLE)
            self.count = count if count is not None else int(configured) if configured is not None else capacity()
        except ValueError:
            self.count = 0
        if self.count < 1:
            raise ValueError(f'{SLOT_COUNT_VARIABLE} must be a positive number of JVMs')

    def take(self):
        """A descriptor holding a free slot, or None while every slot is taken."""
        self.directory.mkdir(parents=True, exist_ok=True)
        for index in range(self.count):
            slot = os.open(self.directory / f'{index}.lock', os.O_RDWR | os.O_CREAT, 0o600)
            try:
                fcntl.flock(slot, fcntl.LOCK_EX | fcntl.LOCK_NB)
                return slot
            except BlockingIOError:
                os.close(slot)
        return None

    def busy(self, label):
        return f'WAIT {label}: every GameTest slot of this machine is busy ({self.count}); it starts when another run ends'

    def wait(self, label):
        """Block until a slot is free, saying once that this run is queued."""
        slot = self.take()
        if slot is None:
            print(self.busy(label), flush=True)
        while slot is None:
            time.sleep(0.5)
            slot = self.take()
        return slot


class Target:
    """One JVM: what it is called, where its fresh directory goes and what it adds to the shared launch."""

    def __init__(self, label, storage, jvm_args, locked_mods=False):
        self.label, self.storage, self.jvm_args, self.locked_mods = label, storage, jvm_args, locked_mods


def resolve(spec, word):
    """A suite, 'suite=fault', 'baseline', or a glob over the baseline's test names."""
    name, _, fault = word.partition('=')
    suites = {key.lower(): key for key in spec['suites']}
    key = suites.get(re.sub(r'[-_]', '', name).lower())
    if key is not None:
        suite = spec['suites'][key]
        if fault and fault not in suite['faults']:
            known = ', '.join(suite['faults']) or 'none'
            raise ValueError(f"{key} has no fault scenario '{fault}' (known: {known})")
        jvm_args = suite['faults'][fault] if fault else suite['jvmArgs']
        return Target(f'{key}={fault}' if fault else key, suite['storage'], [*jvm_args, spec['filterArg'] + suite['filter']],
                      suite.get('lockedMods', False))
    if fault:
        raise ValueError(f"Unknown suite '{name}'; --list names them")
    if word == BASELINE:
        return Target(BASELINE, spec['baseline']['storage'], [])
    if not TEST_GLOB.fullmatch(word):
        raise ValueError(f"'{word}' is neither a suite (--list) nor a glob over test names such as 'monster_*'")
    return Target(word, spec['baseline']['storage'], [spec['filterArg'] + word])


def everything(spec):
    """The baseline, then every suite it does not already contain, once per fault scenario."""
    words = [BASELINE]
    for name, suite in spec['suites'].items():
        if suite['inBaseline']:
            continue
        words.extend([f'{name}={fault}' for fault in suite['faults']] or [name])
    return words


def property_name(argument):
    """The name of a -Dname=value argument; None for any other."""
    return argument[2:].partition('=')[0] if argument.startswith('-D') else None


def command(spec, target, extra=()):
    """The shared launch, then the target's own arguments; a system property the target sets again replaces the shared one
    (the shared launch switches the competition runtime off, a suite that needs it switches it on)."""
    own = {property_name(argument) for argument in (*extra, *target.jvm_args)} - {None}
    shared = [argument for argument in spec['jvmArgs'] if property_name(argument) not in own]
    return [spec['java'], *shared, *extra, *target.jvm_args, REPORT_ARG + REPORT, '-cp', os.pathsep.join(spec['classpath']),
            spec['mainClass'], *spec['programArgs']]


def verdict(log, exit_code, stopped=None):
    """(passed, outcome in a few words, the log lines that explain a failure)."""
    lines = log.splitlines()
    if stopped:
        return False, f'stopped: {stopped}', lines[-5:]
    complete = next((index for index, line in enumerate(lines) if COMPLETE.search(line)), None)
    if complete is None:
        if NOTHING_SELECTED in log:
            return False, 'no test matched', []
        return False, f'ended without a GameTest summary (exit code {exit_code})', lines[-15:]
    tests = int(COMPLETE.search(lines[complete]).group(1))
    # Vanilla lists the failures between the completion line and a closing rule.
    summary = []
    for line in lines[complete + 1:]:
        if '=====' in line:
            break
        summary.append(line)
    # The exit code is the failure count, which wraps at 256; the summary is the authority.
    failed = REQUIRED_FAILED.search('\n'.join(summary))
    if failed is None and exit_code == 0:
        return True, f'{tests} tests', []
    return False, f'{failed.group(1) if failed else "?"} of {tests} tests failed (exit code {exit_code})', summary[:40]


def phases(log, launched, ended):
    """Seconds the run spent starting its server, running its tests and shutting down, as far as it got. The log marks
    the boundaries with a clock of whole seconds and no date; `launched` and `ended` are time.time()."""
    lines = log.splitlines()

    def moment(marker):
        clock = next((CLOCK.match(line) for line in lines if marker.search(line)), None)
        if clock is None:
            return None
        year, month, day = time.localtime(launched)[:3]
        at = time.mktime((year, month, day, *map(int, clock.groups()), 0, 0, -1))
        if at < launched - 1:  # The run went past midnight.
            at = time.mktime((year, month, day + 1, *map(int, clock.groups()), 0, 0, -1))
        return min(max(at, launched), ended)

    running, complete = moment(RUNNING), moment(COMPLETE)
    if running is None:
        return {}
    if complete is None:
        return {'startup': running - launched, 'tests': ended - running}
    return {'startup': running - launched, 'tests': complete - running, 'shutdown': ended - complete}


def spent(seconds):
    """'startup 12s, tests 46s, shutdown 2s'."""
    return ', '.join(f'{phase} {duration:.0f}s' for phase, duration in seconds.items())


def slowest(report, count=SLOWEST):
    """The longest-running tests of a run as (seconds, name), longest first; none for a run of a single test or without
    a readable report. Tests of one batch run side by side, so these overlap and do not add up to the run."""
    try:
        cases = [(float(case.get('time')), case.get('name').rpartition(':')[2])
                 for case in ElementTree.parse(report).getroot().iter('testcase')]
    except (OSError, ElementTree.ParseError, AttributeError, TypeError, ValueError):
        return []
    return sorted(cases, reverse=True)[:count] if len(cases) > 1 else []


def stop(process):
    """End one run's own process group, politely first."""
    for sign, patience in ((signal.SIGTERM, 10), (signal.SIGKILL, 10)):
        try:
            os.killpg(process.pid, sign)
        except ProcessLookupError:
            return  # It exited between poll() and killpg().
        try:
            process.wait(timeout=patience)
            return
        except subprocess.TimeoutExpired:
            pass


class Run:
    def __init__(self, spec, target, log=None, slot=None, extra=()):
        """The log stays in the run's own directory unless the caller keeps it elsewhere. `slot` comes from
        Slots.take(); a caller without one waits here for its turn. `extra` goes into the JVM's arguments."""
        slot = Slots().wait(target.label) if slot is None else slot
        try:
            self.target = target
            self.directory = Path(spec['storageRoot']) / target.storage / str(uuid.uuid4())
            self.directory.mkdir(parents=True)
            # GameTest runs only reuse the acceptance the user already recorded (Gradle's checkAcceptedEula verified it).
            shutil.copy(spec['acceptedEula'], self.directory / 'eula.txt')
            self.log = log or self.directory / 'gametest.log'
            self.started, self.launched = time.monotonic(), time.time()
            self.phases = {}
            environment = {**os.environ, **{key: str(value) for key, value in spec['environment'].items()}}
            self.command = command(spec, target, extra)
            with self.log.open('wb') as output:
                self.process = subprocess.Popen(self.command, cwd=self.directory, env=environment, stdout=output,
                                                stderr=subprocess.STDOUT, stdin=subprocess.DEVNULL, start_new_session=True,
                                                pass_fds=(slot,))
        finally:
            os.close(slot)  # The JVM holds the slot from here on and frees it by exiting.

    def overrun(self, timeout):
        """Why the watchdog stops this run, once it has to."""
        if time.monotonic() - self.started > timeout:
            return f'still running after {timeout}s'
        for log in (self.log, self.directory / 'logs/latest.log'):
            if log.is_file() and log.stat().st_size > LOG_LIMIT:
                return f'{log.name} grew past {LOG_LIMIT >> 20} MB'
        return None

    def verdict(self, stopped):
        return verdict(self.log.read_text(encoding='utf-8', errors='replace'), self.process.returncode, stopped)

    def finish(self, stopped, keep):
        """Report this run; True when it passed."""
        log = self.log.read_text(encoding='utf-8', errors='replace')
        passed, outcome, evidence = verdict(log, self.process.returncode, stopped)
        self.phases = phases(log, self.launched, time.time())
        took = f'{time.monotonic() - self.started:.0f}s' + (f': {spent(self.phases)}' if self.phases else '')
        print(f'{"PASS" if passed else "FAIL"} {self.target.label}: {outcome} ({took})', flush=True)
        for index, (seconds, name) in enumerate(slowest(self.directory / REPORT)):
            print(f'    {"slowest" if index == 0 else "":7} {seconds:5.1f}s {name}')
        if passed and not keep:
            shutil.rmtree(self.directory, ignore_errors=True)
        else:
            for line in evidence:
                print('    ' + line[:300])
            print(f'    log: {self.log}', flush=True)
        return passed


def run_all(spec, targets, jobs, timeout, keep, slots):
    """Run every target, at most `jobs` at once and never beyond the machine's free slots; the labels that did not pass,
    and the seconds all runs together spent in each phase."""
    waiting, running, failed, queued, total = list(targets), [], [], False, {}
    extra = side_by_side_args(min(jobs, len(waiting)))
    try:
        while waiting or running:
            while waiting and len(running) < jobs:
                slot = slots.take()
                if slot is None:
                    if not queued:
                        print(slots.busy(waiting[0].label), flush=True)
                    queued = True
                    break
                queued = False
                running.append(Run(spec, waiting.pop(0), slot=slot, extra=extra))
                print(f'RUN  {running[-1].target.label}', flush=True)
            time.sleep(0.5)
            for run in list(running):
                stopped = None if run.process.poll() is not None else run.overrun(timeout)
                if stopped:
                    stop(run.process)
                if run.process.poll() is not None:
                    running.remove(run)
                    if not run.finish(stopped, keep):
                        failed.append(run.target.label)
                    for phase, seconds in run.phases.items():
                        total[phase] = total.get(phase, 0) + seconds
    finally:
        for run in running:  # Interrupted: leave neither a JVM nor its abandoned directory behind.
            stop(run.process)
            shutil.rmtree(run.directory, ignore_errors=True)
    return failed, total


def load_launch_spec():
    spec = json.loads(LAUNCH_SPEC.read_text(encoding='utf-8'))
    if spec.get('schema') != 1:
        raise ValueError(f'Unsupported launch specification: {LAUNCH_SPEC}')
    return spec


def gradle(command, what):
    """Runs one Gradle invocation. Gradle starts no game here, so its daemon is welcome and nothing needs the watchdog."""
    result = subprocess.run(command, cwd=ROOT, stdin=subprocess.DEVNULL, stdout=subprocess.PIPE,
                            stderr=subprocess.STDOUT, encoding='utf-8', errors='replace')
    if result.returncode != 0:
        print('\n'.join(result.stdout.splitlines()[-80:]))
        raise SystemExit(f'{what} failed (exit code {result.returncode}); no test ran.')


def build_launch_spec():
    """Compile everything and describe the launch in one Gradle invocation."""
    started = time.monotonic()
    gradle(LAUNCH_SPEC_COMMAND, 'The build')
    try:
        spec = load_launch_spec()
    except ValueError as error:
        raise SystemExit(str(error)) from error
    print(f'Built in {time.monotonic() - started:.0f}s', flush=True)
    return spec


def prune(spec):
    """Delete the run directories earlier launches left behind, sparing any a running test may still own."""
    storages = {spec['baseline']['storage'], *(suite['storage'] for suite in spec['suites'].values())}
    count = freed = 0
    for storage in sorted(storages):
        for directory in (Path(spec['storageRoot']) / storage).glob('*'):
            if (not directory.is_dir() or directory.is_symlink() or not RUN_DIRECTORY.fullmatch(directory.name)
                    or time.time() - directory.stat().st_mtime < STALE_SECONDS):
                continue
            freed += sum(file.lstat().st_size for file in directory.rglob('*') if file.is_file() and not file.is_symlink())
            shutil.rmtree(directory)
            count += 1
    print(f'Removed {count} run directories, {freed / 2**30:.1f} GB')


def interrupt(*_):
    raise KeyboardInterrupt


def main(arguments=None):
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument('targets', nargs='*', metavar='target', help="a suite, 'suite=fault', 'baseline' or a test-name glob")
    parser.add_argument('--all', action='store_true', help='the baseline, every dedicated suite and every fault scenario')
    parser.add_argument('--list', action='store_true', help='name the dedicated suites and exit')
    parser.add_argument('--jobs', type=int,
                        help="JVMs side by side, within the machine-wide slots (default: the slots, which follow the machine's processors and memory)")
    parser.add_argument('--timeout', type=int, default=600, help='seconds before the watchdog stops one run (default 600)')
    parser.add_argument('--keep', action='store_true', help='keep the directories of passing runs too')
    parser.add_argument('--prune', action='store_true', help='delete run directories left below .local/ by earlier launches and exit')
    options = parser.parse_args(arguments)
    if (options.jobs is not None and options.jobs < 1) or options.timeout < 1:
        parser.error('--jobs and --timeout must be positive')
    if options.all and options.targets:
        parser.error('--all already selects every target')
    try:
        slots = Slots()
    except ValueError as error:
        parser.error(str(error))

    spec = build_launch_spec()
    if options.list:
        for name, suite in spec['suites'].items():
            faults = f"  (={' | ='.join(suite['faults'])})" if suite['faults'] else ''
            print(f"{name:<18} {suite['filter']}{'  [also in the baseline]' if suite['inBaseline'] else ''}{faults}")
        return 0
    if options.prune:
        prune(spec)
        return 0
    try:
        targets = [resolve(spec, word) for word in dict.fromkeys(everything(spec) if options.all else options.targets or [BASELINE])]
    except ValueError as error:
        parser.error(str(error))
    if any(target.locked_mods for target in targets):
        gradle(LOCKED_MODS_COMMAND, 'Downloading the locked mods')

    signal.signal(signal.SIGTERM, interrupt)
    started = time.monotonic()
    try:
        failed, total = run_all(spec, targets, options.jobs or slots.count, options.timeout, options.keep, slots)
    except KeyboardInterrupt:
        print('Interrupted; every started run was stopped.', file=sys.stderr)
        return 130
    print(f'{len(targets) - len(failed)} of {len(targets)} passed in {time.monotonic() - started:.0f}s'
          + (f'; failed: {", ".join(failed)}' if failed else ''), flush=True)
    if len(targets) > 1 and total:
        print(f'    all JVMs together {sum(total.values()):.0f}s: {spent(total)}', flush=True)
    return 1 if failed else 0


if __name__ == '__main__':
    sys.exit(main())
