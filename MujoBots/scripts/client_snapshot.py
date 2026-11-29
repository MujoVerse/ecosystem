"""Shared snapshot leases and child cleanup for the macOS/Linux client launchers."""
from __future__ import annotations

from contextlib import contextmanager
import fcntl
from pathlib import Path
import re
import shutil
import subprocess
import sys


def _live_commands() -> str | None:
    try:
        return subprocess.run(["ps", "-axww", "-o", "command="], check=True,
                              capture_output=True, text=True).stdout
    except (OSError, subprocess.CalledProcessError):
        # Process inspection can be denied by a sandbox. Never guess that an
        # old snapshot is unused when its legacy launcher did not take a lease.
        return None


def _cleanup_stale_snapshots(directory: Path) -> None:
    snapshots = [path for path in directory.glob("class-snapshot-*")
                 if re.fullmatch(r"class-snapshot-\d+", path.name)
                 and path.is_dir() and not path.is_symlink() and not (path / ".keep").exists()]
    if not snapshots:
        return
    commands = _live_commands()
    if commands is None:
        print(f"Cannot inspect live processes; retaining old snapshots in {directory}", file=sys.stderr)
        return
    for snapshot in snapshots:
        if str(snapshot) + "/" in commands:
            continue
        try:
            lease = (snapshot / ".lock").open("a+")
        except FileNotFoundError:
            # Its owning launcher may have exited since the directory scan.
            continue
        with lease:
            try:
                fcntl.flock(lease, fcntl.LOCK_EX | fcntl.LOCK_NB)
            except BlockingIOError:
                continue
            try:
                shutil.rmtree(snapshot)
            except FileNotFoundError:
                # The owner can remove the tree just before releasing its lease.
                pass


def cleanup_stale_snapshots(directory: Path) -> None:
    """Remove only unused snapshots in this instance; serialize with new runs."""
    with (directory / ".class-snapshots.lock").open("a+") as guard:
        fcntl.flock(guard, fcntl.LOCK_EX)
        _cleanup_stale_snapshots(directory)


@contextmanager
def snapshot_run(directory: Path, stamp: int, *, keep: bool = False):
    """Lease a snapshot while copying/running; remove it on every exit path."""
    snapshot = directory / f"class-snapshot-{stamp}"
    with (directory / ".class-snapshots.lock").open("a+") as guard:
        fcntl.flock(guard, fcntl.LOCK_EX)
        _cleanup_stale_snapshots(directory)
        snapshot.mkdir()
        with (snapshot / ".lock").open("a+") as lease:
            fcntl.flock(lease, fcntl.LOCK_EX)
            try:
                if keep:
                    (snapshot / ".keep").touch()
                fcntl.flock(guard, fcntl.LOCK_UN)
                yield lease.fileno()
            finally:
                if not keep:
                    shutil.rmtree(snapshot)


@contextmanager
def client_process(command: list[str], directory: Path, *, log, snapshot_fd: int):
    # Inherit the lease so a surviving JVM remains protected if its launcher is
    # killed before its finally block can run.
    process = subprocess.Popen(command, cwd=directory, stdout=log, stderr=subprocess.STDOUT,
                               pass_fds=(snapshot_fd,))
    try:
        yield process
    finally:
        if process.poll() is None:
            process.terminate()
            try:
                process.wait(timeout=10)
            except subprocess.TimeoutExpired:
                process.kill()
                process.wait()
