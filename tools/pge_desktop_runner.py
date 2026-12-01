#!/usr/bin/env python3
"""
PGE Desktop Runner (tools/pge_desktop_runner.py)

Lets you test any PGE-packaged .zip (or project folder) directly on PC using the exact
same manifest validation, PyPI pure-Python wheel installer, and runtime/pge_bootstrap/main.py
launcher used on Android.

Usage:
  python tools/pge_desktop_runner.py examples/star_dodger.zip
  python tools/pge_desktop_runner.py examples/star_dodger --install-packages
"""

from __future__ import annotations

import argparse
import shutil
import sys
import tempfile
import zipfile
from pathlib import Path

_ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(_ROOT / "runtime" / "pge_bootstrap"))

from main import run_game
from pge_manifest import MAIN_TXT, ManifestError, load_manifest_from_dir
from pge_wheel_resolver import PackageInstallError, install_requirements


def _unwrap_root(base_dir: Path) -> Path:
    if (base_dir / MAIN_TXT).is_file():
        return base_dir
    children = [p for p in base_dir.iterdir() if p.name != "__MACOSX" and not p.name.startswith(".")]
    if len(children) == 1 and children[0].is_dir() and (children[0] / MAIN_TXT).is_file():
        return children[0]
    return base_dir


def main() -> int:
    parser = argparse.ArgumentParser(description="Run a PGE .zip or project folder on desktop.")
    parser.add_argument("target", type=Path, help="Path to a PGE .zip archive or project folder")
    parser.add_argument(
        "--install-packages",
        action="store_true",
        help="Download and extract pure-Python packages from packages.txt into an isolated site-packages dir",
    )
    args = parser.parse_args()

    target = args.target.resolve()
    temp_dir = Path(tempfile.mkdtemp(prefix="pge_desktop_"))
    try:
        if target.is_file() and target.suffix.lower() == ".zip":
            extract_dir = temp_dir / "extracted"
            extract_dir.mkdir(parents=True, exist_ok=True)
            with zipfile.ZipFile(target, "r") as zf:
                zf.extractall(extract_dir)
            game_dir = _unwrap_root(extract_dir)
            game_name = target.stem
        elif target.is_dir():
            game_dir = target
            game_name = target.name
        else:
            print(f"[ERROR] Target not found: {target}", file=sys.stderr)
            return 1

        manifest, warnings = load_manifest_from_dir(game_dir)
        for w in warnings:
            print(f"[WARN] {w}")

        site_packages = temp_dir / "site-packages"
        site_packages.mkdir(parents=True, exist_ok=True)

        if args.install_packages and manifest.packages:
            print("[PGE] Installing pure-Python packages from packages.txt ...")
            install_requirements(manifest.packages, site_packages, progress_cb=print)

        log_file = temp_dir / "last_run.log"
        launch_config = {
            "game_id": "desktop-test",
            "game_name": game_name,
            "game_dir": str(game_dir),
            "entry_script": manifest.entry_script,
            "site_packages_dir": str(site_packages),
            "log_file": str(log_file),
        }
        print(f"[PGE] Launching {game_name} ({manifest.entry_script}) ...")
        exit_code = run_game(launch_config)
        if exit_code != 0:
            print(f"\n[PGE] Game exited with error code {exit_code}. Log output:\n")
            print(log_file.read_text(encoding="utf-8"))
        return exit_code
    except (ManifestError, PackageInstallError) as exc:
        print(f"[ERROR] {exc}", file=sys.stderr)
        return 1
    finally:
        shutil.rmtree(temp_dir, ignore_errors=True)


if __name__ == "__main__":
    raise SystemExit(main())
