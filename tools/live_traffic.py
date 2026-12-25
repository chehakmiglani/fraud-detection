"""Sends made-up payments forever, so the public dashboard always has something to show."""
import itertools
import json
import os
import signal
import sys
import time

from confluent_kafka import Producer

from fraudml.data import prepare
from fraudml.generate import generate

# The model learned from about 1,350 payments an hour. Faster traffic is spread over several
# separate sets of accounts, so no account looks busier than it did in training.
TRAINING_PER_HOUR = 1_000_000 / 743


def events(rows: int, seed: int, worlds: int):
    tag = f"-{seed}"
    for r in prepare(generate(rows, seed)).itertuples():
        w = f"-w{hash_of(r.orig) % worlds}"
        yield {"paymentId": r.payment_id + tag, "type": r.type, "amountCents": int(r.amount_cents),
               "origAccount": r.orig + w, "destAccount": r.dest + w,
               "origBalanceCents": int(r.orig_balance_cents), "destBalanceCents": int(r.dest_balance_cents)}


def hash_of(account: str) -> int:
    return int(account[1:]) * 2654435761 >> 7


def main():
    signal.signal(signal.SIGTERM, lambda *_: sys.exit(0))
    rate = float(os.environ.get("PAYMENTS_PER_SECOND", "2"))
    worlds = max(1, round(rate * 3600 / TRAINING_PER_HOUR))
    producer = Producer({"bootstrap.servers": os.environ["KAFKA_BOOTSTRAP"], "enable.idempotence": True, "acks": "all"})
    print(f"Sending {rate:g} payments per second across {worlds} sets of accounts")
    due = time.monotonic()
    for n in itertools.count():
        for e in events(20_000, int(time.time()) + n, worlds):
            body = json.dumps({**e, "eventTime": int(time.time() * 1000)}).encode()
            # One payment in fifty is sent twice, as a nervous payment system would.
            for _ in range(2 if hash_of(e["origAccount"].split("-")[0]) % 50 == 0 else 1):
                producer.produce("payments", body, e["origAccount"])
            producer.poll(0)
            due = max(due + 1 / rate, time.monotonic() - 5)
            time.sleep(max(0, due - time.monotonic()))


if __name__ == "__main__":
    main()
