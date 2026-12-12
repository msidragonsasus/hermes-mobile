"""Windows watchdog for OpenResearch v0.2.32 Antigravity pre-turn git deadlock (#1300).

Background:
- Before launching Google Antigravity (`agy.exe acp`), `orx up` runs:
      git.exe ls-files --error-unmatch .agents/hooks.json
- On Windows in `orx 0.2.32`, that child `git.exe` process frequently deadlocks in
  I/O wait (`Wait/Executive`), leaving the turn stuck at `delivery_state = not_sent`
  indefinitely so `agy.exe` is never started.
- Because `git ls-files --error-unmatch .agents/hooks.json` normally finishes in ~10ms,
  any such `git.exe` child of `orx.exe` still alive after `min_age_seconds` (default 5s)
  is deadlocked. Terminating it with exit code 1 (untracked) unblocks `orx up` so it
  proceeds immediately to spawn `agy.exe acp`.

Implementation notes:
- Uses pure Win32 APIs via Python's stdlib `ctypes` (`CreateToolhelp32Snapshot`,
  `GetProcessTimes`, `NtQueryInformationProcess(ProcessCommandLineInformation)`,
  `TerminateProcess`) — zero subprocesses, zero console flashes, <1ms per poll.
- Safe by construction: ONLY touches `git.exe` processes that simultaneously:
    1. Have `orx.exe` as parent or grandparent (`orx.exe -> git.exe -> git.exe`).
    2. Have been alive for at least `min_age_seconds`.
    3. Have a command line matching `ls-files`, `--error-unmatch`, and `.agents/hooks.json`.
"""

from __future__ import annotations

import argparse
import asyncio
import ctypes
import logging
import sys
import time
from dataclasses import dataclass
from typing import Callable, Mapping, Sequence

LOGGER = logging.getLogger("openresearch_bridge.watchdog")

DEFAULT_POLL_INTERVAL_SECONDS = 2.0
DEFAULT_MIN_AGE_SECONDS = 5.0
REQUIRED_CMDLINE_TOKENS = ("ls-files", "--error-unmatch", ".agents/hooks.json")


@dataclass(frozen=True)
class ProcessInfo:
    pid: int
    ppid: int
    name: str
    age_seconds: float | None = None
    command_line: str | None = None


def is_hooks_ls_files_command(command_line: str | None) -> bool:
    if not command_line:
        return False
    normalized = command_line.lower().replace("\\", "/")
    return all(token in normalized for token in REQUIRED_CMDLINE_TOKENS)


def has_orx_ancestor(
    pid: int,
    processes: Mapping[int, ProcessInfo],
    max_depth: int = 3,
) -> bool:
    current = processes.get(pid)
    visited: set[int] = {pid}
    for _ in range(max_depth):
        if current is None or current.ppid <= 0 or current.ppid in visited:
            return False
        parent = processes.get(current.ppid)
        if parent is None:
            return False
        if parent.name.lower() == "orx.exe":
            return True
        visited.add(parent.pid)
        current = parent
    return False


def select_deadlocked_git_pids(
    processes: Mapping[int, ProcessInfo],
    min_age_seconds: float = DEFAULT_MIN_AGE_SECONDS,
    inspect_process: Callable[[ProcessInfo], tuple[float | None, str | None]] | None = None,
) -> list[int]:
    """Return hung `git.exe` PIDs ordered deepest-child first so shims exit cleanly."""
    matched: list[tuple[int, int]] = []  # (depth_from_orx, pid)
    for info in processes.values():
        if info.name.lower() != "git.exe":
            continue
        if not has_orx_ancestor(info.pid, processes):
            continue
        age = info.age_seconds
        cmdline = info.command_line
        if inspect_process is not None and (age is None or cmdline is None):
            inspected_age, inspected_cmd = inspect_process(info)
            if age is None:
                age = inspected_age
            if cmdline is None:
                cmdline = inspected_cmd
        if age is None or age < min_age_seconds:
            continue
        if not is_hooks_ls_files_command(cmdline):
            continue
        # Child mingw64 git.exe has parent git.exe (depth 2); shim git.exe has parent orx.exe (depth 1).
        parent = processes.get(info.ppid)
        depth = 2 if parent is not None and parent.name.lower() == "git.exe" else 1
        matched.append((depth, info.pid))

    matched.sort(key=lambda item: (-item[0], item[1]))
    return [pid for _, pid in matched]


if sys.platform == "win32":
    from ctypes import wintypes

    _kernel32 = ctypes.WinDLL("kernel32", use_last_error=True)
    _ntdll = ctypes.WinDLL("ntdll")

    TH32CS_SNAPPROCESS = 0x00000002
    INVALID_HANDLE_VALUE = ctypes.c_void_p(-1).value
    PROCESS_QUERY_LIMITED_INFORMATION = 0x1000
    PROCESS_TERMINATE = 0x0001
    PROCESS_COMMAND_LINE_INFORMATION = 60
    WINDOWS_EPOCH_DIFF_SECONDS = 11644473600.0

    class _PROCESSENTRY32W(ctypes.Structure):
        _fields_ = [
            ("dwSize", wintypes.DWORD),
            ("cntUsage", wintypes.DWORD),
            ("th32ProcessID", wintypes.DWORD),
            ("th32DefaultHeapID", ctypes.c_size_t),
            ("th32ModuleID", wintypes.DWORD),
            ("cntThreads", wintypes.DWORD),
            ("th32ParentProcessID", wintypes.DWORD),
            ("pcPriClassBase", wintypes.LONG),
            ("dwFlags", wintypes.DWORD),
            ("szExeFile", wintypes.WCHAR * 260),
        ]

    class _UNICODE_STRING(ctypes.Structure):
        _fields_ = [
            ("Length", wintypes.USHORT),
            ("MaximumLength", wintypes.USHORT),
            ("Buffer", ctypes.c_void_p),
        ]

    _kernel32.CreateToolhelp32Snapshot.argtypes = [wintypes.DWORD, wintypes.DWORD]
    _kernel32.CreateToolhelp32Snapshot.restype = wintypes.HANDLE
    _kernel32.Process32FirstW.argtypes = [wintypes.HANDLE, ctypes.POINTER(_PROCESSENTRY32W)]
    _kernel32.Process32FirstW.restype = wintypes.BOOL
    _kernel32.Process32NextW.argtypes = [wintypes.HANDLE, ctypes.POINTER(_PROCESSENTRY32W)]
    _kernel32.Process32NextW.restype = wintypes.BOOL
    _kernel32.OpenProcess.argtypes = [wintypes.DWORD, wintypes.BOOL, wintypes.DWORD]
    _kernel32.OpenProcess.restype = wintypes.HANDLE
    _kernel32.CloseHandle.argtypes = [wintypes.HANDLE]
    _kernel32.CloseHandle.restype = wintypes.BOOL
    _kernel32.GetProcessTimes.argtypes = [
        wintypes.HANDLE,
        ctypes.POINTER(wintypes.FILETIME),
        ctypes.POINTER(wintypes.FILETIME),
        ctypes.POINTER(wintypes.FILETIME),
        ctypes.POINTER(wintypes.FILETIME),
    ]
    _kernel32.GetProcessTimes.restype = wintypes.BOOL
    _kernel32.TerminateProcess.argtypes = [wintypes.HANDLE, wintypes.UINT]
    _kernel32.TerminateProcess.restype = wintypes.BOOL
    _ntdll.NtQueryInformationProcess.argtypes = [
        wintypes.HANDLE,
        wintypes.ULONG,
        ctypes.c_void_p,
        wintypes.ULONG,
        ctypes.POINTER(wintypes.ULONG),
    ]
    _ntdll.NtQueryInformationProcess.restype = ctypes.c_long

    def snapshot_processes() -> dict[int, ProcessInfo]:
        snapshot = _kernel32.CreateToolhelp32Snapshot(TH32CS_SNAPPROCESS, 0)
        if not snapshot or snapshot == INVALID_HANDLE_VALUE:
            return {}
        try:
            entry = _PROCESSENTRY32W()
            entry.dwSize = ctypes.sizeof(_PROCESSENTRY32W)
            result: dict[int, ProcessInfo] = {}
            if not _kernel32.Process32FirstW(snapshot, ctypes.byref(entry)):
                return result
            while True:
                pid = int(entry.th32ProcessID)
                result[pid] = ProcessInfo(
                    pid=pid,
                    ppid=int(entry.th32ParentProcessID),
                    name=entry.szExeFile,
                )
                if not _kernel32.Process32NextW(snapshot, ctypes.byref(entry)):
                    break
            return result
        finally:
            _kernel32.CloseHandle(snapshot)

    def _filetime_to_unix_seconds(ft: wintypes.FILETIME) -> float:
        ticks = (int(ft.dwHighDateTime) << 32) | int(ft.dwLowDateTime)
        return (ticks / 10_000_000.0) - WINDOWS_EPOCH_DIFF_SECONDS

    def inspect_win32_process(info: ProcessInfo) -> tuple[float | None, str | None]:
        handle = _kernel32.OpenProcess(PROCESS_QUERY_LIMITED_INFORMATION, False, info.pid)
        if not handle:
            return None, None
        try:
            creation = wintypes.FILETIME()
            exit_t = wintypes.FILETIME()
            kernel_t = wintypes.FILETIME()
            user_t = wintypes.FILETIME()
            age: float | None = None
            if _kernel32.GetProcessTimes(
                handle,
                ctypes.byref(creation),
                ctypes.byref(exit_t),
                ctypes.byref(kernel_t),
                ctypes.byref(user_t),
            ):
                age = max(0.0, time.time() - _filetime_to_unix_seconds(creation))

            needed = wintypes.ULONG(0)
            _ntdll.NtQueryInformationProcess(
                handle,
                PROCESS_COMMAND_LINE_INFORMATION,
                None,
                0,
                ctypes.byref(needed),
            )
            buf_size = max(int(needed.value), 512)
            buf = ctypes.create_string_buffer(buf_size)
            status = _ntdll.NtQueryInformationProcess(
                handle,
                PROCESS_COMMAND_LINE_INFORMATION,
                buf,
                buf_size,
                ctypes.byref(needed),
            )
            cmdline: str | None = None
            if status == 0:
                us = _UNICODE_STRING.from_buffer(buf)
                if us.Buffer and us.Length > 0:
                    cmdline = ctypes.wstring_at(us.Buffer, us.Length // 2)
            return age, cmdline
        finally:
            _kernel32.CloseHandle(handle)

    def terminate_win32_process(pid: int, exit_code: int = 1) -> bool:
        handle = _kernel32.OpenProcess(PROCESS_TERMINATE, False, pid)
        if not handle:
            return False
        try:
            return bool(_kernel32.TerminateProcess(handle, exit_code))
        finally:
            _kernel32.CloseHandle(handle)

else:

    def snapshot_processes() -> dict[int, ProcessInfo]:
        return {}

    def inspect_win32_process(info: ProcessInfo) -> tuple[float | None, str | None]:
        return None, None

    def terminate_win32_process(pid: int, exit_code: int = 1) -> bool:
        return False


class OrxAntigravityWatchdog:
    """Periodically breaks hung `orx -> git ls-files --error-unmatch .agents/hooks.json` deadlocks."""

    def __init__(
        self,
        poll_interval: float = DEFAULT_POLL_INTERVAL_SECONDS,
        min_age_seconds: float = DEFAULT_MIN_AGE_SECONDS,
        snapshot_fn: Callable[[], Mapping[int, ProcessInfo]] = snapshot_processes,
        inspect_fn: Callable[[ProcessInfo], tuple[float | None, str | None]] = inspect_win32_process,
        terminate_fn: Callable[[int, int], bool] = terminate_win32_process,
    ) -> None:
        self.poll_interval = max(0.5, poll_interval)
        self.min_age_seconds = max(1.0, min_age_seconds)
        self._snapshot_fn = snapshot_fn
        self._inspect_fn = inspect_fn
        self._terminate_fn = terminate_fn
        self.unstuck_count: int = 0
        self.last_unstuck_at: float | None = None

    def sweep_once(self) -> list[int]:
        processes = self._snapshot_fn()
        targets = select_deadlocked_git_pids(
            processes,
            min_age_seconds=self.min_age_seconds,
            inspect_process=self._inspect_fn,
        )
        terminated: list[int] = []
        for pid in targets:
            if self._terminate_fn(pid, 1):
                terminated.append(pid)
        if terminated:
            self.unstuck_count += len(terminated)
            self.last_unstuck_at = time.time()
            LOGGER.warning(
                "Unstuck OpenResearch Antigravity pre-turn git deadlock: terminated pids=%s (total=%d)",
                terminated,
                self.unstuck_count,
            )
        return terminated

    async def run(self, stop_event: asyncio.Event) -> None:
        LOGGER.info(
            "OpenResearch Antigravity git-deadlock watchdog active (poll=%.1fs, min_age=%.1fs)",
            self.poll_interval,
            self.min_age_seconds,
        )
        while not stop_event.is_set():
            try:
                self.sweep_once()
            except Exception as exc:
                LOGGER.warning("Watchdog sweep error (%s)", type(exc).__name__)
            try:
                await asyncio.wait_for(stop_event.wait(), timeout=self.poll_interval)
            except asyncio.TimeoutError:
                continue


def main(argv: Sequence[str] | None = None) -> int:
    logging.basicConfig(
        level=logging.INFO,
        format="%(asctime)s %(levelname)s %(name)s: %(message)s",
    )
    parser = argparse.ArgumentParser(
        description="Watchdog for OpenResearch v0.2.32 Antigravity pre-turn git ls-files deadlock (#1300)."
    )
    parser.add_argument("--poll-interval", type=float, default=DEFAULT_POLL_INTERVAL_SECONDS)
    parser.add_argument("--min-age", type=float, default=DEFAULT_MIN_AGE_SECONDS)
    parser.add_argument("--once", action="store_true", help="Run a single sweep and exit.")
    args = parser.parse_args(argv)

    watchdog = OrxAntigravityWatchdog(
        poll_interval=args.poll_interval,
        min_age_seconds=args.min_age,
    )
    if args.once:
        terminated = watchdog.sweep_once()
        LOGGER.info("Single sweep complete: terminated=%s", terminated)
        return 0

    async def runner() -> None:
        stop_event = asyncio.Event()
        await watchdog.run(stop_event)

    try:
        asyncio.run(runner())
    except KeyboardInterrupt:
        pass
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
