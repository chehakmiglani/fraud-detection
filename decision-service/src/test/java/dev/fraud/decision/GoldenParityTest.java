package dev.fraud.decision;

import static org.assertj.core.api.Assertions.assertThat;

import dev.fraud.decision.History.Window;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Replays payments scored in Python and expects the same features and scores from Java. */
class GoldenParityTest {
    record Seen(long time, long cents) {}

    @Test
    void javaMatchesPython() throws Exception {
        var json = new JsonMapper();
        var model = new TreeModel(Path.of("../model/model.json"), FeatureBuilder.NAMES);
        Map<String, List<Seen>> seen = new HashMap<>();
        int n = 0, high = 0;
        for (String line : Files.readAllLines(Path.of("../model/golden.jsonl"))) {
            JsonNode row = json.readTree(line);
            Payment p = json.treeToValue(row.get("event"), Payment.class).validated();
            History h = new History(window(seen, "o" + p.origAccount(), p), window(seen, "d" + p.destAccount(), p), true);
            float[] x = FeatureBuilder.build(p, h);
            for (int i = 0; i < x.length; i++) {
                assertThat(x[i]).as(p.paymentId() + " " + FeatureBuilder.NAMES.get(i)).isEqualTo((float) row.get("features").get(i).asDouble());
            }
            float want = (float) row.get("score").asDouble();
            assertThat(model.score(x)).as(p.paymentId()).isCloseTo(want, org.assertj.core.data.Offset.offset(1e-5f));
            n++;
            if (want > 0.5) high++;
        }
        assertThat(n).isGreaterThan(500);
        assertThat(high).as("sample must include payments the model dislikes").isGreaterThan(20);
    }

    private static Window window(Map<String, List<Seen>> all, String key, Payment p) {
        var list = all.computeIfAbsent(key, k -> new ArrayList<>());
        long c1 = 0, s1 = 0, c24 = 0, s24 = 0, t = p.eventTime();
        for (Seen s : list) {
            if (s.time >= t || s.time < t - 24 * 3_600_000L) continue;
            c24++;
            s24 += s.cents;
            if (s.time >= t - 3_600_000L) {
                c1++;
                s1 += s.cents;
            }
        }
        list.add(new Seen(t, p.amountCents()));
        return new Window(c1, s1, c24, s24);
    }
}
