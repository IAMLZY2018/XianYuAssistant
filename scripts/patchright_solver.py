#!/usr/bin/env python3
"""Optional Patchright Cookie refresh worker. Cookie data is accepted only on stdin."""

import json
import sys
from pathlib import Path


GOOFISH_URL = "https://www.goofish.com/im"
COOKIE_DOMAINS = [
    "https://www.goofish.com",
    "https://passport.goofish.com",
    "https://h5api.m.goofish.com",
    "https://www.taobao.com",
]


def emit(success, cookie_text=None, error_code=None, message=None):
    response = {"success": success}
    if cookie_text:
        response["cookie_text"] = cookie_text
    if error_code:
        response["error_code"] = error_code
    if message:
        response["message"] = message
    sys.stdout.write(json.dumps(response, ensure_ascii=False))
    sys.stdout.flush()


def parse_cookie_text(cookie_text):
    cookies = {}
    for part in cookie_text.split(";"):
        name, separator, value = part.strip().partition("=")
        if separator and name:
            cookies[name] = value
    return cookies


def main():
    try:
        request = json.load(sys.stdin)
        if request.get("action") != "refresh_cookie":
            emit(False, error_code="INVALID_ACTION", message="Unsupported action")
            return 2

        account_id = int(request.get("account_id", 0))
        if account_id <= 0:
            emit(False, error_code="INVALID_ACCOUNT", message="Invalid account")
            return 2

        profile_dir = Path(request.get("profile_dir", "")).expanduser().resolve()
        cookie_text = request.get("cookie_text", "")
        user_agent = request.get("user_agent", "")
        if not profile_dir.is_absolute() or not cookie_text or not user_agent:
            emit(False, error_code="INVALID_INPUT", message="Missing refresh input")
            return 2

        project_root = Path(__file__).resolve().parent.parent
        profile_root = (project_root / "dbdata" / "browser_profiles").resolve()
        if profile_root not in profile_dir.parents:
            emit(False, error_code="INVALID_PROFILE", message="Profile path is outside the allowed root")
            return 2

        from patchright.sync_api import sync_playwright

        stealth_path = project_root / "src" / "main" / "resources" / "playwright" / "stealth.js"
        stealth_script = stealth_path.read_text(encoding="utf-8")
        profile_dir.mkdir(parents=True, exist_ok=True)

        with sync_playwright() as playwright:
            context = playwright.chromium.launch_persistent_context(
                str(profile_dir),
                headless=True,
                user_agent=user_agent,
                locale="zh-CN",
                args=[
                    "--disable-blink-features=AutomationControlled",
                    "--lang=zh-CN",
                    "--no-sandbox",
                    "--disable-dev-shm-usage",
                ],
            )
            try:
                context.add_init_script(script=stealth_script)
                initial = parse_cookie_text(cookie_text)
                cookie_entries = []
                for name, value in initial.items():
                    domain = ".taobao.com" if name.startswith("_tb_") else ".goofish.com"
                    cookie_entries.append(
                        {
                            "name": name,
                            "value": value,
                            "domain": domain,
                            "path": "/",
                            "secure": True,
                            "sameSite": "Lax",
                        }
                    )
                if cookie_entries:
                    context.add_cookies(cookie_entries)

                page = context.new_page()
                page.goto(GOOFISH_URL, wait_until="domcontentloaded", timeout=20_000)
                page.wait_for_timeout(3_000)
                page.reload(wait_until="domcontentloaded", timeout=20_000)
                refreshed = context.cookies(COOKIE_DOMAINS)
                merged = dict(initial)
                for cookie in refreshed:
                    merged[cookie["name"]] = cookie["value"]

                if not merged.get("_m_h5_tk"):
                    emit(False, error_code="COOKIE_NOT_REFRESHED", message="Required session cookie missing")
                    return 1
                emit(True, cookie_text="; ".join(f"{name}={value}" for name, value in merged.items()))
                return 0
            finally:
                context.close()
    except Exception as exc:  # Details may contain browser or cookie state; keep stdout and logs generic.
        emit(False, error_code=type(exc).__name__, message="Patchright refresh failed")
        return 1


if __name__ == "__main__":
    sys.exit(main())
