"""Compatibility CLI. Install with pip install -e . from ml/ first."""
from econoformer.train import main
from econoformer.train import loss_fn, evaluate

if __name__ == "__main__":
    main()
