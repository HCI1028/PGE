"""
Automated unit & integration tests for PGE core manifest parsing, wheel resolution,
ZIP packaging/validation, and Python runtime bootstrap execution.
"""

from __future__ import annotations

import hashlib
import io
import json
import sys
import tempfile
import unittest
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / "runtime" / "pge_bootstrap"))
sys.path.insert(0, str(ROOT / "tools"))

from main import run_game
from pge_manifest import (
    ManifestError,
    load_manifest_from_dir,
    parse_editable_txt,
    parse_main_txt,
    parse_packages_txt,
)
from pge_pack import pack_project, validate_target
from pge_wheel_resolver import (
    PackageInstallError,
    install_requirements,
    is_pure_python_wheel,
    select_pure_wheel_from_pypi_json,
    should_include_dependency,
)


def _build_dummy_wheel(module_name: str, code: str) -> bytes:
    buf = io.BytesIO()
    with zipfile.ZipFile(buf, "w", zipfile.ZIP_DEFLATED) as zf:
        zf.writestr(f"{module_name}/__init__.py", code)
        zf.writestr(f"{module_name}-1.0.0.dist-info/METADATA", f"Name: {module_name}\nVersion: 1.0.0\n")
    return buf.getvalue()


class TestManifestParser(unittest.TestCase):
    def test_parse_main_txt_handles_bom_comments_and_backslashes(self) -> None:
        raw = "\ufeff# comment\n\n  src\\game.py  \n# trailing\n"
        self.assertEqual(parse_main_txt(raw), "src/game.py")

    def test_parse_main_txt_rejects_non_py_and_traversal(self) -> None:
        with self.assertRaises(ManifestError):
            parse_main_txt("src/not_python.txt")
        with self.assertRaises(ManifestError):
            parse_main_txt("../escape.py")
        with self.assertRaises(ManifestError):
            parse_main_txt("C:/abs/main.py")
        with self.assertRaises(ManifestError):
            parse_main_txt("# only comments\n\n")

    def test_parse_packages_txt_normalizes_and_flags_prebundled(self) -> None:
        raw = """
        # core
        PyGame >= 2.5
        Pillow
        My_Pure.Pkg==1.2.3  # inline comment
        my-pure-pkg>=1.0
        """
        pkgs = parse_packages_txt(raw)
        self.assertEqual(len(pkgs), 3)
        self.assertTrue(pkgs[0].is_prebundled)
        self.assertEqual(pkgs[0].normalized_name, "pygame")
        self.assertTrue(pkgs[1].is_prebundled)
        self.assertFalse(pkgs[2].is_prebundled)
        self.assertEqual(pkgs[2].normalized_name, "my-pure-pkg")
        self.assertEqual(pkgs[2].specifier, "==1.2.3")

    def test_parse_editable_txt_deduplicates_and_blocks_escape(self) -> None:
        raw = "\nconfig\\settings.json\nconfig/settings.json\ndata/level1.txt\n"
        self.assertEqual(parse_editable_txt(raw), ["config/settings.json", "data/level1.txt"])
        with self.assertRaises(ManifestError):
            parse_editable_txt("../../etc/passwd")

    def test_optional_editable_txt_omitted_disables_player_edit(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            root = Path(tmp)
            (root / "main.txt").write_text("main.py\n", encoding="utf-8")
            (root / "main.py").write_text("print('hi')\n", encoding="utf-8")
            manifest, warnings = load_manifest_from_dir(root)
            self.assertEqual(manifest.entry_script, "main.py")
            self.assertFalse(manifest.allow_player_edit)
            self.assertEqual(manifest.editable_files, [])
            self.assertTrue(any("packages.txt" in w for w in warnings))


class TestWheelResolver(unittest.TestCase):
    def test_pure_wheel_tag_detection(self) -> None:
        self.assertTrue(is_pure_python_wheel("colorama-0.4.6-py2.py3-none-any.whl"))
        self.assertTrue(is_pure_python_wheel("pyyaml-6.0.2-py3-none-any.whl"))
        self.assertFalse(is_pure_python_wheel("numpy-1.26.4-cp311-cp311-manylinux_2_17_x86_64.whl"))
        self.assertFalse(is_pure_python_wheel("foo-1.0.tar.gz"))

    def test_marker_filtering(self) -> None:
        self.assertTrue(should_include_dependency(None))
        self.assertFalse(should_include_dependency("extra == 'dev'"))
        self.assertFalse(should_include_dependency("sys_platform == 'win32'"))
        self.assertFalse(should_include_dependency("python_version < '3.8'"))
        self.assertTrue(should_include_dependency("sys_platform != 'win32'"))

    def test_install_requirements_resolves_transitive_pure_wheels(self) -> None:
        wheel_a = _build_dummy_wheel("alpha_pkg", "VALUE = 40\n")
        wheel_b = _build_dummy_wheel("beta_pkg", "import alpha_pkg\nRESULT = alpha_pkg.VALUE + 2\n")
        sha_a = hashlib.sha256(wheel_a).hexdigest()
        sha_b = hashlib.sha256(wheel_b).hexdigest()

        fake_pypi = {
            "https://pypi.org/pypi/beta-pkg/json": {
                "info": {
                    "name": "beta-pkg",
                    "version": "1.0.0",
                    "requires_dist": ["alpha-pkg>=1.0", "pytest; extra == 'test'"],
                },
                "urls": [
                    {
                        "filename": "beta_pkg-1.0.0-py3-none-any.whl",
                        "packagetype": "bdist_wheel",
                        "url": "https://files.example/beta.whl",
                        "digests": {"sha256": sha_b},
                    }
                ],
            },
            "https://pypi.org/pypi/alpha-pkg/json": {
                "info": {"name": "alpha-pkg", "version": "1.0.0", "requires_dist": []},
                "urls": [
                    {
                        "filename": "alpha_pkg-1.0.0-py3-none-any.whl",
                        "packagetype": "bdist_wheel",
                        "url": "https://files.example/alpha.whl",
                        "digests": {"sha256": sha_a},
                    }
                ],
            },
        }
        fake_bytes = {
            "https://files.example/alpha.whl": wheel_a,
            "https://files.example/beta.whl": wheel_b,
        }

        reqs = parse_packages_txt("pygame\nbeta-pkg\n")
        with tempfile.TemporaryDirectory() as tmp:
            site_dir = Path(tmp) / "site-packages"
            installed = install_requirements(
                reqs,
                site_dir,
                fetch_json=lambda u: fake_pypi[u],
                fetch_bytes=lambda u: fake_bytes[u],
            )
            self.assertEqual([w.package_name for w in installed], ["beta-pkg", "alpha-pkg"])
            self.assertTrue((site_dir / "alpha_pkg" / "__init__.py").is_file())
            self.assertTrue((site_dir / "beta_pkg" / "__init__.py").is_file())

    def test_native_only_package_raises_clear_error(self) -> None:
        native_only = {
            "info": {"name": "native-mod", "version": "2.0.0"},
            "urls": [
                {
                    "filename": "native_mod-2.0.0-cp311-cp311-win_amd64.whl",
                    "packagetype": "bdist_wheel",
                    "url": "https://files.example/native.whl",
                    "digests": {"sha256": "abc"},
                }
            ],
        }
        with self.assertRaises(PackageInstallError):
            select_pure_wheel_from_pypi_json("native-mod", native_only)


class TestPackagerAndBootstrapRunner(unittest.TestCase):
    def test_pack_and_validate_star_dodger_example(self) -> None:
        example_dir = ROOT / "examples" / "star_dodger"
        self.assertEqual(validate_target(example_dir), 0)
        with tempfile.TemporaryDirectory() as tmp:
            out_zip = Path(tmp) / "star_dodger_test.zip"
            pack_project(example_dir, out_zip)
            self.assertTrue(out_zip.is_file())
            self.assertEqual(validate_target(out_zip), 0)

    def test_validate_single_folder_wrapped_zip(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            zpath = Path(tmp) / "wrapped.zip"
            with zipfile.ZipFile(zpath, "w") as zf:
                zf.writestr("MyWrappedGame/main.txt", "app.py\n")
                zf.writestr("MyWrappedGame/app.py", "print('ok')\n")
            self.assertEqual(validate_target(zpath), 0)

    def test_bootstrap_executes_game_with_site_packages_and_captures_logs(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            base = Path(tmp)
            game_dir = base / "content"
            site_dir = base / "site-packages"
            (game_dir / "src").mkdir(parents=True)
            (site_dir / "custom_helper").mkdir(parents=True)

            (site_dir / "custom_helper" / "__init__.py").write_text(
                "def greeting(): return 'HELLO_FROM_SITE_PACKAGES'\n",
                encoding="utf-8",
            )
            (game_dir / "data.txt").write_text("CWD_OK", encoding="utf-8")
            (game_dir / "src" / "entry.py").write_text(
                "import pathlib, custom_helper\n"
                "print(custom_helper.greeting(), pathlib.Path('data.txt').read_text())\n",
                encoding="utf-8",
            )

            log_file = base / "last_run.log"
            code = run_game(
                {
                    "game_id": "test1",
                    "game_name": "UnitTestGame",
                    "game_dir": str(game_dir),
                    "entry_script": "src/entry.py",
                    "site_packages_dir": str(site_dir),
                    "log_file": str(log_file),
                }
            )
            self.assertEqual(code, 0)
            log_text = log_file.read_text(encoding="utf-8")
            self.assertIn("HELLO_FROM_SITE_PACKAGES CWD_OK", log_text)
            self.assertIn("PGE Exit (code=0)", log_text)

    def test_bootstrap_captures_crash_traceback(self) -> None:
        with tempfile.TemporaryDirectory() as tmp:
            base = Path(tmp)
            game_dir = base / "content"
            game_dir.mkdir(parents=True)
            (game_dir / "boom.py").write_text("raise RuntimeError('IntentionalTestBoom')\n", encoding="utf-8")

            log_file = base / "crash.log"
            code = run_game(
                {
                    "game_id": "crash1",
                    "game_name": "CrashGame",
                    "game_dir": str(game_dir),
                    "entry_script": "boom.py",
                    "log_file": str(log_file),
                }
            )
            self.assertNotEqual(code, 0)
            log_text = log_file.read_text(encoding="utf-8")
            self.assertIn("RuntimeError: IntentionalTestBoom", log_text)


if __name__ == "__main__":
    unittest.main()
