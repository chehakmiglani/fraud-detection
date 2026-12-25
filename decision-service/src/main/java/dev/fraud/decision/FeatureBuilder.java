package dev.fraud.decision;

import java.util.List;

/** Must match ml/fraudml/features.py number for number. GoldenParityTest checks that it does. */
final class FeatureBuilder {
    static final List<String> NAMES = List.of(
            "amount", "is_transfer", "is_cash_out", "orig_balance", "dest_balance", "balance_left",
            "amount_to_balance", "dest_is_merchant", "hour_of_day",
            "orig_count_1h", "orig_sum_1h", "orig_count_24h",
            "dest_count_1h", "dest_sum_1h", "dest_count_24h", "dest_sum_24h");

    private FeatureBuilder() {}

    static float[] build(Payment p, History h) {
        long amount = p.amountCents(), balance = p.origBalanceCents();
        return new float[] {
                money(amount),
                p.type() == Payment.Type.TRANSFER ? 1 : 0,
                p.type() == Payment.Type.CASH_OUT ? 1 : 0,
                money(balance),
                money(p.destBalanceCents()),
                money(balance - amount),
                amountToBalance(p),
                p.destAccount().startsWith("M") ? 1 : 0,
                p.eventTime() / 3_600_000L % 24,
                h.orig().count1h(), money(h.orig().cents1h()), h.orig().count24h(),
                h.dest().count1h(), money(h.dest().cents1h()), h.dest().count24h(), money(h.dest().cents24h()),
        };
    }

    static float amountToBalance(Payment p) {
        long balance = p.origBalanceCents();
        return balance > 0 ? (float) Math.min((double) p.amountCents() / balance, 1000.0) : -1f;
    }

    private static float money(long cents) {
        return (float) (cents / 100.0);
    }
}
