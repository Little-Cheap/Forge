package com.forge.runtime.knowledge;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

class TextChunkerTest {

    @Test
    void blankInputReturnsEmpty() {
        assertThat(TextChunker.chunk("   \n\n ", 200, 20)).isEmpty();
        assertThat(TextChunker.chunk(null, 200, 20)).isEmpty();
    }

    @Test
    void chunksRespectSizeLimit() {
        String text = "第一段内容。".repeat(120);
        List<String> chunks = TextChunker.chunk(text, 200, 20);
        assertThat(chunks).isNotEmpty();
        assertThat(chunks).allSatisfy(chunk -> assertThat(chunk.length()).isLessThanOrEqualTo(220));
    }

    @Test
    void markdownHeadingsPreferNewChunk() {
        String text = """
                # 年假制度
                员工入职满一年后享有年假，具体天数按工龄计算。年假需提前申请，部门负责人审批后生效。
                未休完的年假可以顺延至次年第一季度，逾期作废，特殊岗位需报备人力资源部。

                # 报销制度
                报销需提交发票原件、审批单与费用明细，差旅报销还需提供行程单与住宿发票。
                单笔超过五千元需财务负责人复核，提交后五个工作日内完成打款。
                """;
        List<String> chunks = TextChunker.chunk(text, 120, 20);
        assertThat(chunks.size()).isGreaterThanOrEqualTo(2);
        assertThat(chunks).anySatisfy(chunk -> assertThat(chunk).contains("报销制度"));
    }

    @Test
    void longParagraphSplitsOnSentenceBoundary() {
        String text = "制度说明。".repeat(200);
        List<String> chunks = TextChunker.chunk(text, 150, 30);
        assertThat(chunks.size()).isGreaterThan(1);
        assertThat(chunks).allSatisfy(chunk -> assertThat(chunk).endsWith("。"));
    }
}
