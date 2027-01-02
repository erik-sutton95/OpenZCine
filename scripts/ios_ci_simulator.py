#!/usr/bin/env python3
"""Bound the pinned OpenCine simulator helper, including any stalled simctl child."""

from __future__ import annotations

import argparse
import json
import os
from pathlib import Path
import signal
import subprocess
import sys
from uuid import UUID, uuid4

HELPER = Path(__file__).resolve().parents[2] / "OpenCine/scripts/ios-private-simulator.py"


def run_bounded(command: list[str], timeout: int, stderr=None) -> str:
    with subprocess.Popen(
        command, start_new_session=True, stdout=subprocess.PIPE, stderr=stderr, text=True
    ) as process:
        try:
            stdout, _ = process.communicate(timeout=timeout)
        except subprocess.TimeoutExpired:
            # Killing just the Python helper leaves bootstatus running.
            try:
                os.killpg(process.pid, signal.SIGKILL)
            except ProcessLookupError:
                pass
            raise
        if process.returncode:
            raise subprocess.CalledProcessError(process.returncode, command)
        return stdout.strip()


def delete(helper: Path, udid: str) -> None:
    run_bounded([sys.executable, str(helper), "delete", str(UUID(udid)).upper()], timeout=45)


def diagnose(helper: Path, name: str, directory: Path) -> None:
    # Setup can stall before the helper writes its report or prints the UDID.
    # Never shut down an existing simulator, even one with the same CI prefix.
    try:
        devices = run_bounded(["xcrun", "simctl", "list", "devices", "--json"], timeout=15)
        (directory / "simulator-devices.json").write_text(devices)
        for runtime in json.loads(devices)["devices"].values():
            for device in runtime:
                if device["name"] == name:
                    delete(helper, device["udid"])
                    return
    except (OSError, ValueError, KeyError, subprocess.SubprocessError) as error:
        print(f"Simulator diagnostics or cleanup failed: {error}", file=sys.stderr)


def create(helper: Path, prefix: str, report: Path, device: str | None) -> str:
    name = f"{prefix}-{uuid4()}"
    report.parent.mkdir(parents=True, exist_ok=True)
    command = [sys.executable, str(helper), "create", name, "--report", str(report)]
    if device:
        command.extend(["--device", device])
    log = report.with_suffix(".log")
    try:
        with log.open("w") as stream:
            udid = run_bounded(command, timeout=300, stderr=stream)
        return str(UUID(udid)).upper()
    except (ValueError, subprocess.SubprocessError) as error:
        with log.open("a") as stream:
            print(f"Simulator setup failed for {name}: {error}", file=stream)
        print(log.read_text(errors="replace"), file=sys.stderr)
        diagnose(helper, name, report.parent)
        raise


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="command", required=True)
    setup = commands.add_parser("create")
    setup.add_argument("name")
    setup.add_argument("--report", type=Path, required=True)
    setup.add_argument("--device")
    commands.add_parser("delete").add_argument("udid")
    args = parser.parse_args()
    if args.command == "create":
        print(create(HELPER, args.name, args.report, args.device))
    else:
        delete(HELPER, args.udid)


if __name__ == "__main__":
    main()
