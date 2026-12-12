package io.github.pinpols.batch.console.arch;

import static com.tngtech.archunit.lang.syntax.ArchRuleDefinition.noClasses;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.tngtech.archunit.core.domain.JavaClasses;
import com.tngtech.archunit.core.importer.ClassFileImporter;
import com.tngtech.archunit.core.importer.ImportOption;

/**
 * Console AI 职责边界架构守护（对应 docs/plans/console-ai-diagnostic-harness-2026-12-12.md §3.1）。
 *
 * <p>强制约束四条依赖方向：
 *
 * <ol>
 *   <li>所有业务限界上下文（除 {@code audit} 外）不得依赖 Spring AI 或 {@code domain.audit.infrastructure.ai}。
 *   <li>纯 Java 诊断内核（{@code domain.audit.diagnosis..}）不得依赖 Spring 框架、MyBatis/JDBC、Web/Servlet、
 *       {@code ConsoleAiTools}、应用层或基础设施层。
 *   <li>诊断推理适配器（{@code domain.audit.infrastructure.ai.diagnosis..}）不得接触 {@code ConsoleAiTools}、
 *       数据源/Mapper 或业务运维/查询服务。
 *   <li>诊断编排层（{@code application.audit.diagnosis..}）不得直接依赖 Spring AI 或基础设施实现，必须经由
 *       {@code DiagnosisRankingPort} 调用。
 * </ol>
 */
@DisplayName("Console AI 架构边界守护: 业务域隔离模型 SDK, 诊断内核保持纯 Java, 推理适配器隔离工具与数据源")
class ConsoleAiArchitectureBoundaryArchTest {

    private static final JavaClasses CLASSES = new ClassFileImporter()
            .withImportOption(ImportOption.Predefined.DO_NOT_INCLUDE_TESTS)
            .importPackages("io.github.pinpols.batch.console..");

    @Test
    @DisplayName("业务限界上下文不得依赖 Spring AI 或 AI 基础设施实现")
    void shouldForbidBusinessDomainsFromDependingOnAiSdkOrInfrastructure() {
        noClasses()
                .that()
                .resideInAnyPackage(
                        "io.github.pinpols.batch.console.domain.job..",
                        "io.github.pinpols.batch.console.domain.workflow..",
                        "io.github.pinpols.batch.console.domain.file..",
                        "io.github.pinpols.batch.console.domain.ops..",
                        "io.github.pinpols.batch.console.domain.governance..",
                        "io.github.pinpols.batch.console.domain.notification..",
                        "io.github.pinpols.batch.console.domain.rbac..",
                        "io.github.pinpols.batch.console.domain.observability..",
                        "io.github.pinpols.batch.console.domain.config..")
                .should()
                .dependOnClassesThat()
                .resideInAnyPackage(
                        "org.springframework.ai..", "io.github.pinpols.batch.console.domain.audit.infrastructure.ai..")
                .because("禁用 AI 后所有业务域与原只读诊断必须保持完全独立，不得依赖模型 SDK 或 AI 基础设施")
                .check(CLASSES);
    }

    @Test
    @DisplayName("纯 Java 诊断内核不得依赖 Spring、持久层、Web、基础设施或 AI 工具")
    void shouldKeepDiagnosisKernelPureJavaWithoutFrameworkOrInfraDependencies() {
        noClasses()
                .that()
                .resideInAPackage("io.github.pinpols.batch.console.domain.audit.diagnosis..")
                .should()
                .dependOnClassesThat()
                .resideInAnyPackage(
                        "org.springframework..",
                        "org.apache.ibatis..",
                        "jakarta.servlet..",
                        "java.sql..",
                        "javax.sql..",
                        "io.github.pinpols.batch.console.application..",
                        "io.github.pinpols.batch.console.config..",
                        "..web..",
                        "..mapper..",
                        "..infrastructure..")
                .because("诊断证据契约、规则、本地知识匹配与校验器必须保持纯 Java 且可离线复现")
                .check(CLASSES);
    }

    @Test
    @DisplayName("诊断推理适配器不得依赖 ConsoleAiTools、数据源/Mapper 或业务运维查询服务")
    void shouldIsolateDiagnosisInferenceAdapterFromToolsAndDataSources() {
        noClasses()
                .that()
                .resideInAPackage("io.github.pinpols.batch.console.domain.audit.infrastructure.ai.diagnosis..")
                .should()
                .dependOnClassesThat()
                .resideInAnyPackage(
                        "io.github.pinpols.batch.console.application.audit..",
                        "io.github.pinpols.batch.console.application.ops..",
                        "io.github.pinpols.batch.console.application.observability..",
                        "..mapper..",
                        "java.sql..",
                        "javax.sql..")
                .because("诊断推理适配器只能消费最小脱敏投影，严禁获取 ConsoleAiTools、数据源或业务控制/查询服务")
                .check(CLASSES);
    }

    @Test
    @DisplayName("诊断编排层不得直接依赖 Spring AI 或 AI 基础设施实现")
    void shouldRouteDiagnosisOrchestratorThroughPortsInsteadOfSdkOrInfra() {
        noClasses()
                .that()
                .resideInAPackage("io.github.pinpols.batch.console.application.audit.diagnosis..")
                .should()
                .dependOnClassesThat()
                .resideInAnyPackage(
                        "org.springframework.ai..", "io.github.pinpols.batch.console.domain.audit.infrastructure.ai..")
                .because("诊断编排层只能通过 DiagnosisRankingPort 触发排序，不得耦合具体模型 SDK 或基础设施实现")
                .check(CLASSES);
    }
}
