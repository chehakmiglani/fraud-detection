package dev.fraud.decision;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

/**
 * Order of work: skip known payments, read history, decide, commit to PostgreSQL, and only
 * then let Kafka move on. A crash at any point means the batch is read again, and the
 * primary key turns the second attempt into a no-op.
 */
@Component
class PaymentListener {
    private static final Logger log = LoggerFactory.getLogger(PaymentListener.class);

    private record Incoming(Payment payment, String hash, Instant receivedAt, String raw) {}

    private final JsonMapper json;
    private final DecisionStore store;
    private final HistoryStore history;
    private final Scorer scorer;
    private final OutboxRelay relay;
    private final KafkaTemplate<String, byte[]> kafka;
    private final FraudProperties props;
    private final MeterRegistry meters;
    private final Counter duplicates, conflicting, rejected;
    private final Timer latency;

    PaymentListener(JsonMapper json, DecisionStore store, HistoryStore history, Scorer scorer, OutboxRelay relay,
                    KafkaTemplate<String, byte[]> kafka, FraudProperties props, MeterRegistry meters) {
        this.json = json;
        this.store = store;
        this.history = history;
        this.scorer = scorer;
        this.relay = relay;
        this.kafka = kafka;
        this.props = props;
        this.meters = meters;
        duplicates = meters.counter("fraud.payments.duplicate");
        conflicting = meters.counter("fraud.payments.conflict");
        rejected = meters.counter("fraud.payments.rejected");
        latency = Timer.builder("fraud.decision.latency").description("Payment sent to decision committed")
                .publishPercentileHistogram().minimumExpectedValue(Duration.ofMillis(1))
                .maximumExpectedValue(Duration.ofSeconds(30)).register(meters);
    }

    @KafkaListener(topics = "${fraud.topics.payments}")
    void onBatch(List<ConsumerRecord<String, byte[]>> records) throws Exception {
        Map<String, Incoming> batch = new LinkedHashMap<>();
        List<Incoming> repeats = new ArrayList<>();
        for (var r : records) {
            Incoming in = parse(r);
            if (in != null && batch.putIfAbsent(in.payment().paymentId(), in) != null) repeats.add(in);
        }

        // Known payments are dropped before Redis, so a changed retry cannot distort the history.
        long t0 = System.nanoTime();
        Map<String, String> known = store.knownHashes(batch.keySet());
        long t1 = System.nanoTime();
        List<Incoming> todo = new ArrayList<>();
        for (Incoming in : batch.values()) {
            if (known.containsKey(in.payment().paymentId())) repeats.add(in);
            else {
                todo.add(in);
                known.put(in.payment().paymentId(), in.hash());
            }
        }

        long t2 = System.nanoTime();
        List<History> histories = history.recordAndRead(todo.stream().map(Incoming::payment).toList());
        long t3 = System.nanoTime();
        List<DecisionStore.Row> rows = new ArrayList<>(todo.size());
        for (int i = 0; i < todo.size(); i++) rows.add(decide(todo.get(i), histories.get(i)));

        List<DecisionStore.Conflict> conflicts = repeats.stream()
                .filter(in -> !in.hash().equals(known.get(in.payment().paymentId())))
                .map(in -> new DecisionStore.Conflict(in.payment().paymentId(), in.hash(), in.raw())).toList();
        long t4 = System.nanoTime();
        boolean[] fresh = store.save(rows, conflicts);
        stage("lookup", t1 - t0);
        stage("history", t3 - t2);
        stage("score", t4 - t3);
        stage("save", System.nanoTime() - t4);
        relay.wake();
        recordLostRaces(todo, fresh);

        Instant now = Instant.now();
        for (int i = 0; i < fresh.length; i++) {
            if (!fresh[i]) {
                duplicates.increment();
                continue;
            }
            meters.counter("fraud.decisions", "outcome", rows.get(i).decision()).increment();
            latency.record(Duration.between(rows.get(i).receivedAt(), now));
        }
        duplicates.increment(repeats.size() - conflicts.size());
        conflicting.increment(conflicts.size());
        if (!conflicts.isEmpty()) log.warn("{} payments reused an ID with different contents", conflicts.size());
    }

    private void stage(String name, long nanos) {
        meters.timer("fraud.batch.stage", "stage", name).record(nanos, TimeUnit.NANOSECONDS);
    }

    /** Another instance decided the same ID between our check and our insert. Its answer stands. */
    private void recordLostRaces(List<Incoming> todo, boolean[] fresh) {
        List<Incoming> lost = new ArrayList<>();
        for (int i = 0; i < fresh.length; i++) if (!fresh[i]) lost.add(todo.get(i));
        if (lost.isEmpty()) return;
        Map<String, String> winners = store.knownHashes(lost.stream().map(in -> in.payment().paymentId()).toList());
        store.save(List.of(), lost.stream()
                .filter(in -> !in.hash().equals(winners.get(in.payment().paymentId())))
                .map(in -> new DecisionStore.Conflict(in.payment().paymentId(), in.hash(), in.raw())).toList());
    }

    private DecisionStore.Row decide(Incoming in, History h) {
        Payment p = in.payment();
        float[] x = FeatureBuilder.build(p, h);
        float score = scorer.model.score(x);
        var result = scorer.policy.decide(p, h, score);
        String outcome = result.outcome().name();

        List<Object> reasons = new ArrayList<>(result.reasons());
        if (result.outcome() != DecisionPolicy.Outcome.APPROVE) {
            for (var c : scorer.model.topReasons(x, 3)) reasons.add(Map.of("code", "MODEL_FACTOR", "detail", c));
        }
        Map<String, Object> features = new LinkedHashMap<>();
        for (int i = 0; i < x.length; i++) features.put(FeatureBuilder.NAMES.get(i), x[i]);
        Map<String, Object> event = new LinkedHashMap<>();
        event.put("paymentId", p.paymentId());
        event.put("decision", outcome);
        event.put("score", score);
        event.put("reasons", result.reasons());
        event.put("modelVersion", scorer.version);
        event.put("receivedAt", in.receivedAt().toEpochMilli());
        return new DecisionStore.Row(p, in.hash(), outcome, score, scorer.version, json.writeValueAsString(reasons),
                json.writeValueAsString(features), h.available(), in.receivedAt(), json.writeValueAsString(event));
    }

    /** A message that can never be read goes to its own topic. Retrying it would block every payment behind it. */
    private Incoming parse(ConsumerRecord<String, byte[]> r) throws Exception {
        try {
            if (r.value() == null) throw new IllegalArgumentException("empty message");
            Payment p = json.readValue(r.value(), Payment.class);
            if (p == null) throw new IllegalArgumentException("empty message");
            p.validated();
            return new Incoming(p, p.hash(), Instant.ofEpochMilli(r.timestamp()), json.writeValueAsString(p));
        } catch (JacksonException | IllegalArgumentException e) {
            var out = new ProducerRecord<>(props.topics().deadLetter(), r.key(), r.value());
            String why = e instanceof JacksonException ? "not a valid payment message" : e.getMessage();
            out.headers().add("reason", why.getBytes(StandardCharsets.UTF_8));
            out.headers().add("source", (r.topic() + "-" + r.partition() + "@" + r.offset()).getBytes(StandardCharsets.UTF_8));
            kafka.send(out).get(20, TimeUnit.SECONDS);
            rejected.increment();
            return null;
        }
    }
}
