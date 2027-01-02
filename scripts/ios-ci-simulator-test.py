#!/usr/bin/env python3
"""Exercise the hosted simulator boundary without requiring Xcode or a device."""

from contextlib import redirect_stderr
import io
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import unittest
from unittest.mock import patch

from ios_ci_simulator import create, run_bounded


class SimulatorTests(unittest.TestCase):
    def test_deadline_interrupts_a_stalled_command(self):
        with self.assertRaises(subprocess.TimeoutExpired):
            run_bounded([sys.executable, "-c", "import signal; signal.pause()"], timeout=0)

    def test_failed_boot_keeps_diagnostics_and_removes_only_the_private_device(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            helper = root / "helper.py"
            helper.write_text("""
import sys
from pathlib import Path

if sys.argv[1] == "create":
    Path(__file__).with_name("name").write_text(sys.argv[2])
    sys.exit("bootstatus failed")
if sys.argv[1] == "delete":
    Path(__file__).with_name("deleted").write_text(sys.argv[2])
""")
            simctl = root / "xcrun"
            simctl.write_text("""#!/bin/sh
name=$(cat "$(dirname "$0")/name")
echo '{"devices":{"iOS":[{"name":"unrelated","udid":"other"},
{"name":"'"$name"'","udid":"01234567-89AB-CDEF-0123-456789ABCDEF"}]}}'
""")
            simctl.chmod(0o755)
            report = root / "setup.json"
            with patch.dict(os.environ, PATH=f"{root}:{os.environ['PATH']}"):
                with redirect_stderr(io.StringIO()), self.assertRaises(subprocess.CalledProcessError):
                    create(helper, "ci-test", report, device=None)
            self.assertIn("bootstatus failed", report.with_suffix(".log").read_text())
            self.assertIn("unrelated", (root / "simulator-devices.json").read_text())
            self.assertEqual((root / "deleted").read_text(), "01234567-89AB-CDEF-0123-456789ABCDEF")

    def test_success_reports_only_the_device_id(self):
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            helper = root / "helper.py"
            helper.write_text('print("01234567-89AB-CDEF-0123-456789ABCDEF")')
            device = create(helper, "ci-test", root / "setup.json", device="iPad Pro 11-inch (M4)")
            self.assertEqual(device, "01234567-89AB-CDEF-0123-456789ABCDEF")


if __name__ == "__main__":
    unittest.main()
