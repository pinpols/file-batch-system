# 用途：验证配置治理清单覆盖仓库生产源码，并排除缓存工作树与构建快照。
# 用法：在仓库根目录执行 python3 -m unittest scripts/ci/tests/test_config_governance.py。
"""验证当前工作树的源码及 Maven 配置扫描范围。"""

import importlib.util
import subprocess
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch


ROOT = Path(__file__).resolve().parents[3]
SCRIPT = ROOT / "scripts/ci/check-config-governance.py"
SPEC = importlib.util.spec_from_file_location("check_config_governance", SCRIPT)
CONFIG_GOVERNANCE = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(CONFIG_GOVERNANCE)


class ConfigGovernanceInventoryTest(unittest.TestCase):
    def setUp(self):
        self.root = Path(self.enterContext(tempfile.TemporaryDirectory()))
        subprocess.run(["git", "init", "-q"], cwd=self.root, check=True)
        self.enterContext(patch.object(CONFIG_GOVERNANCE, "ROOT", self.root))

    def write_file(self, relative_path, contents):
        path = self.root / relative_path
        path.parent.mkdir(parents=True, exist_ok=True)
        path.write_text(contents, encoding="utf-8")
        return path

    def test_inventory_keeps_worktree_sources_and_excludes_cached_copies(self):
        tracked = "module/src/main/java/LiveProperties.java"
        untracked = "module with space/src/main/java/NewProperties.java"
        source = '@ConfigurationProperties("batch.live")\nclass LiveProperties {}\n'
        self.write_file(tracked, source)
        subprocess.run(["git", "add", "--", tracked], cwd=self.root, check=True)
        self.write_file(
            untracked,
            '@ConfigurationProperties("batch.new")\nclass NewProperties {}\n',
        )
        self.write_file(f".git/pre-push-maven-worktree/{tracked}", source)
        self.write_file(f"build/{tracked}", source)
        self.write_file(f"module/target/{tracked}", source)
        self.write_file(".gitignore", "/local-copy/\n")
        self.write_file(f"local-copy/{tracked}", source)

        entries = CONFIG_GOVERNANCE.inventory()

        self.assertEqual(
            [entry["id"] for entry in entries],
            [f"{untracked}#NewProperties", f"{tracked}#LiveProperties"],
        )

    def test_forbidden_usages_checks_live_java_and_pom_only(self):
        java = "module/src/main/java/LiveProperties.java"
        pom = "module/pom.xml"
        self.write_file(".git/pre-push-maven-worktree/pom.xml", "nacos-config")
        self.write_file(f".git/pre-push-maven-worktree/{java}", "@RefreshScope")
        self.write_file("module/target/generated/pom.xml", "apollo-client")

        self.assertEqual(CONFIG_GOVERNANCE.forbidden_usages(), [])

        self.write_file(java, "@RefreshScope")
        self.write_file(pom, "<artifactId>spring-cloud-context</artifactId>")
        self.assertEqual(
            CONFIG_GOVERNANCE.forbidden_usages(),
            [
                f"{java}: 禁止使用 @RefreshScope",
                f"{pom}: 禁止依赖 spring-cloud-context",
            ],
        )


if __name__ == "__main__":
    unittest.main()
