package io.github.pinpols.batch.e2e;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/** 统一 occurrence 回归场景使用的 JVM 启动器与常规退出流程。 */
final class WorkflowOccurrenceChildJvm {

    private WorkflowOccurrenceChildJvm() {}

    static Process start(Path log, List<String> arguments) throws IOException {
        Path javaExecutable = Path.of(System.getProperty("java.home"), "bin", "java");
        List<String> command = new ArrayList<>(arguments.size() + 1);
        command.add(javaExecutable.toString());
        command.addAll(arguments);
        return new ProcessBuilder(command)
                .redirectErrorStream(true)
                .redirectOutput(log.toFile())
                .start();
    }

    static void stop(Process process, int forcedExitTimeoutSeconds) throws InterruptedException {
        process.destroy();
        if (!process.waitFor(10, TimeUnit.SECONDS)) {
            process.destroyForcibly();
            process.waitFor(forcedExitTimeoutSeconds, TimeUnit.SECONDS);
        }
    }
}
