"""Loads PaySim (real or generated) and turns rows into payment events.

Real PaySim: put the Kaggle CSV at data/paysim.csv. Same columns, no code change.
"""
from __future__ import annotations

import hashlib
from pathlib import Path

import numpy as np
import pandas as pd

ROOT = Path(__file__).resolve().parents[2]
DATA = ROOT / "data"
MODEL = ROOT / "model"
REPORTS = ROOT / "reports"

# PaySim has no calendar date, only an hour counter ("step"). Step 1 starts here.
EPOCH_MS = 1_767_225_600_000  # 2026-01-01T00:00:00Z
HOUR_MS = 3_600_000
TYPES = ["PAYMENT", "TRANSFER", "CASH_OUT", "CASH_IN", "DEBIT"]

RAW_COLUMNS = [
    "step", "type", "amount", "nameOrig", "oldbalanceOrg", "newbalanceOrig",
    "nameDest", "oldbalanceDest", "newbalanceDest", "isFraud", "isFlaggedFraud",
]
# newbalanceOrig / newbalanceDest are balances AFTER the payment. They do not exist
# when the decision is made, and PaySim cancels fraud so they leak the label.
USED_COLUMNS = [c for c in RAW_COLUMNS if not c.startswith("newbalance") and c != "isFlaggedFraud"]


def source_path() -> tuple[Path, str]:
    real, synthetic = DATA / "paysim.csv", DATA / "synthetic.csv"
    if real.exists():
        return real, "paysim"
    if synthetic.exists():
        return synthetic, "synthetic"
    raise SystemExit("No data. Run `python -m fraudml.generate`, or put the Kaggle CSV at data/paysim.csv")


def load() -> tuple[pd.DataFrame, str]:
    path, source = source_path()
    raw = pd.read_csv(path, usecols=USED_COLUMNS)
    return prepare(raw), source


def prepare(raw: pd.DataFrame) -> pd.DataFrame:
    df = raw.sort_values("step", kind="stable").reset_index(drop=True)
    # Rows inside one hour keep their file order and are spread evenly across it.
    rank = df.groupby("step").cumcount()
    size = df.groupby("step")["step"].transform("size")
    out = pd.DataFrame({
        "payment_id": [f"ps-{i:08d}" for i in range(len(df))],
        "event_time": EPOCH_MS + (df["step"] - 1) * HOUR_MS + rank * HOUR_MS // size,
        "step": df["step"],
        "type": df["type"],
        "amount_cents": to_cents(df["amount"]),
        "orig": df["nameOrig"],
        "dest": df["nameDest"],
        "orig_balance_cents": to_cents(df["oldbalanceOrg"]),
        "dest_balance_cents": to_cents(df["oldbalanceDest"]),
        "is_fraud": df["isFraud"].astype(int),
    })
    return out


def to_cents(s: pd.Series) -> pd.Series:
    return np.rint(s.to_numpy() * 100).astype(np.int64)


def split_steps(df: pd.DataFrame) -> tuple[int, int]:
    """Time split by row count: first 70% train, next 10% validation, last 20% test.

    Returned as step boundaries so one hour is never shared between two sets.
    """
    s = df["step"].to_numpy()
    return int(s[int(len(s) * 0.70)]), int(s[int(len(s) * 0.80)])


def file_sha(path: Path) -> str:
    h = hashlib.sha256()
    with open(path, "rb") as f:
        while chunk := f.read(1 << 20):
            h.update(chunk)
    return h.hexdigest()
