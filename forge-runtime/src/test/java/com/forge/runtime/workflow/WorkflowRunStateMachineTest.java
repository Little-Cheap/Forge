package com.forge.runtime.workflow;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.forge.common.error.ForgeException;
import org.junit.jupiter.api.Test;

class WorkflowRunStateMachineTest {

    @Test
    void allowsExpectedTransitions() {
        assertTrue(WorkflowRunStateMachine.canTransition("queued", "running"));
        assertTrue(WorkflowRunStateMachine.canTransition("running", "waiting_approval"));
        assertTrue(WorkflowRunStateMachine.canTransition("waiting_approval", "running"));
        assertTrue(WorkflowRunStateMachine.canTransition("running", "succeeded"));
        assertTrue(WorkflowRunStateMachine.canTransition("running", "failed"));
        assertTrue(WorkflowRunStateMachine.canTransition("waiting_approval", "canceled"));
        assertTrue(WorkflowRunStateMachine.canTransition("failed", "queued"));
        assertTrue(WorkflowRunStateMachine.canTransition("canceled", "queued"));
    }

    @Test
    void rejectsInvalidTransitions() {
        assertFalse(WorkflowRunStateMachine.canTransition("succeeded", "running"));
        assertFalse(WorkflowRunStateMachine.canTransition("queued", "succeeded"));
        assertFalse(WorkflowRunStateMachine.canTransition("failed", "succeeded"));
        assertThrows(ForgeException.class,
                () -> WorkflowRunStateMachine.requireTransition("succeeded", "queued"));
    }

    @Test
    void classifiesTerminalAndActiveStates() {
        assertTrue(WorkflowRunStateMachine.isTerminal("succeeded"));
        assertTrue(WorkflowRunStateMachine.isTerminal("failed"));
        assertFalse(WorkflowRunStateMachine.isTerminal("waiting_approval"));
        assertTrue(WorkflowRunStateMachine.isActive("waiting_approval"));
        assertFalse(WorkflowRunStateMachine.isActive("canceled"));
    }
}
