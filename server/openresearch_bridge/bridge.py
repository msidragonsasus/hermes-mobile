"""Loopback HTTP/1.1 + SSE + WebSocket bridge for local OpenResearch (`orx up`).

Why this exists:
- `orx up` binds to `127.0.0.1` without authentication and validates incoming
  `Host` and `Origin` headers to protect loopback access.
- When `cloudflared` (protected by Cloudflare Access) forwards external HTTPS
  requests to `127.0.0.1`, this bridge:
    1. Binds strictly to loopback (`127.0.0.1:4799` by default).
    2. Rewrites `Host`, `Origin`, and `Referer` to the local `orx up` origin.
    3. Strips Cloudflare / proxy forwarding headers and `CF_Authorization`
       cookies so edge identity tokens are never forwarded into `orx`.
    4. Streams SSE (`text/event-stream`) chunks immediately with no buffering
       and relays upgraded WebSocket connections (`101 Switching Protocols`)
       bidirectionally.
    5. Rewrites absolute loopback `Location` redirects to relative paths.

No third-party dependencies: Python 3 standard library (`asyncio`) only.
"""

from __future__ import annotations

import argparse
import asyncio
import json
import logging
import os
import signal
import sys
from dataclasses import dataclass
from typing import Sequence
from urllib.parse import urlsplit

from orx_watchdog import (
    DEFAULT_MIN_AGE_SECONDS,
    DEFAULT_POLL_INTERVAL_SECONDS,
    OrxAntigravityWatchdog,
)

LOGGER = logging.getLogger("openresearch_bridge")

DEFAULT_LISTEN_HOST = "127.0.0.1"
DEFAULT_LISTEN_PORT = 4799
DEFAULT_UPSTREAM_HOST = "127.0.0.1"
DEFAULT_UPSTREAM_PORTS = (4792, 4791)
MAX_HEADER_BYTES = 64 * 1024
STREAM_CHUNK_BYTES = 16 * 1024
CONNECT_TIMEOUT_SECONDS = 5.0
CLIENT_HEADER_READ_TIMEOUT_SECONDS = 15.0
UPSTREAM_HEADER_READ_TIMEOUT_SECONDS = 300.0

LOOPBACK_HOSTS = frozenset({"127.0.0.1", "localhost", "::1"})

HOP_BY_HOP_HEADERS = frozenset(
    {
        "keep-alive",
        "proxy-authenticate",
        "proxy-authorization",
        "te",
        "trailers",
        "proxy-connection",
    }
)

STRIPPED_REQUEST_HEADERS = frozenset(
    {
        "x-forwarded-for",
        "x-forwarded-host",
        "x-forwarded-proto",
        "x-forwarded-port",
        "x-real-ip",
        "forwarded",
        "cf-connecting-ip",
        "cf-ipcountry",
        "cf-ray",
        "cf-visitor",
        "cf-warp-tag-id",
        "true-client-ip",
        "cdn-loop",
        "cf-access-jwt-assertion",
        "cf-access-authenticated-user-email",
        "cf-access-client-id",
        "cf-access-client-secret",
    }
)

STRIPPED_COOKIE_NAMES = frozenset({"cf_authorization", "cf_app_session"})


@dataclass(frozen=True)
class BridgeConfig:
    listen_host: str = DEFAULT_LISTEN_HOST
    listen_port: int = DEFAULT_LISTEN_PORT
    upstream_host: str = DEFAULT_UPSTREAM_HOST
    upstream_ports: tuple[int, ...] = DEFAULT_UPSTREAM_PORTS
    allow_non_loopback: bool = False
    connect_timeout: float = CONNECT_TIMEOUT_SECONDS

    def validate(self) -> None:
        if not self.allow_non_loopback and self.listen_host.lower() not in LOOPBACK_HOSTS:
            raise ValueError(
                f"Refusing to bind non-loopback address {self.listen_host!r} without "
                "--allow-non-loopback. Keep this bridge on 127.0.0.1 behind cloudflared."
            )
        if self.upstream_host.lower() not in LOOPBACK_HOSTS:
            raise ValueError(
                f"Upstream host must stay loopback, got {self.upstream_host!r}."
            )
        if not self.upstream_ports:
            raise ValueError("At least one upstream port must be configured.")
        for port in self.upstream_ports:
            if not (1 <= port <= 65535):
                raise ValueError(f"Invalid upstream port: {port}")
        if not (0 <= self.listen_port <= 65535):
            raise ValueError(f"Invalid listen port: {self.listen_port}")


def is_websocket_upgrade(headers: Sequence[tuple[str, str]]) -> bool:
    upgrade_ws = False
    connection_upgrade = False
    for name, value in headers:
        lower = name.lower()
        if lower == "upgrade" and "websocket" in value.lower():
            upgrade_ws = True
        elif lower == "connection":
            tokens = {part.strip().lower() for part in value.split(",")}
            if "upgrade" in tokens:
                connection_upgrade = True
    return upgrade_ws and connection_upgrade


def strip_cloudflare_cookies(cookie_header: str) -> str | None:
    """Remove Cloudflare Access cookies while keeping app-local cookies intact."""
    kept: list[str] = []
    for raw_pair in cookie_header.split(";"):
        pair = raw_pair.strip()
        if not pair:
            continue
        if "=" in pair:
            key, _ = pair.split("=", 1)
            if key.strip().lower() in STRIPPED_COOKIE_NAMES:
                continue
        else:
            if pair.lower() in STRIPPED_COOKIE_NAMES:
                continue
        kept.append(pair)
    return "; ".join(kept) if kept else None


def rewrite_referer(value: str, upstream_origin: str) -> str:
    parsed = urlsplit(value.strip())
    path = parsed.path or "/"
    query = f"?{parsed.query}" if parsed.query else ""
    return f"{upstream_origin}{path}{query}"


def rewrite_request_headers(
    headers: Sequence[tuple[str, str]],
    upstream_host: str,
    upstream_port: int,
    websocket: bool,
) -> list[tuple[str, str]]:
    """Normalize Host/Origin/Referer for `orx up` and strip edge auth headers."""
    upstream_authority = f"{upstream_host}:{upstream_port}"
    upstream_origin = f"http://{upstream_authority}"
    rewritten: list[tuple[str, str]] = []
    connection_tokens: set[str] = set()

    for name, value in headers:
        if name.lower() == "connection":
            for token in value.split(","):
                cleaned = token.strip().lower()
                if cleaned:
                    connection_tokens.add(cleaned)

    for name, value in headers:
        lower = name.lower()
        if lower in STRIPPED_REQUEST_HEADERS or lower in HOP_BY_HOP_HEADERS:
            continue
        if lower == "host":
            continue
        if lower == "connection":
            continue
        if not websocket and lower in connection_tokens and lower not in {"upgrade"}:
            continue
        if not websocket and lower == "upgrade":
            continue
        if lower == "origin":
            rewritten.append(("Origin", upstream_origin))
            continue
        if lower == "referer":
            rewritten.append(("Referer", rewrite_referer(value, upstream_origin)))
            continue
        if lower == "cookie":
            filtered = strip_cloudflare_cookies(value)
            if filtered:
                rewritten.append(("Cookie", filtered))
            continue
        rewritten.append((name, value))

    rewritten.insert(0, ("Host", upstream_authority))
    if websocket:
        rewritten.append(("Connection", "Upgrade"))
    else:
        rewritten.append(("Connection", "close"))
    return rewritten


def rewrite_location(value: str, upstream_host: str, upstream_port: int) -> str:
    """Keep browser on the public HTTPS origin if upstream emits loopback redirects."""
    parsed = urlsplit(value.strip())
    if parsed.scheme in ("http", "https") and parsed.hostname in (upstream_host, "127.0.0.1", "localhost"):
        if parsed.port == upstream_port:
            path = parsed.path or "/"
            query = f"?{parsed.query}" if parsed.query else ""
            fragment = f"#{parsed.fragment}" if parsed.fragment else ""
            return f"{path}{query}{fragment}"
    return value


def rewrite_response_headers(
    headers: Sequence[tuple[str, str]],
    upstream_host: str,
    upstream_port: int,
    switched_protocol: bool,
) -> list[tuple[str, str]]:
    rewritten: list[tuple[str, str]] = []
    has_accel_buffering = False
    is_sse = False

    for name, value in headers:
        lower = name.lower()
        if lower in HOP_BY_HOP_HEADERS:
            continue
        if lower == "connection" and not switched_protocol:
            continue
        if lower == "location":
            rewritten.append((name, rewrite_location(value, upstream_host, upstream_port)))
            continue
        if lower == "content-type" and "text/event-stream" in value.lower():
            is_sse = True
        if lower == "x-accel-buffering":
            has_accel_buffering = True
        rewritten.append((name, value))

    if is_sse and not has_accel_buffering:
        rewritten.append(("X-Accel-Buffering", "no"))
    if not switched_protocol:
        rewritten.append(("Connection", "close"))
    return rewritten


def parse_header_block(raw: bytes) -> tuple[str, list[tuple[str, str]]]:
    text = raw.decode("iso-8859-1")
    lines = text.split("\r\n")
    if not lines or not lines[0]:
        raise ValueError("Empty HTTP start line")
    start_line = lines[0]
    headers: list[tuple[str, str]] = []
    for line in lines[1:]:
        if not line:
            continue
        if ":" not in line:
            raise ValueError("Malformed HTTP header line")
        name, value = line.split(":", 1)
        headers.append((name.strip(), value.strip()))
    return start_line, headers


def format_header_block(start_line: str, headers: Sequence[tuple[str, str]]) -> bytes:
    parts = [start_line]
    for name, value in headers:
        parts.append(f"{name}: {value}")
    return ("\r\n".join(parts) + "\r\n\r\n").encode("iso-8859-1")


def header_value(headers: Sequence[tuple[str, str]], name: str) -> str | None:
    target = name.lower()
    for key, value in headers:
        if key.lower() == target:
            return value
    return None


async def read_header_block(
    reader: asyncio.StreamReader,
    timeout: float = CLIENT_HEADER_READ_TIMEOUT_SECONDS,
) -> bytes | None:
    buf = bytearray()
    while True:
        chunk = await asyncio.wait_for(
            reader.readuntil(b"\r\n"),
            timeout=timeout,
        )
        buf.extend(chunk)
        if len(buf) > MAX_HEADER_BYTES:
            raise ValueError("HTTP header block exceeds limit")
        if buf.endswith(b"\r\n\r\n"):
            return bytes(buf[:-4])
        if buf == b"\r\n":
            return None


async def send_simple_response(
    writer: asyncio.StreamWriter,
    status_line: str,
    body: bytes,
    content_type: str = "application/json; charset=utf-8",
) -> None:
    headers = [
        ("Content-Type", content_type),
        ("Content-Length", str(len(body))),
        ("Cache-Control", "no-store"),
        ("Connection", "close"),
    ]
    writer.write(format_header_block(status_line, headers))
    writer.write(body)
    await writer.drain()


async def open_upstream(
    config: BridgeConfig,
) -> tuple[asyncio.StreamReader, asyncio.StreamWriter, int]:
    last_error: OSError | None = None
    for port in config.upstream_ports:
        try:
            reader, writer = await asyncio.wait_for(
                asyncio.open_connection(config.upstream_host, port),
                timeout=config.connect_timeout,
            )
            return reader, writer, port
        except (OSError, asyncio.TimeoutError) as exc:
            last_error = exc if isinstance(exc, OSError) else OSError(str(exc))
    raise OSError(
        f"OpenResearch upstream unreachable on {config.upstream_host}:{list(config.upstream_ports)}"
    ) from last_error


async def probe_upstream_port(config: BridgeConfig) -> int | None:
    for port in config.upstream_ports:
        try:
            _, writer = await asyncio.wait_for(
                asyncio.open_connection(config.upstream_host, port),
                timeout=1.0,
            )
            writer.close()
            try:
                await writer.wait_closed()
            except OSError:
                pass
            return port
        except (OSError, asyncio.TimeoutError):
            continue
    return None


async def forward_request_body(
    client_reader: asyncio.StreamReader,
    upstream_writer: asyncio.StreamWriter,
    headers: Sequence[tuple[str, str]],
) -> None:
    transfer_encoding = (header_value(headers, "transfer-encoding") or "").lower()
    if "chunked" in transfer_encoding:
        while True:
            size_line = await client_reader.readuntil(b"\r\n")
            upstream_writer.write(size_line)
            size_token = size_line.split(b";", 1)[0].strip()
            chunk_size = int(size_token, 16)
            if chunk_size == 0:
                while True:
                    trailer = await client_reader.readuntil(b"\r\n")
                    upstream_writer.write(trailer)
                    if trailer == b"\r\n":
                        break
                await upstream_writer.drain()
                return
            remaining = chunk_size + 2  # include trailing CRLF
            while remaining > 0:
                data = await client_reader.readexactly(min(remaining, STREAM_CHUNK_BYTES))
                upstream_writer.write(data)
                await upstream_writer.drain()
                remaining -= len(data)
        return

    content_length_raw = header_value(headers, "content-length")
    if not content_length_raw:
        return
    remaining = int(content_length_raw)
    while remaining > 0:
        data = await client_reader.read(min(remaining, STREAM_CHUNK_BYTES))
        if not data:
            break
        upstream_writer.write(data)
        await upstream_writer.drain()
        remaining -= len(data)


async def pipe_stream(
    reader: asyncio.StreamReader,
    writer: asyncio.StreamWriter,
) -> None:
    try:
        while True:
            data = await reader.read(STREAM_CHUNK_BYTES)
            if not data:
                break
            writer.write(data)
            await writer.drain()
    except (ConnectionError, OSError, asyncio.CancelledError):
        pass
    finally:
        if writer.can_write_eof():
            try:
                writer.write_eof()
            except (OSError, RuntimeError):
                pass


class OpenResearchBridge:
    def __init__(
        self,
        config: BridgeConfig,
        watchdog: OrxAntigravityWatchdog | None = None,
    ) -> None:
        config.validate()
        self.config = config
        self._watchdog = watchdog
        self._server: asyncio.AbstractServer | None = None

    @property
    def bound_port(self) -> int:
        if self._server is None or not self._server.sockets:
            return self.config.listen_port
        return int(self._server.sockets[0].getsockname()[1])

    async def start(self) -> None:
        self._server = await asyncio.start_server(
            self._handle_client,
            host=self.config.listen_host,
            port=self.config.listen_port,
        )
        LOGGER.info(
            "OpenResearch bridge listening on http://%s:%d -> %s:%s",
            self.config.listen_host,
            self.bound_port,
            self.config.upstream_host,
            list(self.config.upstream_ports),
        )

    async def close(self) -> None:
        if self._server is not None:
            self._server.close()
            await self._server.wait_closed()
            self._server = None

    async def serve_forever(self) -> None:
        await self.start()
        assert self._server is not None
        async with self._server:
            await self._server.serve_forever()

    async def _handle_client(
        self,
        client_reader: asyncio.StreamReader,
        client_writer: asyncio.StreamWriter,
    ) -> None:
        upstream_writer: asyncio.StreamWriter | None = None
        try:
            try:
                raw_headers = await read_header_block(client_reader)
            except (asyncio.IncompleteReadError, asyncio.TimeoutError, ConnectionError):
                return
            except ValueError:
                await send_simple_response(
                    client_writer,
                    "HTTP/1.1 400 Bad Request",
                    json.dumps({"ok": False, "error": "bad_request"}).encode("utf-8"),
                )
                return

            if not raw_headers:
                return

            request_line, req_headers = parse_header_block(raw_headers)
            parts = request_line.split(" ")
            if len(parts) != 3:
                await send_simple_response(
                    client_writer,
                    "HTTP/1.1 400 Bad Request",
                    json.dumps({"ok": False, "error": "invalid_request_line"}).encode("utf-8"),
                )
                return

            method, target, version = parts
            if method == "GET" and urlsplit(target).path == "/_bridge/health":
                reachable_port = await probe_upstream_port(self.config)
                payload = {
                    "ok": reachable_port is not None,
                    "service": "openresearch-bridge",
                    "upstream_host": self.config.upstream_host,
                    "upstream_port": reachable_port,
                    "candidate_ports": list(self.config.upstream_ports),
                    "antigravity_watchdog": {
                        "enabled": self._watchdog is not None,
                        "unstuck_count": self._watchdog.unstuck_count if self._watchdog is not None else 0,
                    },
                }
                status = "HTTP/1.1 200 OK" if reachable_port is not None else "HTTP/1.1 503 Service Unavailable"
                await send_simple_response(
                    client_writer,
                    status,
                    json.dumps(payload).encode("utf-8"),
                )
                return

            try:
                upstream_reader, upstream_writer, upstream_port = await open_upstream(self.config)
            except OSError:
                await send_simple_response(
                    client_writer,
                    "HTTP/1.1 502 Bad Gateway",
                    json.dumps(
                        {
                            "ok": False,
                            "error": "upstream_unreachable",
                            "message": "OpenResearch (orx up) is not listening on localhost.",
                        }
                    ).encode("utf-8"),
                )
                return

            websocket = is_websocket_upgrade(req_headers)
            rewritten_req = rewrite_request_headers(
                req_headers,
                upstream_host=self.config.upstream_host,
                upstream_port=upstream_port,
                websocket=websocket,
            )
            upstream_writer.write(format_header_block(f"{method} {target} {version}", rewritten_req))
            await upstream_writer.drain()

            if not websocket:
                await forward_request_body(client_reader, upstream_writer, req_headers)

            raw_resp_headers = await read_header_block(
                upstream_reader,
                timeout=UPSTREAM_HEADER_READ_TIMEOUT_SECONDS,
            )
            if not raw_resp_headers:
                await send_simple_response(
                    client_writer,
                    "HTTP/1.1 502 Bad Gateway",
                    json.dumps({"ok": False, "error": "empty_upstream_response"}).encode("utf-8"),
                )
                return

            status_line, resp_headers = parse_header_block(raw_resp_headers)
            status_parts = status_line.split(" ", 2)
            status_code = int(status_parts[1]) if len(status_parts) >= 2 and status_parts[1].isdigit() else 502
            switched = websocket and status_code == 101

            rewritten_resp = rewrite_response_headers(
                resp_headers,
                upstream_host=self.config.upstream_host,
                upstream_port=upstream_port,
                switched_protocol=switched,
            )
            client_writer.write(format_header_block(status_line, rewritten_resp))
            await client_writer.drain()

            if switched:
                await asyncio.gather(
                    pipe_stream(client_reader, upstream_writer),
                    pipe_stream(upstream_reader, client_writer),
                )
            elif method != "HEAD" and status_code not in (204, 304):
                await pipe_stream(upstream_reader, client_writer)
        except (ConnectionError, OSError, asyncio.IncompleteReadError):
            pass
        except Exception as exc:
            LOGGER.warning("Bridge request failed (%s)", type(exc).__name__)
        finally:
            for writer in (upstream_writer, client_writer):
                if writer is not None:
                    writer.close()
                    try:
                        await writer.wait_closed()
                    except OSError:
                        pass


def parse_ports(raw: str) -> tuple[int, ...]:
    ports: list[int] = []
    for item in raw.split(","):
        cleaned = item.strip()
        if not cleaned:
            continue
        ports.append(int(cleaned))
    return tuple(ports)


def build_arg_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(
        description="Loopback HTTP/SSE/WebSocket bridge for OpenResearch (`orx up`) behind cloudflared."
    )
    parser.add_argument(
        "--listen-host",
        default=os.environ.get("OPENRESEARCH_BRIDGE_HOST", DEFAULT_LISTEN_HOST),
        help="Listen host (loopback only by default: 127.0.0.1).",
    )
    parser.add_argument(
        "--listen-port",
        type=int,
        default=int(os.environ.get("OPENRESEARCH_BRIDGE_PORT", str(DEFAULT_LISTEN_PORT))),
        help=f"Listen port (default: {DEFAULT_LISTEN_PORT}).",
    )
    parser.add_argument(
        "--upstream-ports",
        default=os.environ.get(
            "OPENRESEARCH_UPSTREAM_PORTS",
            ",".join(str(p) for p in DEFAULT_UPSTREAM_PORTS),
        ),
        help="Comma-separated local `orx up` candidate ports in priority order (default: 4792,4791).",
    )
    parser.add_argument(
        "--allow-non-loopback",
        action="store_true",
        help="Explicitly allow binding a non-loopback address (not recommended unless behind strict firewall/auth).",
    )
    parser.add_argument(
        "--disable-orx-watchdog",
        action="store_true",
        help="Disable automatic Windows recovery for OpenResearch v0.2.32 Antigravity git ls-files deadlocks (#1300).",
    )
    parser.add_argument(
        "--orx-watchdog-interval",
        type=float,
        default=DEFAULT_POLL_INTERVAL_SECONDS,
        help=f"Watchdog polling interval in seconds (default: {DEFAULT_POLL_INTERVAL_SECONDS}).",
    )
    parser.add_argument(
        "--orx-watchdog-min-age",
        type=float,
        default=DEFAULT_MIN_AGE_SECONDS,
        help=f"Seconds a hooks.json git ls-files child of orx.exe must hang before termination (default: {DEFAULT_MIN_AGE_SECONDS}).",
    )
    return parser


def main(argv: Sequence[str] | None = None) -> int:
    logging.basicConfig(
        level=logging.INFO,
        format="%(asctime)s %(levelname)s %(name)s: %(message)s",
    )
    args = build_arg_parser().parse_args(argv)
    config = BridgeConfig(
        listen_host=args.listen_host,
        listen_port=args.listen_port,
        upstream_ports=parse_ports(args.upstream_ports),
        allow_non_loopback=args.allow_non_loopback,
    )
    watchdog: OrxAntigravityWatchdog | None = None
    if sys.platform == "win32" and not args.disable_orx_watchdog:
        watchdog = OrxAntigravityWatchdog(
            poll_interval=args.orx_watchdog_interval,
            min_age_seconds=args.orx_watchdog_min_age,
        )
    bridge = OpenResearchBridge(config, watchdog=watchdog)

    async def runner() -> None:
        stop_event = asyncio.Event()
        loop = asyncio.get_running_loop()
        for sig in (signal.SIGINT, signal.SIGTERM):
            try:
                loop.add_signal_handler(sig, stop_event.set)
            except NotImplementedError:
                pass
        await bridge.start()
        watchdog_task: asyncio.Task[None] | None = None
        if watchdog is not None:
            watchdog_task = asyncio.create_task(watchdog.run(stop_event))
        try:
            await stop_event.wait()
        finally:
            stop_event.set()
            if watchdog_task is not None:
                watchdog_task.cancel()
                try:
                    await watchdog_task
                except asyncio.CancelledError:
                    pass
            await bridge.close()

    try:
        asyncio.run(runner())
    except KeyboardInterrupt:
        pass
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
