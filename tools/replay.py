"""Replays test-period payments as live traffic, optionally kills services, then checks every result.

  python tools/replay.py                                  full test period
  python tools/replay.py --limit 60000 --crash decision-service
  python tools/replay.py --limit 60000 --crash kafka postgres redis

Each run tags its payments and accounts, so runs never touch each other's history.
"""
from __future__ import annotations

import argparse
import collections
import json
import random
import subprocess
import sys
import threading
import time
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / "ml"))

import numpy as np
import psycopg
from confluent_kafka import Consumer, Producer, TopicPartition

from fraudml import data, features
from fraudml.train import event, summarise


def read_env():
    return dict(l.split("=", 1) for l in (ROOT / ".env").read_text().split())


class Decisions(threading.Thread):
    """Listens to the decisions topic the way a payment system would."""

    def __init__(self, bootstrap, tag):
        super().__init__(daemon=True)
        self.tag, self.done = tag, threading.Event()
        self.seen = collections.defaultdict(list)
        self.latency, self.times = {}, []
        self.c = Consumer({"bootstrap.servers": bootstrap, "group.id": f"replay-{tag}", "enable.auto.commit": False})
        # On a new machine the service may still be creating its topics. Listening to a topic that
        # does not exist yet raises no error; it just hears nothing.
        give_up = time.time() + 90
        while not (parts := self.c.list_topics("decisions", timeout=20).topics["decisions"].partitions):
            if time.time() > give_up:
                raise SystemExit("The decisions topic never appeared. Is decision-service running?")
            time.sleep(1)
        self.c.assign([TopicPartition("decisions", p, self.c.get_watermark_offsets(TopicPartition("decisions", p), timeout=20)[1])
                       for p in parts])

    def run(self):
        while not self.done.is_set():
            for m in self.c.consume(1000, 0.2):
                if m.error():
                    continue
                e = json.loads(m.value())
                pid = e["paymentId"]
                if not pid.endswith(self.tag):
                    continue
                self.seen[pid].append(e["decision"])
                sent = m.timestamp()[1]
                self.latency.setdefault(pid, sent - e["receivedAt"])
                self.times.append(sent)
        self.c.close()


def docker(*a):
    return subprocess.run(["docker", *a], check=True, capture_output=True, text=True, cwd=ROOT).stdout.split()


def crash(services, down, log):
    for s in services:
        ids = docker("compose", "ps", "-q", s)
        if not ids:
            raise SystemExit(f"{s} is not running")
        at = time.time()
        docker("kill", "-s", "KILL", *ids)
        print(f"  killed {s} ({len(ids)} container(s))", flush=True)
        time.sleep(down)
        docker("start", *ids)
        log.append({"service": s, "containers": len(ids), "down_seconds": round(time.time() - at, 1)})
        print(f"  started {s}", flush=True)
        time.sleep(down)


def pct(v, q):
    return round(float(np.percentile(v, q)), 1) if len(v) else None


def main():
    a = argparse.ArgumentParser()
    a.add_argument("--rate", type=int, default=4000, help="payments per second")
    a.add_argument("--limit", type=int, help="only the first N payments")
    a.add_argument("--retry-share", type=float, default=0.02, help="share of payments sent again later")
    a.add_argument("--crash", nargs="*", default=[], choices=["decision-service", "redis", "postgres", "kafka"])
    a.add_argument("--down", type=float, default=6, help="seconds each service stays dead")
    a.add_argument("--bootstrap", default="127.0.0.1:19092")
    a.add_argument("--db", help="PostgreSQL URL (default: the compose database)")
    a.add_argument("--label", default="run")
    a = a.parse_args()
    db = a.db or f"postgresql://fraud:{read_env()['DB_PASSWORD']}@localhost:15432/fraud"

    df, source = data.load()
    _, test_from = data.split_steps(df)
    # 24 extra hours first, so account history is already full when the test period begins.
    df = df[df["step"] >= test_from - 24]
    if a.limit:
        df = df.iloc[:a.limit]
    df = df.reset_index(drop=True)
    expected = features.build(df)
    tag = f"-r{int(time.time())}"
    for c in ("payment_id", "orig", "dest"):
        df[c] = df[c] + tag
    is_test = (df["step"] >= test_from).to_numpy()

    listener = Decisions(a.bootstrap, tag)
    listener.start()
    p = Producer({"bootstrap.servers": a.bootstrap, "enable.idempotence": True, "acks": "all", "linger.ms": 5,
                  "delivery.timeout.ms": 180_000, "queue.buffering.max.messages": 1_000_000})
    failed = []

    def confirm(err, msg):
        if err:
            failed.append(str(err))

    rng, retries, retried = random.Random(1), collections.deque(), 0
    crashes, killer = [], None
    if a.crash:
        killer = threading.Thread(target=lambda: (time.sleep(len(df) / a.rate * 0.3), crash(a.crash, a.down, crashes)))
        killer.start()
    print(f"{len(df):,} payments ({source} data) at {a.rate}/s", flush=True)
    start = time.perf_counter()
    for i, r in enumerate(df.itertuples()):
        body = json.dumps(event(r)).encode()
        p.produce("payments", body, r.orig, on_delivery=confirm)
        if rng.random() < a.retry_share:
            retries.append((i + rng.randint(1, 20_000), r.orig, body))
        while retries and retries[0][0] <= i:
            _, k, b = retries.popleft()
            p.produce("payments", b, k, on_delivery=confirm)
            retried += 1
        if i % 50 == 0:
            p.poll(0)
            ahead = i / a.rate - (time.perf_counter() - start)
            if ahead > 0:
                time.sleep(ahead)
    for _, k, b in retries:
        p.produce("payments", b, k, on_delivery=confirm)
        retried += 1
    unsent = p.flush(200)
    sent_in = time.perf_counter() - start
    if killer:
        killer.join()

    wait_until = time.time() + 120
    while len(listener.seen) < len(df) and time.time() < wait_until:
        time.sleep(0.2)
    time.sleep(3)  # anything sent twice would arrive now
    listener.done.set()
    listener.join()

    with psycopg.connect(db) as conn:
        rows = conn.execute("select payment_id, decision, score, features, history_available from decisions "
                            "where right(payment_id, %s) = %s", (len(tag), tag)).fetchall()
    stored = {r[0]: r for r in rows}
    ids = df["payment_id"].tolist()
    both = [(i, stored[x]) for i, x in enumerate(ids) if x in stored]
    exp = expected.to_numpy()
    same = sum(np.array_equal(exp[i], np.array([r[3][f] for f in features.FEATURES], np.float32)) for i, r in both)
    seen = listener.seen
    lat = [listener.latency[x] for n, x in enumerate(ids) if n >= len(ids) // 4 and x in listener.latency]
    times = np.sort(listener.times)
    report = {
        "data_source": source, "rate_per_second": a.rate, "achieved_per_second": round(len(df) / sent_in),
        "crashes": crashes,
        "payments_sent": len(df), "retries_sent": retried, "not_accepted_by_kafka": len(failed) + unsent,
        "lost_no_decision_stored": len(df) - len(both),
        "lost_no_event_published": sum(x not in seen for x in ids),
        "decided_twice": len(rows) - len(stored),
        "events_repeated": sum(len(v) - 1 for v in seen.values()),
        "events_contradicting_each_other": sum(len(set(v)) > 1 for v in seen.values()),
        "longest_gap_between_decisions_ms": int(np.diff(times).max()) if len(times) > 1 else None,
        "latency_ms_after_first_quarter": {"p50": pct(lat, 50), "p95": pct(lat, 95), "p99": pct(lat, 99), "max": pct(lat, 100)},
        "decided_without_history": sum(not r[4] for _, r in both),
        "features_identical_to_training": round(same / max(len(both), 1), 5),
    }
    test = [(i, r) for i, r in both if is_test[i]]
    if test:
        report["test_period"] = summarise(df["is_fraud"].to_numpy()[[i for i, _ in test]], np.array([r[1] for _, r in test]))
    (ROOT / "reports" / f"replay-{a.label}.json").write_text(json.dumps(report, indent=2))
    print(json.dumps(report, indent=2))
    bad = ["not_accepted_by_kafka", "lost_no_decision_stored", "lost_no_event_published", "decided_twice", "events_contradicting_each_other"]
    if any(report[k] for k in bad):
        raise SystemExit("FAILED: payments were lost or doubled")


if __name__ == "__main__":
    main()
