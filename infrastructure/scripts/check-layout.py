"""Check repository entry points, without modifying anything."""
from pathlib import Path
root = Path(__file__).resolve().parents[2]
for rel in ("backend/pom.xml", "backend/Dockerfile", "backend/mvnw", "backend/src/main",
            "ml/pyproject.toml", "ml/src/econoformer/model.py", "ml/v1/notebooks/00_Quickstart.ipynb", "ml/v1/README.md", "ml/v2/README.md", "ml/v3/README.md", "ml/v4/README.md", "ml/v1/model.py", "ml/v2/model.py", "ml/v3/model.py", "ml/v4/model.py", "ml/v4/iql.py", "ml/v4/ECONOFORMER.md",
            "docs/TECHNICAL_BACKLOG.md", "compose.yml", "compose.experiment.yml"):
    assert (root / rel).exists(), rel
for rel in ("compose.yml", "compose.experiment.yml"):
    assert "context: ./backend" in (root / rel).read_text(), rel
print("Layout OK")
