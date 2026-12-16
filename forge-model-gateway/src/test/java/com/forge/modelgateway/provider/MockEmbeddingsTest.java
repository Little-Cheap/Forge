package com.forge.modelgateway.provider;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

class MockEmbeddingsTest {

    @Test
    void embeddingIsDeterministicAndNormalized() {
        float[] first = MockEmbeddings.embedOne("试用期年假怎么算", 1024);
        float[] second = MockEmbeddings.embedOne("试用期年假怎么算", 1024);
        assertThat(first).hasSize(1024).containsExactly(second);
        double norm = 0;
        for (float value : first) {
            norm += value * value;
        }
        assertThat(Math.sqrt(norm)).isCloseTo(1.0, org.assertj.core.data.Offset.offset(1e-5));
    }

    @Test
    void similarTextScoresHigherThanUnrelatedText() {
        float[] query = MockEmbeddings.embedOne("年假怎么算", 1024);
        float[] related = MockEmbeddings.embedOne("员工年假天数按工龄计算，入职满一年可享受年假", 1024);
        float[] unrelated = MockEmbeddings.embedOne("差旅报销需要提供发票与行程单", 1024);
        assertThat(cosine(query, related)).isGreaterThan(cosine(query, unrelated));
    }

    @Test
    void batchKeepsOrderAndDimension() {
        List<float[]> vectors = MockEmbeddings.embed(List.of("a", "b"), 256);
        assertThat(vectors).hasSize(2);
        assertThat(vectors.get(0)).hasSize(256);
        assertThat(vectors.get(1)).hasSize(256);
    }

    private double cosine(float[] left, float[] right) {
        double dot = 0;
        for (int i = 0; i < left.length; i++) {
            dot += left[i] * right[i];
        }
        return dot;
    }
}
