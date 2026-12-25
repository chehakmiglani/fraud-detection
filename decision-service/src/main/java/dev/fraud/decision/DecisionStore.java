package dev.fraud.decision;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
class DecisionStore {
    record Row(Payment payment, String hash, String decision, float score, String modelVersion, String reasons,
               String features, boolean historyAvailable, Instant receivedAt, String event) {}

    record Conflict(String paymentId, String hash, String payload) {}

    // Decision and outgoing event stand or fall together; a payment already decided adds neither.
    private static final String INSERT = """
            with d as (
              insert into decisions (payment_id, request_hash, event_time, orig_account, dest_account, type, amount_cents,
                decision, score, model_version, reasons, features, history_available, received_at, decided_at)
              values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?::jsonb, ?::jsonb, ?, ?, clock_timestamp())
              on conflict (payment_id) do nothing
              returning payment_id)
            insert into outbox (payment_id, payload) select payment_id, ?::jsonb from d
            """;

    private final JdbcTemplate jdbc;

    DecisionStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    Map<String, String> knownHashes(Collection<String> ids) {
        Map<String, String> out = new HashMap<>();
        if (ids.isEmpty()) return out;
        jdbc.query("select payment_id, request_hash from decisions where payment_id = any(?)",
                ps -> ps.setArray(1, ps.getConnection().createArrayOf("text", ids.toArray())),
                rs -> { out.put(rs.getString(1), rs.getString(2)); });
        return out;
    }

    /** Returns, for each row, whether it was new. */
    @Transactional
    public boolean[] save(List<Row> rows, List<Conflict> conflicts) {
        for (Conflict c : conflicts) {
            jdbc.update("insert into payment_conflicts (payment_id, request_hash, payload) values (?, ?, ?::jsonb) on conflict do nothing",
                    c.paymentId(), c.hash(), c.payload());
        }
        boolean[] fresh = new boolean[rows.size()];
        if (rows.isEmpty()) return fresh;
        int[] counts = jdbc.batchUpdate(INSERT, rows.stream().map(DecisionStore::args).toList());
        for (int i = 0; i < counts.length; i++) fresh[i] = counts[i] == 1;
        return fresh;
    }

    private static Object[] args(Row r) {
        Payment p = r.payment();
        return new Object[] {p.paymentId(), r.hash(), Timestamp.from(Instant.ofEpochMilli(p.eventTime())),
                p.origAccount(), p.destAccount(), p.type().name(), p.amountCents(), r.decision(), r.score(),
                r.modelVersion(), r.reasons(), r.features(), r.historyAvailable(), Timestamp.from(r.receivedAt()), r.event()};
    }
}
