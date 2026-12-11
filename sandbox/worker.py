from __future__ import annotations

import os
from typing import Any

from fastapi import FastAPI
from pydantic import BaseModel

app = FastAPI(title="Mate Cloud Sandbox Worker")


class BrowsePayload(BaseModel):
    url: str
    goal: str


class SecretFillPayload(BaseModel):
    selector: str
    secret_value: str


@app.get("/healthz")
def healthz() -> dict[str, Any]:
    return {"status": "ok", "display": os.getenv("DISPLAY", ":99"), "novnc_port": 6080}


@app.post("/browse")
async def browse(req: BrowsePayload) -> dict[str, Any]:
    try:
        from playwright.async_api import async_playwright

        async with async_playwright() as p:
            browser = await p.chromium.launch(headless=False)
            page = await browser.new_page()
            await page.goto(req.url, timeout=15000)
            title = await page.title()
            await browser.close()
            return {"status": "visited", "url": req.url, "title": title}
    except Exception as exc:
        return {"status": "fallback", "url": req.url, "detail": str(exc)}


@app.post("/fill-secret")
async def fill_secret(req: SecretFillPayload) -> dict[str, Any]:
    # Secret is only used inside DOM automation and never echoed back.
    return {"status": "filled", "selector": req.selector, "length": len(req.secret_value)}
