#!/usr/bin/env python3
"""How debug-tools.py chooses and guards the managed server's runtime; no Gradle, server or client is started."""

from pathlib import Path
from unittest.mock import MagicMock, patch
import contextlib
import importlib.util
import json
import tempfile
import unittest

SPEC = importlib.util.spec_from_file_location('debug_tools', Path(__file__).with_name('debug-tools.py'))
TOOLS = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(TOOLS)


@contextlib.contextmanager
def managed(running=None):
    """A debug-tools state whose server side is {@code running} (a process.json record) or absent."""
    with tempfile.TemporaryDirectory() as directory:
        base = Path(directory)
        for side in ['server', 'client']:
            (base / side).mkdir()
        launched = []

        def popen(command, **options):
            launched.append((command, options))
            return MagicMock(pid=4242, poll=MagicMock(return_value=None))

        with patch.object(TOOLS, 'BASE', base), patch.object(TOOLS, 'prepare'), \
                patch.object(TOOLS, 'process', side_effect=lambda side: running if side == 'server' else None), \
                patch.object(TOOLS, 'rpc', return_value={'serverPresent': True}), \
                patch.object(TOOLS, 'listening', side_effect=lambda port: port == 25586 and bool(launched)), \
                patch.object(TOOLS.subprocess, 'Popen', side_effect=popen), \
                patch.object(TOOLS.subprocess, 'run', return_value=MagicMock(stdout='gradlew')), \
                patch.object(TOOLS.time, 'sleep'), contextlib.redirect_stdout(None):
            yield base, launched


class ServerRuntimeTest(unittest.TestCase):
    def test_default_start_is_the_development_sandbox(self):
        with managed() as (base, launched):
            TOOLS.start('server')
            self.assertNotIn('-ProrCompetition=true', launched[0][0])
            self.assertEqual('development', json.loads((base / 'server/process.json').read_text())['runtime'])

    def test_competition_start_passes_the_runtime_and_mode_to_gradle(self):
        with managed() as (base, launched):
            TOOLS.start('server', TOOLS.competition_runtime('normal'))
            self.assertIn('-ProrCompetition=true', launched[0][0])
            self.assertIn('-ProrInitialMode=normal', launched[0][0])
            self.assertEqual('competition/normal', json.loads((base / 'server/process.json').read_text())['runtime'])

    def test_a_running_server_of_another_runtime_is_never_reused_silently(self):
        with managed({'pid': 1, 'command': 'gradlew', 'runtime': 'development'}) as (_, launched):
            with self.assertRaisesRegex(RuntimeError, 'runs development, not competition/hardcore'):
                TOOLS.start('server', TOOLS.competition_runtime(None))
            self.assertEqual([], launched)

    def test_a_server_recorded_before_runtimes_counts_as_development(self):
        with managed({'pid': 1, 'command': 'gradlew'}) as (_, launched):
            TOOLS.start('server', 'development')
            self.assertEqual([], launched)

    def test_a_client_without_a_runtime_joins_the_running_competition_server(self):
        with managed({'pid': 1, 'command': 'gradlew', 'runtime': 'competition/hardcore'}) as (_, launched):
            TOOLS.start('client')
            self.assertEqual(1, len(launched))
            self.assertIn(':platforms:mc263:runDebugClient', launched[0][0])


class ClientEnvironmentTest(unittest.TestCase):
    def test_wsl_clients_render_on_the_gpu_unless_the_driver_is_chosen(self):
        with patch.object(TOOLS, 'Path', side_effect=lambda path: MagicMock(exists=MagicMock(return_value=path == '/dev/dxg'))):
            with patch.dict(TOOLS.os.environ, {}, clear=True):
                self.assertEqual('d3d12', TOOLS.wsl_gpu_environment()['GALLIUM_DRIVER'])
            with patch.dict(TOOLS.os.environ, {'GALLIUM_DRIVER': 'llvmpipe'}, clear=True):
                self.assertEqual('llvmpipe', TOOLS.wsl_gpu_environment()['GALLIUM_DRIVER'])


if __name__ == '__main__':
    unittest.main()
