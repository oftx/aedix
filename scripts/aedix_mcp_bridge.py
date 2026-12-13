#!/usr/bin/env python3
"""
Zero-dependency stdio <-> HTTP MCP bridge for Aedix.

Allows any MCP client that uses local stdio servers to talk directly
to Aedix's embedded HTTP MCP server running inside Minecraft.

Usage:
    python3 scripts/aedix_mcp_bridge.py
"""

import argparse
import http.client
import json
import os
import sys


def parse_args() -> argparse.Namespace:
    parser = argparse.ArgumentParser(description="Aedix stdio <-> HTTP MCP bridge")
    parser.add_argument(
        "--host",
        default=os.environ.get("AEDIX_MCP_HOST", "127.0.0.1"),
        help="Aedix MCP host (default: 127.0.0.1)",
    )
    parser.add_argument(
        "--port",
        type=int,
        default=int(os.environ.get("AEDIX_MCP_PORT", "25575")),
        help="Aedix MCP port (default: 25575)",
    )
    parser.add_argument(
        "--path",
        default=os.environ.get("AEDIX_MCP_PATH", "/mcp"),
        help="Aedix MCP endpoint path (default: /mcp)",
    )
    parser.add_argument(
        "--token",
        default=os.environ.get("AEDIX_MCP_TOKEN", ""),
        help="Optional Bearer token when /aedix mcp auth is enabled",
    )
    parser.add_argument(
        "--timeout",
        type=float,
        default=float(os.environ.get("AEDIX_MCP_TIMEOUT", "60")),
        help="HTTP request timeout in seconds (default: 60)",
    )
    return parser.parse_args()


def write_stdout_json(obj: object) -> None:
    line = json.dumps(obj, ensure_ascii=False, separators=(",", ":"))
    sys.stdout.write(line + "\n")
    sys.stdout.flush()


def jsonrpc_error(req_id: object, code: int, message: str) -> dict:
    return {
        "jsonrpc": "2.0",
        "id": req_id,
        "error": {
            "code": code,
            "message": message,
        },
    }


def forward_to_aedix(
    host: str,
    port: int,
    path: str,
    raw_body: bytes,
    token: str,
    timeout: float,
) -> tuple[int, str, bytes]:
    conn = http.client.HTTPConnection(host, port, timeout=timeout)
    try:
        headers = {
            "Content-Type": "application/json",
            "Accept": "application/json, text/event-stream",
        }
        if token:
            headers["Authorization"] = f"Bearer {token}"
        conn.request("POST", path, body=raw_body, headers=headers)
        resp = conn.getresponse()
        content_type = resp.getheader("Content-Type", "")
        data = resp.read()
        return resp.status, content_type, data
    finally:
        conn.close()


def extract_json_messages(content_type: str, data: bytes) -> list[object]:
    text = data.decode("utf-8", errors="replace").strip()
    if not text:
        return []
    if "text/event-stream" in content_type.lower():
        messages = []
        for line in text.splitlines():
            if line.startswith("data:"):
                payload = line[5:].strip()
                if payload and payload != "[DONE]":
                    messages.append(json.loads(payload))
        return messages
    return [json.loads(text)]


def main() -> int:
    args = parse_args()

    for raw_line in sys.stdin:
        line = raw_line.strip()
        if not line:
            continue

        try:
            msg = json.loads(line)
        except json.JSONDecodeError as exc:
            write_stdout_json(jsonrpc_error(None, -32700, f"Invalid JSON: {exc}"))
            continue

        has_id = isinstance(msg, dict) and "id" in msg and msg["id"] is not None
        req_id = msg.get("id") if isinstance(msg, dict) else None

        try:
            status, content_type, data = forward_to_aedix(
                args.host,
                args.port,
                args.path,
                line.encode("utf-8"),
                args.token,
                args.timeout,
            )
        except Exception as exc:
            sys.stderr.write(f"[aedix-mcp-bridge] Failed to reach {args.host}:{args.port}{args.path}: {exc}\n")
            sys.stderr.flush()
            if has_id:
                write_stdout_json(
                    jsonrpc_error(
                        req_id,
                        -32000,
                        f"Cannot reach Aedix MCP at {args.host}:{args.port}{args.path} (is Minecraft running?): {exc}",
                    )
                )
            continue

        if not has_id:
            continue

        if status >= 400 and not data.strip():
            write_stdout_json(
                jsonrpc_error(req_id, -32000, f"Aedix HTTP MCP returned status {status}")
            )
            continue

        try:
            responses = extract_json_messages(content_type, data)
        except Exception as exc:
            write_stdout_json(
                jsonrpc_error(
                    req_id,
                    -32603,
                    f"Failed to parse Aedix MCP response (HTTP {status}): {exc}",
                )
            )
            continue

        for resp_obj in responses:
            write_stdout_json(resp_obj)

    return 0


if __name__ == "__main__":
    raise SystemExit(main())
