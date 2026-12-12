from __future__ import annotations

import os
import sys
import unittest

from orx_watchdog import (
    OrxAntigravityWatchdog,
    ProcessInfo,
    has_orx_ancestor,
    inspect_win32_process,
    is_hooks_ls_files_command,
    select_deadlocked_git_pids,
    snapshot_processes,
)


class WatchdogLogicTest(unittest.TestCase):
    def test_matches_hooks_ls_files_command_variants(self) -> None:
        self.assertTrue(
            is_hooks_ls_files_command(
                '"C:\\Program Files\\Git\\cmd\\git.exe" ls-files --error-unmatch .agents/hooks.json'
            )
        )
        self.assertTrue(
            is_hooks_ls_files_command(
                r"git.exe ls-files --error-unmatch .agents\hooks.json"
            )
        )
        self.assertFalse(is_hooks_ls_files_command("git.exe status"))
        self.assertFalse(is_hooks_ls_files_command("git.exe ls-files --error-unmatch README.md"))
        self.assertFalse(is_hooks_ls_files_command(None))

    def test_selects_only_hung_orx_child_git_deepest_first(self) -> None:
        procs = {
            100: ProcessInfo(pid=100, ppid=1, name="orx.exe"),
            200: ProcessInfo(
                pid=200,
                ppid=100,
                name="git.exe",
                age_seconds=12.0,
                command_line='"C:\\Program Files\\Git\\cmd\\git.exe" ls-files --error-unmatch .agents/hooks.json',
            ),
            201: ProcessInfo(
                pid=201,
                ppid=200,
                name="git.exe",
                age_seconds=12.0,
                command_line="git.exe ls-files --error-unmatch .agents/hooks.json",
            ),
            # Fresh git.exe under orx.exe (< 5s): must NOT be killed
            202: ProcessInfo(
                pid=202,
                ppid=100,
                name="git.exe",
                age_seconds=1.2,
                command_line="git.exe ls-files --error-unmatch .agents/hooks.json",
            ),
            # Different git command under orx.exe: must NOT be killed
            203: ProcessInfo(
                pid=203,
                ppid=100,
                name="git.exe",
                age_seconds=30.0,
                command_line="git.exe status --porcelain",
            ),
            # Unrelated terminal running the exact same command: must NOT be killed
            300: ProcessInfo(pid=300, ppid=1, name="powershell.exe"),
            301: ProcessInfo(
                pid=301,
                ppid=300,
                name="git.exe",
                age_seconds=30.0,
                command_line="git.exe ls-files --error-unmatch .agents/hooks.json",
            ),
        }
        self.assertTrue(has_orx_ancestor(201, procs))
        self.assertFalse(has_orx_ancestor(301, procs))
        self.assertEqual(select_deadlocked_git_pids(procs, min_age_seconds=5.0), [201, 200])

    def test_watchdog_sweep_records_unstuck_count(self) -> None:
        procs = {
            10: ProcessInfo(pid=10, ppid=1, name="orx.exe"),
            20: ProcessInfo(pid=20, ppid=10, name="git.exe"),
        }
        killed: list[tuple[int, int]] = []

        def fake_inspect(info: ProcessInfo) -> tuple[float | None, str | None]:
            return 9.5, "git.exe ls-files --error-unmatch .agents/hooks.json"

        def fake_terminate(pid: int, exit_code: int) -> bool:
            killed.append((pid, exit_code))
            return True

        wd = OrxAntigravityWatchdog(
            min_age_seconds=5.0,
            snapshot_fn=lambda: procs,
            inspect_fn=fake_inspect,
            terminate_fn=fake_terminate,
        )
        self.assertEqual(wd.sweep_once(), [20])
        self.assertEqual(killed, [(20, 1)])
        self.assertEqual(wd.unstuck_count, 1)
        self.assertIsNotNone(wd.last_unstuck_at)

    @unittest.skipUnless(sys.platform == "win32", "Win32 syscall self-test")
    def test_win32_snapshot_and_inspect_current_process(self) -> None:
        procs = snapshot_processes()
        me = os.getpid()
        self.assertIn(me, procs)
        age, cmdline = inspect_win32_process(procs[me])
        self.assertIsNotNone(age)
        self.assertIsNotNone(cmdline)
        self.assertIn("python", cmdline.lower())


if __name__ == "__main__":
    unittest.main()
