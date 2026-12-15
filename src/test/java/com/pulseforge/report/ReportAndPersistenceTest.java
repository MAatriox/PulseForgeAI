package com.pulseforge.report;

import com.pulseforge.Fixtures;
import com.pulseforge.ScriptedLlm;
import com.pulseforge.domain.AthleteProfile;
import com.pulseforge.domain.TrainingGoal;
import com.pulseforge.facade.PulseForgeFacade;
import com.pulseforge.persistence.ProfileRepository;
import com.pulseforge.session.RestTimer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** F10 {@link ReportGenerator} / {@link SimplePdfWriter} and {@link ProfileRepository} (integration). */
class ReportAndPersistenceTest {

    @TempDir
    Path tmp;

    private PulseForgeFacade sessionWithData() {
        PulseForgeFacade f = Fixtures.fatiguedFacade(ScriptedLlm.failing());
        f.generateAdaptedWorkout("legs", "hypertrophy");
        f.startSession();
        f.logSet(0, 100, 8, 8);
        f.finishSession();
        f.addManualMeal("Oats", 400, 15, 60, 8, "");
        return f;
    }

    @Test
    void markdownAndPdfExports() throws Exception {
        PulseForgeFacade f = sessionWithData();
        LocalDate to = LocalDate.now();
        String md = Files.readString(f.exportReport(to.minusDays(29), to, ReportGenerator.Format.MARKDOWN, tmp.resolve("a.md")));
        assertTrue(md.contains("## Weekly averages") && md.contains("800 kg") && md.contains("| " + to.minusDays(1)));
        byte[] pdf = Files.readAllBytes(f.exportReport(to.minusDays(29), to, ReportGenerator.Format.PDF, tmp.resolve("a.pdf")));
        assertTrue(new String(pdf, 0, 8, StandardCharsets.ISO_8859_1).startsWith("%PDF-1.4"));
        assertTrue(new String(pdf, StandardCharsets.ISO_8859_1).trim().endsWith("%%EOF"));
    }

    @Test
    void exportErrorCases() {
        PulseForgeFacade f = sessionWithData();
        LocalDate to = LocalDate.now();
        assertThrows(IOException.class, () -> f.exportReport(to.minusDays(7), to, ReportGenerator.Format.MARKDOWN,
                tmp.resolve("no-such-dir").resolve("x.md")));
        assertThrows(IllegalArgumentException.class,
                () -> f.exportReport(to, to.minusDays(7), ReportGenerator.Format.PDF, tmp.resolve("y.pdf")), "reversed range");
        assertThrows(IllegalArgumentException.class, () -> f.exportReport(LocalDate.of(2001, 1, 1), LocalDate.of(2001, 1, 31),
                ReportGenerator.Format.PDF, tmp.resolve("z.pdf")), "range with no data");
    }

    @Test
    void profileRoundTripsThroughTheRepository() throws Exception {
        Path dir = tmp.resolve("store");
        ProfileRepository repo = new ProfileRepository(dir);
        PulseForgeFacade f = new PulseForgeFacade(repo.load(), repo, ScriptedLlm.failing(), new RestTimer(false));
        f.updateProfile("Joe", 30, "F", 62, 168, TrainingGoal.STRENGTH);
        f.importHealthData(Fixtures.garmin());
        f.addManualMeal("Eggs", 300, 20, 2, 22, "breakfast");
        f.generateAdaptedWorkout("pull", "strength");
        f.startSession();
        f.logSet(0, 80, 5, 8);
        f.finishSession();
        f.planDeloadWeek();

        AthleteProfile loaded = new ProfileRepository(dir).load();
        assertEquals("Joe", loaded.getName());
        assertEquals("F", loaded.getSex());
        assertEquals(TrainingGoal.STRENGTH, loaded.getGoal());
        assertEquals(21, loaded.getRecords().size());
        assertEquals(1, loaded.getMeals().size());
        assertEquals(1, loaded.getSessions().size());
        assertEquals(400, loaded.getSessions().get(0).tonnage(), 0.01);
        assertEquals(7, loaded.getDeloadCalendar().size());
        assertEquals(f.getProfile().getLatestReadiness().score(), loaded.getLatestReadiness().score(), 0.01);
    }

    @Test
    void missingProfileFileLoadsDefaults() {
        AthleteProfile p = new ProfileRepository(tmp.resolve("empty")).load();
        assertEquals("Athlete", p.getName());
        assertEquals(0, p.getRecords().size());
    }
}
