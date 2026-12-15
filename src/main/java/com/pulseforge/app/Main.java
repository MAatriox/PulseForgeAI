package com.pulseforge.app;

import com.pulseforge.config.AppConfig;
import com.pulseforge.facade.PulseForgeFacade;
import com.pulseforge.ui.cli.WorkoutCLI;
import com.pulseforge.ui.gui.WorkoutGUI;

import javax.swing.SwingUtilities;
import java.awt.GraphicsEnvironment;
import java.util.Arrays;
import java.util.List;

/**
 * Entry point.
 * <pre>
 *   java -jar pulseforge.jar                 launch the GUI
 *   java -jar pulseforge.jar --cli           interactive CLI shell
 *   java -jar pulseforge.jar --cli status    run one CLI command and exit
 * </pre>
 */
public final class Main {

    private Main() {
    }

    /** Stage 3 KUMA entry point; lives in src/eval/java and is only present in the Maven-built JAR. */
    static final String EVAL_MAIN = "com.pulseforge.eval.EvalMain";

    public static void main(String[] args) {
        if (args.length > 0 && args[0].equals("--eval-session")) {
            runEvalSession(args);
            return;
        }
        PulseForgeFacade facade = PulseForgeFacade.create(AppConfig.load());
        boolean cli = args.length > 0 && (args[0].equalsIgnoreCase("--cli") || args[0].equalsIgnoreCase("cli"));
        if (cli) {
            WorkoutCLI shell = new WorkoutCLI(facade);
            List<String> rest = Arrays.asList(args).subList(1, args.length);
            if (rest.isEmpty()) {
                shell.runInteractive();
                System.exit(0);
            }
            System.exit(shell.runOnce(rest));
        }
        if (GraphicsEnvironment.isHeadless()) {
            System.err.println("No display available - starting the CLI instead.");
            new WorkoutCLI(facade).runInteractive();
            return;
        }
        SwingUtilities.invokeLater(() -> new WorkoutGUI(facade).setVisible(true));
    }

    /**
     * Hands control to the evaluation entry point without a compile-time dependency, so the
     * dependency-free javac build (build.ps1 / build.sh) keeps working. No GUI, no menu, and
     * stdout is reserved for the JSON-line protocol.
     */
    private static void runEvalSession(String[] args) {
        try {
            Class.forName(EVAL_MAIN).getMethod("main", String[].class).invoke(null, (Object) args);
        } catch (ClassNotFoundException e) {
            System.err.println("--eval-session needs the Maven build (mvn package -> target/my-agent.jar), "
                    + "which includes the OpenTelemetry exporter.");
            System.exit(2);
        } catch (ReflectiveOperationException e) {
            System.err.println("Evaluation entry point failed: " + e.getCause());
            System.exit(1);
        }
    }
}
