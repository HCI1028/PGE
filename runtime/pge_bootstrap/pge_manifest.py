"""
PGE (Pygame Emulator) Manifest Parser & Validator.

Shared specification for the three optional/required root .txt files inside a PGE .zip package:
  1. main.txt      (Required) Relative path to the Python entrypoint script (e.g. src/main.py)
  2. packages.txt  (Optional) One pip package specifier per line (e.g. pyyaml>=6.0)
  3. editable.txt  (Optional) Relative paths of files the player is allowed to edit
"""

from __future__ import annotations

import os
import posixpath
import re
from dataclasses import dataclass, field
from pathlib import Path
from typing import Iterable, List, Optional, Tuple

MAIN_TXT = "main.txt"
PACKAGES_TXT = "packages.txt"
EDITABLE_TXT = "editable.txt"

# Packages pre-compiled with native C extensions inside the Android APK via python-for-android
PREBUNDLED_PACKAGES = frozenset(
    {
        "pygame",
        "pygame-ce",
        "numpy",
        "pillow",
        "pil",
        "certifi",
        "charset-normalizer",
        "idna",
        "urllib3",
        "six",
        "pyjnius",
        "android",
    }
)

_PKG_NAME_RE = re.compile(r"^\s*([A-Za-z0-9][A-Za-z0-9._-]*)\s*(.*)$")


class ManifestError(ValueError):
    """Raised when a PGE game package manifest is invalid or unsafe."""


@dataclass(frozen=True)
class PackageRequirement:
    raw: str
    name: str
    normalized_name: str
    specifier: str = ""

    @property
    def is_prebundled(self) -> bool:
        return self.normalized_name in PREBUNDLED_PACKAGES


@dataclass(frozen=True)
class GameManifest:
    entry_script: str
    packages: List[PackageRequirement] = field(default_factory=list)
    editable_files: List[str] = field(default_factory=list)

    @property
    def allow_player_edit(self) -> bool:
        return len(self.editable_files) > 0


def normalize_package_name(name: str) -> str:
    """PEP 503 package name normalization."""
    return re.sub(r"[-_.]+", "-", name.strip()).lower()


def sanitize_relative_path(raw_path: str, field_name: str) -> str:
    """
    Normalize a manifest path to clean POSIX relative form and reject
    absolute paths, drive letters, null bytes, or '..' traversal escapes.
    """
    cleaned = raw_path.strip().replace("\\", "/")
    if not cleaned:
        raise ManifestError(f"{field_name} contains an empty path.")
    if "\x00" in cleaned:
        raise ManifestError(f"{field_name} contains an illegal null byte.")
    if cleaned.startswith("/") or re.match(r"^[A-Za-z]:", cleaned):
        raise ManifestError(f"{field_name} must be a relative path, got: {raw_path!r}")

    normalized = posixpath.normpath(cleaned)
    if normalized in (".", "..") or normalized.startswith("../") or "/../" in normalized:
        raise ManifestError(f"{field_name} attempts path traversal outside game root: {raw_path!r}")
    return normalized


def _iter_meaningful_lines(text: str) -> Iterable[str]:
    # Strip UTF-8 BOM if created by Windows Notepad
    if text.startswith("\ufeff"):
        text = text[1:]
    for line in text.splitlines():
        stripped = line.strip()
        if not stripped or stripped.startswith("#"):
            continue
        yield stripped


def parse_main_txt(content: str) -> str:
    """Parse main.txt and return the normalized relative path to the entrypoint .py file."""
    lines = list(_iter_meaningful_lines(content))
    if not lines:
        raise ManifestError("main.txt is empty. Specify the relative path to your main Python file (e.g. main.py).")
    entry = sanitize_relative_path(lines[0], MAIN_TXT)
    if not entry.lower().endswith(".py"):
        raise ManifestError(f"main.txt must point to a .py file, got: {entry!r}")
    return entry


def parse_packages_txt(content: str) -> List[PackageRequirement]:
    """Parse packages.txt into normalized package requirements."""
    results: List[PackageRequirement] = []
    seen = set()
    for line in _iter_meaningful_lines(content):
        # Strip inline comments preceded by whitespace
        line_no_comment = re.split(r"\s+#", line, maxsplit=1)[0].strip()
        if not line_no_comment:
            continue
        match = _PKG_NAME_RE.match(line_no_comment)
        if not match:
            raise ManifestError(f"Invalid package specifier in packages.txt: {line!r}")
        name = match.group(1)
        spec = match.group(2).strip()
        norm = normalize_package_name(name)
        if norm in seen:
            continue
        seen.add(norm)
        results.append(
            PackageRequirement(
                raw=line_no_comment,
                name=name,
                normalized_name=norm,
                specifier=spec,
            )
        )
    return results


def parse_editable_txt(content: str) -> List[str]:
    """Parse editable.txt into a deduplicated list of safe relative file paths."""
    results: List[str] = []
    seen = set()
    for line in _iter_meaningful_lines(content):
        rel_path = sanitize_relative_path(line, EDITABLE_TXT)
        if rel_path not in seen:
            seen.add(rel_path)
            results.append(rel_path)
    return results


def load_manifest_from_dir(game_dir: Path) -> Tuple[GameManifest, List[str]]:
    """
    Load and validate a PGE manifest from an extracted project directory.
    Returns (manifest, warnings).
    Raises ManifestError on fatal issues.
    """
    game_dir = Path(game_dir).resolve()
    warnings: List[str] = []

    main_file = game_dir / MAIN_TXT
    if not main_file.is_file():
        raise ManifestError(
            f"Missing required {MAIN_TXT} in project root ({game_dir}). "
            f"Create {MAIN_TXT} containing the relative path to your main .py file."
        )

    entry_script = parse_main_txt(main_file.read_text(encoding="utf-8"))
    resolved_entry = (game_dir / entry_script).resolve()
    if not _is_within(resolved_entry, game_dir):
        raise ManifestError(f"Entry script escapes project root: {entry_script}")
    if not resolved_entry.is_file():
        raise ManifestError(f"Entry script listed in {MAIN_TXT} does not exist: {entry_script}")

    packages: List[PackageRequirement] = []
    packages_file = game_dir / PACKAGES_TXT
    if packages_file.is_file():
        packages = parse_packages_txt(packages_file.read_text(encoding="utf-8"))
    else:
        warnings.append(f"{PACKAGES_TXT} not found; only pre-bundled packages (pygame, numpy, pillow) will be used.")

    editable_files: List[str] = []
    editable_file = game_dir / EDITABLE_TXT
    if editable_file.is_file():
        editable_files = parse_editable_txt(editable_file.read_text(encoding="utf-8"))
        for rel in editable_files:
            resolved_edit = (game_dir / rel).resolve()
            if not _is_within(resolved_edit, game_dir):
                raise ManifestError(f"Editable file escapes project root: {rel}")
            if not resolved_edit.is_file():
                raise ManifestError(f"Editable file listed in {EDITABLE_TXT} does not exist: {rel}")

    return GameManifest(
        entry_script=entry_script,
        packages=packages,
        editable_files=editable_files,
    ), warnings


def _is_within(child: Path, parent: Path) -> bool:
    try:
        child.relative_to(parent)
        return True
    except ValueError:
        return False
