package dev.fraud.decision;

import java.nio.file.Path;
import java.util.List;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

@Component
class Scorer {
    record Metadata(String version, List<String> features, float reviewThreshold, float blockThreshold) {}

    final TreeModel model;
    final DecisionPolicy policy;
    final String version;

    Scorer(FraudProperties props) {
        Path dir = props.modelDir();
        Metadata meta = JsonMapper.builder().build().readValue(dir.resolve("metadata.json").toFile(), Metadata.class);
        model = new TreeModel(dir.resolve("model.json"), FeatureBuilder.NAMES);
        policy = new DecisionPolicy(meta.reviewThreshold(), meta.blockThreshold());
        version = meta.version();
    }
}
