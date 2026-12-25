package dev.fraud.decision;

import io.lettuce.core.ClientOptions;
import org.apache.kafka.clients.admin.NewTopic;
import org.springframework.boot.data.redis.autoconfigure.LettuceClientOptionsBuilderCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.KafkaAdmin;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.util.backoff.FixedBackOff;

@Configuration
class KafkaConfig {
    @Bean
    KafkaAdmin.NewTopics topics(FraudProperties p) {
        var t = p.topics();
        return new KafkaAdmin.NewTopics(topic(t.payments(), t.partitions()), topic(t.decisions(), t.partitions()), topic(t.deadLetter(), 1));
    }

    /** The broker stamps every message, so latency is measured on one clock. */
    private static NewTopic topic(String name, int partitions) {
        return TopicBuilder.name(name).partitions(partitions).replicas(1)
                .config("message.timestamp.type", "LogAppendTime").build();
    }

    /** Never give up. The default handler skips a batch after ten tries, which would lose payments in an outage. */
    @Bean
    DefaultErrorHandler errorHandler() {
        var handler = new DefaultErrorHandler(new FixedBackOff(1000, FixedBackOff.UNLIMITED_ATTEMPTS));
        // Some exceptions skip retries by default. With no recoverer that also means a lost payment.
        handler.setClassifications(java.util.Map.of(), true);
        return handler;
    }

    /** While Redis is down, fail at once instead of queueing commands until they time out. */
    @Bean
    LettuceClientOptionsBuilderCustomizer rejectWhenDisconnected() {
        return b -> b.disconnectedBehavior(ClientOptions.DisconnectedBehavior.REJECT_COMMANDS);
    }
}
