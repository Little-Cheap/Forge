package com.forge.runtime.workflow;

import com.forge.common.error.ForgeException;
import com.forge.common.error.ErrorCodes;
import java.util.Map;
import java.util.Set;

/**
 * 工作流 Run 状态机：
 * queued -> running -> waiting_approval -> running -> succeeded/failed/canceled/expired；
 * 失败/取消/过期后可由人工从检查点续跑回到 queued。
 */
public final class WorkflowRunStateMachine {

    private static final Map<String, Set<String>> ALLOWED = Map.of(
            "queued", Set.of("running", "canceled", "expired", "failed"),
            "running", Set.of("waiting_approval", "succeeded", "failed", "canceled", "expired"),
            "waiting_approval", Set.of("running", "failed", "canceled", "expired"),
            "failed", Set.of("queued"),
            "canceled", Set.of("queued"),
            "expired", Set.of("queued"),
            "succeeded", Set.of());

    private WorkflowRunStateMachine() {
    }

    public static boolean canTransition(String from, String to) {
        return ALLOWED.getOrDefault(from, Set.of()).contains(to);
    }

    public static void requireTransition(String from, String to) {
        if (!canTransition(from, to)) {
            throw new ForgeException("WORKFLOW_STATE_CONFLICT", org.springframework.http.HttpStatus.CONFLICT,
                    "工作流运行状态不允许从 " + from + " 变更为 " + to);
        }
    }

    public static boolean isTerminal(String status) {
        return Set.of("succeeded", "failed", "canceled", "expired").contains(status);
    }

    public static boolean isActive(String status) {
        return Set.of("queued", "running", "waiting_approval").contains(status);
    }
}
