#!/usr/bin/env python3
# 用途：生产 Helm overlay 安全。
# 用法：在仓库根目录执行 python3 scripts/ci/check-production-overlay-safety.py；参数与前置环境见下方说明及所属 README。
"""检查生产 Helm overlay 默认保持失败关闭。
Chart 允许开发环境使用宽松默认值；生产 overlay 必须显式约束安全、配额与网络，
防止发布时静默回落到开发配置。"""

from __future__ import annotations

import re
import sys
from pathlib import Path

import yaml


ROOT = Path(__file__).resolve().parents[2]
CHART_VALUES = ROOT / "helm/batch-platform/values.yaml"
PROD_VALUES = ROOT / "helm/values-prod.yaml"
LOCAL_K8S_VALUES = ROOT / "helm/batch-platform/examples/values-local-k8s.yaml"
HEAVY_WORKER_VALUES = ROOT / "helm/batch-platform/examples/values-heavy-worker-pools.yaml"
GATE_CODE = "PRODUCTION_OVERLAY_SAFETY"
GATE_NAME = "生产 Helm 覆盖安全"

GC_ENABLE_PATTERN = re.compile(
    r"-XX:\+Use(?:Serial|Parallel|G1|Z|Shenandoah|Epsilon)GC(?:\s|$)"
)


def get(values: dict, *path: str):
    current = values
    for key in path:
        if not isinstance(current, dict) or key not in current:
            return None
        current = current[key]
    return current


def is_true(value: object) -> bool:
    """兼容 YAML 布尔值及现有环境变量绑定使用的字符串布尔值。"""
    return value is True or (isinstance(value, str) and value.strip().lower() == "true")


def merge_values(base: dict, overlay: dict) -> dict:
    """按本检查涉及的 Helm map 递归覆盖语义合并 values。"""
    merged = dict(base)
    for key, value in overlay.items():
        if isinstance(value, dict) and isinstance(merged.get(key), dict):
            merged[key] = merge_values(merged[key], value)
        else:
            merged[key] = value
    return merged


def enabled_collectors(options: str) -> set[str]:
    return {match.group(0).strip() for match in GC_ENABLE_PATTERN.finditer(options)}


def validate_gc_configuration(label: str, values: dict, errors: list[str]) -> None:
    """禁止公共层选择 GC，并确保每个最终服务恰好选择一种 GC。"""
    common_java_opts = str(get(values, "javaOpts") or "")
    common_collectors = enabled_collectors(common_java_opts)
    if common_collectors:
        errors.append(
            f"{label} javaOpts must not select a garbage collector; use service.javaOptsExtra: "
            f"{', '.join(sorted(common_collectors))}"
        )

    for service_name in (
        "consoleApi",
        "trigger",
        "orchestrator",
        "workerImport",
        "workerExport",
        "workerProcess",
        "workerAtomic",
        "workerDispatch",
    ):
        service_java_opts = str(get(values, service_name, "javaOptsExtra") or "")
        collectors = enabled_collectors(f"{common_java_opts} {service_java_opts}")
        if len(collectors) != 1:
            errors.append(
                f"{label} {service_name} must select exactly one garbage collector: "
                f"{', '.join(sorted(collectors)) or 'none'}"
            )

    for pool_key in ("tenantWorkerPools", "workerResourcePools"):
        for index, pool in enumerate(get(values, pool_key) or []):
            pool_java_opts = str(pool.get("javaOptsExtra") or "-XX:+UseG1GC")
            collectors = enabled_collectors(f"{common_java_opts} {pool_java_opts}")
            if len(collectors) != 1:
                errors.append(
                    f"{label} {pool_key}[{index}] must select exactly one garbage collector: "
                    f"{', '.join(sorted(collectors)) or 'none'}"
                )


def main() -> int:
    chart_values = yaml.safe_load(CHART_VALUES.read_text(encoding="utf-8")) or {}
    prod_values = yaml.safe_load(PROD_VALUES.read_text(encoding="utf-8")) or {}
    local_k8s_values = yaml.safe_load(LOCAL_K8S_VALUES.read_text(encoding="utf-8")) or {}
    heavy_worker_values = yaml.safe_load(HEAVY_WORKER_VALUES.read_text(encoding="utf-8")) or {}
    values = merge_values(chart_values, prod_values)
    errors: list[str] = []

    compose_app = (ROOT / "deploy/docker/compose/app.yml").read_text(encoding="utf-8")
    if "SPRING_DATA_REDIS_HOST: ${COMPOSE_REDIS_HOST:-valkey}" not in compose_app:
        errors.append("Compose Spring Redis host must use COMPOSE_REDIS_HOST with a local default")
    if "BATCH_REDIS_HOST: ${COMPOSE_REDIS_HOST:-valkey}" not in compose_app:
        errors.append("Compose business Redis host must use the same COMPOSE_REDIS_HOST")
    if "SPRING_DATA_REDIS_PORT: ${COMPOSE_REDIS_PORT:-6379}" not in compose_app:
        errors.append("Compose Spring Redis port must use the container-network port default")
    if "BATCH_REDIS_PORT: ${COMPOSE_REDIS_PORT:-6379}" not in compose_app:
        errors.append("Compose business Redis port must use the same COMPOSE_REDIS_PORT")

    external_compose = (ROOT / "deploy/docker/compose/app.external.deploy.yml").read_text(encoding="utf-8")
    for endpoint in (
        "BATCH_PLATFORM_DB_URL",
        "COMPOSE_REDIS_HOST",
        "COMPOSE_REDIS_PORT",
        "BATCH_KAFKA_BOOTSTRAP_SERVERS",
        "BATCH_DATASOURCE_BUSINESS_URL",
        "BATCH_S3_ENDPOINT",
    ):
        if f"${{{endpoint}:?" not in external_compose:
            errors.append(f"External Compose deployment must require {endpoint}")
    if "SPRING_DATASOURCE_URL: ${BATCH_PLATFORM_DB_URL:?" not in external_compose:
        errors.append("External Compose must derive Spring's platform database URL from the canonical platform URL")
    if "SPRING_KAFKA_BOOTSTRAP_SERVERS: ${BATCH_KAFKA_BOOTSTRAP_SERVERS:?" not in external_compose:
        errors.append("External Compose must derive Spring's Kafka bootstrap servers from the canonical Kafka URL")
    if "external: true" not in external_compose or "${APP_EXTERNAL_NETWORK:?" not in external_compose:
        errors.append("External Compose deployment must require a pre-created site network")
    if external_compose.count("depends_on: !reset []") != 8:
        errors.append("External Compose deployment must remove local infrastructure dependencies from all 8 apps")

    validate_gc_configuration("chart defaults", chart_values, errors)
    validate_gc_configuration("production overlay", values, errors)
    validate_gc_configuration(
        "local Kubernetes example", merge_values(chart_values, local_k8s_values), errors
    )
    validate_gc_configuration(
        "heavy worker pools example", merge_values(chart_values, heavy_worker_values), errors
    )

    required_true = (
        ("production.requireExplicitTopology", ("production", "requireExplicitTopology")),
        ("security.enforceStrongSecrets", ("security", "enforceStrongSecrets")),
        ("networkPolicy.enabled", ("networkPolicy", "enabled")),
        ("security.loginEncryption.required", ("security", "loginEncryption", "required")),
        ("workerAtomic.productionIsolationRequired", ("workerAtomic", "productionIsolationRequired")),
        ("workerAtomic.requireIsolation", ("workerAtomic", "requireIsolation")),
        ("workerAtomic.isolationAcknowledged", ("workerAtomic", "isolationAcknowledged")),
        ("workerAtomic.networkPolicy.enabled", ("workerAtomic", "networkPolicy", "enabled")),
        ("otel.enabled", ("otel", "enabled")),
        ("serviceMonitor.enabled", ("serviceMonitor", "enabled")),
        ("prometheusRule.enabled", ("prometheusRule", "enabled")),
    )
    for label, path in required_true:
        if not is_true(get(values, *path)):
            errors.append(f"{label} must be true in helm/values-prod.yaml")

    if get(values, "orchestrator", "quota", "redisFailureMode") != "FAIL_CLOSED":
        errors.append("orchestrator.quota.redisFailureMode must be FAIL_CLOSED in production")

    topology_inputs = (
        ("image.registry", ("image", "registry")),
        ("clusterDomain", ("clusterDomain",)),
        ("postgresql.platform.url", ("postgresql", "platform", "url")),
        ("postgresql.business.url", ("postgresql", "business", "url")),
        ("kafka.bootstrapServers", ("kafka", "bootstrapServers")),
        ("redis.host", ("redis", "host")),
        ("redis.port", ("redis", "port")),
        ("objectStorage.endpoint", ("objectStorage", "endpoint")),
        ("objectStorage.bucket", ("objectStorage", "bucket")),
        ("otel.endpoint", ("otel", "endpoint")),
        ("consoleApi.ai.attachment.storageBucket", ("consoleApi", "ai", "attachment", "storageBucket")),
        ("workerAtomic.serviceAccountName", ("workerAtomic", "serviceAccountName")),
        ("workerAtomic.envFromSecretName", ("workerAtomic", "envFromSecretName")),
        ("workerAtomic.networkPolicy.egress.postgresql.port", ("workerAtomic", "networkPolicy", "egress", "postgresql", "port")),
        ("workerAtomic.networkPolicy.egress.kafka.port", ("workerAtomic", "networkPolicy", "egress", "kafka", "port")),
        ("consoleApi.readReplica.primaryUrl", ("consoleApi", "readReplica", "primaryUrl")),
        ("consoleApi.readReplica.replicaUrl", ("consoleApi", "readReplica", "replicaUrl")),
    )
    for label, path in topology_inputs:
        if get(prod_values, *path) not in ("", None):
            errors.append(f"{label} must be supplied by the site values overlay, not helm/values-prod.yaml")

    if get(prod_values, "consoleApi", "ingress", "hosts") != []:
        errors.append("consoleApi.ingress.hosts must be empty in helm/values-prod.yaml")
    if get(prod_values, "networkPolicy", "ingress", "from") != []:
        errors.append("networkPolicy.ingress.from must be supplied by the site values overlay")
    for label, path in (
        ("workerAtomic.networkPolicy.egress.postgresql.to", ("workerAtomic", "networkPolicy", "egress", "postgresql", "to")),
        ("workerAtomic.networkPolicy.egress.kafka.to", ("workerAtomic", "networkPolicy", "egress", "kafka", "to")),
    ):
        if get(prod_values, *path) != []:
            errors.append(f"{label} must be supplied by the site values overlay")

    try:
        sampling_probability = float(get(values, "otel", "samplingProbability"))
        if sampling_probability != 1.0:
            errors.append("otel.samplingProbability must be 1.0 so Collector tail sampling can retain errors")
    except (TypeError, ValueError):
        errors.append("otel.samplingProbability must be a numeric string")

    atomic_network = get(values, "workerAtomic", "networkPolicy", "egress") or {}
    for kind in ("postgresql", "kafka"):
        peers = get(atomic_network, kind, "to") or []
        for peer in peers:
            if get(peer, "ipBlock", "cidr") in {"0.0.0.0/0", "::/0"}:
                errors.append(f"workerAtomic.networkPolicy.egress.{kind} must not allow {get(peer, 'ipBlock', 'cidr')}")

    # ARCH-20261113-13：原子任务 Worker 管理端点必须纳入入站 NetworkPolicy，且默认不暴露可写 loggers。
    ingress_policy = (ROOT / "helm/batch-platform/templates/networkpolicy.yaml").read_text(encoding="utf-8")
    if "- worker-atomic" not in ingress_policy or "- Ingress" not in ingress_policy:
        errors.append("helm/batch-platform/templates/networkpolicy.yaml must cover worker-atomic under Ingress policy")
    atomic_app_yml = (ROOT / "batch-worker/atomic/src/main/resources/application.yml").read_text(encoding="utf-8")
    exposure_match = re.search(r"BATCH_WORKER_ATOMIC_ACTUATOR_EXPOSURE:([^}\n]+)", atomic_app_yml)
    if not exposure_match:
        errors.append("batch-worker/atomic/src/main/resources/application.yml must define BATCH_WORKER_ATOMIC_ACTUATOR_EXPOSURE default")
    else:
        exposed_endpoints = {part.strip() for part in exposure_match.group(1).split(",") if part.strip()}
        if "loggers" in exposed_endpoints or "*" in exposed_endpoints:
            errors.append(
                "batch-worker/atomic default actuator exposure must not include writable 'loggers' or '*'"
            )

    if errors:
        print(f"❌ 不通过 | code={GATE_CODE} | gate={GATE_NAME} | exit_code=1")
        for error in errors:
            print(f"  - {error}")
        return 1

    print(f"✅ 通过 | code={GATE_CODE} | gate={GATE_NAME}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
