package com.example.domain.statemachine

import com.example.domain.models.ProjectStatus
import com.example.domain.models.TaskStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class StateMachineTest {

    @Test
    fun projectStateMachine_enforcesAllowedTransitions_andThrowsOnInvalid() {
        assertEquals(ProjectStatus.INTAKE, ProjectStateMachine.requireTransition(ProjectStatus.DRAFT, ProjectStatus.INTAKE))
        assertEquals(ProjectStatus.CLARIFYING, ProjectStateMachine.requireTransition(ProjectStatus.INTAKE, ProjectStatus.CLARIFYING))
        assertEquals(ProjectStatus.INTAKE, ProjectStateMachine.requireTransition(ProjectStatus.CLARIFYING, ProjectStatus.INTAKE))
        assertEquals(ProjectStatus.ROUTING, ProjectStateMachine.requireTransition(ProjectStatus.INTAKE, ProjectStatus.ROUTING))
        assertEquals(ProjectStatus.PLANNING, ProjectStateMachine.requireTransition(ProjectStatus.ROUTING, ProjectStatus.PLANNING))
        assertEquals(ProjectStatus.AWAITING_APPROVAL, ProjectStateMachine.requireTransition(ProjectStatus.PLANNING, ProjectStatus.AWAITING_APPROVAL))
        assertEquals(ProjectStatus.EXECUTING, ProjectStateMachine.requireTransition(ProjectStatus.AWAITING_APPROVAL, ProjectStatus.EXECUTING))
        assertEquals(ProjectStatus.PAUSED, ProjectStateMachine.requireTransition(ProjectStatus.EXECUTING, ProjectStatus.PAUSED))
        assertEquals(ProjectStatus.EXECUTING, ProjectStateMachine.requireTransition(ProjectStatus.PAUSED, ProjectStatus.EXECUTING))
        assertEquals(ProjectStatus.FINAL_REVIEW, ProjectStateMachine.requireTransition(ProjectStatus.EXECUTING, ProjectStatus.FINAL_REVIEW))
        assertEquals(ProjectStatus.EXECUTING, ProjectStateMachine.requireTransition(ProjectStatus.FINAL_REVIEW, ProjectStatus.EXECUTING))
        assertEquals(ProjectStatus.AWAITING_SIGNOFF, ProjectStateMachine.requireTransition(ProjectStatus.FINAL_REVIEW, ProjectStatus.AWAITING_SIGNOFF))
        assertEquals(ProjectStatus.DELIVERED, ProjectStateMachine.requireTransition(ProjectStatus.AWAITING_SIGNOFF, ProjectStatus.DELIVERED))
        assertEquals(ProjectStatus.ARCHIVED, ProjectStateMachine.requireTransition(ProjectStatus.DELIVERED, ProjectStatus.ARCHIVED))

        // Any non-terminal -> STOPPED or FAILED
        assertTrue(ProjectStateMachine.canTransition(ProjectStatus.EXECUTING, ProjectStatus.STOPPED))
        assertTrue(ProjectStateMachine.canTransition(ProjectStatus.PAUSED, ProjectStatus.FAILED))

        // Invalid jumps must throw
        assertThrows(InvalidStateTransitionException::class.java) {
            ProjectStateMachine.requireTransition(ProjectStatus.DRAFT, ProjectStatus.EXECUTING)
        }
        assertThrows(InvalidStateTransitionException::class.java) {
            ProjectStateMachine.requireTransition(ProjectStatus.AWAITING_APPROVAL, ProjectStatus.DELIVERED)
        }
        assertThrows(InvalidStateTransitionException::class.java) {
            ProjectStateMachine.requireTransition(ProjectStatus.ARCHIVED, ProjectStatus.EXECUTING)
        }
        assertThrows(InvalidStateTransitionException::class.java) {
            ProjectStateMachine.requireTransition(ProjectStatus.STOPPED, ProjectStatus.EXECUTING)
        }
        assertThrows(InvalidStateTransitionException::class.java) {
            ProjectStateMachine.requireTransition(ProjectStatus.FAILED, ProjectStatus.INTAKE)
        }
    }

    @Test
    fun taskStateMachine_enforcesAllowedTransitions_reworkLimit_andThrowsOnInvalid() {
        assertEquals(TaskStatus.InProgress, TaskStateMachine.requireTransition(TaskStatus.Backlog, TaskStatus.InProgress))
        assertEquals(TaskStatus.InReview, TaskStateMachine.requireTransition(TaskStatus.InProgress, TaskStatus.InReview))
        assertEquals(TaskStatus.Blocked, TaskStateMachine.requireTransition(TaskStatus.InProgress, TaskStatus.Blocked))
        assertEquals(TaskStatus.Done, TaskStateMachine.requireTransition(TaskStatus.InReview, TaskStatus.Done))
        assertEquals(TaskStatus.Rework, TaskStateMachine.requireTransition(TaskStatus.InReview, TaskStatus.Rework))
        assertEquals(TaskStatus.InProgress, TaskStateMachine.requireTransition(TaskStatus.Rework, TaskStatus.InProgress, reworkCount = 0))
        assertEquals(TaskStatus.InProgress, TaskStateMachine.requireTransition(TaskStatus.Rework, TaskStatus.InProgress, reworkCount = 1))
        assertEquals(TaskStatus.Blocked, TaskStateMachine.requireTransition(TaskStatus.Rework, TaskStatus.Blocked, reworkCount = 2))
        assertEquals(TaskStatus.InProgress, TaskStateMachine.requireTransition(TaskStatus.Blocked, TaskStatus.InProgress))

        // Max rework (reworkCount == 2) forbids Rework -> InProgress
        assertFalse(TaskStateMachine.canTransition(TaskStatus.Rework, TaskStatus.InProgress, reworkCount = 2))
        assertThrows(InvalidStateTransitionException::class.java) {
            TaskStateMachine.requireTransition(TaskStatus.Rework, TaskStatus.InProgress, reworkCount = 2)
        }

        // Disallowed shortcuts and terminal Done transitions
        assertThrows(InvalidStateTransitionException::class.java) {
            TaskStateMachine.requireTransition(TaskStatus.Backlog, TaskStatus.Done)
        }
        assertThrows(InvalidStateTransitionException::class.java) {
            TaskStateMachine.requireTransition(TaskStatus.Backlog, TaskStatus.InReview)
        }
        assertThrows(InvalidStateTransitionException::class.java) {
            TaskStateMachine.requireTransition(TaskStatus.Done, TaskStatus.InProgress)
        }
        assertThrows(InvalidStateTransitionException::class.java) {
            TaskStateMachine.requireTransition(TaskStatus.Done, TaskStatus.Blocked)
        }
    }
}
