"""
PGE (Pygame Emulator) Python Runtime Bootstrapper.

This file is the single entrypoint executed by python-for-android's SDL2 bootstrap
(and also reused by tools/pge_desktop_runner.py on PC for parity testing).

Launch protocol:
  Kotlin GamePlayerActivity writes a JSON file at:
    - Env var PGE_LAUNCH_CONFIG, OR
    - <app_files_dir>/pge_launch.json (resolved relative to current working dir / ANDROID_PRIVATE)

  Launch JSON schema:
    {
      "game_id": "abc123",
      "game_name": "Star Dodger",
      "game_dir": "/data/user/0/com.pge.emulator/files/games/abc123/content",
      "entry_script": "src/game.py",
      "site_packages_dir": "/data/user/0/com.pge.emulator/files/games/abc123/site-packages",
      "log_file": "/data/user/0/com.pge.emulator/files/games/abc123/last_run.log"
    }
"""

from __future__ import annotations

import datetime
import io
import json
import os
import runpy
import sys
import traceback
from pathlib import Path
from typing import Any, Dict, Optional

# Ensure sibling modules in pge_bootstrap are importable
_BOOTSTRAP_DIR = Path(__file__).resolve().parent
if str(_BOOTSTRAP_DIR) not in sys.path:
    sys.path.insert(0, str(_BOOTSTRAP_DIR))

from pge_compat import configure_runtime_environment, safe_quit_pygame


class _TeeStream(io.TextIOBase):
    """Mirrors writes to both the original stdout/stderr and the per-game log file."""

    def __init__(self, original, log_fp) -> None:
        self._original = original
        self._log_fp = log_fp

    def write(self, data: str) -> int:
        if self._original is not None:
            try:
                self._original.write(data)
                self._original.flush()
            except Exception:
                pass
        if self._log_fp is not None:
            try:
                self._log_fp.write(data)
                self._log_fp.flush()
            except Exception:
                pass
        return len(data)

    def flush(self) -> None:
        for stream in (self._original, self._log_fp):
            if stream is not None:
                try:
                    stream.flush()
                except Exception:
                    pass

    @property
    def encoding(self) -> str:
        return getattr(self._original, "encoding", "utf-8") or "utf-8"


def find_launch_config_path() -> Optional[Path]:
    """Locate pge_launch.json via environment variable or standard Android internal paths."""
    env_path = os.environ.get("PGE_LAUNCH_CONFIG")
    if env_path:
        p = Path(env_path)
        if p.is_file():
            return p

    candidates = []
    android_private = os.environ.get("ANDROID_PRIVATE")
    if android_private:
        private_path = Path(android_private)
        candidates.append(private_path / "pge_launch.json")
        candidates.append(private_path.parent / "pge_launch.json")

    cwd = Path.cwd()
    candidates.append(cwd / "pge_launch.json")
    candidates.append(cwd.parent / "pge_launch.json")
    candidates.append(_BOOTSTRAP_DIR / "pge_launch.json")

    for candidate in candidates:
        if candidate.is_file():
            return candidate
    return None


def load_launch_config(config_path: Optional[Path] = None) -> Dict[str, Any]:
    path = config_path or find_launch_config_path()
    if path is None or not path.is_file():
        raise FileNotFoundError(
            "PGE launch configuration (pge_launch.json) was not found. "
            "Launch a game from the PGE Launcher UI or pass PGE_LAUNCH_CONFIG."
        )
    with path.open("r", encoding="utf-8") as fp:
        data = json.load(fp)
    for required_key in ("game_dir", "entry_script"):
        if not data.get(required_key):
            raise ValueError(f"Launch config missing required field: {required_key}")
    return data


def run_game(launch_config: Dict[str, Any]) -> int:
    """
    Execute the target Pygame game script inside an isolated working directory
    with stdout/stderr log capture and graceful exit handling.
    Returns 0 on normal exit, non-zero on unhandled exception.
    """
    game_dir = Path(launch_config["game_dir"]).resolve()
    entry_rel = str(launch_config["entry_script"])
    entry_path = (game_dir / entry_rel).resolve()

    try:
        entry_path.relative_to(game_dir)
    except ValueError as exc:
        raise ValueError(f"Refusing to execute script outside game directory: {entry_rel}") from exc

    if not entry_path.is_file():
        raise FileNotFoundError(f"Game entry script not found: {entry_path}")

    log_path_str = launch_config.get("log_file")
    log_path = Path(log_path_str) if log_path_str else (game_dir.parent / "last_run.log")
    log_path.parent.mkdir(parents=True, exist_ok=True)

    orig_stdout, orig_stderr = sys.stdout, sys.stderr
    orig_cwd = Path.cwd()
    orig_argv = list(sys.argv)
    exit_code = 0

    with log_path.open("w", encoding="utf-8") as log_fp:
        ts = datetime.datetime.now().isoformat(timespec="seconds")
        log_fp.write(f"=== PGE Launch [{ts}] ===\n")
        log_fp.write(f"Game: {launch_config.get('game_name', game_dir.name)}\n")
        log_fp.write(f"Entry: {entry_rel}\n")
        log_fp.write(f"Python: {sys.version.splitlines()[0]}\n")
        log_fp.write("=" * 40 + "\n")
        log_fp.flush()

        sys.stdout = _TeeStream(orig_stdout, log_fp)
        sys.stderr = _TeeStream(orig_stderr, log_fp)
        try:
            configure_runtime_environment(launch_config)
            os.chdir(game_dir)
            sys.argv = [str(entry_path)]
            runpy.run_path(str(entry_path), run_name="__main__")
        except SystemExit as exc:
            code = exc.code
            if code is None or code == 0:
                exit_code = 0
            elif isinstance(code, int):
                exit_code = code
                log_fp.write(f"\n[PGE] Game exited with code {code}\n")
            else:
                exit_code = 1
                log_fp.write(f"\n[PGE] Game exited with message: {code}\n")
        except BaseException:
            exit_code = 1
            log_fp.write("\n[PGE] Unhandled exception in game:\n")
            traceback.print_exc(file=sys.stderr)
        finally:
            safe_quit_pygame()
            try:
                os.chdir(orig_cwd)
            except Exception:
                pass
            sys.argv = orig_argv
            sys.stdout = orig_stdout
            sys.stderr = orig_stderr
            log_fp.write(f"\n=== PGE Exit (code={exit_code}) ===\n")
            log_fp.flush()

    return exit_code


def main() -> int:
    try:
        config = load_launch_config()
        return run_game(config)
    except Exception:
        traceback.print_exc()
        return 1


if __name__ == "__main__":
    raise SystemExit(main())
