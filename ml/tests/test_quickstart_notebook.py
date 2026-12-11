"""The quickstart must find ml/ from each documented notebook working directory."""
import json
from pathlib import Path
import subprocess
import sys

import pytest


ML = Path(__file__).resolve().parents[1]
NOTEBOOK = ML / "v1/notebooks/00_Quickstart.ipynb"


@pytest.mark.parametrize("directory", [ML, ML / "v1", ML / "v1/notebooks"])
def test_quickstart_setup_finds_ml_root(directory):
    notebook = json.loads(NOTEBOOK.read_text(encoding="utf-8"))
    setup = next("".join(cell["source"]) for cell in notebook["cells"] if cell["cell_type"] == "code")
    command = setup + "\nassert Path.cwd() == Path(" + repr(str(ML)) + ")\n"
    subprocess.run([sys.executable, "-c", command], cwd=directory, check=True, timeout=30)
