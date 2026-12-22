"""Telethon client carried over the G-net Apps Script relay.

MTProto's HTTP transport is request/response shaped: one packet is
POSTed to the DC's web endpoint https://<dc-name>.web.telegram.org/apiw1
and the response body is the next packet. The bare-IP form
(http://<dc-ip>/api, Telethon's ConnectionHttp framing) cannot be used
through the relay: Cloudflare Workers fetch() refuses IP-literal URLs
(HTTP 403, 17-byte body "error code: 1003"), and Apps Script
UrlFetchApp cannot fetch bare IPs either. The web-DC domain form is
the same MTProto HTTP transport Telegram Web uses; verified live
(req_pq -> resPQ on all five web DCs, full Telethon auth-key DH +
initConnection + help.getConfig over venus). Telethon's stock
ConnectionHttp only does HTTP *framing* over a persistent socket, so
RelayConnection below replaces the socket entirely: every packet
Telethon sends becomes one synchronous Kotlin relay-envelope POST
(base64 binary body, see RelayClient), and the response bytes are
queued back as the received packet.

Unsolicited updates cannot arrive on their own over HTTP transport;
while the Telegram tab is open a poll task issues updates.GetState
every POLL_INTERVAL seconds and any updates piggybacked on RPC
responses are delivered through the normal Telethon event handlers.
Polling pauses when the tab closes (quota).

All public functions are called from Kotlin (Chaquopy) on a worker
thread and return JSON strings. A dedicated thread runs the asyncio
loop Telethon lives on.
"""

import asyncio
import json
import os
import threading
import time

os.environ.setdefault("PYTHONDONTWRITEBYTECODE", "1")

# Telethon imported lazily on first start, not module import: it pulls
# the full TL schema and dominated the 7.9s first-open init on device.
_tl = None


def _load_telethon():
    global _tl
    if _tl is not None:
        return _tl
    started = time.time()
    from telethon import TelegramClient, events, functions
    from telethon.errors import (
        PhoneNumberUnoccupiedError,
        SessionPasswordNeededError,
    )
    from telethon.extensions.messagepacker import MessagePacker
    from telethon.network.connection.connection import Connection
    from telethon.sessions import StringSession

    # Log outgoing packet composition (request class names + packed
    # size) to Logs via the bridge: RelayConnection.send only sees the
    # encrypted packet, so this is the one place the constructor/type
    # of e.g. the held 104B long-poll packet is visible. Telethon
    # itself never sends http_wait (verified in 1.36 source: HttpWait
    # type exists, no sender usage), so there is no max_delay knob to
    # turn; the hold is absorbed by the 55s Worker fetch ceiling.
    if not getattr(MessagePacker, "_gnet_logged", False):
        _orig_get = MessagePacker.get

        async def _logged_get(self):
            batch, data = await _orig_get(self)
            if batch and _bridge is not None:
                try:
                    names = ",".join(
                        type(s.request).__name__ for s in batch)
                    _bridge.log("packet types={} packed={}B".format(
                        names, len(data) if data else 0))
                except Exception:
                    pass
            return batch, data

        MessagePacker.get = _logged_get
        MessagePacker._gnet_logged = True

    class RelayConnection(Connection):
        """Connection with no socket: packet == one relay POST."""

        packet_codec = None

        async def connect(self, timeout=None, ssl=None):
            self._connected = True
            self._recv_queue = asyncio.Queue()

        async def disconnect(self):
            self._connected = False

        async def send(self, data):
            if not self._connected:
                raise ConnectionError("Not connected")
            if _bridge is None:
                raise ConnectionError("Relay bridge not set")
            name = WEB_DC_NAMES.get(self._dc_id, "venus")
            url = "https://{}.web.telegram.org/apiw1".format(name)
            loop = asyncio.get_running_loop()
            response = await loop.run_in_executor(
                None, _bridge.post, url, bytes(data))
            if response:
                await self._recv_queue.put((bytes(response), None))

        async def recv(self):
            while self._connected:
                result, err = await self._recv_queue.get()
                if err:
                    raise err
                if result:
                    return result
            raise ConnectionError("Not connected")

    _tl = {
        "TelegramClient": TelegramClient,
        "events": events,
        "functions": functions,
        "PhoneNumberUnoccupiedError": PhoneNumberUnoccupiedError,
        "SessionPasswordNeededError": SessionPasswordNeededError,
        "StringSession": StringSession,
        "RelayConnection": RelayConnection,
    }
    print("telethon import {}ms".format(
        int((time.time() - started) * 1000)))
    return _tl

POLL_INTERVAL = 15.0

# MTProto web-DC hostnames by dc_id (Telegram Web endpoints).
WEB_DC_NAMES = {
    1: "pluto",
    2: "venus",
    3: "aurora",
    4: "vesta",
    5: "flora",
}

_bridge = None  # Kotlin RelayBridge: post(url, bytes) -> bytes, on_event(json)


def set_bridge(bridge):
    global _bridge
    _bridge = bridge


class _Client:
    def __init__(self):
        self.loop = None
        self.thread = None
        self.client = None
        self.phone = None
        self.phone_code_hash = None
        self.poll_task = None
        self.polling = False

    # -- lifecycle ---------------------------------------------------
    def start(self, api_id, api_hash, session_string):
        self.stop()
        self.loop = asyncio.new_event_loop()
        self.thread = threading.Thread(
            target=self._run_loop, name="gnet-telethon", daemon=True)
        self.thread.start()
        return self._call(self._start(api_id, api_hash, session_string))

    def _run_loop(self):
        asyncio.set_event_loop(self.loop)
        self.loop.run_forever()

    async def _start(self, api_id, api_hash, session_string):
        tl = _load_telethon()
        session = tl["StringSession"](session_string or None)
        self.client = tl["TelegramClient"](
            session, int(api_id), api_hash,
            connection=tl["RelayConnection"],
            connection_retries=1,
            request_retries=1,
            retry_delay=2,
            timeout=90,
            device_model="G-net",
            system_version="Android",
            app_version="0.11.4",
        )
        self.client.add_event_handler(
            self._on_new_message, tl["events"].NewMessage)
        await self.client.connect()
        authorized = await self.client.is_user_authorized()
        return {
            "auth": "ready" if authorized else "wait_phone",
            "session": self.client.session.save(),
        }

    def stop(self):
        if self.loop is not None:
            try:
                if self.client is not None:
                    self._call(self._disconnect(), timeout=10)
            except Exception:
                pass
            self.loop.call_soon_threadsafe(self.loop.stop)
            if self.thread is not None:
                self.thread.join(timeout=5)
        self.loop = None
        self.thread = None
        self.client = None
        self.poll_task = None
        self.polling = False

    async def _disconnect(self):
        self.polling = False
        if self.poll_task is not None:
            self.poll_task.cancel()
            self.poll_task = None
        if self.client is not None:
            await self.client.disconnect()

    def _call(self, coro, timeout=300):
        future = asyncio.run_coroutine_threadsafe(coro, self.loop)
        return future.result(timeout=timeout)

    def _session(self):
        return self.client.session.save() if self.client else ""

    # -- auth ---------------------------------------------------------
    async def _send_code(self, phone):
        self.phone = phone
        sent = await self.client.send_code_request(phone)
        self.phone_code_hash = sent.phone_code_hash
        kind = type(sent.type).__name__.replace("SentCodeType", "")
        return {
            "auth": "wait_code",
            "code_type": kind,
            "session": self._session(),
        }

    async def _sign_in_code(self, code):
        try:
            await self.client.sign_in(
                phone=self.phone, code=code,
                phone_code_hash=self.phone_code_hash)
        except _tl["SessionPasswordNeededError"]:
            return {"auth": "wait_password", "session": self._session()}
        except _tl["PhoneNumberUnoccupiedError"]:
            return {"auth": "wait_registration",
                    "session": self._session()}
        return {"auth": "ready", "session": self._session()}

    async def _sign_in_password(self, password):
        await self.client.sign_in(password=password)
        return {"auth": "ready", "session": self._session()}

    async def _sign_up(self, code, first_name, last_name):
        await self.client.sign_up(
            code, first_name, last_name,
            phone=self.phone,
            phone_code_hash=self.phone_code_hash)
        return {"auth": "ready", "session": self._session()}

    async def _log_out(self):
        await self.client.log_out()
        return {"auth": "wait_phone", "session": ""}

    # -- data ---------------------------------------------------------
    async def _dialogs(self, limit):
        out = []
        async for dialog in self.client.iter_dialogs(limit=limit):
            last = dialog.message
            out.append({
                "id": dialog.id,
                "title": dialog.name or "Chat",
                "last": (last.message or "") if last else "",
                "unread": dialog.unread_count or 0,
            })
        return {"dialogs": out, "session": self._session()}

    async def _history(self, chat_id, limit):
        messages = await self.client.get_messages(
            int(chat_id), limit=limit)
        out = [{
            "id": m.id,
            "text": m.message or _media_label(m),
            "outgoing": bool(m.out),
            "date": int(m.date.timestamp()) if m.date else 0,
        } for m in reversed(messages)]
        return {"messages": out, "session": self._session()}

    async def _send_message(self, chat_id, text):
        message = await self.client.send_message(int(chat_id), text)
        return {
            "message": {
                "id": message.id,
                "text": message.message or text,
                "outgoing": True,
                "date": int(message.date.timestamp())
                if message.date else int(time.time()),
            },
            "session": self._session(),
        }

    # -- updates polling ----------------------------------------------
    async def _poll_loop(self):
        while self.polling:
            try:
                await self.client(_tl["functions"].updates.GetStateRequest())
            except Exception:
                pass  # next tick retries; errors surface on real calls
            await asyncio.sleep(POLL_INTERVAL)

    def set_polling(self, active):
        if self.loop is None or self.client is None:
            return {"ok": False}
        if active and not self.polling:
            self.polling = True
            self.poll_task = asyncio.run_coroutine_threadsafe(
                self._poll_loop(), self.loop)
        elif not active:
            self.polling = False
        return {"ok": True}

    async def _on_new_message(self, event):
        if _bridge is None:
            return
        message = event.message
        payload = json.dumps({
            "chat_id": event.chat_id,
            "message": {
                "id": message.id,
                "text": message.message or _media_label(message),
                "outgoing": bool(message.out),
                "date": int(message.date.timestamp())
                if message.date else 0,
            },
        })
        try:
            _bridge.on_event(payload)
        except Exception:
            pass


def _media_label(message):
    if getattr(message, "photo", None):
        return "[Photo]"
    if getattr(message, "voice", None):
        return "[Voice message]"
    if getattr(message, "video", None):
        return "[Video]"
    if getattr(message, "document", None):
        return "[File]"
    if getattr(message, "sticker", None):
        return "[Sticker]"
    return ""


_client = _Client()


def _wrap(fn):
    try:
        return json.dumps(fn())
    except Exception as e:  # surfaced in UI, never swallowed
        return json.dumps({
            "error": "{}: {}".format(type(e).__name__, e),
            "session": _client._session(),
        })


def start(api_id, api_hash, session_string):
    return _wrap(lambda: _client.start(api_id, api_hash, session_string))


def stop():
    return _wrap(lambda: (_client.stop(), {"ok": True})[1])


def send_code(phone):
    return _wrap(lambda: _client._call(_client._send_code(phone)))


def sign_in_code(code):
    return _wrap(lambda: _client._call(_client._sign_in_code(code)))


def sign_in_password(password):
    return _wrap(
        lambda: _client._call(_client._sign_in_password(password)))


def sign_up(code, first_name, last_name):
    return _wrap(
        lambda: _client._call(_client._sign_up(code, first_name, last_name)))


def log_out():
    return _wrap(lambda: _client._call(_client._log_out()))


def dialogs(limit):
    return _wrap(lambda: _client._call(_client._dialogs(int(limit))))


def history(chat_id, limit):
    return _wrap(
        lambda: _client._call(_client._history(chat_id, int(limit))))


def send_message(chat_id, text):
    return _wrap(
        lambda: _client._call(_client._send_message(chat_id, text)))


def set_polling(active):
    return _wrap(lambda: _client.set_polling(bool(active)))
