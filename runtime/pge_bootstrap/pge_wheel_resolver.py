"""
Pure-Python PyPI Wheel Resolver & Installer (Desktop & Shared Spec).

Used by tools/pge_desktop_runner.py on PC and mirrors the exact algorithm implemented
in Kotlin (PyPiPackageInstaller.kt) on Android:
  - Skips packages pre-bundled in the APK (pygame, numpy, pillow, etc.)
  - Queries PyPI JSON API (https://pypi.org/pypi/<name>/json)
  - Picks universal pure-Python wheels (*-py3-none-any.whl or *-py2.py3-none-any.whl)
  - Resolves transitive pure-Python dependencies recursively
  - Verifies SHA-256 digests before extracting into <game>/site-packages
"""

from __future__ import annotations

import hashlib
import io
import json
import re
import urllib.error
import urllib.request
import zipfile
from dataclasses import dataclass
from pathlib import Path
from typing import Callable, Dict, Iterable, List, Optional, Set, Tuple

from pge_manifest import (
    PREBUNDLED_PACKAGES,
    PackageRequirement,
    normalize_package_name,
)

PYPI_JSON_URL = "https://pypi.org/pypi/{name}/json"
PYPI_VERSION_JSON_URL = "https://pypi.org/pypi/{name}/{version}/json"

_EXACT_PIN_RE = re.compile(r"^==\s*([A-Za-z0-9_.+-]+)\s*$")
_DEP_NAME_RE = re.compile(r"^\s*([A-Za-z0-9][A-Za-z0-9._-]*)(?:\[[^\]]*\])?\s*([^;]*)(?:;(.*))?$")


class PackageInstallError(RuntimeError):
    """Raised when a package cannot be resolved or installed as a pure-Python wheel."""


@dataclass(frozen=True)
class WheelCandidate:
    package_name: str
    version: str
    filename: str
    url: str
    sha256: str
    requires_dist: Tuple[str, ...]


def is_pure_python_wheel(filename: str) -> bool:
    """Return True if a wheel filename is an architecture-independent Python 3 wheel."""
    lower = filename.lower()
    if not lower.endswith(".whl"):
        return False
    # Wheel format: {dist}-{ver}(-{build})?-{python}-{abi}-{platform}.whl
    parts = lower[:-4].split("-")
    if len(parts) < 5:
        return False
    py_tag, abi_tag, plat_tag = parts[-3], parts[-2], parts[-1]
    py_ok = "py3" in py_tag.split(".")
    abi_ok = abi_tag == "none"
    plat_ok = plat_tag == "any"
    return py_ok and abi_ok and plat_ok


def should_include_dependency(marker: Optional[str]) -> bool:
    """
    Conservative PEP 508 environment marker evaluator targeting Android/Linux Python 3.11+.
    Skips optional extras (extra == ...), Windows/macOS-only deps, and Python 2 deps.
    """
    if not marker or not marker.strip():
        return True
    m = marker.lower()
    if "extra ==" in m or "extra==" in m:
        return False
    if "win32" in m or "windows" in m or "darwin" in m or "cygwin" in m:
        if "!=" not in m:
            return False
    if "python_version <" in m or "python_version<" in m:
        # Assume Python 3.11+; reject legacy < 3.10 shims
        match = re.search(r"python_version\s*<\s*['\"](\d+)\.(\d+)['\"]", m)
        if match:
            major, minor = int(match.group(1)), int(match.group(2))
            if (major, minor) <= (3, 11):
                return False
    return True


def select_pure_wheel_from_pypi_json(
    package_name: str,
    pypi_data: Dict,
    pinned_version: Optional[str] = None,
) -> WheelCandidate:
    """Select the best pure-Python wheel from a PyPI JSON payload."""
    info = pypi_data.get("info", {})
    version = pinned_version or info.get("version", "")
    urls = pypi_data.get("urls") or pypi_data.get("releases", {}).get(version, [])
    requires_dist = tuple(info.get("requires_dist") or ())

    for entry in urls:
        if entry.get("yanked"):
            continue
        filename = entry.get("filename", "")
        if entry.get("packagetype") == "bdist_wheel" and is_pure_python_wheel(filename):
            return WheelCandidate(
                package_name=normalize_package_name(info.get("name", package_name)),
                version=version,
                filename=filename,
                url=entry["url"],
                sha256=(entry.get("digests") or {}).get("sha256", ""),
                requires_dist=requires_dist,
            )

    raise PackageInstallError(
        f"Package '{package_name}' (version {version}) has no pure-Python wheel (*-py3-none-any.whl) on PyPI. "
        "Packages with native C/C++ extensions must be pre-bundled in the Android APK build."
    )


def parse_requires_dist(requires_dist: Iterable[str]) -> List[PackageRequirement]:
    """Parse PyPI requires_dist entries into active PackageRequirement objects."""
    deps: List[PackageRequirement] = []
    for raw in requires_dist:
        match = _DEP_NAME_RE.match(raw)
        if not match:
            continue
        dep_name, spec, marker = match.group(1), (match.group(2) or "").strip(), match.group(3)
        if not should_include_dependency(marker):
            continue
        deps.append(
            PackageRequirement(
                raw=raw,
                name=dep_name,
                normalized_name=normalize_package_name(dep_name),
                specifier=spec,
            )
        )
    return deps


def _default_fetch_json(url: str) -> Dict:
    req = urllib.request.Request(url, headers={"User-Agent": "PGE-Emulator/1.0"})
    with urllib.request.urlopen(req, timeout=20) as resp:
        return json.loads(resp.read().decode("utf-8"))


def _default_fetch_bytes(url: str) -> bytes:
    req = urllib.request.Request(url, headers={"User-Agent": "PGE-Emulator/1.0"})
    with urllib.request.urlopen(req, timeout=60) as resp:
        return resp.read()


def install_requirements(
    requirements: Iterable[PackageRequirement],
    target_site_packages: Path,
    progress_cb: Optional[Callable[[str], None]] = None,
    fetch_json: Callable[[str], Dict] = _default_fetch_json,
    fetch_bytes: Callable[[str], bytes] = _default_fetch_bytes,
    prebundled: Set[str] | frozenset[str] = PREBUNDLED_PACKAGES,
) -> List[WheelCandidate]:
    """
    Resolve and extract pure-Python wheels for all requirements into target_site_packages.
    Returns the list of installed WheelCandidate objects.
    """
    target_site_packages = Path(target_site_packages)
    target_site_packages.mkdir(parents=True, exist_ok=True)

    visited: Set[str] = set()
    installed: List[WheelCandidate] = []
    queue: List[PackageRequirement] = list(requirements)

    def log(msg: str) -> None:
        if progress_cb:
            progress_cb(msg)

    while queue:
        req = queue.pop(0)
        norm = req.normalized_name
        if norm in visited:
            continue
        visited.add(norm)

        if norm in prebundled:
            log(f"[SKIP] {req.name} (pre-bundled in PGE runtime)")
            continue

        pinned_version = None
        pin_match = _EXACT_PIN_RE.match(req.specifier)
        if pin_match:
            pinned_version = pin_match.group(1)

        url = (
            PYPI_VERSION_JSON_URL.format(name=norm, version=pinned_version)
            if pinned_version
            else PYPI_JSON_URL.format(name=norm)
        )
        log(f"[QUERY] Resolving {req.raw} from PyPI...")
        try:
            pypi_data = fetch_json(url)
        except urllib.error.HTTPError as exc:
            raise PackageInstallError(f"Package '{req.name}' not found on PyPI (HTTP {exc.code}).") from exc
        except Exception as exc:
            raise PackageInstallError(f"Failed to query PyPI for '{req.name}': {exc}") from exc

        candidate = select_pure_wheel_from_pypi_json(req.name, pypi_data, pinned_version=pinned_version)
        log(f"[DOWNLOAD] {candidate.filename}")
        wheel_bytes = fetch_bytes(candidate.url)

        if candidate.sha256:
            actual_sha = hashlib.sha256(wheel_bytes).hexdigest()
            if actual_sha.lower() != candidate.sha256.lower():
                raise PackageInstallError(
                    f"SHA-256 checksum mismatch for {candidate.filename}: expected {candidate.sha256}, got {actual_sha}"
                )

        with zipfile.ZipFile(io.BytesIO(wheel_bytes)) as zf:
            for member in zf.infolist():
                member_path = Path(member.filename)
                if member_path.is_absolute() or ".." in member_path.parts:
                    raise PackageInstallError(f"Unsafe path in wheel {candidate.filename}: {member.filename}")
                zf.extract(member, target_site_packages)

        installed.append(candidate)
        for dep in parse_requires_dist(candidate.requires_dist):
            if dep.normalized_name not in visited:
                queue.append(dep)

    return installed
