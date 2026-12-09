"""Select a version; model layers are owned by the independent version packages."""
from .data import ACTION


def EconoFormer(width=64, variant="full", action_features=len(ACTION), quantiles=False, version=None):
    # Legacy variant names remain supported. Explicit V4 is selected for hybrid checkpoints.
    if version is None:
        version = ("v1" if variant == "basic" and not quantiles else
                   "v2" if variant == "no_history" and not quantiles else "v3")
    if version == "v1":
        from econoformer_v1.model import EconoFormer as Model
    elif version == "v2":
        from econoformer_v2.model import EconoFormer as Model
    elif version == "v3":
        from econoformer_v3.model import EconoFormer as Model
    elif version == "v4":
        from econoformer_v4.model import EconoFormer as Model
    else:
        raise ValueError(f"Unknown model version: {version}")
    model = Model(width, variant, action_features, quantiles)
    model.version = version
    return model
