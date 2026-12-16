package com.forge.contracts.run;

import java.util.List;

/** 运行追踪详情：Turn / Step / 事件 / 检查点。 */
public record RunDetailView(
        RunView run,
        List<RunTurnView> turns,
        List<RunStepView> steps,
        List<RunEventView> events,
        List<RunCheckpointView> checkpoints) {
}
