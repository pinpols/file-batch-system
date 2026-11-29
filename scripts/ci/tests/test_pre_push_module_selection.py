# 用途：验证预推送 Maven 编译范围。
# 用法：在仓库根目录执行 python3 -m unittest scripts/ci/tests/test_pre_push_module_selection.py。
from pathlib import Path
import subprocess
import unittest


ROOT = Path(__file__).resolve().parents[3]
SELECTOR = ROOT / "scripts/ci/select-pre-push-maven-modules.py"


class PrePushModuleSelectionTest(unittest.TestCase):
    def select_modules(self, *paths: str) -> list[str]:
        result = subprocess.run(
            ["python3", str(SELECTOR)], cwd=ROOT, input="\n".join(paths),
            check=True, capture_output=True, text=True,
        )
        return result.stdout.splitlines()

    def test_worker_and_sdk_select_real_leaf_paths(self) -> None:
        self.assertEqual(
            ["batch-worker/core", "batch-worker/import", "sdk/java/spring"],
            self.select_modules(
                "batch-worker/core/src/main/java/c/Utils.java",
                "batch-worker/import/src/main/java/c/Import.java",
                "batch-worker/import/src/main/java/c/batch-common/Other.java",
                "sdk/java/spring/src/test/java/c/SpringTest.java",
            ),
        )

    def test_module_pom_and_e2e_test_are_selected(self) -> None:
        self.assertEqual(
            ["batch-e2e-tests", "batch-trigger"],
            self.select_modules("batch-trigger/pom.xml", "batch-e2e-tests/src/test/java/Example.java"),
        )

    def test_root_or_wrapper_change_selects_full_reactor(self) -> None:
        for path in ("pom.xml", ".mvn/jvm.config", "mvnw"):
            with self.subTest(path=path):
                self.assertEqual(["."], self.select_modules(path))

    def test_unknown_java_does_not_silently_narrow_the_reactor(self) -> None:
        self.assertEqual(["."], self.select_modules("new-component/src/main/java/A.java"))

    def test_docs_and_separately_built_load_tests_are_excluded(self) -> None:
        self.assertEqual(
            [],
            self.select_modules("docs/README.md", "load-tests/pom.xml", "load-tests/src/test/java/A.java"),
        )


if __name__ == "__main__":
    unittest.main()
