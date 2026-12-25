package dev.fraud.decision;

import static dev.fraud.decision.DecisionPolicy.Outcome.*;
import static org.assertj.core.api.Assertions.assertThat;

import dev.fraud.decision.History.Window;
import org.junit.jupiter.api.Test;

class DecisionPolicyTest {
    final DecisionPolicy policy = new DecisionPolicy(0.2f, 0.8f);

    static Payment pay(Payment.Type type, long cents, long balance) {
        return new Payment("p1", 1_767_225_600_000L, type, cents, "C1", "C2", balance, 0L);
    }

    static History history(long recent) {
        return new History(new Window(recent, 0, recent, 0), Window.EMPTY, true);
    }

    @Test
    void combinesRulesAndScore() {
        var plain = pay(Payment.Type.TRANSFER, 100, 1000);
        var emptied = pay(Payment.Type.TRANSFER, 1000, 1000);
        assertThat(policy.decide(plain, history(0), 0.1f).outcome()).isEqualTo(APPROVE);
        assertThat(policy.decide(plain, history(0), 0.2f).outcome()).isEqualTo(REVIEW);
        assertThat(policy.decide(plain, history(0), 0.8f).outcome()).isEqualTo(BLOCK);
        assertThat(policy.decide(emptied, history(0), 0.1f).outcome()).isEqualTo(REVIEW);
        assertThat(policy.decide(emptied, history(0), 0.2f).outcome()).isEqualTo(REVIEW);
        assertThat(policy.decide(emptied, history(4), 0.0f).outcome()).isEqualTo(BLOCK);
        assertThat(policy.decide(plain, history(3), 0.0f).outcome()).isEqualTo(APPROVE);
        assertThat(policy.decide(pay(Payment.Type.PAYMENT, 1000, 1000), history(9), 0.0f).outcome()).isEqualTo(APPROVE);
    }

    @Test
    void neverApprovesWithoutHistoryAndAlwaysGivesAReason() {
        var r = policy.decide(pay(Payment.Type.PAYMENT, 1, 1000), History.UNAVAILABLE, 0f);
        assertThat(r.outcome()).isEqualTo(REVIEW);
        assertThat(r.reasons()).extracting(DecisionPolicy.Reason::code).containsExactly("HISTORY_UNAVAILABLE");
        assertThat(policy.decide(pay(Payment.Type.PAYMENT, 1, 1000), history(0), 0f).reasons()).isNotEmpty();
    }
}
