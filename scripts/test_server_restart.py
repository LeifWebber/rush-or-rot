#!/usr/bin/env python3
"""Bounded prefix compatibility checks; no server, filesystem fixture or client required."""

from pathlib import Path
from unittest.mock import patch
import contextlib
import importlib.util
import struct
import tempfile
import unittest
import uuid

SPEC = importlib.util.spec_from_file_location('server_restart', Path(__file__).with_name('server-restart.py'))
RUNNER = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(RUNNER)
ROUND = uuid.UUID('f3e990c5-f902-4a20-bc6a-0be4a91d4c57')


def encoded_text(value):
    value = value.encode('utf-8')
    return struct.pack('>i', len(value)) + value


def prefix(schema=4, clean=1, uncertain=0):
    return (struct.pack('>Ii', 0x48525331, schema) + ROUND.bytes
            + struct.pack('>qqq', 3, -12345, 14) + encoded_text('minecraftVersion=26.3\nmode=NORMAL\n')
            + encoded_text('RUNNING') + encoded_text('SERVER_STOPPED')
            + struct.pack('>qqBB', 13_000_000_000, 0, clean, uncertain))


@contextlib.contextmanager
def declared_codec(source):
    with tempfile.TemporaryDirectory() as directory:
        codec = Path(directory) / 'RoundSnapshotCodec.java'
        codec.write_text(source, encoding='utf-8')
        with patch.object(RUNNER, 'SNAPSHOT_CODEC', codec):
            yield


class SnapshotHeaderTest(unittest.TestCase):
    def test_all_known_schemas_share_the_identity_and_timing_prefix(self):
        for schema in range(RUNNER.FIRST_PREFIX_SCHEMA, RUNNER.current_snapshot_schema() + 1):
            with self.subTest(schema=schema):
                result = RUNNER.read_snapshot_header(prefix(schema) + b'participant-tail-is-checked-by-JVM')
                self.assertEqual(result, {
                    'schema': schema, 'roundId': str(ROUND), 'sequence': 3, 'seed': -12345, 'version': 14,
                    'rules': 'minecraftVersion=26.3\nmode=NORMAL\n', 'phase': 'RUNNING',
                    'pauseReason': 'SERVER_STOPPED', 'challengeNanos': 13_000_000_000,
                    'remainingPhaseNanos': 0, 'cleanShutdown': True, 'timingUncertain': False,
                })

    def test_unknown_schema_and_magic_fail_closed(self):
        for schema in (-1, RUNNER.FIRST_PREFIX_SCHEMA - 1, RUNNER.current_snapshot_schema() + 1, 2**31 - 1):
            with self.subTest(schema=schema), self.assertRaisesRegex(RuntimeError, 'Unsupported round snapshot schema'):
                RUNNER.read_snapshot_header(prefix(schema))
        with self.assertRaisesRegex(RuntimeError, 'Unsupported round snapshot format'):
            RUNNER.read_snapshot_header(b'BAD!' + prefix()[4:])

    def test_accepted_schemas_follow_the_codec_declaration(self):
        with declared_codec('    private static final int SCHEMA = 3;\n'):
            self.assertEqual(RUNNER.current_snapshot_schema(), 3)
            self.assertEqual(RUNNER.read_snapshot_header(prefix(3))['schema'], 3)
            with self.assertRaisesRegex(RuntimeError, 'Unsupported round snapshot schema 4; this checkout reads 1 to 3'):
                RUNNER.read_snapshot_header(prefix(4))

    def test_schemas_before_a_layout_change_are_refused(self):
        with declared_codec('    public static final int SCHEMA = 5;\n'), patch.object(RUNNER, 'FIRST_PREFIX_SCHEMA', 4):
            self.assertEqual(RUNNER.read_snapshot_header(prefix(4))['schema'], 4)
            with self.assertRaisesRegex(RuntimeError, 'Unsupported round snapshot schema 3'):
                RUNNER.read_snapshot_header(prefix(3))

    def test_a_codec_without_one_literal_schema_fails_closed(self):
        line = '    private static final int SCHEMA = 3;\n'
        for source in ('', line * 2, '    private static final int SCHEMA = OTHER + 1;\n', '    // int SCHEMA = 3;\n'):
            with self.subTest(source=source), declared_codec(source), \
                    self.assertRaisesRegex(RuntimeError, 'Expected one literal SCHEMA declaration'):
                RUNNER.read_snapshot_header(prefix(3))

    def test_prefix_must_agree_with_the_jvm_decoded_checkpoint(self):
        snapshot = RUNNER.read_snapshot_header(prefix())
        fixture = {key: snapshot[key] for key in ('roundId', 'sequence', 'challengeNanos', 'remainingPhaseNanos')}
        RUNNER.check_fixture_agreement(snapshot, fixture)
        for key in fixture:
            with self.subTest(key=key), self.assertRaisesRegex(RuntimeError, f'prefix {key} differs'):
                RUNNER.check_fixture_agreement(snapshot, dict(fixture, **{key: 'other'}))
        for header in (prefix(clean=0), prefix(uncertain=1)):
            with self.assertRaisesRegex(RuntimeError, 'Normal-stop marker'):
                RUNNER.check_fixture_agreement(RUNNER.read_snapshot_header(header), fixture)

    def test_truncated_prefix_never_reads_partial_fields(self):
        value = prefix()
        for length in range(len(value)):
            with self.subTest(length=length), self.assertRaises(RuntimeError):
                RUNNER.read_snapshot_header(value[:length])

    def test_text_bounds_and_utf8_remain_strict(self):
        start = prefix()[:48]  # Magic/schema, UUID, sequence/seed/version; then rules byte length.
        for length in (-1, 131073, 2**31 - 1):
            with self.subTest(length=length), self.assertRaisesRegex(RuntimeError, 'Invalid snapshot text length'):
                RUNNER.read_snapshot_header(start + struct.pack('>i', length))
        with self.assertRaises(UnicodeDecodeError):
            RUNNER.read_snapshot_header(start + struct.pack('>i', 1) + b'\xff')
        before_phase = start + encoded_text('rules')
        for length in (-1, 65):
            with self.subTest(phase_length=length), self.assertRaisesRegex(RuntimeError, 'Invalid snapshot text length'):
                RUNNER.read_snapshot_header(before_phase + struct.pack('>i', length))

    def test_total_size_matches_java_codec_limit(self):
        for size in (4 * 1024 * 1024 + 1, 5 * 1024 * 1024):
            with self.subTest(size=size), self.assertRaisesRegex(RuntimeError, 'exceeds size limit'):
                RUNNER.read_snapshot_header(prefix() + bytes(size - len(prefix())))

    def test_heads_have_their_own_allowance_from_the_schema_that_added_them(self):
        limit = RUNNER.MAX_SNAPSHOT_BYTES + RUNNER.MAX_TROPHY_BYTES
        source = f'static final int SCHEMA = {RUNNER.TROPHY_SCHEMA};'
        with declared_codec(source):
            def sized(schema, size):
                return prefix(schema) + bytes(size - len(prefix(schema)))
            self.assertEqual(RUNNER.read_snapshot_header(sized(RUNNER.TROPHY_SCHEMA, limit))['schema'], RUNNER.TROPHY_SCHEMA)
            with self.assertRaisesRegex(RuntimeError, 'exceeds size limit'):
                RUNNER.read_snapshot_header(sized(RUNNER.TROPHY_SCHEMA, limit + 1))
            self.assertEqual(RUNNER.read_snapshot_header(
                sized(RUNNER.TROPHY_SCHEMA - 1, RUNNER.MAX_SNAPSHOT_BYTES))['schema'], RUNNER.TROPHY_SCHEMA - 1)
            with self.assertRaisesRegex(RuntimeError, 'exceeds size limit'):
                RUNNER.read_snapshot_header(sized(RUNNER.TROPHY_SCHEMA - 1, RUNNER.MAX_SNAPSHOT_BYTES + 1))

    def test_clean_and_uncertain_flags_are_preserved_and_validated(self):
        for clean in (0, 1):
            for uncertain in (0, 1):
                with self.subTest(clean=clean, uncertain=uncertain):
                    result = RUNNER.read_snapshot_header(prefix(clean=clean, uncertain=uncertain))
                    self.assertEqual(result['cleanShutdown'], bool(clean))
                    self.assertEqual(result['timingUncertain'], bool(uncertain))
        for clean, uncertain in ((2, 0), (0, 2), (255, 255)):
            with self.subTest(clean=clean, uncertain=uncertain), self.assertRaisesRegex(RuntimeError, 'Invalid snapshot stop markers'):
                RUNNER.read_snapshot_header(prefix(clean=clean, uncertain=uncertain))


if __name__ == '__main__':
    unittest.main()
