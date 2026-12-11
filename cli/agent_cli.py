#!/usr/bin/env python3
"""
Mate Agent Terminal TUI (/agent) + Local Machine Bridge Daemon.

Usage:
  python agent_cli.py                   # Launch interactive /agent Terminal TUI
  python agent_cli.py bridge            # Connect Local Machine Bridge over WebSocket
  python agent_cli.py cmd "/status"     # Send single command / prompt
"""
from __future__ import annotations

import asyncio
import json
import os
import socket
import sys
from pathlib import Path
from typing import Any

import httpx
import websockets
from textual.app import App, ComposeResult
from textual.binding import Binding
from textual.containers import Horizontal, Vertical
from textual.widgets import Footer, Header, Input, RichLog, Static


DEFAULT_API_URL = os.getenv("MATE_API_URL", "http://127.0.0.1:8000").rstrip("/")


class MateTuiApp(App):
    CSS = """
    Screen { layout: vertical; background: #0b0f17; color: #e2e8f0; }
    #top-bar { height: 3; background: #111827; padding: 0 2; content-align: left middle; }
    #main-split { height: 1fr; }
    #sidebar { width: 32; background: #0f172a; border-right: solid #1e293b; padding: 1; }
    #chat-pane { width: 1fr; padding: 1; }
    #input-box { dock: bottom; margin: 0 1 1 1; }
    """

    BINDINGS = [
        Binding("ctrl+r", "refresh_state", "Refresh"),
        Binding("ctrl+q", "quit", "Quit"),
    ]

    def __init__(self, api_url: str = DEFAULT_API_URL) -> None:
        super().__init__()
        self.api_url = api_url
        self.channel_id = "chn_general"
        self.agent_id = "agt_primary"

    def compose(self) -> ComposeResult:
        yield Header(show_clock=True)
        yield Static(f"Mate Agent TUI (/agent)  |  API: {self.api_url}", id="top-bar")
        with Horizontal(id="main-split"):
            yield Static("Loading workspace...", id="sidebar")
            with Vertical(id="chat-pane"):
                yield RichLog(id="log", wrap=True, markup=True)
        yield Input(placeholder="Message Mate or enter slash command (/status, /tasks, /brief, /remember ...)", id="input-box")
        yield Footer()

    async def on_mount(self) -> None:
        await self.action_refresh_state()

    async def action_refresh_state(self) -> None:
        sidebar = self.query_one("#sidebar", Static)
        log = self.query_one("#log", RichLog)
        try:
            async with httpx.AsyncClient(timeout=10.0) as client:
                ws = (await client.get(f"{self.api_url}/api/workspace")).json()
                tasks = (await client.get(f"{self.api_url}/api/tasks")).json().get("tasks", [])
                approvals = (await client.get(f"{self.api_url}/api/approvals")).json().get("approvals", [])
            agents = ws.get("agents", [])
            channels = ws.get("channels", [])
            if agents:
                self.agent_id = agents[0]["id"]
            if channels:
                non_ev = [c for c in channels if not c.get("is_everything_feed")]
                self.channel_id = (non_ev[0] if non_ev else channels[0])["id"]
            sb_lines = [
                f"[b]Agents ({len(agents)})[/b]",
                *[f"• {a['name']} [{a['status']}]" for a in agents],
                "",
                f"[b]Active Tasks ({len(tasks)})[/b]",
                *[f"• {t['status']}: {t['title'][:22]}" for t in tasks[:5]],
                "",
                f"[b]Approvals ({len(approvals)})[/b]",
                *[f"! {ap['id']}: {ap['action_type']}" for ap in approvals[:4]],
                "",
                f"LLM: {ws.get('llm', {}).get('active_provider', 'unknown')}",
                f"Spend: ${ws.get('user', {}).get('daily_spent_usd', 0):.4f} / ${ws.get('user', {}).get('token_budget_daily', 5):.2f}",
            ]
            sidebar.update("\n".join(sb_lines))
        except Exception as exc:
            sidebar.update(f"Offline / API Error:\n{exc}")
            log.write(f"[red]Failed to connect to {self.api_url}: {exc}[/red]")

    async def on_input_submitted(self, event: Input.Submitted) -> None:
        text = event.value.strip()
        if not text:
            return
        event.input.value = ""
        log = self.query_one("#log", RichLog)
        log.write(f"[bold cyan]You:[/bold cyan] {text}")
        try:
            async with httpx.AsyncClient(timeout=30.0) as client:
                resp = await client.post(
                    f"{self.api_url}/api/messages",
                    json={"agent_id": self.agent_id, "channel_id": self.channel_id, "content": text},
                )
                data = resp.json()
            reply = data.get("reply", {}).get("content", json.dumps(data))
            log.write(f"[bold green]Mate:[/bold green] {reply}")
            await self.action_refresh_state()
        except Exception as exc:
            log.write(f"[red]Error:[/red] {exc}")


async def run_local_bridge(api_url: str, device_name: str, allowed_root: str) -> None:
    ws_url = api_url.replace("https://", "wss://").replace("http://", "ws://") + f"/ws/bridge/{device_name}"
    root = Path(allowed_root).resolve()
    print(f"[Mate Local Bridge] Connecting {device_name} -> {ws_url} (root: {root})")
    async with websockets.connect(ws_url) as ws:
        await ws.send(json.dumps({"event": "bridge_ready", "device": device_name, "root": str(root)}))
        async for raw in ws:
            try:
                cmd = json.loads(raw)
                op = cmd.get("op")
                if op == "list_dir":
                    rel = Path(cmd.get("path", ".")).name if cmd.get("path") == "." else cmd.get("path", ".")
                    target = (root / rel).resolve()
                    if not str(target).startswith(str(root)):
                        await ws.send(json.dumps({"error": "Access outside trusted root blocked"}))
                        continue
                    files = [p.name for p in target.iterdir()] if target.is_dir() else []
                    await ws.send(json.dumps({"op": "list_dir", "files": files[:100]}))
                else:
                    await ws.send(json.dumps({"ack": op}))
            except Exception as exc:
                await ws.send(json.dumps({"error": str(exc)}))


async def send_single_command(api_url: str, content: str) -> dict[str, Any]:
    async with httpx.AsyncClient(timeout=20.0) as client:
        r = await client.post(f"{api_url}/api/messages", json={"agent_id": "agt_primary", "channel_id": "chn_general", "content": content})
        r.raise_for_status()
        return r.json()


def main(argv: list[str] | None = None) -> int:
    args = argv if argv is not None else sys.argv[1:]
    if args and args[0] == "bridge":
        dev = socket.gethostname()
        root = args[1] if len(args) > 1 else os.getcwd()
        asyncio.run(run_local_bridge(DEFAULT_API_URL, dev, root))
        return 0
    if args and args[0] == "cmd" and len(args) > 1:
        res = asyncio.run(send_single_command(DEFAULT_API_URL, " ".join(args[1:])))
        print(res.get("reply", {}).get("content", json.dumps(res, indent=2)))
        return 0
    MateTuiApp(DEFAULT_API_URL).run()
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
