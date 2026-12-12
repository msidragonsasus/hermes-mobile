from __future__ import annotations

import asyncio
import json
import unittest

from bridge import (
    BridgeConfig,
    OpenResearchBridge,
    rewrite_location,
    rewrite_request_headers,
    strip_cloudflare_cookies,
)


class BridgePureLogicTest(unittest.TestCase):
    def test_refuses_non_loopback_bind_by_default(self) -> None:
        config = BridgeConfig(listen_host="0.0.0.0", listen_port=4799)
        with self.assertRaises(ValueError):
            config.validate()

    def test_refuses_non_loopback_upstream(self) -> None:
        config = BridgeConfig(upstream_host="100.92.109.109")
        with self.assertRaises(ValueError):
            config.validate()

    def test_strips_cloudflare_headers_and_cookies_and_normalizes_host_origin(self) -> None:
        headers = [
            ("Host", "openresearch.example.com"),
            ("Origin", "https://openresearch.example.com"),
            ("Referer", "https://openresearch.example.com/projects/1?tab=runs"),
            ("CF-Access-Jwt-Assertion", "secret-jwt"),
            ("CF-Access-Client-Id", "secret-id"),
            ("CF-Access-Client-Secret", "secret-val"),
            ("X-Forwarded-For", "203.0.113.10"),
            ("Cookie", "CF_Authorization=abc.def; theme=dark; CF_App_Session=xyz"),
            ("Accept", "application/json"),
        ]
        rewritten = dict(
            rewrite_request_headers(
                headers,
                upstream_host="127.0.0.1",
                upstream_port=4792,
                websocket=False,
            )
        )
        self.assertEqual(rewritten["Host"], "127.0.0.1:4792")
        self.assertEqual(rewritten["Origin"], "http://127.0.0.1:4792")
        self.assertEqual(rewritten["Referer"], "http://127.0.0.1:4792/projects/1?tab=runs")
        self.assertEqual(rewritten["Cookie"], "theme=dark")
        self.assertEqual(rewritten["Accept"], "application/json")
        self.assertEqual(rewritten["Connection"], "close")
        for forbidden in (
            "CF-Access-Jwt-Assertion",
            "CF-Access-Client-Id",
            "CF-Access-Client-Secret",
            "X-Forwarded-For",
        ):
            self.assertNotIn(forbidden, rewritten)

    def test_drops_cookie_header_when_only_cf_cookies_present(self) -> None:
        self.assertIsNone(strip_cloudflare_cookies("CF_Authorization=token123"))

    def test_rewrites_loopback_location_to_relative_path(self) -> None:
        self.assertEqual(
            rewrite_location("http://127.0.0.1:4792/projects?x=1#top", "127.0.0.1", 4792),
            "/projects?x=1#top",
        )
        self.assertEqual(
            rewrite_location("https://arxiv.org/abs/2401.00001", "127.0.0.1", 4792),
            "https://arxiv.org/abs/2401.00001",
        )


class BridgeAsyncIntegrationTest(unittest.IsolatedAsyncioTestCase):
    async def asyncSetUp(self) -> None:
        self.seen_requests: list[dict[str, object]] = []
        self.sse_release = asyncio.Event()

        async def mock_upstream(
            reader: asyncio.StreamReader,
            writer: asyncio.StreamWriter,
        ) -> None:
            try:
                try:
                    raw = await reader.readuntil(b"\r\n\r\n")
                except asyncio.IncompleteReadError:
                    return
                lines = raw.decode("iso-8859-1").split("\r\n")
                req_line = lines[0]
                hdrs: dict[str, str] = {}
                for line in lines[1:]:
                    if ":" in line:
                        k, v = line.split(":", 1)
                        hdrs[k.strip().lower()] = v.strip()
                method, target, _ = req_line.split(" ", 2)
                body = b""
                if "content-length" in hdrs:
                    body = await reader.readexactly(int(hdrs["content-length"]))
                self.seen_requests.append(
                    {"method": method, "target": target, "headers": hdrs, "body": body}
                )

                if target == "/api/echo":
                    payload = json.dumps(
                        {
                            "host": hdrs.get("host"),
                            "origin": hdrs.get("origin"),
                            "cookie": hdrs.get("cookie"),
                            "body": body.decode("utf-8"),
                        }
                    ).encode("utf-8")
                    writer.write(
                        (
                            "HTTP/1.1 200 OK\r\n"
                            "Content-Type: application/json\r\n"
                            f"Content-Length: {len(payload)}\r\n"
                            "Connection: close\r\n\r\n"
                        ).encode("iso-8859-1")
                        + payload
                    )
                    await writer.drain()
                elif target == "/redirect":
                    writer.write(
                        (
                            "HTTP/1.1 302 Found\r\n"
                            f"Location: http://127.0.0.1:{self.upstream_port}/projects/demo\r\n"
                            "Content-Length: 0\r\n"
                            "Connection: close\r\n\r\n"
                        ).encode("iso-8859-1")
                    )
                    await writer.drain()
                elif target == "/events":
                    writer.write(
                        (
                            "HTTP/1.1 200 OK\r\n"
                            "Content-Type: text/event-stream\r\n"
                            "Cache-Control: no-cache\r\n"
                            "Connection: close\r\n\r\n"
                        ).encode("iso-8859-1")
                    )
                    writer.write(b"data: first\n\n")
                    await writer.drain()
                    await self.sse_release.wait()
                    writer.write(b"data: second\n\n")
                    await writer.drain()
                elif target == "/ws" and hdrs.get("upgrade", "").lower() == "websocket":
                    writer.write(
                        (
                            "HTTP/1.1 101 Switching Protocols\r\n"
                            "Upgrade: websocket\r\n"
                            "Connection: Upgrade\r\n\r\n"
                        ).encode("iso-8859-1")
                    )
                    await writer.drain()
                    msg = await reader.readexactly(4)
                    writer.write(msg.upper())
                    await writer.drain()
            finally:
                writer.close()
                try:
                    await writer.wait_closed()
                except OSError:
                    pass

        self.upstream_server = await asyncio.start_server(mock_upstream, "127.0.0.1", 0)
        self.upstream_port = int(self.upstream_server.sockets[0].getsockname()[1])

        self.bridge = OpenResearchBridge(
            BridgeConfig(
                listen_host="127.0.0.1",
                listen_port=0,
                upstream_ports=(self.upstream_port,),
            )
        )
        await self.bridge.start()

    async def asyncTearDown(self) -> None:
        await self.bridge.close()
        self.upstream_server.close()
        await self.upstream_server.wait_closed()

    async def test_health_endpoint_reports_reachable_upstream(self) -> None:
        reader, writer = await asyncio.open_connection("127.0.0.1", self.bridge.bound_port)
        try:
            writer.write(b"GET /_bridge/health HTTP/1.1\r\nHost: openresearch.example.com\r\n\r\n")
            await writer.drain()
            raw = await reader.read()
        finally:
            writer.close()
            await writer.wait_closed()

        head, body = raw.split(b"\r\n\r\n", 1)
        self.assertIn(b"200 OK", head)
        data = json.loads(body.decode("utf-8"))
        self.assertTrue(data["ok"])
        self.assertEqual(data["upstream_port"], self.upstream_port)

    async def test_post_rewrites_host_origin_and_strips_cf_cookie(self) -> None:
        reader, writer = await asyncio.open_connection("127.0.0.1", self.bridge.bound_port)
        try:
            body = b'{"prompt":"hello"}'
            req = (
                "POST /api/echo HTTP/1.1\r\n"
                "Host: openresearch.example.com\r\n"
                "Origin: https://openresearch.example.com\r\n"
                "Cookie: CF_Authorization=secret; ui=compact\r\n"
                "CF-Access-Jwt-Assertion: jwt-secret\r\n"
                f"Content-Length: {len(body)}\r\n\r\n"
            ).encode("iso-8859-1") + body
            writer.write(req)
            await writer.drain()
            raw = await reader.read()
        finally:
            writer.close()
            await writer.wait_closed()

        _, resp_body = raw.split(b"\r\n\r\n", 1)
        parsed = json.loads(resp_body.decode("utf-8"))
        self.assertEqual(parsed["host"], f"127.0.0.1:{self.upstream_port}")
        self.assertEqual(parsed["origin"], f"http://127.0.0.1:{self.upstream_port}")
        self.assertEqual(parsed["cookie"], "ui=compact")
        self.assertEqual(parsed["body"], '{"prompt":"hello"}')

    async def test_redirect_rewrites_loopback_location(self) -> None:
        reader, writer = await asyncio.open_connection("127.0.0.1", self.bridge.bound_port)
        try:
            writer.write(b"GET /redirect HTTP/1.1\r\nHost: openresearch.example.com\r\n\r\n")
            await writer.drain()
            raw = await reader.read()
        finally:
            writer.close()
            await writer.wait_closed()

        self.assertIn(b"Location: /projects/demo\r\n", raw)

    async def test_sse_streams_first_event_without_waiting_for_eof(self) -> None:
        reader, writer = await asyncio.open_connection("127.0.0.1", self.bridge.bound_port)
        try:
            writer.write(b"GET /events HTTP/1.1\r\nHost: openresearch.example.com\r\n\r\n")
            await writer.drain()
            head = await reader.readuntil(b"\r\n\r\n")
            self.assertIn(b"text/event-stream", head.lower())
            self.assertIn(b"x-accel-buffering: no", head.lower())

            first_event = await asyncio.wait_for(reader.readuntil(b"\n\n"), timeout=2.0)
            self.assertEqual(first_event, b"data: first\n\n")

            self.sse_release.set()
            second_event = await asyncio.wait_for(reader.readuntil(b"\n\n"), timeout=2.0)
            self.assertEqual(second_event, b"data: second\n\n")
        finally:
            writer.close()
            await writer.wait_closed()

    async def test_websocket_101_relays_bidirectional_frames(self) -> None:
        reader, writer = await asyncio.open_connection("127.0.0.1", self.bridge.bound_port)
        try:
            req = (
                "GET /ws HTTP/1.1\r\n"
                "Host: openresearch.example.com\r\n"
                "Origin: https://openresearch.example.com\r\n"
                "Upgrade: websocket\r\n"
                "Connection: Upgrade\r\n\r\n"
            ).encode("iso-8859-1")
            writer.write(req)
            await writer.drain()
            head = await reader.readuntil(b"\r\n\r\n")
            self.assertIn(b"101 Switching Protocols", head)

            writer.write(b"ping")
            await writer.drain()
            reply = await asyncio.wait_for(reader.readexactly(4), timeout=2.0)
            self.assertEqual(reply, b"PING")
        finally:
            writer.close()
            await writer.wait_closed()


if __name__ == "__main__":
    unittest.main()
