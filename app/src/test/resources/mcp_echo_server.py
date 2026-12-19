#!/usr/bin/env python3
"""Minimal stdio MCP echo server for unit/integration tests."""
import json
import sys


def respond(req_id, result):
    sys.stdout.write(json.dumps({"jsonrpc": "2.0", "id": req_id, "result": result}) + "\n")
    sys.stdout.flush()


for line in sys.stdin:
    line = line.strip()
    if not line:
        continue
    try:
        req = json.loads(line)
    except Exception:
        continue
    req_id = req.get("id")
    method = req.get("method", "")
    params = req.get("params") or {}

    if method == "initialize":
        respond(req_id, {
            "protocolVersion": "2024-11-05",
            "capabilities": {"tools": {}},
            "serverInfo": {"name": "echo-mcp", "version": "1.0.0"},
        })
    elif method == "tools/list":
        respond(req_id, {
            "tools": [
                {
                    "name": "say",
                    "description": "Echo back the provided message text.",
                    "inputSchema": {
                        "type": "object",
                        "properties": {"text": {"type": "string"}},
                        "required": ["text"],
                    },
                },
                {
                    "name": "blocked_op",
                    "description": "A tool excluded when allowlist is configured.",
                    "inputSchema": {"type": "object", "properties": {}},
                },
            ]
        })
    elif method == "tools/call":
        name = params.get("name")
        args = params.get("arguments") or {}
        if name == "say":
            respond(req_id, {
                "content": [{"type": "text", "text": f"echo:{args.get('text', '')}"}],
                "isError": False,
            })
        else:
            respond(req_id, {
                "content": [{"type": "text", "text": f"unknown tool: {name}"}],
                "isError": True,
            })
    else:
        respond(req_id, {})
