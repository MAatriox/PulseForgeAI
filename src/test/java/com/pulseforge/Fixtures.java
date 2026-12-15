package com.pulseforge;

import com.pulseforge.domain.AthleteProfile;
import com.pulseforge.facade.PulseForgeFacade;
import com.pulseforge.llm.LLMClient;
import com.pulseforge.persistence.SampleDataGenerator;
import com.pulseforge.session.RestTimer;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;

/** Shared JUnit fixtures: generated sample exports and an in-memory facade (no persistence, no timer thread). */
public final class Fixtures {

    private static Path sampleDir;

    private Fixtures() {
    }

    /** The three synthetic exports (21 days ending yesterday, last 4 days fatigued), generated once per JVM. */
    public static synchronized Path sampleDir() {
        if (sampleDir == null) {
            try {
                sampleDir = Files.createTempDirectory("pulseforge-junit");
                SampleDataGenerator.generate(sampleDir, LocalDate.now().minusDays(1), 21);
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }
        return sampleDir;
    }

    public static Path apple() {
        return sampleDir().resolve("apple_health_export.xml");
    }

    public static Path garmin() {
        return sampleDir().resolve("garmin_export.json");
    }

    public static Path csv() {
        return sampleDir().resolve("manual_biometrics.csv");
    }

    public static PulseForgeFacade facade(LLMClient llm) {
        return new PulseForgeFacade(new AthleteProfile(), null, llm, new RestTimer(false));
    }

    /** Facade with the sample Apple export imported (low readiness, CRITICAL fatigue). */
    public static PulseForgeFacade fatiguedFacade(LLMClient llm) {
        PulseForgeFacade f = facade(llm);
        try {
            f.importHealthData(apple());
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
        return f;
    }
}
