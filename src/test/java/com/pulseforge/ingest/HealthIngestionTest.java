package com.pulseforge.ingest;

import com.pulseforge.Fixtures;
import com.pulseforge.ScriptedLlm;
import com.pulseforge.domain.BiometricRecord;
import com.pulseforge.facade.PulseForgeFacade;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** F01: Adapter pattern ingestion ({@link HealthParserFactory}, Apple / Garmin / CSV adapters). */
class HealthIngestionTest {

    @TempDir
    Path tmp;

    @Test
    void appleAdapterNormalizesTwentyOneDays() throws Exception {
        List<BiometricRecord> recs = new AppleHealthXmlAdapter().parse(Fixtures.apple());
        assertEquals(21, recs.size());
        BiometricRecord last = recs.get(recs.size() - 1);
        assertEquals(LocalDate.now().minusDays(1), last.getDate());
        assertTrue(last.getHrvMs() != null && last.getHrvMs() < 45, "fatigued HRV expected");
        assertTrue(last.getSleepMinutes() > 250 && last.getSleepMinutes() < 400);
        assertTrue(last.getDeepSleepMinutes() > 0 && last.getRemSleepMinutes() > 0, "sleep stages parsed");
        assertTrue(last.getActiveEnergyKcal() > 200, "active energy summed across samples");
        assertNotNull(last.sleepEfficiency());
        assertTrue(last.sleepEfficiency() < 1.0, "efficiency derived from awake time");
    }

    @Test
    void allThreeFormatsAgree() throws Exception {
        List<BiometricRecord> apple = new AppleHealthXmlAdapter().parse(Fixtures.apple());
        List<BiometricRecord> garmin = new GarminJsonAdapter().parse(Fixtures.garmin());
        List<BiometricRecord> csv = new CsvBiometricAdapter().parse(Fixtures.csv());
        assertEquals(apple.size(), garmin.size());
        assertEquals(apple.size(), csv.size());
        assertEquals(apple.get(5).getSleepMinutes(), garmin.get(5).getSleepMinutes(), 1.5);
        assertEquals(apple.get(5).getHrvMs(), csv.get(5).getHrvMs(), 0.01);
        assertEquals(apple.get(5).getActiveEnergyKcal(), garmin.get(5).getActiveEnergyKcal(), 0.01);
    }

    @Test
    void factoryPicksAdapterByExtension() throws Exception {
        assertInstanceOf(AppleHealthXmlAdapter.class, HealthParserFactory.forFile(Fixtures.apple()));
        assertInstanceOf(GarminJsonAdapter.class, HealthParserFactory.forFile(Fixtures.garmin()));
        assertInstanceOf(CsvBiometricAdapter.class, HealthParserFactory.forFile(Fixtures.csv()));
        Path txt = Files.writeString(tmp.resolve("notes.txt"), "hello");
        assertThrows(InvalidHealthDataException.class, () -> HealthParserFactory.forFile(txt));
    }

    static Stream<Arguments> invalidFiles() {
        return Stream.of(
                Arguments.of("corrupt.xml", "<HealthData><Record type=\"HKQuantityTypeIdentifierRestingHeartRate\" value=\"60\""),
                Arguments.of("empty.xml", "<HealthData><Record type=\"Other\" startDate=\"2026-01-01 00:00:00 -0500\" value=\"1\"/></HealthData>"),
                Arguments.of("bad.csv", "date,resting_hr\n2026-01-01,abc\n"),
                Arguments.of("range.csv", "date,resting_hr\n2026-01-01,500\n"),
                Arguments.of("broken.json", "{\"dailies\": ["));
    }

    @ParameterizedTest(name = "{0} is rejected")
    @MethodSource("invalidFiles")
    void invalidFilesRaiseAndLeaveStateUnchanged(String name, String content) throws Exception {
        Path file = Files.writeString(tmp.resolve(name), content);
        PulseForgeFacade f = Fixtures.facade(ScriptedLlm.failing());
        assertThrows(InvalidHealthDataException.class, () -> f.importHealthData(file));
        assertEquals(0, f.getProfile().getRecords().size(), "no partial import");
    }

    @Test
    void missingFileIsRejected() {
        PulseForgeFacade f = Fixtures.facade(ScriptedLlm.failing());
        assertThrows(InvalidHealthDataException.class, () -> f.importHealthData(tmp.resolve("missing.xml")));
    }

    @Test
    void reimportingMergesByDateInsteadOfDuplicating() throws Exception {
        PulseForgeFacade f = Fixtures.facade(ScriptedLlm.failing());
        f.importHealthData(Fixtures.apple());
        f.importHealthData(Fixtures.garmin());
        assertEquals(21, f.getProfile().getRecords().size());
    }
}
