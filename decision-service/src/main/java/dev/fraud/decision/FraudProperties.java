package dev.fraud.decision;

import java.nio.file.Path;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("fraud")
public record FraudProperties(Path modelDir, Topics topics) {
    public record Topics(String payments, String decisions, String deadLetter, int partitions) {}
}
