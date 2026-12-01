#!/usr/bin/env python3
"""
PGE Packager CLI (tools/pge_pack.py)

Helps developers initialize, validate, and pack Pygame projects into .zip archives
that can be transferred to Android and imported directly by the PGE emulator.

Commands:
  python tools/pge_pack.py init <project_dir> [--entry main.py]
  python tools/pge_pack.py validate <project_dir_or_zip>
  python tools/pge_pack.py pack <project_dir> [-o output.zip]
"""

from __future__ import annotations

import argparse
import os
import sys
import tempfile
import zipfile
from pathlib import Path
from typing import Iterable, List, Set

_ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(_ROOT / "runtime" / "pge_bootstrap"))

from pge_manifest import (
    EDITABLE_TXT,
    MAIN_TXT,
    PACKAGES_TXT,
    ManifestError,
    load_manifest_from_dir,
)

EXCLUDED_DIRS: Set[str] = {
    "__pycache__",
    ".git",
    ".hg",
    ".svn",
    ".venv",
    "venv",
    ".mypy_cache",
    ".pytest_cache",
    ".idea",
    ".vscode",
    "build",
    "dist",
    "node_modules",
}

EXCLUDED_EXTENSIONS: Set[str] = {".pyc", ".pyo", ".pyd"}


def cmd_init(project_dir: Path, entry: str, with_editable: bool) -> int:
    project_dir = project_dir.resolve()
    project_dir.mkdir(parents=True, exist_ok=True)

    main_txt = project_dir / MAIN_TXT
    if not main_txt.exists():
        main_txt.write_text(
            f"# PGE 主程式入口路徑（相對於專案根目錄）\n{entry}\n",
            encoding="utf-8",
        )
        print(f"[CREATE] {main_txt}")
    else:
        print(f"[EXISTS] {main_txt}")

    pkg_txt = project_dir / PACKAGES_TXT
    if not pkg_txt.exists():
        pkg_txt.write_text(
            "# 遊戲所需的 Python 套件（每行一個，# 開頭為註解）\n"
            "# pygame、numpy、pillow 已預先內建於 Android APK\n"
            "# 其他純 Python 套件（如 pyyaml、colorama）將於手機端自動從 PyPI 安裝\n"
            "pygame\n",
            encoding="utf-8",
        )
        print(f"[CREATE] {pkg_txt}")
    else:
        print(f"[EXISTS] {pkg_txt}")

    if with_editable:
        edit_txt = project_dir / EDITABLE_TXT
        if not edit_txt.exists():
            edit_txt.write_text(
                "# 允許玩家在手機上修改的檔案（相對於專案根目錄，每行一個）\n"
                "# 若不希望玩家修改任何檔案，直接刪除此檔或留空即可\n"
                "# 例如：\n"
                "# config/settings.json\n",
                encoding="utf-8",
            )
            print(f"[CREATE] {edit_txt}")
        else:
            print(f"[EXISTS] {edit_txt}")
    return 0


def _unwrap_extracted_root(temp_dir: Path) -> Path:
    if (temp_dir / MAIN_TXT).is_file():
        return temp_dir
    children = [p for p in temp_dir.iterdir() if p.name != "__MACOSX" and not p.name.startswith(".")]
    if len(children) == 1 and children[0].is_dir() and (children[0] / MAIN_TXT).is_file():
        return children[0]
    return temp_dir


def validate_target(target: Path) -> int:
    target = target.resolve()
    if target.is_file() and target.suffix.lower() == ".zip":
        with tempfile.TemporaryDirectory(prefix="pge_validate_") as tmp:
            tmp_path = Path(tmp)
            with zipfile.ZipFile(target, "r") as zf:
                for member in zf.infolist():
                    member_path = Path(member.filename)
                    if member_path.is_absolute() or ".." in member_path.parts:
                        raise ManifestError(f"Unsafe Zip-Slip path in archive: {member.filename}")
                zf.extractall(tmp_path)
            root = _unwrap_extracted_root(tmp_path)
            manifest, warnings = load_manifest_from_dir(root)
    elif target.is_dir():
        manifest, warnings = load_manifest_from_dir(target)
    else:
        raise ManifestError(f"Target not found or unsupported: {target}")

    print("=== PGE Validation Passed ===")
    print(f"  Entry script   : {manifest.entry_script}")
    if manifest.packages:
        print("  Packages       :")
        for pkg in manifest.packages:
            tag = "pre-bundled in APK" if pkg.is_prebundled else "PyPI runtime wheel"
            print(f"    - {pkg.raw} ({tag})")
    else:
        print("  Packages       : (none declared)")

    if manifest.allow_player_edit:
        print("  Editable files :")
        for rel in manifest.editable_files:
            print(f"    - {rel}")
    else:
        print("  Editable files : (disabled — no editable.txt entries)")

    for w in warnings:
        print(f"  [WARN] {w}")
    return 0


def iter_packable_files(project_dir: Path) -> Iterable[Path]:
    for root, dirs, files in os.walk(project_dir):
        dirs[:] = sorted(d for d in dirs if d not in EXCLUDED_DIRS)
        for filename in sorted(files):
            file_path = Path(root) / filename
            if file_path.suffix.lower() in EXCLUDED_EXTENSIONS:
                continue
            if filename == ".DS_Store":
                continue
            yield file_path


def pack_project(project_dir: Path, output_zip: Path) -> Path:
    project_dir = project_dir.resolve()
    output_zip = output_zip.resolve()

    # Validate before packing
    validate_target(project_dir)

    output_zip.parent.mkdir(parents=True, exist_ok=True)
    file_count = 0
    with zipfile.ZipFile(output_zip, "w", compression=zipfile.ZIP_DEFLATED, compresslevel=6) as zf:
        for file_path in iter_packable_files(project_dir):
            if file_path.resolve() == output_zip:
                continue
            arcname = file_path.relative_to(project_dir).as_posix()
            zf.write(file_path, arcname=arcname)
            file_count += 1

    size_kb = output_zip.stat().st_size / 1024.0
    print(f"\n[OK] Packed {file_count} files -> {output_zip} ({size_kb:.1f} KB)")
    print("Transfer this .zip to your Android phone and import it in the PGE app.")
    return output_zip


def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(
        prog="pge_pack.py",
        description="Initialize, validate, and pack Pygame projects into Android PGE .zip bundles.",
    )
    sub = parser.add_subparsers(dest="command", required=True)

    p_init = sub.add_parser("init", help="Generate template main.txt, packages.txt, editable.txt")
    p_init.add_argument("project_dir", type=Path, help="Target Pygame project folder")
    p_init.add_argument("--entry", default="main.py", help="Relative path to main .py script")
    p_init.add_argument(
        "--no-editable",
        action="store_true",
        help="Skip creating editable.txt (players will not be allowed to modify files)",
    )

    p_val = sub.add_parser("validate", help="Validate a project folder or .zip package")
    p_val.add_argument("target", type=Path, help="Project directory or .zip file")

    p_pack = sub.add_parser("pack", help="Validate and bundle a project folder into a .zip")
    p_pack.add_argument("project_dir", type=Path, help="Project directory to pack")
    p_pack.add_argument("-o", "--output", type=Path, default=None, help="Output .zip path")

    return parser


def main(argv: List[str] | None = None) -> int:
    args = build_parser().parse_args(argv)
    try:
        if args.command == "init":
            return cmd_init(args.project_dir, args.entry, with_editable=not args.no_editable)
        if args.command == "validate":
            return validate_target(args.target)
        if args.command == "pack":
            out = args.output or (args.project_dir.resolve().parent / f"{args.project_dir.resolve().name}.zip")
            pack_project(args.project_dir, out)
            return 0
    except ManifestError as exc:
        print(f"[ERROR] {exc}", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
