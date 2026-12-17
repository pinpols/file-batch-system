package io.github.pinpols.batch.console.application.ops;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

@DisplayName("Console 应用层边界守卫: application.ops 不得反向依赖 domain.ops.infrastructure")
class ConsoleApplicationOpsBoundaryGuardTest {

    @Test
    @DisplayName("application.ops 及其代理接口不得再导入 domain.ops.infrastructure 中的 DTO 或实现")
    void shouldNotImportDomainOpsInfrastructureFromApplicationOps() throws IOException {
        Path root = Path.of("src/main/java/io/github/pinpols/batch/console/application/ops");
        List<String> violations;
        try (Stream<Path> stream = Files.walk(root)) {
            violations = stream.filter(path -> path.toString().endsWith(".java"))
                    .filter(path -> {
                        try {
                            return Files.readString(path)
                                    .contains("io.github.pinpols.batch.console.domain.ops.infrastructure.");
                        } catch (IOException ex) {
                            throw new IllegalStateException(ex);
                        }
                    })
                    .map(Path::toString)
                    .toList();
        }
        assertThat(violations)
                .as("application.ops 不得反向依赖 domain.ops.infrastructure")
                .isEmpty();
    }
}
