import numpy as np
import pandas as pd

from fraudml.data import HOUR_MS, RAW_COLUMNS, USED_COLUMNS, prepare, split_steps
from fraudml.features import window_history
from fraudml.generate import generate


def test_window_matches_brute_force():
    rng = np.random.default_rng(1)
    n = 600
    acc = pd.Series(rng.integers(0, 12, n).astype(str))
    t = np.sort(rng.integers(0, 60 * HOUR_MS, n) // 60_000 * 60_000)  # forces ties
    cents = rng.integers(1, 10_000, n)
    for w in (HOUR_MS, 24 * HOUR_MS):
        count, total = window_history(acc, t, cents, w)
        for i in range(n):
            m = (acc == acc[i]).to_numpy() & (t >= t[i] - w) & (t < t[i])
            assert count[i] == m.sum() and total[i] == cents[m].sum()


def test_after_payment_balances_are_never_loaded():
    assert not [c for c in USED_COLUMNS if c.startswith("newbalance")]


def test_generated_data_looks_like_paysim():
    df = generate(20_000, 3)
    assert list(df.columns) == RAW_COLUMNS
    assert 0.0010 < df.isFraud.mean() < 0.0015
    p = prepare(df)
    assert p.event_time.is_monotonic_increasing
    a, b = split_steps(p)
    assert 1 < a < b <= p.step.max()
