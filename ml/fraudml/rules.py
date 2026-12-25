"""Rule logic, vectorised. Used to choose thresholds for the combined decision and to
report offline numbers. Mirrors DecisionPolicy.java."""
import numpy as np
import pandas as pd

MANY_TRANSFERS = 4          # earlier payments by this sender in the last hour
EMPTIED_LOW, EMPTIED_HIGH = 0.99, 1.0


def rule_hits(f: pd.DataFrame) -> pd.DataFrame:
    outgoing = (f["is_transfer"] + f["is_cash_out"]) > 0
    ratio = f["amount_to_balance"].astype(float)
    return pd.DataFrame({
        "ACCOUNT_EMPTIED": outgoing & (ratio >= EMPTIED_LOW) & (ratio <= EMPTIED_HIGH),
        "MANY_TRANSFERS": outgoing & (f["orig_count_1h"] >= MANY_TRANSFERS),
    })


def decide(score: np.ndarray, hits: pd.DataFrame, review: float, block: float) -> np.ndarray:
    n = hits.sum(axis=1).to_numpy()
    blocked = (score >= block) | (n >= 2)
    return np.where(blocked, "BLOCK", np.where((score >= review) | (n >= 1), "REVIEW", "APPROVE"))
