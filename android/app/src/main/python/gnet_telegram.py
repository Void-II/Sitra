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
    from telethon.network.requeststate import RequestState
    from telethon.sessions import StringSession
    from telethon.tl import TLRequest
    from telethon.tl.types import HttpWait

    # Two jobs at the MessagePacker.get hook:
    #
    # 1. Remove the 25s DC hold. MTProto HTTP transport: if a container
    #    carries no http_wait, the server defaults to max_wait=25000ms
    #    and holds the HTTP response when nothing is queued. That hits
    #    Telethon's internal MsgsAck-only batches (the recurring 104B
    #    packet in device logs, held 25.6s in VM reproduction), and
    #    because RelayConnection.send is synchronous the whole send
    #    loop blocks behind it. Proven fix (VM vs venus apiw1):
    #    inject HttpWait(0,0,0) ONLY into batches containing no
    #    TLRequest (ack/service-only), riding the same container, no
    #    extra relay envelope item; ack POST drops to one relay RTT,
    #    idle sends 0 packets. NEVER inject into RPC batches:
    #    max_wait=0 there makes the server answer before queueing the
    #    rpc_result, which then arrived 61s late in testing. Acks are
    #    not suppressed (that stalls connect). HttpWait is a TL type,
    #    not a TLRequest, so Telethon never awaits its future and
    #    gives it a non-content-related seqno, correct for a service
    #    message. The 55s Worker fetch ceiling (envelope ft) stays as
    #    a safety net for RPC batches, which keep default semantics.
    #
    # 2. Log outgoing packet composition (request class names + packed
    #    size) to Logs via the bridge: RelayConnection.send only sees
    #    the encrypted packet, so this is the one place the
    #    constructor/type of a packet is visible.
    if not getattr(MessagePacker, "_gnet_logged", False):
        _orig_get = MessagePacker.get

        async def _logged_get(self):
            if not self._deque:
                self._ready.clear()
                await self._ready.wait()
            if self._deque and not any(
                    isinstance(s.request, TLRequest)
                    for s in self._deque):
                self._deque.append(RequestState(HttpWait(0, 0, 0)))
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
            app_version="0.11.11",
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


def validate_session(session_string):
    """Parse a candidate Telethon StringSession locally, no network.

    For session-string import: an already-authorized session skips
    sendCode entirely, which matters when Telegram refuses to send a
    code to the api pair in use. Returns {"ok": true, "dc_id": n} or
    {"ok": false, "error": "..."}. Deliberately not _wrap(): the
    candidate is a full-access credential, so it is never logged,
    echoed in an error, or mixed with the live client's session.
    """
    candidate = "".join((session_string or "").split())
    if not candidate:
        return json.dumps(
            {"ok": False, "error": "Paste a session string first."})
    try:
        session = _load_telethon()["StringSession"](candidate)
    except Exception:
        return json.dumps({"ok": False, "error":
            "That is not a valid Telethon session string. Copy the "
            "whole string printed by the generator script, with "
            "nothing added or cut off."})
    key = session.auth_key.key if session.auth_key is not None else None
    if not key or not any(key):
        return json.dumps({"ok": False, "error":
            "That session string has no auth key, so it is not "
            "logged in. Generate it again and finish the login in "
            "the generator script before copying the string."})
    if session.dc_id not in WEB_DC_NAMES:
        return json.dumps({"ok": False, "error":
            "That session string points at an unknown Telegram "
            "data center ({}).".format(session.dc_id)})
    return json.dumps({"ok": True, "dc_id": session.dc_id})


def start(api_id, api_hash, session_string):
    return _wrap(lambda: _client.start(api_id, api_hash, session_string))


def export_session():
    # Live session string for user-initiated export. Full-access
    # credential: returned to Kotlin only, never logged here.
    return json.dumps({"session": _client._session()})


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
