package com.pulseforge.readiness;

import com.pulseforge.Fixtures;
import com.pulseforge.ScriptedLlm;
import com.pulseforge.domain.AthleteProfile;
import com.pulseforge.domain.BiometricRecord;
import com.pulseforge.domain.FatigueAssessment;
import com.pulseforge.domain.ProfileEvent;
import com.pulseforge.domain.ReadinessResult;
import com.pulseforge.domain.ReadinessTier;
import com.pulseforge.facade.PulseForgeFacade;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** F03 {@link ReadinessCalculator} and F08 {@link FatigueSentinel}. */
class ReadinessAndFatigueTest {

    @ParameterizedTest(name = "score {0} -> {1}")
    @CsvSource({"100, PRIME", "80, PRIME", "79.9, BALANCED", "40, FATIGUED", "39.9, DEPLETED", "0, DEPLETED"})
    void tierBoundaries(double score, ReadinessTier tier) {
        assertEquals(tier, ReadinessTier.fromScore(score));
    }

    @Test
    void fewerThanThreeDaysUsesDefaultBaselinesAndIsFlagged() {
        AthleteProfile p = new AthleteProfile();
        BiometricRecord r = new BiometricRecord(LocalDate.of(2026, 10, 20), "test");
        r.setHrvMs(55.0);
        r.setRestingHr(60.0);
        r.setSleepMinutes(450.0);
        p.storeRecords(List.of(r));
        ReadinessResult res = new ReadinessCalculator().computeReadiness(p);
        assertTrue(res.approximation());
        assertTrue(res.score() > 45 && res.score() < 75, "mid-range score, got " + res.score());
    }

    @Test
    void fatiguedDaysScoreFarBelowHealthyDaysAndObserversAreNotified() throws Exception {
        PulseForgeFacade f = Fixtures.facade(ScriptedLlm.failing());
        List<ProfileEvent> events = new ArrayList<>();
        f.addProfileObserver((profile, event) -> events.add(event));
        PulseForgeFacade.ImportResult res = f.importHealthData(Fixtures.apple());
        assertEquals(21, res.daysImported());
        assertTrue(events.contains(ProfileEvent.BIOMETRICS_IMPORTED));
        assertTrue(events.contains(ProfileEvent.READINESS_UPDATED));
        assertFalse(res.readiness().approximation());
        assertTrue(res.readiness().score() < 45, "fatigued readiness, got " + res.readiness().score());
        List<ReadinessResult> hist = f.readinessHistory(14);
        double healthyMean = hist.subList(0, 10).stream().mapToDouble(ReadinessResult::score).average().orElse(0);
        assertTrue(healthyMean > res.readiness().score() + 15);
    }

    @Test
    void scoreIsAlwaysWithinZeroToHundred() throws Exception {
        PulseForgeFacade f = Fixtures.fatiguedFacade(ScriptedLlm.failing());
        for (ReadinessResult r : f.readinessHistory(21)) {
            assertTrue(r.score() >= 0 && r.score() <= 100, "out of range: " + r.score());
        }
    }

    @Test
    void sentinelWithNoDataReportsAllDaysMissingAndNoDeload() {
        FatigueAssessment empty = Fixtures.facade(ScriptedLlm.failing()).assessFatigue();
        assertFalse(empty.isDeloadRecommended());
        assertEquals(14, empty.getMissingDates().size());
    }

    @Test
    void sentinelFlagsSampleFatiguePatternAsCritical() {
        PulseForgeFacade f = Fixtures.fatiguedFacade(ScriptedLlm.failing());
        FatigueAssessment a = f.diagnoseFatigue();
        assertTrue(a.getConsecutiveSuppressedDays() >= 3);
        assertEquals(FatigueAssessment.Risk.CRITICAL, a.getRisk());
        assertTrue(a.isDeloadRecommended());
        assertTrue(a.getDiagnosisSource().startsWith("Rule-based"), "LLM down -> rule-based diagnosis");
        assertNotNull(f.generateAdaptedWorkout("push", "hypertrophy").fatigue(), "generation surfaces the warning");
    }
}
