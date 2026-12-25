"""Makes a stand-in dataset with PaySim's columns and its ~0.13% fraud rate.

Results on this data show that the pipeline works. They say nothing about how well
the model would do on real PaySim, because the fraud patterns here are ones we chose.
"""
from __future__ import annotations

import argparse

import numpy as np
import pandas as pd

from .data import DATA, RAW_COLUMNS

STEPS = 743


def generate(rows: int, seed: int) -> pd.DataFrame:
    rng = np.random.default_rng(seed)
    n_fraud = int(rows * 0.0013)
    n = rows - n_fraud

    # Legitimate traffic: busy days, quiet nights.
    hours = np.arange(1, STEPS + 1)
    weight = np.where((hours % 24 >= 8) & (hours % 24 <= 21), 1.0, 0.12)
    step = rng.choice(hours, n, p=weight / weight.sum())
    kind = rng.choice(["CASH_OUT", "PAYMENT", "CASH_IN", "TRANSFER", "DEBIT"], n,
                      p=[0.3517, 0.3381, 0.2199, 0.0838, 0.0065])
    mean = pd.Series(kind).map({"CASH_OUT": 11.6, "PAYMENT": 8.9, "CASH_IN": 11.5,
                                "TRANSFER": 12.6, "DEBIT": 8.0}).to_numpy()
    amount = np.round(np.exp(rng.normal(mean, 1.0)), 2)

    # Most senders appear once, as in PaySim. A few are regulars.
    orig_id = np.where(rng.random(n) < 0.97, 10_000_000 + np.arange(n), rng.integers(1, 6_000, n))
    balance = np.where(rng.random(n) < 0.33, 0, np.round(np.exp(rng.normal(10.8, 1.9, n)), 2))
    # Some honest customers also close out an account.
    empties = (rng.random(n) < 0.004) & np.isin(kind, ["CASH_OUT", "TRANSFER"]) & (balance > 0)
    amount = np.where(empties, balance, amount)

    customers = 20_000_000 + (rng.pareto(1.3, n) * 2_000).astype(np.int64) % 120_000
    merchant = kind == "PAYMENT"
    dest = np.where(merchant, 30_000_000 + rng.integers(0, 200_000, n), customers)
    dest_balance = np.where(merchant | (rng.random(n) < 0.12), 0, np.round(np.exp(rng.normal(13, 1.6, n)), 2))
    legit = pd.DataFrame({
        "step": step, "type": kind, "amount": amount, "o": orig_id, "oldbalanceOrg": balance,
        "d": dest, "oldbalanceDest": dest_balance, "m": merchant, "isFraud": 0,
    })

    frauds, made, victim = [], 0, 50_000_000
    while made < n_fraud:
        victim += 1
        t = int(rng.integers(1, STEPS + 1))
        bal = round(float(np.exp(rng.normal(12.4, 1.5))), 2)
        # A fifth of the time the criminals reuse an account that also gets honest money.
        mule = int(rng.integers(20_000_000, 20_004_000)) if rng.random() < 0.2 else 60_000_000 + int(rng.integers(0, 400))
        mule_bal = 0.0 if rng.random() < 0.6 else round(float(np.exp(rng.normal(11, 1.5))), 2)
        style = rng.random()
        if style < 0.60:    # move everything out, then cash out
            parts = [("TRANSFER", bal, bal), ("CASH_OUT", bal, bal)]
        elif style < 0.80:  # many smaller transfers in one hour
            k = int(rng.integers(5, 10))
            each = round(bal / (k + 1), 2)
            parts = [("TRANSFER", each, round(bal - each * i, 2)) for i in range(k)]
        else:               # careful thief: takes part of the balance, looks ordinary
            parts = [(str(rng.choice(["TRANSFER", "CASH_OUT"])), round(bal * float(rng.uniform(0.2, 0.8)), 2), bal)]
        for kind_, amt, before in parts:
            frauds.append((t, kind_, amt, victim, before, mule, mule_bal, False, 1))
            made += 1
    fraud = pd.DataFrame(frauds[:n_fraud], columns=legit.columns)

    df = pd.concat([legit, fraud], ignore_index=True)
    df["order"] = rng.random(len(df))
    df = df.sort_values(["step", "order"]).reset_index(drop=True)
    outgoing = df["type"] != "CASH_IN"
    df["nameOrig"] = "C" + df["o"].astype(str)
    df["nameDest"] = np.where(df["m"], "M", "C") + df["d"].astype(str)
    df["newbalanceOrig"] = np.where(outgoing, np.maximum(df["oldbalanceOrg"] - df["amount"], 0),
                                    df["oldbalanceOrg"] + df["amount"]).round(2)
    df["newbalanceDest"] = np.where(df["m"], 0, df["oldbalanceDest"] + df["amount"]).round(2)
    df["isFlaggedFraud"] = 0
    return df[RAW_COLUMNS]


if __name__ == "__main__":
    p = argparse.ArgumentParser()
    p.add_argument("--rows", type=int, default=1_000_000)
    p.add_argument("--seed", type=int, default=7)
    a = p.parse_args()
    DATA.mkdir(exist_ok=True)
    df = generate(a.rows, a.seed)
    df.to_csv(DATA / "synthetic.csv", index=False)
    print(f"{len(df):,} rows, {df.isFraud.sum():,} fraud ({df.isFraud.mean():.3%}) -> data/synthetic.csv")
