"""Check repository entry points, without modifying anything."""
from pathlib import Path
root = Path(__file__).resolve().parents[2]
for rel in ("backend/pom.xml", "backend/Dockerfile", "backend/mvnw", "backend/src/main",
            "ml/pyproject.toml", "ml/src/econoformer/model.py", "ml/notebooks/EconoFormer.ipynb",
            "docs/TECHNICAL_BACKLOG.md", "compose.yml", "compose.experiment.yml"):
    assert (root / rel).exists(), rel
for rel in ("compose.yml", "compose.experiment.yml"):
    assert "context: ./backend" in (root / rel).read_text(), rel
print("Layout OK")
