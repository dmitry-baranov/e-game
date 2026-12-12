"""Installed commands and module entry points remain usable without root wrappers."""
import subprocess
import sys

import pytest


@pytest.mark.parametrize("name", ["export", "train", "score"])
@pytest.mark.parametrize("mode", ["command", "module"])
def test_cli_help(name, mode):
    command = [f"econo-{name}"] if mode == "command" else [sys.executable, "-m", f"econoformer.{name}"]
    result = subprocess.run(command + ["--help"], capture_output=True, text=True, timeout=30, check=True)
    assert "usage:" in result.stdout.lower()
