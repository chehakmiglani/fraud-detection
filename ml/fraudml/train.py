"""Trains on earlier payments, picks thresholds on the next slice, tests on the last."""
from __future__ import annotations

import json

import numpy as np
import pandas as pd
import xgboost as xgb
from sklearn.metrics import average_precision_score, precision_recall_curve

from . import rules
from .data import MODEL, REPORTS, file_sha, load, source_path, split_steps
from .features import FEATURES, build


def pick_block(y, score, target_precision=0.95):
    """Lowest score that still keeps the target share of blocks correct."""
    p, _, t = precision_recall_curve(y, score)
    ok = np.flatnonzero(p[:-1] >= target_precision)
    return float(t[ok[0]]) if len(ok) else 0.99


def pick_review(score, block, budget=0.002):
    """Lowest score that sends at most `budget` of all payments to people."""
    s = np.sort(score)[::-1]
    return float(min(max(s[int(len(s) * budget)], 1e-4), block))


def summarise(y, decision):
    fraud = y == 1
    def pr(flag):
        tp = int((flag & fraud).sum())
        return {"flagged": int(flag.sum()), "precision": round(tp / max(int(flag.sum()), 1), 4),
                "recall": round(tp / max(int(fraud.sum()), 1), 4)}
    return {"payments": len(y), "fraud": int(fraud.sum()),
            "block": pr(decision == "BLOCK"), "block_or_review": pr(decision != "APPROVE")}


def main():
    df, source = load()
    x, y = build(df), df["is_fraud"].to_numpy()
    val_from, test_from = split_steps(df)
    step = df["step"].to_numpy()
    tr, va, te = step < val_from, (step >= val_from) & (step < test_from), step >= test_from

    model = xgb.XGBClassifier(
        n_estimators=600, max_depth=6, learning_rate=0.08, subsample=0.9, colsample_bytree=0.8,
        min_child_weight=2, reg_lambda=2.0, tree_method="hist", eval_metric="aucpr",
        early_stopping_rounds=40, random_state=7)
    model.fit(x[tr], y[tr], eval_set=[(x[va], y[va])], verbose=False)
    booster = model.get_booster()[: model.best_iteration + 1]

    def score(mask):
        return booster.predict(xgb.DMatrix(x[mask], feature_names=FEATURES))

    val, test = score(va), score(te)
    block = pick_block(y[va], val)
    review = pick_review(val, block)

    MODEL.mkdir(exist_ok=True)
    REPORTS.mkdir(exist_ok=True)
    booster.save_model(MODEL / "model.json")
    version = f"{source}-{file_sha(MODEL / 'model.json')[:12]}"
    (MODEL / "metadata.json").write_text(json.dumps({
        "version": version, "features": FEATURES, "reviewThreshold": review, "blockThreshold": block,
    }, indent=2))

    hits = rules.rule_hits(x[te])
    none = np.zeros(int(te.sum()))
    report = {
        "data_source": source, "data_sha256": file_sha(source_path()[0]), "model_version": version,
        "trees": booster.num_boosted_rounds(),
        "split": {"train_steps": f"1-{val_from - 1}", "validation_steps": f"{val_from}-{test_from - 1}",
                  "test_steps": f"{test_from}-{int(step.max())}",
                  "rows": [int(tr.sum()), int(va.sum()), int(te.sum())],
                  "fraud": [int(y[tr].sum()), int(y[va].sum()), int(y[te].sum())]},
        "average_precision": {"validation": round(float(average_precision_score(y[va], val)), 4),
                              "test": round(float(average_precision_score(y[te], test)), 4)},
        "test_rules_only": summarise(y[te], rules.decide(none, hits, 2, 2)),
        "test_model_only": summarise(y[te], rules.decide(test, hits & False, review, block)),
        "test_combined": summarise(y[te], rules.decide(test, hits, review, block)),
    }
    (REPORTS / "offline.json").write_text(json.dumps(report, indent=2))
    write_golden(df, x, booster)
    print(json.dumps(report, indent=2))


def write_golden(df, x, booster):
    """A run of payments with their full history, plus expected features and scores."""
    busy = df["orig"].isin(df.loc[df["is_fraud"] == 1, "orig"].iloc[:150])
    accounts = set(df.loc[busy, "dest"])
    # The last 24h window needs every earlier payment that touches these accounts.
    pick = df[df["dest"].isin(accounts) | busy].iloc[:4000]
    fx = build(pick)
    pred = booster.predict(xgb.DMatrix(fx, feature_names=FEATURES))
    with open(MODEL / "golden.jsonl", "w", newline="\n") as f:
        for row, feat, s in zip(pick.itertuples(), fx.to_numpy(), pred):
            f.write(json.dumps({"event": event(row), "features": [float(v) for v in feat], "score": float(s)}) + "\n")


def event(r) -> dict:
    """The message a payment system would send. No label and no after-payment balances."""
    return {"paymentId": r.payment_id, "eventTime": int(r.event_time), "type": r.type,
            "amountCents": int(r.amount_cents), "origAccount": r.orig, "destAccount": r.dest,
            "origBalanceCents": int(r.orig_balance_cents), "destBalanceCents": int(r.dest_balance_cents)}


if __name__ == "__main__":
    main()
