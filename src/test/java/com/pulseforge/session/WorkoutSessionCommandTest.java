package com.pulseforge.session;

import com.pulseforge.Fixtures;
import com.pulseforge.ScriptedLlm;
import com.pulseforge.domain.WorkoutSession;
import com.pulseforge.facade.PulseForgeFacade;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** F06 Command pattern: {@link LogSetCommand}, {@link DeleteExerciseCommand}, {@link CommandInvoker}, {@link WorkoutSessionManager}. */
class WorkoutSessionCommandTest {

    private PulseForgeFacade f;

    @BeforeEach
    void startSession() {
        f = Fixtures.facade(ScriptedLlm.failing());
        f.generateAdaptedWorkout("legs", "hypertrophy");
        f.startSession();
    }

    private double tonnage() {
        return f.getSessionManager().tonnage();
    }

    @Test
    void logUndoRedo() {
        assertFalse(f.canUndo());
        assertTrue(f.undoLastAction().isEmpty(), "empty undo returns empty");
        assertTrue(f.redoLastAction().isEmpty(), "empty redo returns empty");
        f.logSet(0, 100, 8, 8);
        f.logSet(0, 100, 7, 9);
        assertEquals(1500, tonnage(), 0.01);
        assertTrue(f.getSessionManager().getTimer().isRunning(), "rest timer auto-started");
        f.undoLastAction();
        assertEquals(800, tonnage(), 0.01);
        assertTrue(f.canRedo());
        f.redoLastAction();
        assertEquals(1500, tonnage(), 0.01);
    }

    @Test
    void newCommandClearsRedoStack() {
        f.logSet(0, 100, 8, 8);
        f.undoLastAction();
        f.logSet(1, 60, 10, 7);
        assertFalse(f.canRedo());
    }

    @Test
    void deleteExerciseIsUndoableAndRestoresItsSets() {
        f.logSet(0, 100, 8, 8);
        f.logSet(1, 60, 10, 7);
        int before = f.getSessionManager().currentRoutine().getExercises().size();
        String name = f.getSessionManager().exerciseAt(1).getName();
        f.deleteExercise(1);
        assertEquals(before - 1, f.getSessionManager().currentRoutine().getExercises().size());
        assertEquals(800, tonnage(), 0.01);
        f.undoLastAction();
        assertEquals(name, f.getSessionManager().exerciseAt(1).getName());
        assertEquals(1400, tonnage(), 0.01);
    }

    @Test
    void extraSetBeyondPrescriptionIsAppendedAndUndoable() {
        int prescribed = f.getSessionManager().exerciseAt(2).getSets().size();
        for (int i = 0; i <= prescribed; i++) {
            f.logSet(2, 50, 10, 7);
        }
        assertEquals(prescribed + 1, f.getSessionManager().exerciseAt(2).getSets().size());
        f.undoLastAction();
        assertEquals(prescribed, f.getSessionManager().exerciseAt(2).getSets().size());
    }

    @ParameterizedTest(name = "index={0} weight={1} reps={2} rpe={3}")
    @CsvSource({"0, -10, 8, 8", "0, 100, 0, 8", "0, 100, 8, 11", "99, 100, 8, 8", "-1, 100, 8, 8"})
    void invalidSetsNeverMutateTheSession(int index, double weight, int reps, double rpe) {
        assertThrows(IllegalArgumentException.class, () -> f.logSet(index, weight, reps, rpe));
        assertEquals(0, tonnage(), 0.0);
        assertFalse(f.canUndo(), "failed commands are not pushed on the undo stack");
    }

    @Test
    void boundaryValuesAreAccepted() {
        f.logSet(0, 0, 1, 10);   // bodyweight set, single rep, RPE 10
        assertTrue(f.canUndo());
    }

    @Test
    void deleteWithBadIndexIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> f.deleteExercise(42));
        assertFalse(f.canUndo());
    }

    @Test
    void finishingStoresTheSessionOnTheProfile() {
        f.logSet(0, 100, 8, 8);
        WorkoutSession done = f.finishSession();
        assertEquals(1, f.getProfile().getSessions().size());
        assertNotNull(done.getEndedAt());
        assertFalse(f.getSessionManager().isActive());
    }

    @Test
    void loggingWithoutAnActiveSessionIsRejected() {
        PulseForgeFacade idle = Fixtures.facade(ScriptedLlm.failing());
        assertThrows(IllegalStateException.class, () -> idle.logSet(0, 100, 8, 8));
        assertThrows(IllegalStateException.class, idle::startSession, "nothing staged");
    }
}
