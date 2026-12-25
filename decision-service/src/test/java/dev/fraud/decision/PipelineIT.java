package dev.fraud.decision;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.test.context.TestPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;

/** The whole service against real Kafka, Redis and PostgreSQL. */
@SpringBootTest(useMainMethod = SpringBootTest.UseMainMethod.ALWAYS)
@Testcontainers
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
@TestPropertySource(properties = "spring.data.redis.timeout=2s")
class PipelineIT {
    @Container @ServiceConnection
    static final KafkaContainer KAFKA = new KafkaContainer("apache/kafka:4.1.1");
    @Container @ServiceConnection
    static final PostgreSQLContainer DB = new PostgreSQLContainer("postgres:16");
    @Container @ServiceConnection(name = "redis")
    static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7.4-alpine").withExposedPorts(6379);

    @Autowired KafkaTemplate<String, byte[]> kafka;
    @Autowired JdbcTemplate jdbc;

    private static String id() {
        return "t-" + UUID.randomUUID();
    }

    private static String event(String id, String orig, long time, long cents, long balance) {
        return """
                {"paymentId":"%s","eventTime":%d,"type":"TRANSFER","amountCents":%d,"origAccount":"%s",\
                "destAccount":"C-dest","origBalanceCents":%d,"destBalanceCents":0}""".formatted(id, time, cents, orig, balance);
    }

    private void send(String key, String body) throws Exception {
        kafka.send("payments", key, body.getBytes(StandardCharsets.UTF_8)).get();
    }

    private int count(String sql, Object... args) {
        return jdbc.queryForObject(sql, Integer.class, args);
    }

    private void awaitDecided(String id) {
        await().atMost(Duration.ofSeconds(30)).until(() -> count("select count(*) from decisions where payment_id = ?", id) == 1);
    }

    @Test @Order(1)
    void retriesCountOnceAndChangedRetriesAreRecorded() throws Exception {
        String a = "C-" + id(), first = id(), last = id();
        long t = 1_767_300_000_000L;
        for (int i = 0; i < 6; i++) send(a, event(first, a, t, 5_00, 1000_00));
        awaitDecided(first);
        send(a, event(first, a, t, 5_00, 1000_00));
        send(a, event(first, a, t, 999_00, 1000_00));
        send(a, event(last, a, t + 1000, 5_00, 995_00));
        awaitDecided(last);

        assertThat(jdbc.queryForObject("select features->>'orig_count_1h' from decisions where payment_id = ?", String.class, last))
                .as("nine messages, but only one earlier payment").startsWith("1");
        assertThat(count("select amount_cents from decisions where payment_id = ?", first)).isEqualTo(5_00);
        assertThat(count("select count(*) from payment_conflicts where payment_id = ?", first)).isEqualTo(1);
        await().atMost(Duration.ofSeconds(10)).until(() -> count("select count(*) from outbox") == 0);
    }

    @Test @Order(2)
    void unreadableMessagesDoNotBlockTheQueue() throws Exception {
        String a = "C-" + id(), good = id();
        for (String bad : List.of("not json", "{}", "null", event(id(), a, 1L, -5, 10), event("x' or 1=1", a, 1L, 5, 10))) send(a, bad);
        send(a, event(good, a, 1_767_300_000_000L, 5_00, 1000_00));
        awaitDecided(good);
    }

    @Test @Order(3)
    void auditRecordsCannotBeChanged() throws Exception {
        String a = "C-" + id(), p = id();
        send(a, event(p, a, 1_767_300_000_000L, 1000_00, 1000_00));
        awaitDecided(p);
        assertThat(jdbc.queryForObject("select reasons::text from decisions where payment_id = ?", String.class, p)).contains("ACCOUNT_EMPTIED");
        assertThatThrownBy(() -> jdbc.update("update decisions set decision = 'APPROVE' where payment_id = ?", p)).hasMessageContaining("append-only");
        assertThatThrownBy(() -> jdbc.update("delete from decisions where payment_id = ?", p)).hasMessageContaining("append-only");
    }

    @Test @Order(9)
    void withoutRedisPaymentsGoToReview() throws Exception {
        REDIS.stop();
        String a = "C-" + id(), p = id();
        send(a, event(p, a, 1_767_300_000_000L, 1_00, 1000_00));
        awaitDecided(p);
        assertThat(jdbc.queryForObject("select decision from decisions where payment_id = ? and not history_available", String.class, p)).isIn("REVIEW", "BLOCK");
    }
}
