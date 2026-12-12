# 用途：验证 init-kafka-topics.sh 的副本拓扑校验与单 broker 兼容行为。
# 用法：在仓库根目录执行 python3 -m unittest scripts.ci.tests.test_init_kafka_topics。
import os
import stat
import subprocess
import tempfile
import unittest
from pathlib import Path


ROOT = Path(__file__).resolve().parents[3]
SCRIPT = ROOT / "scripts" / "data" / "init-kafka-topics.sh"


class InitKafkaTopicsTest(unittest.TestCase):
    def setUp(self) -> None:
        self.temp_dir = tempfile.TemporaryDirectory(prefix="init-kafka-topics-test-")
        self.bin_dir = Path(self.temp_dir.name)
        self.write_executable(
            "kafka-topics.sh",
            """#!/bin/sh
case " $* " in
  *" --describe "*) printf 'Topic: sample PartitionCount: 4 ReplicationFactor: 1\\n' ;;
esac
exit 0
""",
        )
        self.write_executable("kafka-configs.sh", "#!/bin/sh\nexit 0\n")
        self.write_executable(
            "kafka-broker-api-versions.sh",
            """#!/bin/sh
count=${TEST_BROKER_COUNT:-1}
n=0
while [ "$n" -lt "$count" ]; do
  echo "broker$n:9092 (id: $n rack: null) -> (Produce: 0)"
  n=$((n + 1))
done
exit 0
""",
        )

    def tearDown(self) -> None:
        self.temp_dir.cleanup()

    def write_executable(self, name: str, content: str) -> None:
        path = self.bin_dir / name
        path.write_text(content, encoding="utf-8")
        path.chmod(path.stat().st_mode | stat.S_IXUSR)

    def run_script(self, replication_factor: str, min_insync: str = "", broker_count: int = 1):
        env = os.environ.copy()
        env.update(
            {
                "KAFKA_BOOTSTRAP_SERVER": "localhost:19092",
                "KAFKA_TOPICS_BIN": str(self.bin_dir / "kafka-topics.sh"),
                "KAFKA_CONFIGS_BIN": str(self.bin_dir / "kafka-configs.sh"),
                "KAFKA_BROKER_API_VERSIONS_BIN": str(
                    self.bin_dir / "kafka-broker-api-versions.sh"
                ),
                "KAFKA_TOPIC_REPLICATION_FACTOR": replication_factor,
                "KAFKA_TOPIC_MIN_INSYNC_REPLICAS": min_insync,
                "KAFKA_TOPICS": "",
                "KAFKA_DIRECT_WORKER_TOPICS": "",
                "TEST_BROKER_COUNT": str(broker_count),
            }
        )
        return subprocess.run(
            ["bash", str(SCRIPT)],
            cwd=ROOT,
            env=env,
            capture_output=True,
            text=True,
            timeout=60,
        )

    def test_single_broker_default_rf_still_passes(self) -> None:
        result = self.run_script("1")

        self.assertEqual(result.returncode, 0, result.stderr)

    def test_rf_exceeding_broker_count_fails_without_creating_topics(self) -> None:
        result = self.run_script("3", broker_count=1)

        self.assertEqual(result.returncode, 2)
        self.assertIn("超过当前 broker 数", result.stderr)

    def test_low_rf_on_three_brokers_warns(self) -> None:
        result = self.run_script("2", broker_count=3)

        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn("WARN:", result.stderr)
        self.assertIn("RF=2", result.stderr)

    def test_invalid_replication_factor_is_rejected(self) -> None:
        result = self.run_script("three")

        self.assertEqual(result.returncode, 2)
        self.assertIn("必须是正整数", result.stderr)

    def test_zero_replication_factor_is_rejected(self) -> None:
        result = self.run_script("0")

        self.assertEqual(result.returncode, 2)
        self.assertIn("必须是正整数", result.stderr)

    def test_min_insync_above_replication_factor_is_rejected(self) -> None:
        result = self.run_script("1", min_insync="2")

        self.assertEqual(result.returncode, 2)
        self.assertIn("不能大于", result.stderr)

    def test_unknown_broker_count_warns_instead_of_failing(self) -> None:
        result = self.run_script("2", broker_count=0)

        self.assertEqual(result.returncode, 0, result.stderr)
        self.assertIn("无法获取 Kafka broker 数", result.stderr)


if __name__ == "__main__":
    unittest.main()
