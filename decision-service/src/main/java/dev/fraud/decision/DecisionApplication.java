package dev.fraud.decision;

import java.util.TimeZone;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

@SpringBootApplication
@ConfigurationPropertiesScan
public class DecisionApplication {
    public static void main(String[] args) {
        // Some Windows machines report zone names PostgreSQL refuses, such as Asia/Calcutta.
        TimeZone.setDefault(TimeZone.getTimeZone("UTC"));
        SpringApplication.run(DecisionApplication.class, args);
    }
}
