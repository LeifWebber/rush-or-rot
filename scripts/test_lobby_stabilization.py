#!/usr/bin/env python3
"""The stabilization matrix's checks and their evidence; stand-in children, no Gradle or server required."""

from pathlib import Path
import contextlib
import hashlib
import importlib.util
import io
import json
import os
import signal
import sys
import tempfile
import threading
import unittest
from unittest import mock

import gametest

MODULE = importlib.util.spec_from_file_location('lobby_stabilization', Path(__file__).with_name('lobby-stabilization.py'))
RUNNER = importlib.util.module_from_spec(MODULE)
MODULE.loader.exec_module(RUNNER)

COMPLETE = "print('===== 1 GAME TESTS COMPLETE IN 1.0 s =====')"
HANG = 'import time; print("up", flush=True); time.sleep(60)'


def launch_spec(root, code=COMPLETE):
    """A launch whose 'JVM' is a Python child running `code`; gametest adds '-cp' and the rest behind it as arguments."""
    (Path(root) / 'eula.txt').write_text('eula=true\n')
    suite = dict(filter='x*', inBaseline=False, jvmArgs=[], faults={})
    return {'schema': 1, 'java': sys.executable, 'jvmArgs': ['-c', code], 'classpath': ['a.jar'], 'mainClass': 'Main',
            'programArgs': ['nogui'], 'environment': {}, 'acceptedEula': str(Path(root) / 'eula.txt'),
            'storageRoot': str(root), 'filterArg': '-Dfilter=mod:', 'baseline': {'storage': 'baseline-check'},
            'suites': {'lobbyRuntime': {**suite, 'storage': 'lobby-runtime'},
                       'personalHunt': {**suite, 'storage': 'personal-hunt', 'faults': {'adapter': [], 'storage': []}},
                       'duskPact': {**suite, 'storage': 'baseline-check', 'inBaseline': True}}}


class SelectionTest(unittest.TestCase):
    def setUp(self):
        self.root = self.enterContext(tempfile.TemporaryDirectory())
        self.spec = launch_spec(self.root)

    def test_the_matrix_is_the_suite_table_between_the_other_checks(self):
        self.assertEqual(['base', 'baseline', 'lobbyRuntime', 'personalHunt=adapter', 'personalHunt=storage',
                          'restart', 'profile-crash', 'python'], RUNNER.matrix(self.spec))

    def test_a_new_suite_joins_by_its_table_row(self):
        self.spec['suites']['brandNew'] = self.spec['suites']['lobbyRuntime']
        self.assertIn('brandNew', RUNNER.matrix(self.spec))

    def test_every_gametest_check_names_exactly_one_target(self):
        for name in gametest.everything(self.spec):
            self.assertEqual(name, gametest.resolve(self.spec, name).label)
            self.assertNotIn(name, RUNNER.PROCESSES)

    def test_selected_checks_run_once_in_the_requested_order(self):
        self.assertEqual(['python', 'lobbyRuntime'], RUNNER.select(self.spec, ['python', 'lobbyRuntime', 'python']))
        self.assertEqual(RUNNER.matrix(self.spec), RUNNER.select(self.spec, None))

    def test_a_check_outside_the_matrix_is_refused(self):
        # Baseline filters and globs pass gametest.resolve, but would not be a whole check.
        for word in ('full-flow', 'personalHunt', 'duskPact', 'monster_*', RUNNER.LAUNCH):
            with self.assertRaisesRegex(ValueError, 'known: base, baseline, lobbyRuntime', msg=word):
                RUNNER.select(self.spec, [word])


class EvidenceTest(unittest.TestCase):
    """main() over stand-in children, in a root of its own."""

    def setUp(self):
        self.root = Path(self.enterContext(tempfile.TemporaryDirectory()))
        self.sources = {'core/A.java': 'hash'}

    def run_matrix(self, *arguments, code=COMPLETE, after_launch=None):
        spec = launch_spec(self.root, code)

        def load():
            if after_launch:
                after_launch()
            return spec

        previous = signal.getsignal(signal.SIGTERM)
        try:
            with mock.patch.object(RUNNER, 'ROOT', self.root), \
                    mock.patch.object(RUNNER, 'sources', lambda: dict(self.sources)), \
                    mock.patch.object(RUNNER.subprocess, 'check_output', return_value=b'head\n'), \
                    mock.patch.dict(RUNNER.PROCESSES, {'python': [sys.executable, '-c', 'print("ok")']}), \
                    mock.patch.object(gametest, 'LAUNCH_SPEC_COMMAND', [sys.executable, '-c', 'print("built")']), \
                    mock.patch.object(gametest, 'load_launch_spec', load), \
                    mock.patch.object(sys, 'argv', ['lobby-stabilization.py', *arguments]), \
                    contextlib.redirect_stdout(io.StringIO()), contextlib.redirect_stderr(io.StringIO()):
                code = RUNNER.main()
        finally:
            signal.signal(signal.SIGTERM, previous)
        directory, = (self.root / '.local/lobby-stabilization-matrix').iterdir()
        result = json.loads((directory / 'result.json').read_text())
        for entry in result['checks']:
            if 'logSha256' in entry:
                self.assertEqual(hashlib.sha256((directory / entry['log']).read_bytes()).hexdigest(), entry['logSha256'])
        self.assertEqual('PASS' if code == 0 else 'FAIL', result['status'])
        return result

    def assert_ended(self, entry):
        with self.assertRaises(ProcessLookupError):
            os.kill(entry['pid'], 0)

    def test_passing_checks_keep_their_logs_and_drop_their_worlds(self):
        result = self.run_matrix('--check', 'lobbyRuntime', '--check', 'personalHunt=storage')
        self.assertEqual([(RUNNER.LAUNCH, 'PASS'), ('lobbyRuntime', 'PASS'), ('personalHunt=storage', 'PASS')],
                         [(entry['name'], entry['status']) for entry in result['checks']])
        game = result['checks'][1]
        self.assertIn('-Dfilter=mod:x*', game['command'])
        self.assertEqual((0, False, '1 tests'), (game['exitCode'], game['storageKept'], game['outcome']))
        self.assertFalse(Path(game['storage']).exists())
        self.assertIn('COMPLETE', (Path(result['directory']) / game['log']).read_text())
        self.assertTrue((Path(result['directory']) / result['launchSpec']).is_file())

    def test_a_check_outside_the_table_needs_no_launch(self):
        result = self.run_matrix('--check', 'python')
        self.assertEqual(['python'], [entry['name'] for entry in result['checks']])

    def test_a_failure_keeps_its_world_and_stops_the_matrix(self):
        # A clean exit without a GameTest summary is no pass.
        result = self.run_matrix('--check', 'lobbyRuntime', '--check', 'python', code='print("stopped early")')
        self.assertEqual([RUNNER.LAUNCH, 'lobbyRuntime'], [entry['name'] for entry in result['checks']])
        self.assertEqual(('FAIL', True), (result['checks'][1]['status'], result['checks'][1]['storageKept']))
        self.assertIn('without a GameTest summary', result['error'])

    def test_a_timeout_ends_the_game_itself(self):
        result = self.run_matrix('--check', 'lobbyRuntime', '--timeout', '2', code=HANG)
        game = result['checks'][1]
        self.assertEqual(('FAIL', 'SIGTERM'), (game['status'], game['cleanup']['signal']))
        self.assertIn('still running after 2s', result['error'])
        self.assert_ended(game)

    def test_a_terminated_matrix_ends_the_game_it_started(self):
        timer = threading.Timer(2, os.kill, (os.getpid(), signal.SIGTERM))
        result = self.run_matrix('--check', 'lobbyRuntime', code=HANG, after_launch=timer.start)
        game = result['checks'][1]
        self.assertEqual(('FAIL', 'stopped: interrupted'), (game['status'], game['outcome']))
        self.assert_ended(game)

    def test_changed_sources_stop_the_matrix_before_the_next_check(self):
        result = self.run_matrix('--check', 'lobbyRuntime', after_launch=lambda: self.sources.update({'core/B.java': 'new'}))
        self.assertEqual([RUNNER.LAUNCH], [entry['name'] for entry in result['checks']])
        self.assertIn('Source files changed', result['error'])

    def test_an_unknown_check_is_reported_in_the_result(self):
        self.assertIn("Unknown check 'full-flow'", self.run_matrix('--check', 'full-flow')['error'])


if __name__ == '__main__':
    unittest.main()
