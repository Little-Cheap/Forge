package com.forge.runtime.run;

import com.forge.common.error.ForgeException;
import java.util.Map;
import java.util.Set;

/** Run 状态机：只允许白名单迁移，迁移由 RunRepository 在事务内 CAS 完成。 */
public final class RunStateMachine {

    public static final Set<String> TERMINAL = Set.of("succeeded", "failed", "canceled", "expired");

    private static final Map<String, Set<String>> ALLOWED = Map.of(
            "queued", Set.of("running", "canceled", "expired"),
            "running", Set.of("succeeded", "failed", "canceled", "waiting_approval", "waiting_input"),
            "waiting_approval", Set.of("running", "canceled", "failed"),
            "waiting_input", Set.of("running", "canceled", "failed"),
            "canceled", Set.of("queued"),
            "failed", Set.of("queued"),
            "expired", Set.of("queued"),
            "succeeded", Set.of());

    private RunStateMachine() {
    }

    public static boolean isTerminal(String status) {
        return TERMINAL.contains(status);
    }

    public static void requireTransition(String from, String to) {
        Set<String> targets = ALLOWED.get(from);
        if (targets == null || !targets.contains(to)) {
            throw ForgeException.badRequest("RUN_STATE_INVALID",
                    "不允许的 Run 状态迁移：" + from + " -> " + to);
        }
    }
}
