package com.pulseforge.session;

import com.pulseforge.domain.MovementType;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** F07 {@link SmartRestEngine} and {@link RestTimer} (driven manually, no background thread). */
class RestTimingTest {

    private final RestTimer timer = new RestTimer(false);
    private final List<String> finished = new ArrayList<>();
    private int ticks;

    @BeforeEach
    void listen() {
        timer.addListener(new TimerListener() {
            @Override public void onTick(int remaining, int total, boolean holding, int hr) { ticks++; }
            @Override public void onFinished(int actual, String reason) { finished.add(reason + ":" + actual); }
        });
    }

    @Test
    void restDurationsScaleWithMovementTypeAndRpe() {
        SmartRestEngine e = new SmartRestEngine();
        assertEquals(180, e.computeRestSeconds(MovementType.COMPOUND, 9));
        assertEquals(75, e.computeRestSeconds(MovementType.ISOLATION, 7));
        assertTrue(e.computeRestSeconds(MovementType.COMPOUND, 7) < e.computeRestSeconds(MovementType.COMPOUND, 9));
        assertEquals(120, e.recoveryHeartRate(200));
    }

    @Test
    void addTimeAndSkip() {
        timer.start(3, null, 0);
        timer.tick();
        timer.addTime(30);
        assertEquals(32, timer.getRemaining());
        timer.skip();
        assertEquals("skipped:1", finished.get(0));
        assertFalse(timer.isRunning());
    }

    @Test
    void completesAfterCountdown() {
        timer.start(2, null, 0);
        timer.tick();
        timer.tick();
        assertEquals("complete:2", finished.get(0));
        assertTrue(ticks >= 2);
    }

    @Test
    void holdsWhileHeartRateIsHighThenReleases() {
        long[] clock = {0};
        SimulatedHeartRateSource hr = new SimulatedHeartRateSource(60, 200, () -> clock[0]);
        hr.onSetCompleted(9);
        timer.start(2, hr, 120);
        timer.tick();
        timer.tick();
        assertTrue(timer.isRunning() && timer.isHolding());
        clock[0] = 300_000;
        timer.tick();
        assertFalse(timer.isRunning());
        assertEquals("complete:3", finished.get(0));
    }

    @Test
    void startingNextRestEarlyAbortsThePreviousOne() {
        timer.start(100, null, 0);
        timer.tick();
        timer.start(50, null, 0);
        assertEquals("next set started early:1", finished.get(0));
    }
}
