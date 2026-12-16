package com.forge.runtime.analytics;

import java.util.List;

/**
 * 质量看板聚合结果。所有数值来自 SQL 聚合，不含模型推算或前端补值；
 * 没有数据的比率返回 null（前端显示「—」），而不是 0，避免把「无样本」误读成 0%。
 */
public record QualityMetrics(
        Range range,
        Overview overview,
        List<Bucket> ticketByStatus,
        List<Bucket> ticketBySource,
        List<Bucket> ticketByPriority,
        List<ChannelBucket> channelDistribution,
        List<TrendPoint> trend,
        List<FallbackQuestion> fallbackQuestions,
        List<Bucket> negativeFeedbackReasons) {

    public record Range(String from, String to, String timezone) {
    }

    public record Overview(
            long sessionCount,
            long messageCount,
            long userMessageCount,
            long assistantMessageCount,
            long fallbackAnswers,
            Double fallbackRate,
            long positiveFeedback,
            long negativeFeedback,
            Double positiveRate,
            long transferredSessions,
            Double transferRate,
            long ticketCount,
            long resolvedTickets,
            long firstResolvedTickets,
            Double firstResolveRate,
            Long firstResponseP50Seconds,
            Long resolutionP50Seconds,
            long firstResponseSlaMet,
            long firstResponseSlaEligible,
            Double firstResponseSlaRate,
            long resolveSlaMet,
            long resolveSlaEligible,
            Double resolveSlaRate,
            Long p50LatencyMs) {
    }

    public record Bucket(String key, long count) {
    }

    public record ChannelBucket(String channel, long sessions, long messages, long fallbackAnswers,
                                Double fallbackRate, long positive, long negative,
                                Double positiveRate, long tickets) {
    }

    public record TrendPoint(String date, long sessions, long messages, long fallbackAnswers,
                             long tickets, long resolvedTickets) {
    }

    public record FallbackQuestion(String question, long count) {
    }
}
