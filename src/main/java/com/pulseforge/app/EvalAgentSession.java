package com.pulseforge.app;

import com.pulseforge.agent.AgentResponse;
import com.pulseforge.agent.ToolInterceptor;
import com.pulseforge.domain.AthleteProfile;
import com.pulseforge.facade.PulseForgeFacade;
import com.pulseforge.ingest.InvalidHealthDataException;
import com.pulseforge.llm.LLMClient;
import com.pulseforge.persistence.SampleDataGenerator;
import com.pulseforge.session.RestTimer;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.stream.Stream;

/**
 * Stage 3: one PulseForge coach session for one KUMA Case.
 * <p>
 * Created once per evaluation process, outside the input loop, so every Input of a Case shares
 * the same {@link AthleteProfile}, biometric history and coach conversation memory. The session
 * is <b>in-memory only</b>: it never loads or writes {@code data/profile.json}, so evaluation runs
 * cannot read or change the developer's real profile, and nothing is written to the evaluated
 * workspace.
 * <p>
 * Documented initial state (mirrored in {@code course-demo/requirement.md}):
 * default profile (Athlete, 21, M, 75 kg, 175 cm, goal hypertrophy), 21 days of synthetic
 * wearable data ending yesterday whose last 4 days show a fatigue pattern, no meals, no completed
 * sessions and no staged workout.
 */
public final class EvalAgentSession implements AutoCloseable {

    public static final int SAMPLE_DAYS = 21;

    private final PulseForgeFacade facade;

    /** Creates a session with the documented sample biometrics already imported. */
    public static EvalAgentSession withSampleData(LLMClient llm) {
        EvalAgentSession session = new EvalAgentSession(llm);
        session.importSampleData(LocalDate.now().minusDays(1));
        return session;
    }

    /** Creates a session with an empty profile (no biometrics). */
    public EvalAgentSession(LLMClient llm) {
        // repository == null: no persistence observer; RestTimer(false): no background thread.
        this.facade = new PulseForgeFacade(new AthleteProfile(), null, llm, new RestTimer(false));
    }

    void importSampleData(LocalDate end) {
        Path dir = null;
        try {
            dir = Files.createTempDirectory("pulseforge-eval");
            SampleDataGenerator.generate(dir, end, SAMPLE_DAYS);
            facade.importHealthData(dir.resolve("apple_health_export.xml"));
        } catch (IOException e) {
            throw new UncheckedIOException("Could not create the evaluation sample data", e);
        } catch (InvalidHealthDataException e) {
            throw new IllegalStateException("Bundled sample data failed validation: " + e.getMessage(), e);
        } finally {
            deleteQuietly(dir);
        }
    }

    public void setToolInterceptor(ToolInterceptor interceptor) {
        facade.setToolInterceptor(interceptor);
    }

    /**
     * Answers one user input through the real coach agent (guardrails, tool loop, memory).
     * Input validation problems (e.g. a blank message) are returned as the agent's reply rather than
     * failing the Case, exactly as the CLI and GUI show them to a user.
     */
    public String answer(String input) {
        try {
            AgentResponse response = facade.askCoach(input);
            return response.answer().trim();
        } catch (IllegalArgumentException invalidInput) {
            return invalidInput.getMessage();
        }
    }

    public PulseForgeFacade facade() {
        return facade;
    }

    @Override
    public void close() {
        // In-memory only; nothing to flush. Kept for symmetry with the per-Case lifecycle.
    }

    private static void deleteQuietly(Path dir) {
        if (dir == null) {
            return;
        }
        try (Stream<Path> walk = Files.walk(dir)) {
            walk.sorted(Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
        } catch (IOException ignored) {
            // Temp files only; the OS cleans the temp directory.
        }
    }
}
