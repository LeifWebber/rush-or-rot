#!/usr/bin/env python3
"""Run command-free 26.3 headless suites sequentially, each with newly owned storage.

The GameTest checks are the suite table of platforms/mc263/build.gradle, named as scripts/gametest.py names its targets:
'baseline', a suite such as 'lobbyRuntime', or one of a suite's fault scenarios such as 'personalHunt=storage'.
"""
from pathlib import Path
import argparse
import hashlib
import importlib.util
import json
import shutil
import signal
import subprocess
import sys
import time
import uuid

import gametest

ROOT = Path(__file__).resolve().parents[1]
SPEC = importlib.util.spec_from_file_location('restart_cleanup', ROOT / 'scripts/server-restart.py')
RESTART = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(RESTART)
GRADLE = [str(ROOT / 'gradlew')]
# Everything the suite table does not describe, run before and after the GameTests.
BEFORE = {
    'base': GRADLE + ['build', '-PhardrushCompetition=true', '--rerun-tasks', '--console=plain'],
}
AFTER = {
    'restart': [sys.executable, str(ROOT / 'scripts/server-restart.py'), '--phase', 'COUNTDOWN',
                '--phase', 'RUNNING', '--phase', 'RESCUE', '--phase', 'CELEBRATING', '--phase', 'ROTATING'],
    'profile-crash': [sys.executable, str(ROOT / 'scripts/server-crash.py'), '--scenario', 'PROFILE', '--boundary', 'PREPARED'],
    'python': [sys.executable, '-m', 'unittest', 'discover', '-s', 'scripts', '-p', 'test_*.py', '-v'],
}
PROCESSES = {**BEFORE, **AFTER}
LAUNCH = 'gametest-launch'


def matrix(spec):
    """Every check in order. The GameTests are the suite table's own list, so a new suite joins by its table row; nothing
    is excluded but the suites that only filter the baseline. 'base' runs the baseline too, on the competition runtime."""
    return [*BEFORE, *gametest.everything(spec), *AFTER]


def select(spec, words):
    """The requested checks in the requested order; the complete matrix when none is."""
    known = matrix(spec)
    for word in words or []:
        if word not in known:
            raise ValueError(f"Unknown check '{word}'; known: {', '.join(known)}")
    return list(dict.fromkeys(words or known))


def run_process(entry, command, log, timeout):
    """Run an ordinary child; (passed, what happened)."""
    entry['command'] = command
    with log.open('wb') as output:
        process = subprocess.Popen(command, cwd=ROOT, stdin=subprocess.DEVNULL, stdout=output,
                                   stderr=subprocess.STDOUT, start_new_session=True)
        entry['pid'] = process.pid
        try:
            process.wait(timeout=timeout)
        except (subprocess.TimeoutExpired, KeyboardInterrupt):
            entry.update(cleanup=RESTART.cleanup_failed_process(process), exitCode=process.returncode)
            return False, 'interrupted/timed out; only this runner child group was cleaned up.'
    entry['exitCode'] = process.returncode
    return process.returncode == 0, f'exited {process.returncode}'


def run_game(entry, spec, target, log, timeout):
    """Run one GameTest JVM as this script's own child; (passed, what happened). Its world is kept only on failure."""
    run = gametest.Run(spec, target, log)
    entry.update(command=run.command, pid=run.process.pid, storage=str(run.directory))
    stopped = None
    try:
        while stopped is None and run.process.poll() is None:
            time.sleep(0.5)
            stopped = run.overrun(timeout)
    except KeyboardInterrupt:
        stopped = 'interrupted'
    if stopped:
        entry['cleanup'] = RESTART.cleanup_failed_process(run.process)
    entry['exitCode'] = run.process.returncode
    passed, entry['outcome'], _ = run.verdict(stopped)
    if passed:
        shutil.rmtree(run.directory, ignore_errors=True)
    entry['storageKept'] = run.directory.exists()
    return passed, entry['outcome']


def sources():
    names = subprocess.check_output(['git', 'ls-files', '-co', '--exclude-standard', '-z'], cwd=ROOT).decode().split('\0')
    return {name: hashlib.sha256((ROOT / name).read_bytes()).hexdigest() for name in sorted(set(names))
            if name and (ROOT / name).is_file() and (name.startswith(('core/', 'persistence/', 'platforms/', 'scripts/', 'gradle/'))
                         or name in ('gradle.properties', 'build.gradle', 'settings.gradle', 'gradlew'))}


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument('--check', action='append', metavar='NAME',
                        help=f'Selected checks; default runs the complete matrix. Besides the GameTests: {", ".join(PROCESSES)}.')
    parser.add_argument('--timeout', type=int, default=1200, help='Seconds per owned check process (restart has per-JVM limits too).')
    args = parser.parse_args()
    if args.timeout < 1:
        parser.error('--timeout must be positive')
    # A watchdog's SIGTERM has to reach the cleanup: every child leads a process group of its own.
    signal.signal(signal.SIGTERM, gametest.interrupt)
    directory = ROOT / '.local/lobby-stabilization-matrix' / str(uuid.uuid4())
    directory.mkdir(parents=True)
    baseline = sources()
    RESTART.write_json(directory / 'source-files.json', baseline)
    result = dict(schema=1, status='RUNNING', directory=str(directory), checks=[],
                  head=subprocess.check_output(['git', 'rev-parse', 'HEAD'], cwd=ROOT).decode().strip(),
                  sourceManifest='source-files.json', scope='Headless native protocol/state only; no graphical or performance acceptance.')
    print(f'Stabilization evidence: {directory}', flush=True)

    def check(name, run, *details):
        if sources() != baseline:
            raise RuntimeError('Source files changed during validation; rerun against one frozen source tree.')
        entry = dict(name=name, log=name + '.log', status='RUNNING')
        log = directory / entry['log']
        result['checks'].append(entry)
        RESTART.write_json(directory / 'result.json', result)
        print(f'RUN {name}', flush=True)
        started = time.monotonic()
        try:
            passed, outcome = run(entry, *details, log, args.timeout)
        except BaseException:
            entry['status'] = 'FAIL'  # It could not even start, or was interrupted while starting.
            raise
        entry.update(status='PASS' if passed else 'FAIL', elapsedSeconds=round(time.monotonic()-started, 3),
                     logSha256=RESTART.sha256(log))
        if not passed:
            raise RuntimeError(f'{name} {outcome}; see {log}')
        print(f'PASS {name} ({entry["elapsedSeconds"]}s)', flush=True)

    try:
        spec, names = None, list(dict.fromkeys(args.check or []))
        if not names or any(name not in PROCESSES for name in names):
            # The names come from the suite table, so the build that describes it is the first piece of evidence.
            check(LAUNCH, run_process, gametest.LAUNCH_SPEC_COMMAND)
            spec = gametest.load_launch_spec()
            RESTART.write_json(directory / (LAUNCH + '.json'), spec)
            result['launchSpec'] = LAUNCH + '.json'
            names = select(spec, names)
        for name in names:
            if name in PROCESSES:
                check(name, run_process, PROCESSES[name])
            else:
                check(name, run_game, spec, gametest.resolve(spec, name))
        if sources() != baseline:
            raise RuntimeError('Source files changed before validation completed.')
        result['status'] = 'PASS'
        print(f'PASS matrix: {directory / "result.json"}', flush=True)
    except (RuntimeError, OSError, ValueError, KeyboardInterrupt) as error:
        message = str(error) or 'Interrupted between checks.'
        result.update(status='FAIL', error=message)
        print(message, file=sys.stderr, flush=True)
    finally:
        RESTART.write_json(directory / 'result.json', result)
    return 0 if result['status'] == 'PASS' else 1


if __name__ == '__main__':
    sys.exit(main())
