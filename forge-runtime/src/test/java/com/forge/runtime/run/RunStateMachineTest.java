package com.forge.runtime.run;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.forge.common.error.ForgeException;
import org.junit.jupiter.api.Test;

class RunStateMachineTest {

    @Test
    void allows_only_whitelisted_transitions() {
        RunStateMachine.requireTransition("queued", "running");
        RunStateMachine.requireTransition("running", "succeeded");
        RunStateMachine.requireTransition("running", "failed");
        RunStateMachine.requireTransition("failed", "queued");

        assertThatThrownBy(() -> RunStateMachine.requireTransition("succeeded", "running"))
                .isInstanceOf(ForgeException.class)
                .hasFieldOrPropertyWithValue("code", "RUN_STATE_INVALID");
        assertThatThrownBy(() -> RunStateMachine.requireTransition("queued", "succeeded"))
                .isInstanceOf(ForgeException.class);
    }

    @Test
    void identifies_terminal_states() {
        assertThat(RunStateMachine.isTerminal("succeeded")).isTrue();
        assertThat(RunStateMachine.isTerminal("failed")).isTrue();
        assertThat(RunStateMachine.isTerminal("running")).isFalse();
        assertThat(RunStateMachine.isTerminal("queued")).isFalse();
    }
}
