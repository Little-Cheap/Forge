package com.forge.modelgateway.provider;

import java.util.ArrayList;
import java.util.List;

/**
 * 本地 Mock 向量化：确定性字符 n-gram 哈希到固定维度并做 L2 归一化。
 *
 * <p>它不是语义模型，但能保证「问题与片段共享字词时相似度更高」，
 * 让未配置密钥的本地环境可以完整跑通上传→检索→引用链路；界面会明确标注 Mock。
 */
public final class MockEmbeddings {

    private MockEmbeddings() {
    }

    public static List<float[]> embed(List<String> texts, int dimension) {
        List<float[]> vectors = new ArrayList<>(texts.size());
        for (String text : texts) {
            vectors.add(embedOne(text, dimension));
        }
        return vectors;
    }

    public static float[] embedOne(String text, int dimension) {
        float[] vector = new float[dimension];
        if (text == null || text.isBlank()) {
            vector[0] = 1.0f;
            return vector;
        }
        String normalized = text.toLowerCase().replaceAll("\\s+", " ").trim();
        int[] codePoints = normalized.codePoints().toArray();
        for (int i = 0; i < codePoints.length; i++) {
            add(vector, hash("u:" + codePoints[i]), 0.5f);
            if (i + 1 < codePoints.length) {
                add(vector, hash("b:" + codePoints[i] + ":" + codePoints[i + 1]), 1.0f);
            }
        }
        for (String word : normalized.split("[^\\p{L}\\p{N}]+")) {
            if (word.length() > 1) {
                add(vector, hash("w:" + word), 1.4f);
            }
        }
        normalize(vector);
        return vector;
    }

    private static void add(float[] vector, long hash, float weight) {
        int index = (int) Math.floorMod(hash, vector.length);
        vector[index] += weight;
    }

    private static void normalize(float[] vector) {
        double sum = 0;
        for (float value : vector) {
            sum += value * value;
        }
        if (sum == 0) {
            vector[0] = 1.0f;
            return;
        }
        float norm = (float) Math.sqrt(sum);
        for (int i = 0; i < vector.length; i++) {
            vector[i] /= norm;
        }
    }

    /** FNV-1a 64 位，跨 JVM 稳定，避免使用不保证稳定的 String.hashCode 组合。 */
    private static long hash(String value) {
        long hash = 0xcbf29ce484222325L;
        for (int i = 0; i < value.length(); i++) {
            hash ^= value.charAt(i);
            hash *= 0x100000001b3L;
        }
        return hash;
    }
}
