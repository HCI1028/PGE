"""
Star Dodger — Sample Pygame Game for PGE (Android Pygame Emulator).

Demonstrates:
  - Running from a nested entrypoint (main.txt -> src/game.py)
  - Reading player-editable configuration files listed in editable.txt:
      * config/settings.json
      * config/welcome.txt
  - Supporting BOTH virtual gamepad / keyboard (Arrow keys, WASD, Space, Enter, Esc)
    AND direct touch / mouse dragging on Android!
"""

from __future__ import annotations

import json
import random
import sys
from pathlib import Path

import pygame

GAME_ROOT = Path.cwd()
SETTINGS_PATH = GAME_ROOT / "config" / "settings.json"
WELCOME_PATH = GAME_ROOT / "config" / "welcome.txt"


def load_settings() -> dict:
    defaults = {
        "title": "Star Dodger",
        "ship_speed": 420,
        "meteor_base_speed": 210,
        "spawn_interval_sec": 0.65,
        "max_lives": 3,
        "ship_color": [56, 189, 248],
        "meteor_color": [248, 113, 113],
        "bg_color": [12, 18, 34],
    }
    if SETTINGS_PATH.is_file():
        try:
            loaded = json.loads(SETTINGS_PATH.read_text(encoding="utf-8"))
            if isinstance(loaded, dict):
                defaults.update(loaded)
        except Exception as exc:
            print(f"[StarDodger] Invalid settings.json, falling back to defaults: {exc}")
    return defaults


def load_welcome_banner() -> str:
    if WELCOME_PATH.is_file():
        return WELCOME_PATH.read_text(encoding="utf-8").strip()
    return "Dodge the meteors!"


def main() -> None:
    cfg = load_settings()
    welcome_msg = load_welcome_banner()

    pygame.init()
    info = pygame.display.Info()
    # Use native display size on Android, or 960x540 window on desktop
    if info.current_w > 0 and info.current_h > 0 and ("android" in sys.modules or "ANDROID_PRIVATE" in __import__("os").environ):
        width, height = info.current_w, info.current_h
        screen = pygame.display.set_mode((width, height))
    else:
        width, height = 960, 540
        screen = pygame.display.set_mode((width, height), pygame.RESIZABLE)

    pygame.display.set_caption(str(cfg["title"]))
    clock = pygame.time.Clock()
    font_lg = pygame.font.Font(None, 48)
    font_sm = pygame.font.Font(None, 28)

    bg_color = tuple(cfg["bg_color"])
    ship_color = tuple(cfg["ship_color"])
    meteor_color = tuple(cfg["meteor_color"])
    ship_speed = float(cfg["ship_speed"])
    meteor_base_speed = float(cfg["meteor_base_speed"])
    spawn_interval = max(0.15, float(cfg["spawn_interval_sec"]))
    max_lives = max(1, int(cfg["max_lives"]))

    stars = [(random.randint(0, width), random.randint(0, height), random.randint(1, 3)) for _ in range(70)]

    def reset_state():
        return {
            "ship": pygame.Rect(width // 2 - 24, height - 96, 48, 48),
            "meteors": [],
            "spawn_timer": 0.0,
            "score": 0.0,
            "lives": max_lives,
            "game_over": False,
        }

    state = reset_state()
    pointer_target_x = None
    running = True

    while running:
        dt = min(clock.tick(60) / 1000.0, 0.05)

        for event in pygame.event.get():
            if event.type == pygame.QUIT:
                running = False
            elif event.type == pygame.VIDEORESIZE:
                width, height = event.w, event.h
                screen = pygame.display.set_mode((width, height), pygame.RESIZABLE)
                state["ship"].clamp_ip(screen.get_rect())
            elif event.type == pygame.KEYDOWN:
                if event.key in (pygame.K_ESCAPE, getattr(pygame, "K_AC_BACK", -1)):
                    running = False
                elif state["game_over"] and event.key in (pygame.K_SPACE, pygame.K_RETURN, pygame.K_z):
                    state = reset_state()
            elif event.type == pygame.MOUSEBUTTONDOWN:
                if state["game_over"]:
                    state = reset_state()
                else:
                    pointer_target_x = event.pos[0]
            elif event.type == pygame.MOUSEMOTION and pygame.mouse.get_pressed()[0]:
                pointer_target_x = event.pos[0]
            elif event.type == pygame.MOUSEBUTTONUP:
                pointer_target_x = None

        keys = pygame.key.get_pressed()
        if not state["game_over"]:
            dx = 0.0
            dy = 0.0
            if keys[pygame.K_LEFT] or keys[pygame.K_a]:
                dx -= 1.0
            if keys[pygame.K_RIGHT] or keys[pygame.K_d]:
                dx += 1.0
            if keys[pygame.K_UP] or keys[pygame.K_w]:
                dy -= 1.0
            if keys[pygame.K_DOWN] or keys[pygame.K_s]:
                dy += 1.0

            ship = state["ship"]
            if dx != 0.0 or dy != 0.0:
                ship.x += int(dx * ship_speed * dt)
                ship.y += int(dy * ship_speed * dt)
            elif pointer_target_x is not None:
                diff = pointer_target_x - ship.centerx
                step = max(-ship_speed * dt, min(ship_speed * dt, diff))
                ship.x += int(step)

            ship.clamp_ip(pygame.Rect(0, 0, width, height))

            state["score"] += dt * 10.0
            state["spawn_timer"] += dt
            if state["spawn_timer"] >= spawn_interval:
                state["spawn_timer"] = 0.0
                radius = random.randint(16, 34)
                mx = random.randint(radius, max(radius, width - radius))
                speed = meteor_base_speed + state["score"] * 0.8 + random.uniform(0, 90)
                state["meteors"].append([float(mx), float(-radius), float(radius), float(speed)])

            remaining = []
            for meteor in state["meteors"]:
                meteor[1] += meteor[3] * dt
                m_rect = pygame.Rect(
                    int(meteor[0] - meteor[2]),
                    int(meteor[1] - meteor[2]),
                    int(meteor[2] * 2),
                    int(meteor[2] * 2),
                )
                if ship.colliderect(m_rect):
                    state["lives"] -= 1
                    if state["lives"] <= 0:
                        state["game_over"] = True
                elif meteor[1] - meteor[2] <= height + 20:
                    remaining.append(meteor)
            state["meteors"] = remaining

        # Render frame
        screen.fill(bg_color)
        for i, (sx, sy, sr) in enumerate(stars):
            sy = (sy + int(45 * dt * sr)) % height
            stars[i] = (sx, sy, sr)
            pygame.draw.circle(screen, (148, 163, 184), (sx, sy), sr)

        # Draw ship triangle
        ship = state["ship"]
        pts = [
            (ship.centerx, ship.top),
            (ship.left, ship.bottom),
            (ship.right, ship.bottom),
        ]
        pygame.draw.polygon(screen, ship_color, pts)

        for mx, my, mr, _ in state["meteors"]:
            pygame.draw.circle(screen, meteor_color, (int(mx), int(my)), int(mr))

        hud = font_sm.render(
            f"Score: {int(state['score'])}   Lives: {state['lives']}   |   {welcome_msg}",
            True,
            (241, 245, 249),
        )
        screen.blit(hud, (16, 16))

        if state["game_over"]:
            overlay = pygame.Surface((width, height), pygame.SRCALPHA)
            overlay.fill((0, 0, 0, 150))
            screen.blit(overlay, (0, 0))
            title_surf = font_lg.render(f"GAME OVER  —  Score: {int(state['score'])}", True, (248, 250, 252))
            hint_surf = font_sm.render("Press SPACE / ENTER / Z or Tap to Restart", True, (56, 189, 248))
            screen.blit(title_surf, title_surf.get_rect(center=(width // 2, height // 2 - 24)))
            screen.blit(hint_surf, hint_surf.get_rect(center=(width // 2, height // 2 + 28)))

        pygame.display.flip()

    pygame.quit()


if __name__ == "__main__":
    main()
