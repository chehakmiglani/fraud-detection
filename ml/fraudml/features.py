"""Offline features. The Java FeatureBuilder must produce exactly the same numbers;
model/golden.jsonl, written by train.py, is the test that holds the two together.

History windows cover [t - window, t): the payment itself and anything at the same
millisecond are excluded, so a feature never sees the present or the future.
"""
from __future__ import annotations

import numpy as np
import pandas as pd

from .data import HOUR_MS

FEATURES = [
    "amount", "is_transfer", "is_cash_out", "orig_balance", "dest_balance", "balance_left",
    "amount_to_balance", "dest_is_merchant", "hour_of_day",
    "orig_count_1h", "orig_sum_1h", "orig_count_24h",
    "dest_count_1h", "dest_sum_1h", "dest_count_24h", "dest_sum_24h",
]


def window_history(account: pd.Series, t: np.ndarray, cents: np.ndarray, window_ms: int):
    """Count and sum (in cents) of the account's earlier payments inside the window."""
    codes = pd.factorize(account)[0].astype(np.int64)
    order = np.lexsort((t, codes))
    span = int(t.max() - t.min()) + 2 * window_ms + 2
    # One sorted number line where every account owns a separate stretch.
    key = codes[order] * span + (t[order] - t.min()) + window_ms
    lo = np.searchsorted(key, key - window_ms, side="left")
    hi = np.searchsorted(key, key, side="left")
    total = np.concatenate([[0], np.cumsum(cents[order])])
    count, summed = np.empty(len(t), np.int64), np.empty(len(t), np.int64)
    count[order], summed[order] = hi - lo, total[hi] - total[lo]
    return count, summed


def build(df: pd.DataFrame) -> pd.DataFrame:
    t, cents = df["event_time"].to_numpy(np.int64), df["amount_cents"].to_numpy(np.int64)
    bal = df["orig_balance_cents"].to_numpy(np.int64)
    o1 = window_history(df["orig"], t, cents, HOUR_MS)
    o24 = window_history(df["orig"], t, cents, 24 * HOUR_MS)
    d1 = window_history(df["dest"], t, cents, HOUR_MS)
    d24 = window_history(df["dest"], t, cents, 24 * HOUR_MS)
    out = pd.DataFrame({
        "amount": cents / 100.0,
        "is_transfer": (df["type"] == "TRANSFER").to_numpy(float),
        "is_cash_out": (df["type"] == "CASH_OUT").to_numpy(float),
        "orig_balance": bal / 100.0,
        "dest_balance": df["dest_balance_cents"].to_numpy() / 100.0,
        "balance_left": (bal - cents) / 100.0,
        "amount_to_balance": np.where(bal > 0, np.minimum(cents / np.maximum(bal, 1), 1000.0), -1.0),
        "dest_is_merchant": df["dest"].str.startswith("M").to_numpy(float),
        "hour_of_day": (t // HOUR_MS % 24).astype(float),
        "orig_count_1h": o1[0], "orig_sum_1h": o1[1] / 100.0, "orig_count_24h": o24[0],
        "dest_count_1h": d1[0], "dest_sum_1h": d1[1] / 100.0,
        "dest_count_24h": d24[0], "dest_sum_24h": d24[1] / 100.0,
    }, index=df.index)
    return out[FEATURES].astype(np.float32)
