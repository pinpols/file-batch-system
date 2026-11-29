package io.github.pinpols.batch.console.application.contract;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.lang.reflect.Modifier;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.type.filter.RegexPatternTypeFilter;

import com.fasterxml.jackson.databind.BeanDescription;
import com.fasterxml.jackson.databind.JavaType;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.introspect.BeanPropertyDefinition;
import com.fasterxml.jackson.dataformat.yaml.YAMLMapper;

/**
 * ARCH-20261113-02：自动比对 Console 请求/响应 DTO 与 OpenAPI schema 的字段集合，
 * 拦截手写 {@code docs/api/console-api.openapi.yaml} 导致的字段遗漏、多写或死组件回潮。
 *
 * <p>历史遗留且删除会触发 OpenAPI breaking check 的 5 个旧字段差异冻结在 {@link #KNOWN_LEGACY_DRIFT}
 * 中；任何新增或变动都会直接失败，清理遗留项后也必须同步缩减白名单。
 */
@DisplayName("Console OpenAPI 字段级契约守护: 全量匹配 DTO 字段一致与无死参数")
class ConsoleOpenApiFieldContractTest {

    private static final String CONSOLE_BASE_PACKAGE = "io.github.pinpols.batch.console";
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    /**
     * 冻结的历史遗留字段差异（删除会触发 oasdiff breaking check）。禁止新增条目；每条必须精确匹配现状。
     */
    private static final Map<String, DriftDiff> KNOWN_LEGACY_DRIFT = Map.of(
            "CompensationCommandRequest",
            new DriftDiff(Set.of("relatedJobInstanceId", "traceId", "workflowCode"), Set.of()),
            "ConsoleAlertRoutingResponse",
            new DriftDiff(
                    Set.of(
                            "alertGroup",
                            "createdAt",
                            "createdBy",
                            "groupBy",
                            "groupIntervalSeconds",
                            "groupWaitSeconds",
                            "isDeleted",
                            "repeatIntervalSeconds",
                            "routeCode",
                            "routeName",
                            "tenantId",
                            "updatedAt",
                            "updatedBy"),
                    Set.of(
                            "alert_group",
                            "created_at",
                            "created_by",
                            "group_by",
                            "group_interval_seconds",
                            "group_wait_seconds",
                            "is_deleted",
                            "repeat_interval_seconds",
                            "route_code",
                            "route_name",
                            "tenant_id",
                            "updated_at",
                            "updated_by")),
            "DrainWorkerRequest",
            new DriftDiff(Set.of("reason"), Set.of()),
            "ForceOfflineWorkerRequest",
            new DriftDiff(Set.of("reason"), Set.of()),
            "WorkflowDefinitionSaveRequest",
            new DriftDiff(Set.of("description"), Set.of()));

    @Test
    @DisplayName("OpenAPI components.parameters 不得残留未被任何路径引用的死参数（如 OperatorIdHeader）")
    void shouldNotKeepUnreferencedParameters() throws IOException {
        Path openApiPath = locateOpenApiFile();
        String rawYaml = Files.readString(openApiPath);
        JsonNode parameters =
                new YAMLMapper().readTree(rawYaml).path("components").path("parameters");
        List<String> unreferenced = new ArrayList<>();
        parameters.fieldNames().forEachRemaining(name -> {
            if (!rawYaml.contains("#/components/parameters/" + name)) {
                unreferenced.add(name);
            }
        });
        assertThat(unreferenced)
                .as("docs/api/console-api.openapi.yaml 中存在未被任何路径引用的孤立 parameters")
                .isEmpty();
    }

    @Test
    @DisplayName("所有与 OpenAPI object schema 同名的 Console DTO 字段集合必须与文档一致")
    void shouldMatchAllConsoleDtoFieldsWithOpenApiSchemas() throws Exception {
        JsonNode schemas = new YAMLMapper()
                .readTree(Files.readString(locateOpenApiFile()))
                .path("components")
                .path("schemas");
        Map<String, Class<?>> dtoTypes = scanMatchingDtoClasses(schemas);
        assertThat(dtoTypes).as("扫描到的匹配 Console DTO 数量不得退化").hasSizeGreaterThanOrEqualTo(200);

        Map<String, String> unexpectedDrifts = new TreeMap<>();
        Set<String> matchedLegacy = new TreeSet<>();
        for (Map.Entry<String, Class<?>> entry : dtoTypes.entrySet()) {
            String schemaName = entry.getKey();
            Class<?> dtoType = entry.getValue();
            DriftDiff actualDiff = diffSchemaAndDto(schemas.path(schemaName), dtoType);
            DriftDiff expectedLegacy = KNOWN_LEGACY_DRIFT.get(schemaName);
            if (expectedLegacy != null) {
                matchedLegacy.add(schemaName);
                if (!expectedLegacy.equals(actualDiff)) {
                    unexpectedDrifts.put(
                            schemaName, "legacy drift changed: expected=" + expectedLegacy + ", actual=" + actualDiff);
                }
                continue;
            }
            if (!actualDiff.isEmpty()) {
                unexpectedDrifts.put(schemaName, actualDiff + " (" + dtoType.getName() + ")");
            }
        }

        assertThat(unexpectedDrifts)
                .as("发现 %d 个 DTO 与 OpenAPI schema 字段漂移", unexpectedDrifts.size())
                .isEmpty();
        assertThat(matchedLegacy)
                .as("KNOWN_LEGACY_DRIFT 中存在已失效条目，请同步移除")
                .containsExactlyInAnyOrderElementsOf(KNOWN_LEGACY_DRIFT.keySet());
    }

    @Test
    @DisplayName("差异检测应拦截文档多写与代码漏写字段，并允许过渡期 deprecated 字段")
    void shouldDetectDriftAndAllowDeprecatedTransitionFields() {
        DriftDiff missingInDoc = diffProperties(Set.of("a"), Set.of("a", "legacy"), Set.of("a", "b"));
        assertThat(missingInDoc.onlyInDoc()).isEmpty();
        assertThat(missingInDoc.onlyInCode()).containsExactly("b");

        DriftDiff extraInDoc = diffProperties(Set.of("a", "ghost"), Set.of("a", "ghost"), Set.of("a"));
        assertThat(extraInDoc.onlyInDoc()).containsExactly("ghost");
        assertThat(extraInDoc.onlyInCode()).isEmpty();

        DriftDiff deprecatedStillInCode = diffProperties(Set.of("a"), Set.of("a", "legacy"), Set.of("a", "legacy"));
        assertThat(deprecatedStillInCode.isEmpty()).isTrue();

        DriftDiff deprecatedRemovedFromCode = diffProperties(Set.of("a"), Set.of("a", "legacy"), Set.of("a"));
        assertThat(deprecatedRemovedFromCode.isEmpty()).isTrue();
    }

    private static Map<String, Class<?>> scanMatchingDtoClasses(JsonNode schemas) throws ClassNotFoundException {
        ClassPathScanningCandidateComponentProvider scanner = new ClassPathScanningCandidateComponentProvider(false);
        scanner.addIncludeFilter(new RegexPatternTypeFilter(Pattern.compile(".*")));
        Map<String, List<Class<?>>> bySimpleName = new LinkedHashMap<>();
        for (BeanDefinition candidate : scanner.findCandidateComponents(CONSOLE_BASE_PACKAGE)) {
            String className = candidate.getBeanClassName();
            if (className == null || className.endsWith("Test") || className.contains("$")) {
                continue;
            }
            Class<?> type = Class.forName(className, false, ConsoleOpenApiFieldContractTest.class.getClassLoader());
            if (type.isInterface() || type.isEnum() || Modifier.isAbstract(type.getModifiers())) {
                continue;
            }
            String simpleName = type.getSimpleName();
            JsonNode schema = schemas.path(simpleName);
            if (schema.isObject() && schema.path("properties").isObject()) {
                bySimpleName
                        .computeIfAbsent(simpleName, ignored -> new ArrayList<>())
                        .add(type);
            }
        }
        Map<String, Class<?>> unique = new TreeMap<>();
        for (Map.Entry<String, List<Class<?>>> entry : bySimpleName.entrySet()) {
            if (entry.getValue().size() == 1) {
                unique.put(entry.getKey(), entry.getValue().get(0));
            }
        }
        return unique;
    }

    private static DriftDiff diffSchemaAndDto(JsonNode schema, Class<?> dtoType) {
        JsonNode properties = schema.path("properties");
        Set<String> activeDocProps = new LinkedHashSet<>();
        Set<String> allDocProps = new LinkedHashSet<>();
        properties.fieldNames().forEachRemaining(name -> {
            allDocProps.add(name);
            if (!properties.path(name).path("deprecated").asBoolean(false)) {
                activeDocProps.add(name);
            }
        });
        Set<String> codeProps = jacksonPropertyNames(dtoType);
        return diffProperties(activeDocProps, allDocProps, codeProps);
    }

    private static DriftDiff diffProperties(
            Set<String> activeDocProps, Set<String> allDocProps, Set<String> codeProps) {
        Set<String> onlyInDoc = new TreeSet<>(activeDocProps);
        onlyInDoc.removeAll(codeProps);
        Set<String> onlyInCode = new TreeSet<>(codeProps);
        onlyInCode.removeAll(allDocProps);
        return new DriftDiff(onlyInDoc, onlyInCode);
    }

    private static Set<String> jacksonPropertyNames(Class<?> dtoType) {
        boolean inbound = isInboundDto(dtoType);
        JavaType javaType = OBJECT_MAPPER.constructType(dtoType);
        BeanDescription description = inbound
                ? OBJECT_MAPPER.getDeserializationConfig().introspect(javaType)
                : OBJECT_MAPPER.getSerializationConfig().introspect(javaType);
        return description.findProperties().stream()
                .filter(prop -> inbound ? prop.couldDeserialize() : prop.couldSerialize())
                .map(BeanPropertyDefinition::getName)
                .collect(Collectors.toCollection(LinkedHashSet::new));
    }

    private static boolean isInboundDto(Class<?> dtoType) {
        String name = dtoType.getSimpleName();
        return name.endsWith("Request") || name.endsWith("Query") || name.endsWith("Command");
    }

    private static Path locateOpenApiFile() {
        for (Path current = Path.of("").toAbsolutePath(); current != null; current = current.getParent()) {
            Path schema = current.resolve("docs/api/console-api.openapi.yaml");
            if (Files.isRegularFile(schema)) {
                return schema;
            }
        }
        throw new IllegalStateException("找不到 Console OpenAPI 权威文件");
    }

    private record DriftDiff(Set<String> onlyInDoc, Set<String> onlyInCode) {

        boolean isEmpty() {
            return onlyInDoc.isEmpty() && onlyInCode.isEmpty();
        }
    }
}
