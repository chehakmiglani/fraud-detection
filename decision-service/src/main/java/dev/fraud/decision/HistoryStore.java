package dev.fraud.decision;

import dev.fraud.decision.History.Window;
import jakarta.annotation.PostConstruct;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

@Component
public class HistoryStore {
    private static final Logger log = LoggerFactory.getLogger(HistoryStore.class);
    private static final long HOUR = 3_600_000L;

    private final StringRedisTemplate redis;
    @SuppressWarnings("rawtypes")
    private final DefaultRedisScript<List> script = new DefaultRedisScript<>();

    HistoryStore(StringRedisTemplate redis) {
        this.redis = redis;
        script.setLocation(new ClassPathResource("history.lua"));
        script.setResultType(List.class);
    }

    /** Connects before the first payment arrives, so that payment does not pay for it. */
    @PostConstruct
    void connect() {
        for (int i = 0; i < 10; i++) {
            try {
                redis.hasKey("warm-up");
                return;
            } catch (DataAccessException e) {
                log.info("Redis is not ready yet: {}", e.getMessage());
            }
        }
    }

    /**
     * One script call for the whole batch, on the shared connection. Spring's executePipelined
     * opens a new connection each time and flushes after every command, which was far slower.
     */
    List<History> recordAndRead(List<Payment> payments) {
        if (payments.isEmpty()) return List.of();
        List<String> keys = new ArrayList<>(payments.size() * 2);
        List<String> args = new ArrayList<>(List.of("" + HOUR, "" + 24 * HOUR, "" + 48 * HOUR));
        for (Payment p : payments) {
            keys.add("h:o:" + p.origAccount());
            keys.add("h:d:" + p.destAccount());
            Collections.addAll(args, p.paymentId(), p.eventTime().toString(), p.amountCents().toString());
        }
        try {
            List<?> reply = redis.execute(script, keys, args.toArray());
            List<History> out = new ArrayList<>(payments.size());
            for (int i = 0; i < reply.size(); i += 2) {
                out.add(new History(window(reply.get(i)), window(reply.get(i + 1)), true));
            }
            return out;
        } catch (DataAccessException e) {
            log.warn("History unavailable for {} payments: {}", payments.size(), e.getMessage());
            return Collections.nCopies(payments.size(), History.UNAVAILABLE);
        }
    }

    private static Window window(Object reply) {
        String[] v = reply.toString().split(" ");
        return new Window(Long.parseLong(v[0]), Long.parseLong(v[1]), Long.parseLong(v[2]), Long.parseLong(v[3]));
    }
}
