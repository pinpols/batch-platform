# 用途：验证 JVM .class 字节码常量池解析与 TIA 倒排索引构建。
# 用法：python3 -m unittest scripts/ci/tests/test_build_tia_reverse_index.py
from __future__ import annotations

import importlib.util
import struct
import tempfile
import unittest
from pathlib import Path

SCRIPT = Path(__file__).resolve().parents[1] / "build-tia-reverse-index.py"
SPEC = importlib.util.spec_from_file_location("build_tia_reverse_index", SCRIPT)
assert SPEC is not None and SPEC.loader is not None
MODULE = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(MODULE)


def make_minimal_classfile(this_internal: str, super_internal: str, extra_refs: list[str] = (), descriptors: list[str] = ()) -> bytes:
    """构造合法的最小 JVM classfile 二进制，用于离线单测常量池解析。"""
    entries: list[bytes] = []

    def add_utf8(text: str) -> int:
        raw = text.encode("utf-8")
        entries.append(struct.pack(">BH", 1, len(raw)) + raw)
        return len(entries)

    def add_class(name: str) -> int:
        name_idx = add_utf8(name)
        entries.append(struct.pack(">BH", 7, name_idx))
        return len(entries)

    this_idx = add_class(this_internal)
    super_idx = add_class(super_internal)
    for ref in extra_refs:
        add_class(ref)
    for desc in descriptors:
        add_utf8(desc)

    header = b"\xca\xfe\xba\xbe" + struct.pack(">HHH", 0, 61, len(entries) + 1)
    body = b"".join(entries)
    tail = struct.pack(">HHHHHHH", 0x0021, this_idx, super_idx, 0, 0, 0, 0)
    return header + body + tail


class BuildTiaReverseIndexTest(unittest.TestCase):
    def test_parses_class_refs_and_utf8_descriptors(self) -> None:
        data = make_minimal_classfile(
            "io/github/pinpols/batch/console/FooController",
            "java/lang/Object",
            extra_refs=["io/github/pinpols/batch/console/FooService", "java/util/List"],
            descriptors=["(Lio/github/pinpols/batch/console/FooDto$Inner;)V"],
        )
        fqn, refs = MODULE.parse_classfile_references(data)
        self.assertEqual(fqn, "io.github.pinpols.batch.console.FooController")
        self.assertEqual(
            refs,
            {
                "io.github.pinpols.batch.console.FooService",
                "io.github.pinpols.batch.console.FooDto",
            },
        )

    def test_builds_transitive_class_to_tests_index(self) -> None:
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            main_dir = root / "batch-console-api/target/classes/io/github/pinpols/batch/svc"
            test_dir = root / "batch-console-api/target/test-classes/io/github/pinpols/batch/svc"
            main_dir.mkdir(parents=True)
            test_dir.mkdir(parents=True)

            # Repo <- Service <- Controller <- ControllerTest
            (main_dir / "FooRepo.class").write_bytes(
                make_minimal_classfile("io/github/pinpols/batch/svc/FooRepo", "java/lang/Object")
            )
            (main_dir / "FooService.class").write_bytes(
                make_minimal_classfile(
                    "io/github/pinpols/batch/svc/FooService",
                    "java/lang/Object",
                    extra_refs=["io/github/pinpols/batch/svc/FooRepo"],
                )
            )
            (test_dir / "FooServiceTest.class").write_bytes(
                make_minimal_classfile(
                    "io/github/pinpols/batch/svc/FooServiceTest",
                    "java/lang/Object",
                    extra_refs=["io/github/pinpols/batch/svc/FooService"],
                )
            )

            index = MODULE.build_reverse_index(root)
            self.assertEqual(index["version"], 1)
            self.assertEqual(index["mainClassCount"], 2)
            self.assertEqual(index["testClassCount"], 1)
            self.assertEqual(
                index["classToTests"]["io.github.pinpols.batch.svc.FooRepo"],
                ["FooServiceTest"],
            )
            self.assertEqual(
                index["classToTests"]["io.github.pinpols.batch.svc.FooService"],
                ["FooServiceTest"],
            )


if __name__ == "__main__":
    unittest.main()
