package io.github.pinpols.batch.console.domain.rbac.support;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 守卫 {@link ConsoleSecurityExpressions} 常量唯一性与 Console 生产代码对角色权限常量的统一引用。
 */
@DisplayName("Console 权限表达式契约守卫: 无同义重复常量且禁止散落裸角色表达式")
class ConsoleSecurityExpressionsContractTest {

    private static final Pattern SIMPLE_AUTHORITY_EXPRESSION = Pattern.compile("^has(?:Any)?Authority\\(([^)]+)\\)$");
    private static final Pattern BARE_ROLE_PRE_AUTHORIZE =
            Pattern.compile("^\\s*@PreAuthorize\\(\"has(?:Any)?Authority\\(");

    @Test
    @DisplayName("ConsoleSecurityExpressions 不得定义权限集合完全相同的重复常量")
    void shouldNotDeclareSynonymousAuthorityConstants() throws IllegalAccessException {
        Map<String, List<String>> normalizedToNames = new LinkedHashMap<>();
        for (Field field : ConsoleSecurityExpressions.class.getDeclaredFields()) {
            int modifiers = field.getModifiers();
            if (!Modifier.isPublic(modifiers)
                    || !Modifier.isStatic(modifiers)
                    || !Modifier.isFinal(modifiers)
                    || field.getType() != String.class) {
                continue;
            }
            String value = (String) field.get(null);
            String canonical = canonicalize(value);
            normalizedToNames.computeIfAbsent(canonical, k -> new ArrayList<>()).add(field.getName());
        }

        List<String> duplicates = normalizedToNames.entrySet().stream()
                .filter(entry -> entry.getValue().size() > 1)
                .map(entry -> entry.getValue() + " -> " + entry.getKey())
                .toList();

        assertThat(normalizedToNames).isNotEmpty();
        assertThat(duplicates).as("发现权限集合完全等价的重复常量，请合并为单一权威常量").isEmpty();
    }

    @Test
    @DisplayName("batch-console-api 生产代码禁止手写裸 @PreAuthorize(\"hasAuthority/hasAnyAuthority(...)\")")
    void shouldUseConsoleSecurityExpressionsInsteadOfBareRoleLiterals() throws IOException {
        Path mainJavaRoot = resolveConsoleMainJavaRoot();
        assertThat(mainJavaRoot).isDirectory();

        List<String> offenders = new ArrayList<>();
        try (Stream<Path> walk = Files.walk(mainJavaRoot)) {
            List<Path> javaFiles = walk.filter(path -> path.toString().endsWith(".java"))
                    .sorted()
                    .toList();
            assertThat(javaFiles.size()).isGreaterThan(100);
            for (Path file : javaFiles) {
                List<String> lines = Files.readAllLines(file, StandardCharsets.UTF_8);
                for (int i = 0; i < lines.size(); i++) {
                    if (BARE_ROLE_PRE_AUTHORIZE.matcher(lines.get(i)).find()) {
                        offenders.add(mainJavaRoot.relativize(file) + ":" + (i + 1) + " -> "
                                + lines.get(i).trim());
                    }
                }
            }
        }

        assertThat(offenders)
                .as("请改为引用 ConsoleSecurityExpressions 常量，避免散落裸 ROLE_* 权限表达式")
                .isEmpty();
    }

    private static String canonicalize(String expression) {
        Matcher matcher = SIMPLE_AUTHORITY_EXPRESSION.matcher(expression.trim());
        if (!matcher.matches()) {
            return expression.trim();
        }
        String sortedRoles = Arrays.stream(matcher.group(1).split(","))
                .map(String::trim)
                .sorted()
                .collect(Collectors.joining(","));
        return "AUTHORITIES:" + sortedRoles;
    }

    private static Path resolveConsoleMainJavaRoot() {
        Path direct = Path.of("src/main/java");
        if (Files.isDirectory(direct)) {
            return direct;
        }
        return Path.of("batch-console-api/src/main/java");
    }
}
