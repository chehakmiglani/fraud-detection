package dev.fraud.decision;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Runs an XGBoost binary classifier from its own JSON file, inside this process.
 * That saves a network call per payment and avoids native libraries.
 */
final class TreeModel {
    record Contribution(String feature, float value, double effect) {}

    private record Tree(int[] left, int[] right, int[] feature, float[] threshold, boolean[] defaultLeft, double[] mean) {}

    private final List<Tree> trees = new ArrayList<>();
    private final double baseMargin;

    TreeModel(Path file, List<String> expectedFeatures) {
        JsonNode learner = new JsonMapper().readTree(file.toFile()).get("learner");
        String objective = learner.at("/objective/name").asString();
        if (!objective.equals("binary:logistic")) throw new IllegalStateException("Unsupported objective " + objective);
        List<String> names = new ArrayList<>();
        learner.get("feature_names").forEach(n -> names.add(n.asString()));
        if (!names.equals(expectedFeatures)) throw new IllegalStateException("Model features do not match this service: " + names);
        // Newer versions write the value as "[1.3E-3]".
        double base = Double.parseDouble(learner.at("/learner_model_param/base_score").asString().replaceAll("[\\[\\]]", ""));
        baseMargin = Math.log(base / (1 - base));
        for (JsonNode t : learner.at("/gradient_booster/model/trees")) {
            if (!t.get("categories").isEmpty()) throw new IllegalStateException("Categorical splits are not supported");
            trees.add(read(t));
        }
        if (trees.isEmpty()) throw new IllegalStateException("Model has no trees");
    }

    private static Tree read(JsonNode t) {
        int n = t.get("left_children").size();
        var tree = new Tree(new int[n], new int[n], new int[n], new float[n], new boolean[n], new double[n]);
        for (int i = 0; i < n; i++) {
            tree.left[i] = t.get("left_children").get(i).asInt();
            tree.right[i] = t.get("right_children").get(i).asInt();
            tree.feature[i] = t.get("split_indices").get(i).asInt();
            tree.threshold[i] = (float) t.get("split_conditions").get(i).asDouble();
            JsonNode d = t.get("default_left").get(i);
            tree.defaultLeft[i] = d.isBoolean() ? d.asBoolean() : d.asInt() != 0;
        }
        fillMean(tree, t.get("sum_hessian"), 0);
        return tree;
    }

    /** Average leaf value below each node, weighted by how much training data reached it. */
    private static double fillMean(Tree t, JsonNode weight, int i) {
        if (t.left[i] < 0) return t.mean[i] = t.threshold[i];
        double l = fillMean(t, weight, t.left[i]), r = fillMean(t, weight, t.right[i]);
        double wl = weight.get(t.left[i]).asDouble(), wr = weight.get(t.right[i]).asDouble();
        return t.mean[i] = wl + wr > 0 ? (l * wl + r * wr) / (wl + wr) : (l + r) / 2;
    }

    float score(float[] x) {
        double margin = baseMargin;
        for (Tree t : trees) {
            int i = 0;
            while (t.left[i] >= 0) i = next(t, i, x);
            margin += t.threshold[i];
        }
        return (float) (1 / (1 + Math.exp(-margin)));
    }

    /** The features that pushed this score up the most, for the audit record. */
    List<Contribution> topReasons(float[] x, int limit) {
        double[] effect = new double[x.length];
        for (Tree t : trees) {
            int i = 0;
            while (t.left[i] >= 0) {
                int j = next(t, i, x);
                effect[t.feature[i]] += t.mean[j] - t.mean[i];
                i = j;
            }
        }
        List<Contribution> all = new ArrayList<>();
        for (int f = 0; f < x.length; f++) {
            if (effect[f] > 0) all.add(new Contribution(FeatureBuilder.NAMES.get(f), x[f], Math.round(effect[f] * 1000) / 1000.0));
        }
        all.sort(Comparator.comparingDouble(Contribution::effect).reversed());
        return List.copyOf(all.subList(0, Math.min(limit, all.size())));
    }

    private static int next(Tree t, int i, float[] x) {
        float v = x[t.feature[i]];
        if (Float.isNaN(v)) return t.defaultLeft[i] ? t.left[i] : t.right[i];
        return v < t.threshold[i] ? t.left[i] : t.right[i];
    }
}
