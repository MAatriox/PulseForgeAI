package com.pulseforge.agent;

import com.pulseforge.Fixtures;
import com.pulseforge.ScriptedLlm;
import com.pulseforge.domain.WorkoutPlan;
import com.pulseforge.domain.WorkoutRoutine;
import com.pulseforge.facade.PulseForgeFacade;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** F05 Strategy pattern ({@link HypertrophyStrategy}, {@link StrengthStrategy}, {@link DeloadStrategy}) and F08 deload. */
class WorkoutStrategyTest {

    static final String GREEDY_ROUTINE = "{\"title\":\"Leg day\",\"recoveryNotes\":\"go hard\",\"exercises\":["
            + "{\"name\":\"Back Squat\",\"muscleGroup\":\"Quads\",\"movementType\":\"COMPOUND\",\"sets\":8,\"reps\":10,\"targetRpe\":10,\"loadPercent\":95},"
            + "{\"name\":\"Leg Press\",\"muscleGroup\":\"Quads\",\"movementType\":\"COMPOUND\",\"sets\":8,\"reps\":\"8-12\",\"targetRpe\":10,\"loadPercent\":90},"
            + "{\"name\":\"Leg Curl\",\"muscleGroup\":\"Hams\",\"movementType\":\"ISOLATION\",\"sets\":8,\"reps\":15,\"targetRpe\":9.5,\"loadPercent\":0}]}";

    @Test
    void llmRoutineIsClampedToDeterministicLimitsOnLowReadiness() {
        ScriptedLlm llm = new ScriptedLlm(GREEDY_ROUTINE);
        PulseForgeFacade f = Fixtures.fatiguedFacade(llm);
        WorkoutPlan plan = f.generateAdaptedWorkout("legs", "hypertrophy").plan();
        assertTrue(plan.isFromLlm());
        WorkoutRoutine r = plan.first();
        assertTrue(r.totalSets() <= 12, "24 requested sets must be clamped, got " + r.totalSets());
        r.getExercises().forEach(e -> e.getSets().forEach(s -> {
            assertTrue(s.getTargetRpe() <= 7.5, "RPE clamped, got " + s.getTargetRpe());
            assertTrue(s.getLoadPercent() <= 75, "load clamped, got " + s.getLoadPercent());
        }));
        String prompt = llm.requests.get(0).messages().get(0).text();
        assertTrue(prompt.contains("HARD LIMITS") && prompt.contains("readiness"));
        assertSame(r, f.getSessionManager().getStaged());
    }

    @Test
    void invalidModelRoutineFallsBackToOfflineTemplate() {
        PulseForgeFacade f = Fixtures.facade(new ScriptedLlm("{\"title\":\"x\",\"exercises\":[]}"));
        WorkoutPlan plan = f.generateAdaptedWorkout("Push", "strength").plan();
        assertFalse(plan.isFromLlm());
        assertNotNull(plan.getFallbackReason());
        assertTrue(plan.first().totalSets() > 0);
        assertEquals("Offline fallback template", plan.first().getGeneratedBy());
    }

    @Test
    void invalidSplitOrStrategyIsRejected() {
        PulseForgeFacade f = Fixtures.facade(ScriptedLlm.failing());
        assertThrows(IllegalArgumentException.class, () -> f.generateAdaptedWorkout("arms-only", "strength"));
        assertThrows(IllegalArgumentException.class, () -> f.generateAdaptedWorkout("push", "cardio"));
        assertThrows(IllegalArgumentException.class, () -> f.generateAdaptedWorkout("push", "deload"));
    }

    @Test
    void strengthUsesFewerSetsAndLowerRepsThanHypertrophy() {
        PulseForgeFacade f = Fixtures.facade(ScriptedLlm.failing());
        WorkoutRoutine hyp = f.generateAdaptedWorkout("upper", "hypertrophy").plan().first();
        WorkoutRoutine str = f.generateAdaptedWorkout("upper", "strength").plan().first();
        assertTrue(str.totalSets() < hyp.totalSets());
        assertTrue(str.getExercises().get(0).getSets().get(0).getTargetReps() <= 5);
        assertTrue(hyp.getExercises().get(0).getSets().get(0).getTargetReps() >= 8);
    }

    @Test
    void deloadWeekRespectsLimitsAndRestoresPreviousStrategy() {
        PulseForgeFacade f = Fixtures.fatiguedFacade(ScriptedLlm.failing());
        f.generateAdaptedWorkout("push", "strength");
        WorkoutPlan week = f.planDeloadWeek();
        assertEquals(7, week.getRoutines().size());
        for (WorkoutRoutine r : week.getRoutines()) {
            assertTrue(r.totalSets() <= 9, r.getDayLabel() + " has " + r.totalSets() + " sets");
            r.getExercises().forEach(e -> e.getSets().forEach(s -> assertTrue(s.getTargetRpe() <= 7)));
        }
        assertEquals(7, f.getProfile().getDeloadCalendar().size());
        assertEquals("Strength", f.generateAdaptedWorkout("push", "strength").plan().first().getStrategyName());
    }

    @Test
    void decliningDeloadSuppressesWarningAndLowersRpeCap() {
        PulseForgeFacade f = Fixtures.fatiguedFacade(ScriptedLlm.failing());
        double before = f.generateAdaptedWorkout("push", "strength").plan().first()
                .getExercises().get(0).getSets().get(0).getTargetRpe();
        f.declineDeload();
        PulseForgeFacade.WorkoutResult after = f.generateAdaptedWorkout("push", "strength");
        assertNull(after.fatigue(), "warning suppressed for 72 h after declining");
        double capAfter = after.plan().first().getExercises().get(0).getSets().get(0).getTargetRpe();
        assertTrue(capAfter <= before - 0.99 || capAfter == 5, before + " -> " + capAfter);
    }

    @Test
    void cannotGenerateDuringActiveSession() {
        PulseForgeFacade f = Fixtures.facade(ScriptedLlm.failing());
        f.generateAdaptedWorkout("legs", "hypertrophy");
        f.startSession();
        assertThrows(IllegalStateException.class, () -> f.generateAdaptedWorkout("push", "strength"));
    }
}
