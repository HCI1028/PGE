"""
Android / Desktop compatibility helpers for Pygame games running inside PGE.
"""

from __future__ import annotations

import os
import sys
from pathlib import Path
from typing import Dict, Any


def configure_runtime_environment(launch_config: Dict[str, Any]) -> None:
    """Configure environment variables and SDL2 hints before running user game code."""
    game_dir = str(launch_config["game_dir"])
    site_packages = str(launch_config.get("site_packages_dir", ""))

    os.environ["PGE_RUNTIME"] = "1"
    os.environ["PGE_GAME_ID"] = str(launch_config.get("game_id", ""))
    os.environ["PGE_GAME_NAME"] = str(launch_config.get("game_name", ""))
    os.environ["PGE_GAME_DIR"] = game_dir
    os.environ["PGE_ENTRY_SCRIPT"] = str(launch_config["entry_script"])

    # Let Pygame games trap Android's back button via pygame.K_AC_BACK / K_ESCAPE
    os.environ.setdefault("SDL_ANDROID_TRAP_BACK_BUTTON", "1")
    # Ensure touch events also synthesize mouse clicks for PC Pygame games
    os.environ.setdefault("SDL_TOUCH_MOUSE_EVENTS", "1")
    os.environ.setdefault("SDL_MOUSE_TOUCH_EVENTS", "0")

    # Prepend per-game site-packages and game root onto sys.path
    insert_paths = []
    if site_packages and Path(site_packages).is_dir():
        insert_paths.append(site_packages)
    insert_paths.append(game_dir)

    entry_parent = str((Path(game_dir) / launch_config["entry_script"]).resolve().parent)
    if entry_parent not in insert_paths:
        insert_paths.append(entry_parent)

    for path in reversed(insert_paths):
        if path in sys.path:
            sys.path.remove(path)
        sys.path.insert(0, path)


def safe_quit_pygame() -> None:
    """Best-effort Pygame shutdown to release audio and SDL surfaces cleanly."""
    try:
        pygame = sys.modules.get("pygame")
        if pygame is not None and hasattr(pygame, "quit"):
            pygame.quit()
    except Exception:
        pass
