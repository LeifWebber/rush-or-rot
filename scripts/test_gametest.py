#!/usr/bin/env python3
"""Target selection, verdicts and timing of the GameTest runner; no Gradle, server or filesystem fixture required."""

from pathlib import Path
from unittest.mock import patch
import contextlib
import io
import os
import subprocess
import sys
import tempfile
import time
import unittest

import gametest

SPEC = {
    'java': '/jdk/bin/java', 'jvmArgs': ['-Dfabric-api.gametest'], 'classpath': ['a.jar', 'b.jar'],
    'mainClass': 'Main', 'programArgs': ['nogui'], 'filterArg': '-Dfilter=mod:', 'baseline': {'storage': 'baseline-check'},
    'suites': {
        'lobbyRuntime': {'storage': 'lobby-runtime', 'filter': 'lobby_runtime_game_test*', 'inBaseline': False,
                         'jvmArgs': ['-Dcompetition', '-Dtest.lobbyRuntime=true'], 'faults': {}},
        'personalHunt': {'storage': 'personal-hunt', 'filter': 'personal_hunt_game_test*', 'inBaseline': False,
                         'jvmArgs': ['-Dfault=adapter'], 'faults': {'adapter': ['-Dfault=adapter'], 'storage': ['-Dfault=storage']}},
        'duskPact': {'storage': 'baseline-check', 'filter': 'dusk_pact_game_test*', 'inBaseline': True, 'jvmArgs': [], 'faults': {}},
    },
}


def log(*summary, tests=3):
    return '\n'.join(['[Server thread/INFO] (Minecraft) Starting', f'(Minecraft) ========= {tests} GAME TESTS COMPLETE IN 1.2 s ======================',
                      *summary, '(Minecraft) ====================================================', 'Stopping server'])


class TargetTest(unittest.TestCase):
    def test_a_suite_brings_its_own_arguments_filter_and_storage(self):
        for word in ('lobbyRuntime', 'lobby-runtime', 'LOBBY_RUNTIME'):
            target = gametest.resolve(SPEC, word)
            self.assertEqual(('lobbyRuntime', 'lobby-runtime'), (target.label, target.storage))
            self.assertEqual(['-Dcompetition', '-Dtest.lobbyRuntime=true', '-Dfilter=mod:lobby_runtime_game_test*'], target.jvm_args)

    def test_a_fault_scenario_replaces_the_default_one(self):
        self.assertEqual(['-Dfault=storage', '-Dfilter=mod:personal_hunt_game_test*'], gametest.resolve(SPEC, 'personalHunt=storage').jvm_args)
        with self.assertRaisesRegex(ValueError, 'known: adapter, storage'):
            gametest.resolve(SPEC, 'personalHunt=bogus')
        with self.assertRaisesRegex(ValueError, 'known: none'):
            gametest.resolve(SPEC, 'lobbyRuntime=storage')

    def test_anything_else_is_the_baseline_or_a_glob_over_it(self):
        self.assertEqual([], gametest.resolve(SPEC, 'baseline').jvm_args)
        glob = gametest.resolve(SPEC, 'monster_*')
        self.assertEqual(('baseline-check', ['-Dfilter=mod:monster_*']), (glob.storage, glob.jvm_args))
        for word in ('Monster*', 'a b', 'unknown=fault', ''):
            with self.assertRaises(ValueError, msg=word):
                gametest.resolve(SPEC, word)

    def test_only_a_suite_that_loads_locked_mods_needs_them(self):
        spec = {**SPEC, 'suites': {**SPEC['suites'], 'replayCompat': {
            'storage': 'baseline-check', 'filter': 'replay_compat_game_test*', 'inBaseline': False, 'lockedMods': True,
            'jvmArgs': ['-Dfabric.addMods=a.jar'], 'faults': {}}}}
        self.assertTrue(gametest.resolve(spec, 'replayCompat').locked_mods)
        for word in ('baseline', 'monster_*', 'lobbyRuntime'):
            self.assertFalse(gametest.resolve(spec, word).locked_mods, word)

    def test_everything_skips_suites_the_baseline_already_runs(self):
        self.assertEqual(['baseline', 'lobbyRuntime', 'personalHunt=adapter', 'personalHunt=storage'], gametest.everything(SPEC))

    def test_the_command_puts_a_targets_arguments_after_the_shared_ones(self):
        target = gametest.resolve(SPEC, 'monster_*')
        self.assertEqual(['/jdk/bin/java', '-Dfabric-api.gametest', '-Dfilter=mod:monster_*', '-Dror.test.report=gametest-report.xml',
                          '-cp', os.pathsep.join(('a.jar', 'b.jar')), 'Main', 'nogui'], gametest.command(SPEC, target))

    def test_a_property_a_target_sets_again_replaces_the_shared_one(self):
        spec = {**SPEC, 'jvmArgs': ['-Dror.competition.enabled=false', '-Xmx3G']}
        target = gametest.Target('suite', 'storage', ['-Dror.competition.enabled=true', '-Dfilter=mod:x*'])
        launch = gametest.command(spec, target)
        self.assertEqual(['-Dror.competition.enabled=true'], [a for a in launch if a.startswith('-Dror.competition')])
        self.assertIn('-Xmx3G', launch)
        self.assertEqual(['-Dror.competition.enabled=false'],
                         [a for a in gametest.command(spec, gametest.resolve(SPEC, 'baseline')) if a.startswith('-Dror.competition')])


class VerdictTest(unittest.TestCase):
    def test_a_clean_summary_passes(self):
        self.assertEqual((True, '3 tests', []), gametest.verdict(log('(Minecraft) All 3 required tests passed :)'), 0))

    def test_failures_are_reported_with_the_lines_vanilla_lists(self):
        passed, outcome, evidence = gametest.verdict(log('(Minecraft) 2 required tests failed :(', '   - mod:first', '   - mod:second'), 2)
        self.assertFalse(passed)
        self.assertIn('2 of 3 tests failed', outcome)
        self.assertEqual(['(Minecraft) 2 required tests failed :(', '   - mod:first', '   - mod:second'], evidence)

    def test_a_wrapped_exit_code_does_not_hide_failures(self):
        self.assertFalse(gametest.verdict(log('(Minecraft) 256 required tests failed :(', tests=300), 0)[0])

    def test_a_passing_summary_with_a_failing_exit_is_not_a_pass(self):
        self.assertFalse(gametest.verdict(log('(Minecraft) All 3 required tests passed :)'), 1)[0])

    def test_optional_failures_alone_pass(self):
        self.assertTrue(gametest.verdict(log('(Minecraft) All 3 required tests passed :)', '(Minecraft) 1 optional tests failed', '   - mod:flaky'), 0)[0])

    def test_a_run_that_selected_or_finished_nothing_fails(self):
        self.assertEqual((False, 'no test matched', []),
                         gametest.verdict('(Minecraft) Test selection matcher (mod:nope*) found no tests\nStopping server', 0))
        self.assertEqual('ended without a GameTest summary (exit code 1)', gametest.verdict('Exception in server tick loop', 1)[1])

    def test_a_stopped_run_fails_whatever_it_logged(self):
        self.assertEqual((False, 'stopped: still running after 600s'),
                         gametest.verdict(log('(Minecraft) All 3 required tests passed :)'), 0, 'still running after 600s')[:2])


def at(hour, minute, second, day=2):
    """A moment of one local day as time.time() would give it."""
    return time.mktime((2026, 12, day, hour, minute, second, 0, 0, -1))


def timed(*lines):
    return '\n'.join(f'[{clock}] [Server thread/INFO] (Minecraft) {text}' for clock, text in lines)


class PhasesTest(unittest.TestCase):
    RUNNING = '398 tests are now running at position 8558905, 4, 2753019!'
    COMPLETE = '========= 398 GAME TESTS COMPLETE IN 2.843 min ======================'

    def test_a_finished_run_splits_into_startup_tests_and_shutdown(self):
        log = timed(('11:13:52', 'Loading'), ('11:14:04', self.RUNNING), ('11:16:54', self.COMPLETE), ('11:16:59', 'Game test server shutting down'))
        seconds = gametest.phases(log, at(11, 13, 51) + .5, at(11, 17, 0))
        self.assertEqual({'startup': 12.5, 'tests': 170, 'shutdown': 6}, seconds)
        self.assertEqual('startup 12s, tests 170s, shutdown 6s', gametest.spent(seconds))

    def test_a_run_stopped_midway_reports_the_phases_it_reached(self):
        self.assertEqual({'startup': 13, 'tests': 587}, gametest.phases(timed(('11:14:04', self.RUNNING)), at(11, 13, 51), at(11, 23, 51)))
        self.assertEqual({}, gametest.phases(timed(('11:13:52', 'Loading')), at(11, 13, 51), at(11, 14, 0)))
        self.assertEqual({}, gametest.phases(log('(Minecraft) All 3 required tests passed :)'), at(11, 13, 51), at(11, 14, 0)))

    def test_the_logs_clock_carries_over_midnight(self):
        log = timed(('23:59:58', self.RUNNING), ('00:00:40', self.COMPLETE))
        self.assertEqual({'startup': 12, 'tests': 42, 'shutdown': 2}, gametest.phases(log, at(23, 59, 46), at(0, 0, 42, day=3)))

    def test_the_slowest_tests_come_longest_first_without_their_namespace(self):
        with tempfile.TemporaryDirectory() as directory:
            report = Path(directory) / gametest.REPORT
            report.write_text('<testsuite>' + ''.join(f'<testcase name="mod:{name}" classname="minecraft:empty" time="{seconds}"/>'
                                                      for name, seconds in (('quick', 0.05), ('slow', 28.3), ('middling', 9.5)))
                              + '</testsuite>', encoding='utf-8')
            self.assertEqual([(28.3, 'slow'), (9.5, 'middling')], gametest.slowest(report, 2))
            # One test is the whole run: its time is already the run's test phase.
            report.write_text('<testsuite><testcase name="mod:only" time="46.0"/></testsuite>', encoding='utf-8')
            self.assertEqual([], gametest.slowest(report))
            report.write_text('<testsuite><testcase name="mod:cut off', encoding='utf-8')
            self.assertEqual([], gametest.slowest(report))
            self.assertEqual([], gametest.slowest(Path(directory) / 'absent.xml'))


class SlotsTest(unittest.TestCase):
    def test_the_machine_offers_only_its_slots_and_a_released_one_is_free_again(self):
        with tempfile.TemporaryDirectory() as directory:
            slots = gametest.Slots(directory, 2)
            first, second = slots.take(), slots.take()
            self.addCleanup(os.close, second)
            # Another checkout's runner sees the same files.
            self.assertIsNone(gametest.Slots(directory, 2).take())
            os.close(first)
            third = slots.take()
            self.addCleanup(os.close, third)
            self.assertIsNotNone(third)

    def test_a_slot_stays_taken_for_as_long_as_the_process_it_was_handed_to_lives(self):
        with tempfile.TemporaryDirectory() as directory:
            slots = gametest.Slots(directory, 1)
            slot = slots.take()
            child = subprocess.Popen([sys.executable, '-c', 'import sys; sys.stdin.read()'], stdin=subprocess.PIPE, pass_fds=(slot,))
            os.close(slot)  # The runner lets go, as Run does; a runner that died would have done the same.
            try:
                self.assertIsNone(slots.take())
            finally:
                child.communicate()
            freed = slots.take()
            self.assertIsNotNone(freed)
            os.close(freed)

    def test_the_slot_count_comes_from_the_environment_and_must_be_positive(self):
        with tempfile.TemporaryDirectory() as directory:
            with patch.dict(os.environ, {gametest.SLOT_COUNT_VARIABLE: '5'}):
                self.assertEqual(5, gametest.Slots(directory).count)
            for value in ('0', 'many'):
                with patch.dict(os.environ, {gametest.SLOT_COUNT_VARIABLE: value}), self.assertRaisesRegex(ValueError, 'positive'):
                    gametest.Slots(directory)

    def test_a_target_waits_for_a_slot_instead_of_starting_beside_a_full_machine(self):
        class Finished:
            """A run that already ended and passed."""
            def __init__(self, spec, target, slot, extra):
                launched.append(extra)
                self.target, self.process, self.phases = target, self, {'startup': 12, 'tests': 30}
                os.close(slot)

            def poll(self):
                return 0

            def finish(self, stopped, keep):
                return True

        launched = []
        with tempfile.TemporaryDirectory() as directory:
            slots = gametest.Slots(directory, 1)
            taken = slots.take()

            def another_run_ends(_):
                nonlocal taken
                if taken is not None and sleeps.call_count == 3:
                    os.close(taken)
                    taken = None

            with patch.object(gametest, 'Run', Finished), patch.object(gametest.time, 'sleep', side_effect=another_run_ends) as sleeps, \
                    contextlib.redirect_stdout(io.StringIO()) as output:
                failed, total = gametest.run_all(SPEC, [gametest.resolve(SPEC, 'baseline'), gametest.resolve(SPEC, 'lobbyRuntime')], 2, 600, False, slots)
            self.assertEqual(([], {'startup': 24, 'tests': 60}), (failed, total))
            self.assertEqual(['WAIT baseline: every GameTest slot of this machine is busy (1); it starts when another run ends',
                              'RUN  baseline', 'RUN  lobbyRuntime'], output.getvalue().splitlines())
            # Two targets at two jobs run side by side, so both JVMs launched with the side-by-side arguments.
            self.assertEqual([gametest.side_by_side_args(2)] * 2, launched)


class CapacityTest(unittest.TestCase):
    GB = 2**30

    def test_one_jvm_per_four_processors_but_two_at_least_and_never_beyond_memory(self):
        self.assertEqual(2, gametest.capacity(4, 15 * self.GB))
        self.assertEqual(2, gametest.capacity(8, 32 * self.GB))
        self.assertEqual(4, gametest.capacity(20, 19 * self.GB))  # 20 threads would take five; 19 GB holds four.
        self.assertEqual(5, gametest.capacity(20, 64 * self.GB))
        self.assertEqual(1, gametest.capacity(16, 6 * self.GB))
        self.assertEqual(1, gametest.capacity(2, 2 * self.GB))

    def test_without_a_configured_count_the_slots_are_the_capacity(self):
        with tempfile.TemporaryDirectory() as directory, patch.dict(os.environ), patch.object(gametest, 'capacity', return_value=7):
            os.environ.pop(gametest.SLOT_COUNT_VARIABLE, None)
            self.assertEqual(7, gametest.Slots(directory).count)

    def test_jvms_side_by_side_take_two_jit_threads_and_their_share_of_processors(self):
        self.assertEqual([], gametest.side_by_side_args(1, 20))
        self.assertEqual(['-XX:CICompilerCount=2', '-XX:ActiveProcessorCount=4'], gametest.side_by_side_args(2, 4))
        self.assertEqual(['-XX:CICompilerCount=2', '-XX:ActiveProcessorCount=5'], gametest.side_by_side_args(4, 20))

    def test_the_extra_arguments_go_before_the_targets_own(self):
        target = gametest.resolve(SPEC, 'lobbyRuntime')
        launch = gametest.command(SPEC, target, ['-XX:CICompilerCount=2'])
        self.assertLess(launch.index('-XX:CICompilerCount=2'), launch.index(target.jvm_args[0]))


class PruneTest(unittest.TestCase):
    def test_only_stale_run_directories_of_known_storages_go(self):
        with tempfile.TemporaryDirectory() as root:
            stale, fresh, named, foreign = (Path(root) / name for name in (
                'baseline-check/11111111-2222-3333-4444-555555555555', 'lobby-runtime/66666666-7777-8888-9999-aaaaaaaaaaaa',
                'baseline-check/notes', 'server-restart/bbbbbbbb-cccc-dddd-eeee-ffffffffffff'))
            for directory in (stale, fresh, named, foreign):
                directory.mkdir(parents=True)
                (directory / 'level.dat').write_bytes(b'x' * 10)
            for directory in (stale, named, foreign):
                os.utime(directory, (0, 0))
            with contextlib.redirect_stdout(io.StringIO()) as output:
                gametest.prune({**SPEC, 'storageRoot': root})
            self.assertEqual([False, True, True, True], [directory.exists() for directory in (stale, fresh, named, foreign)])
            self.assertIn('Removed 1 run directories', output.getvalue())


if __name__ == '__main__':
    unittest.main()
