package dev.fraud.decision;

import java.util.ArrayList;
import java.util.List;


/** Combines rules and model score. Mirrors ml/fraudml/rules.py. */
record DecisionPolicy(float reviewThreshold, float blockThreshold) {
    enum Outcome { APPROVE, REVIEW, BLOCK }

    record Reason(String code, String detail) {}

    record Result(Outcome outcome, List<Reason> reasons) {}

    static final int MANY_TRANSFERS = 4;

    DecisionPolicy {
        if (!(reviewThreshold > 0 && reviewThreshold <= blockThreshold && blockThreshold <= 1)) {
            throw new IllegalStateException("Bad thresholds: review " + reviewThreshold + ", block " + blockThreshold);
        }
    }

    Result decide(Payment p, History h, float score) {
        List<Reason> reasons = new ArrayList<>();
        float share = FeatureBuilder.amountToBalance(p);
        if (p.outgoing() && share >= 0.99f && share <= 1.0f) {
            reasons.add(new Reason("ACCOUNT_EMPTIED", "Takes %.1f%% of the sender's balance".formatted(share * 100)));
        }
        if (p.outgoing() && h.orig().count1h() >= MANY_TRANSFERS) {
            reasons.add(new Reason("MANY_TRANSFERS", h.orig().count1h() + " earlier payments by the sender in the last hour"));
        }
        int rules = reasons.size();
        if (score >= blockThreshold) reasons.add(new Reason("MODEL_HIGH", "Score %.4f, block limit %.4f".formatted(score, blockThreshold)));
        else if (score >= reviewThreshold) reasons.add(new Reason("MODEL_ELEVATED", "Score %.4f, review limit %.4f".formatted(score, reviewThreshold)));

        // One rule alone only asks a person: on validation data, letting it block cut precision from 0.95 to 0.86.
        boolean block = score >= blockThreshold || rules >= 2;
        // Without history the checks are half blind, so nothing is waved through.
        if (!h.available()) reasons.add(new Reason("HISTORY_UNAVAILABLE", "Account history could not be read"));
        if (reasons.isEmpty()) reasons.add(new Reason("NO_RISK_FOUND", "No rule matched and score %.4f is under the review limit %.4f".formatted(score, reviewThreshold)));
        Outcome o = block ? Outcome.BLOCK
                : rules > 0 || score >= reviewThreshold || !h.available() ? Outcome.REVIEW : Outcome.APPROVE;
        return new Result(o, List.copyOf(reasons));
    }
}
