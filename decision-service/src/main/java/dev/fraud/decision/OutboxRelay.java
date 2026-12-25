package dev.fraud.decision;

import jakarta.annotation.PreDestroy;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Future;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Publishes committed decisions. A crash between sending and deleting sends an event twice,
 * so consumers must ignore a paymentId they have already seen. No event is ever skipped.
 */
@Component
class OutboxRelay {
    private static final Logger log = LoggerFactory.getLogger(OutboxRelay.class);
    private static final int BATCH = 500;

    private record Item(long id, String paymentId, String payload) {}

    private final JdbcTemplate jdbc;
    private final TransactionTemplate tx;
    private final KafkaTemplate<String, byte[]> kafka;
    private final String topic;
    private final Semaphore signal = new Semaphore(0);
    private volatile boolean running = true;
    private Thread thread;

    OutboxRelay(JdbcTemplate jdbc, TransactionTemplate tx, KafkaTemplate<String, byte[]> kafka, FraudProperties props) {
        this.jdbc = jdbc;
        this.tx = tx;
        this.kafka = kafka;
        this.topic = props.topics().decisions();
    }

    void wake() {
        signal.release();
    }

    @EventListener(ApplicationReadyEvent.class)
    void start() {
        thread = new Thread(this::loop, "outbox-relay");
        thread.start();
    }

    @PreDestroy
    void stop() throws InterruptedException {
        running = false;
        wake();
        if (thread != null) thread.join(10_000);
    }

    private void loop() {
        while (running) {
            try {
                // The timeout picks up rows left behind by an instance that crashed.
                signal.tryAcquire(500, TimeUnit.MILLISECONDS);
                signal.drainPermits();
                Integer sent;
                do sent = tx.execute(s -> publish()); while (running && sent != null && sent == BATCH);
            } catch (InterruptedException e) {
                return;
            } catch (Exception e) {
                log.warn("Publishing decisions failed, will retry: {}", e.toString());
                try { Thread.sleep(500); } catch (InterruptedException x) { return; }
            }
        }
    }

    private int publish() {
        // SKIP LOCKED lets several instances share the work without sending the same row.
        List<Item> items = jdbc.query("select id, payment_id, payload from outbox order by id limit " + BATCH + " for update skip locked",
                (rs, n) -> new Item(rs.getLong(1), rs.getString(2), rs.getString(3)));
        if (items.isEmpty()) return 0;
        List<Future<?>> sends = new ArrayList<>(items.size());
        for (Item i : items) sends.add(kafka.send(topic, i.paymentId(), i.payload().getBytes(StandardCharsets.UTF_8)));
        try {
            for (Future<?> f : sends) f.get(20, TimeUnit.SECONDS);
        } catch (Exception e) {
            throw new IllegalStateException("Kafka did not confirm", e);
        }
        jdbc.update("delete from outbox where id = any(?)",
                ps -> ps.setArray(1, ps.getConnection().createArrayOf("bigint", items.stream().map(Item::id).toArray())));
        return items.size();
    }
}
