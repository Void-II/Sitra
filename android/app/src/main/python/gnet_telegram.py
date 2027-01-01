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
Polling pauses when the tab closes (quota). Polling is adaptive:
a tick is skipped while any RPC / relay post is in flight (updates
piggyback on those responses anyway), and the interval backs off
after consecutive errors.

All public functions are called from Kotlin (Chaquopy) on a worker
thread and return JSON strings. A dedicated thread runs the asyncio
loop Telethon lives on. Every function except validate_session /
export_session returns via _wrap() and includes "session" so Kotlin
can persist the (possibly rotated) StringSession after each call.

Message object shape (v0.13.1 contract):
  {"id","text","outgoing","date","sender_id","sender_name",
   "reply_to_id","reply_to_text","reply_to_sender",
   "forward_from","views",
   "entities":[{"type","offset","length","url","user_id"}],
   "media": null | {"kind","name","file_name","mime","mime_type",
                    "size","duration","width","height","emoji"},
   "reactions":[{"emoji","count","chosen"}],
   "buttons":[[{"text","type","url","data_b64"}]],
   "reply_keyboard":[[{"text"}]]}
Entity "type" values match the Kotlin renderer exactly: bold,
italic, underline, strikethrough, code, pre, blockquote, spoiler,
text_url, url, mention, text_mention, email, phone, hashtag,
cashtag, bot_command. Media "kind" includes "gif" (animated /
image/gif) and "sticker_tgs" (application/x-tgsticker).
v0.13.1 additions: mark_read / set_ghost_mode (ghost = never send
read acknowledgements; history/dialogs/poll never ack either),
forward_messages(hide_sender, no_caption), edit_message, profile
"music_items" + download_music(ref, path). Telethon 1.46 (TL layer
233) provides users.GetSavedMusicRequest and UserFull.saved_music,
so profile music is fetched for real (see _saved_music_items).
v0.13.3: fast download (512KB parts x4 per relay POST, progress
file path+".progress", sequential fallback; see _ProgressWriter
notes) and "me" {id,name,username} on ready auth results.
Entity offsets/lengths are UTF-16 code units, which is what
Telegram (and Telethon) use natively; they pass through unchanged
and the markdown parser below computes offsets in UTF-16 units.
Dialog objs additionally carry pinned/archived/muted/verified/
online/last_date/last_outgoing/last_entities/mention_unread/
draft/typing/is_saved/folder_ids; dialogs() returns
{dialogs, folders:[{id,title}], stories:[{chat_id,title,unread}],
session} (folders/stories/archived best-effort). Chat actions:
pin_chat / archive_chat / mute_chat / delete_chat /
clear_history / search_all(query) -> {hits:[{chat_id,chat_title,
message_id,text,date,entities}]}. mark_read takes force=True
only for an explicit user "mark as read" tap (ghost bypass).
"""

import asyncio
import datetime
import base64
import inspect
import json
import os
import random
import re
import string
import threading
import time

os.environ.setdefault("PYTHONDONTWRITEBYTECODE", "1")

# Telethon imported lazily on first start, not module import: it pulls
# the full TL schema and dominated the 7.9s first-open init on device.
_tl = None

# Relay posts currently in flight (any packet, incl. ack batches).
# The poll loop skips a tick while this is non-zero: whatever update
# the poll would fetch is already piggybacking on that response.
_bridge_inflight = 0


def _load_telethon():
    global _tl
    if _tl is not None:
        return _tl
    started = time.time()
    from telethon import TelegramClient, events, functions, utils
    from telethon.errors import (
        PhoneNumberUnoccupiedError,
        SessionPasswordNeededError,
    )
    from telethon.extensions.messagepacker import MessagePacker
    from telethon.network.connection.connection import Connection
    from telethon.network.requeststate import RequestState
    from telethon.sessions import StringSession
    from telethon.tl import TLRequest, types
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
            global _bridge_inflight
            if not self._connected:
                raise ConnectionError("Not connected")
            if _bridge is None:
                raise ConnectionError("Relay bridge not set")
            name = WEB_DC_NAMES.get(self._dc_id, "venus")
            url = "https://{}.web.telegram.org/apiw1".format(name)
            loop = asyncio.get_running_loop()
            _bridge_inflight += 1
            try:
                response = await loop.run_in_executor(
                    None, _bridge.post, url, bytes(data))
            finally:
                _bridge_inflight -= 1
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
        "types": types,
        "utils": utils,
        "PhoneNumberUnoccupiedError": PhoneNumberUnoccupiedError,
        "SessionPasswordNeededError": SessionPasswordNeededError,
        "StringSession": StringSession,
        "RelayConnection": RelayConnection,
    }
    print("telethon import {}ms".format(
        int((time.time() - started) * 1000)))
    return _tl


POLL_INTERVAL = 20.0
POLL_BACKOFF_INTERVAL = 60.0
POLL_ERRORS_BEFORE_BACKOFF = 3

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


# ----------------------------------------------------------------------
# Small duck-typed helpers. Serializers deliberately avoid isinstance
# against Telethon classes (class-name / attribute checks instead) so
# they also work on plain fake objects in unit tests and never force
# the lazy Telethon import.
# ----------------------------------------------------------------------

def _cls(obj):
    return type(obj).__name__ if obj is not None else ""


def _u16len(text):
    """Length in UTF-16 code units (Telegram entity offset unit)."""
    return len(text.encode("utf-16-le", "surrogatepass")) // 2


def _u16slice(text, offset, length):
    raw = text.encode("utf-16-le", "surrogatepass")
    return raw[offset * 2:(offset + length) * 2].decode(
        "utf-16-le", "surrogatepass")


def _marked_peer_id(peer):
    """Peer object -> marked id (user +, chat -, channel -100...)."""
    name = _cls(peer)
    if name == "PeerUser":
        return int(getattr(peer, "user_id", 0) or 0)
    if name == "PeerChat":
        return -int(getattr(peer, "chat_id", 0) or 0)
    if name == "PeerChannel":
        return -(1000000000000 + int(
            getattr(peer, "channel_id", 0) or 0))
    return 0


def _marked_entity_id(entity):
    name = _cls(entity)
    raw = int(getattr(entity, "id", 0) or 0)
    if name == "Chat":
        return -raw
    if name == "Channel":
        return -(1000000000000 + raw)
    return raw


def _entity_kind(entity):
    name = _cls(entity)
    if name == "User":
        return "bot" if getattr(entity, "bot", False) else "user"
    if name == "Channel":
        return "channel" if getattr(entity, "broadcast", False) \
            else "group"
    if name == "Chat":
        return "group"
    if getattr(entity, "broadcast", False):
        return "channel"
    if getattr(entity, "megagroup", False):
        return "group"
    if getattr(entity, "bot", False):
        return "bot"
    return "user"


def _display_name(entity):
    if entity is None:
        return ""
    title = getattr(entity, "title", None)
    if title:
        return title
    first = getattr(entity, "first_name", None) or ""
    last = getattr(entity, "last_name", None) or ""
    name = (first + " " + last).strip()
    if name:
        return name
    return getattr(entity, "username", None) or ""


def _epoch(value):
    if value is None:
        return 0
    if isinstance(value, (int, float)):
        return int(value)
    try:
        return int(value.timestamp())
    except Exception:
        return 0


# ----------------------------------------------------------------------
# Markdown-ish composer parser.
#
#   **bold** / *bold*  _italic_  __underline__  `mono`  ```pre```
#   ||spoiler||  ~~strike~~ / ~strike~  [label](url)
#   lines starting "> " = blockquote
#
# Telegram markdown-v2 style: __ is underline, _ is italic.
# Single _ never fires inside a word, so snake_case stays literal;
# single * / _ require non-space flanking on the inner side, so
# "2 * 3 * 4" stays literal too.
#
# Implemented by hand (not Telethon parse_mode) because quote and
# spoiler need exact control and markers must be stripped with
# UTF-16 offsets computed on the stripped text. Unclosed markers
# stay literal; backslash escapes punctuation. Returns
# (plain_text, [entity dicts]) where entity dicts carry
# type/offset/length/url/user_id (+language for pre, internal).
# ----------------------------------------------------------------------

_INLINE_MARKERS = (
    ("**", "bold"),
    ("__", "underline"),
    ("||", "spoiler"),
    ("~~", "strikethrough"),
)
_LINK_RE = re.compile(r"\[([^\]\n]+)\]\(([^)\s]+)\)")


def _entity(type_, offset, length, url="", user_id=0, language=""):
    return {
        "type": type_,
        "offset": int(offset),
        "length": int(length),
        "url": url or "",
        "user_id": int(user_id or 0),
        "language": language or "",
    }


def _parse_inline(text, depth=0):
    if depth > 10:
        return text, []
    out = []
    entities = []
    out16 = 0

    def emit(chunk):
        nonlocal out16
        if chunk:
            out.append(chunk)
            out16 += _u16len(chunk)

    def emit_formatted(inner, type_, url=""):
        nonlocal out16
        plain, inner_entities = _parse_inline(inner, depth + 1)
        start = out16
        emit(plain)
        for e in inner_entities:
            e = dict(e)
            e["offset"] += start
            entities.append(e)
        entities.append(_entity(type_, start, _u16len(plain), url=url))

    i = 0
    n = len(text)
    while i < n:
        # ```pre``` (optionally ```lang\n...\n```)
        if text.startswith("```", i):
            j = text.find("```", i + 3)
            if j > i + 3:
                content = text[i + 3:j]
                language = ""
                m = re.match(r"([A-Za-z0-9_+-]+)\n", content)
                if m:
                    language = m.group(1)
                    content = content[m.end():]
                if content.startswith("\n"):
                    content = content[1:]
                if content.endswith("\n"):
                    content = content[:-1]
                start = out16
                emit(content)
                entities.append(_entity(
                    "pre", start, _u16len(content), language=language))
                i = j + 3
                continue
            emit("```")
            i += 3
            continue
        # `mono`
        if text[i] == "`":
            j = text.find("`", i + 1)
            if j > i + 1 and "\n" not in text[i + 1:j]:
                content = text[i + 1:j]
                start = out16
                emit(content)
                entities.append(_entity("code", start, _u16len(content)))
                i = j + 1
                continue
            emit("`")
            i += 1
            continue
        # [label](url)
        if text[i] == "[":
            m = _LINK_RE.match(text, i)
            if m:
                emit_formatted(m.group(1), "text_url", url=m.group(2))
                i = m.end()
                continue
            emit("[")
            i += 1
            continue
        # backslash escape of punctuation
        if text[i] == "\\" and i + 1 < n \
                and text[i + 1] in string.punctuation:
            emit(text[i + 1])
            i += 2
            continue
        matched = False
        for marker, type_ in _INLINE_MARKERS:
            if text.startswith(marker, i):
                j = text.find(marker, i + 2)
                if j > i + 2:
                    emit_formatted(text[i + 2:j], type_)
                    i = j + 2
                else:
                    emit(marker)
                    i += 2
                matched = True
                break
        if matched:
            continue
        # Single-marker Telegram style: *bold*, _italic_, ~strike~.
        if text[i] in "*_~":
            marker = text[i]
            prev = text[i - 1] if i > 0 else ""
            nxt = text[i + 1] if i + 1 < n else ""
            # Opener: next char exists, is not space / same marker;
            # "_" additionally must not follow a word char, which
            # keeps snake_case_words literal.
            opener_ok = bool(nxt) and not nxt.isspace() \
                and nxt != marker
            if marker == "_" and (prev.isalnum() or prev == "_"):
                opener_ok = False
            if opener_ok:
                j = i + 1
                closed = False
                while True:
                    j = text.find(marker, j + 1)
                    if j < 0:
                        break
                    inner = text[i + 1:j]
                    after = text[j + 1] if j + 1 < n else ""
                    # Closer: inner non-empty, no space before the
                    # marker, not a doubled marker; "_" closer must
                    # not be followed by a word char either.
                    if not inner or inner[-1].isspace() \
                            or after == marker:
                        continue
                    if marker == "_" and (after.isalnum()
                                           or after == "_"):
                        continue
                    emit_formatted(
                        inner,
                        {"*": "bold", "_": "italic"}.get(
                            marker, "strikethrough"))
                    i = j + 1
                    closed = True
                    break
                if not closed:
                    emit(marker)
                    i += 1
                continue
            emit(marker)
            i += 1
            continue
        emit(text[i])
        i += 1
    return "".join(out), entities


def parse_markdown(text):
    """Composer markdown -> (plain text, entity dicts, UTF-16)."""
    text = text or ""
    if not text:
        return "", []
    # Segment into blockquote / normal line runs. Lines inside a
    # ``` fence are never treated as quote lines.
    segments = []  # (is_quote, [lines])
    in_fence = False
    for line in text.split("\n"):
        is_quote = False
        if not in_fence and (line.startswith("> ") or line == ">"):
            is_quote = True
        if line.lstrip().startswith("```"):
            in_fence = not in_fence
        if segments and segments[-1][0] == is_quote:
            segments[-1][1].append(line)
        else:
            segments.append((is_quote, [line]))

    out = []
    entities = []
    out16 = 0
    for index, (is_quote, lines) in enumerate(segments):
        if is_quote:
            raw = "\n".join(
                line[2:] if line.startswith("> ") else ""
                for line in lines)
        else:
            raw = "\n".join(lines)
        plain, seg_entities = _parse_inline(raw)
        if index > 0:
            out.append("\n")
            out16 += 1
        start = out16
        out.append(plain)
        out16 += _u16len(plain)
        for e in seg_entities:
            e = dict(e)
            e["offset"] += start
            entities.append(e)
        if is_quote and plain:
            entities.append(
                _entity("blockquote", start, _u16len(plain)))
    return "".join(out), entities


def _entity_dicts_to_tl(entity_dicts):
    types = _tl["types"]
    simple = {
        "bold": types.MessageEntityBold,
        "italic": types.MessageEntityItalic,
        "underline": types.MessageEntityUnderline,
        "strike": types.MessageEntityStrike,
        "strikethrough": types.MessageEntityStrike,
        "code": types.MessageEntityCode,
        "blockquote": types.MessageEntityBlockquote,
        "spoiler": types.MessageEntitySpoiler,
        "mention": types.MessageEntityMention,
        "email": types.MessageEntityEmail,
        "phone": types.MessageEntityPhone,
        "hashtag": types.MessageEntityHashtag,
        "bot_command": types.MessageEntityBotCommand,
    }
    out = []
    for e in entity_dicts or []:
        type_ = e["type"]
        if type_ in ("link", "text_url"):
            out.append(types.MessageEntityTextUrl(
                e["offset"], e["length"], e.get("url") or ""))
        elif type_ == "pre":
            out.append(types.MessageEntityPre(
                e["offset"], e["length"], e.get("language") or ""))
        elif type_ in simple:
            out.append(simple[type_](e["offset"], e["length"]))
    return out


# ----------------------------------------------------------------------
# Message / dialog serialization (contract shapes, see module doc).
# ----------------------------------------------------------------------

_ENTITY_TYPES = {
    "MessageEntityBold": "bold",
    "MessageEntityItalic": "italic",
    "MessageEntityUnderline": "underline",
    "MessageEntityStrike": "strikethrough",
    "MessageEntityCode": "code",
    "MessageEntityPre": "pre",
    "MessageEntityBlockquote": "blockquote",
    "MessageEntityExpandableBlockquote": "blockquote",
    # Kotlin styles "text_url"/"url"; the old "link" value matched
    # nothing there, so links rendered as plain text.
    "MessageEntityTextUrl": "text_url",
    "MessageEntityUrl": "url",
    "MessageEntityMention": "mention",
    "MessageEntityMentionName": "text_mention",
    "InputMessageEntityMentionName": "text_mention",
    "MessageEntitySpoiler": "spoiler",
    "MessageEntityEmail": "email",
    "MessageEntityPhone": "phone",
    "MessageEntityHashtag": "hashtag",
    "MessageEntityCashtag": "cashtag",
    "MessageEntityBotCommand": "bot_command",
    "MessageEntityCustomEmoji": "custom_emoji",
}


def _raw_text(message):
    """The unformatted message/caption text, never markdown.

    Telethon's custom Message.message (the TL field) and
    .raw_text are both the plain text the entity offsets index
    into; .text is the parse_mode-formatted rendering and must
    never be serialized (it would inject ** markers and shift
    every offset). Media captions live in the same field, so
    captioned media needs no special case. The client is also
    client.parse_mode=None set in _start so .text can
    never silently format anywhere else either."""
    text = getattr(message, "message", None)
    if isinstance(text, str) and text:
        return text
    raw = getattr(message, "raw_text", None)
    if isinstance(raw, str) and raw:
        return raw
    return text if isinstance(text, str) else ""


def _entity_user_id(entity):
    """Mention-name target id. MessageEntityMentionName carries
    a plain int user_id, but InputMessageEntityMentionName
    carries an InputUser object; int() on that raised and took
    the whole history/dialogs serialization down with it."""
    value = getattr(entity, "user_id", 0)
    if isinstance(value, (int, float)):
        return int(value)
    inner = getattr(value, "user_id", 0)
    return int(inner) if isinstance(inner, (int, float)) else 0


def _entities_obj(message, text):
    """Contract entities for a message. Always a list (possibly
    empty), offsets/lengths UTF-16 units into `text` unchanged.

    Source is message.entities (present on TL Message and on
    Telethon's custom Message alike, captions included; it is
    None only when the message truly has no formatting). If
    that is empty, fall back to get_entities_text(), which
    pairs each entity with its covered text -- it reads the
    same .entities, so it only helps shapes where .entities
    is not directly exposed, but it costs nothing."""
    raw_entities = getattr(message, "entities", None) or []
    if not raw_entities:
        getter = getattr(message, "get_entities_text", None)
        if callable(getter):
            try:
                raw_entities = [
                    pair[0] for pair in (getter() or [])
                    if isinstance(pair, (list, tuple)) and pair
                ]
            except Exception:
                raw_entities = []
    out = []
    for e in raw_entities:
        type_ = _ENTITY_TYPES.get(_cls(e))
        if type_ is None:
            continue  # bank card / unknown: not in contract
        try:
            offset = int(getattr(e, "offset", 0) or 0)
            length = int(getattr(e, "length", 0) or 0)
        except Exception:
            continue
        if length <= 0 or offset < 0:
            continue
        # Clamp into the text (UTF-16 units): a stale/oversized
        # span must never style past the end or split a
        # surrogate pair at the boundary.
        limit = _u16len(text or "")
        if limit and offset >= limit:
            continue
        if limit:
            length = min(length, limit - offset)
        url = getattr(e, "url", "") or ""
        if _cls(e) == "MessageEntityUrl" and not url and text:
            try:
                url = _u16slice(text, offset, length)
            except Exception:
                url = ""
        out.append({
            "type": type_,
            "offset": offset,
            "length": length,
            "url": url,
            "user_id": _entity_user_id(e),
        })
    out.sort(key=lambda e: (e["offset"], -e["length"]))
    return out


_MIME_EXT = {
    "image/jpeg": ".jpg", "image/png": ".png", "image/webp": ".webp",
    "image/gif": ".gif", "video/mp4": ".mp4", "video/webm": ".webm",
    "video/quicktime": ".mov", "audio/mpeg": ".mp3",
    "audio/ogg": ".ogg", "audio/mp4": ".m4a", "audio/wav": ".wav",
    "application/pdf": ".pdf", "application/zip": ".zip",
    "application/x-tgsticker": ".tgs",
    "text/plain": ".txt",
}


def _media_obj(message):
    media = getattr(message, "media", None)
    media_cls = _cls(media)
    msg_id = int(getattr(message, "id", 0) or 0)
    if media_cls == "MessageMediaPhoto":
        photo = getattr(media, "photo", None)
        if _cls(photo) != "Photo":
            return None
        width = height = size = 0
        for s in getattr(photo, "sizes", None) or []:
            w = int(getattr(s, "w", 0) or 0)
            h = int(getattr(s, "h", 0) or 0)
            if w * h >= width * height:
                width, height = w, h
                size = int(getattr(s, "size", 0) or 0)
                if not size:
                    sizes = getattr(s, "sizes", None) or []
                    size = int(sizes[-1]) if sizes else 0
        return {
            "kind": "photo",
            "name": "photo_{}.jpg".format(msg_id),
            "file_name": "photo_{}.jpg".format(msg_id),
            "mime": "image/jpeg",
            "mime_type": "image/jpeg",
            "size": size,
            "duration": 0,
            "width": width,
            "height": height,
            "emoji": "",
        }
    if media_cls != "MessageMediaDocument":
        return None  # webpage preview / poll / geo / ...: no media obj
    doc = getattr(media, "document", None)
    if _cls(doc) != "Document":
        return None
    mime = getattr(doc, "mime_type", "") or ""
    filename = ""
    emoji = ""
    duration = width = height = 0
    has_sticker = has_animated = False
    video_attr = audio_attr = None
    for attr in getattr(doc, "attributes", None) or []:
        name = _cls(attr)
        if name == "DocumentAttributeFilename":
            filename = getattr(attr, "file_name", "") or ""
        elif name == "DocumentAttributeSticker":
            has_sticker = True
            emoji = getattr(attr, "alt", "") or ""
        elif name == "DocumentAttributeAnimated":
            has_animated = True
        elif name == "DocumentAttributeVideo":
            video_attr = attr
        elif name == "DocumentAttributeAudio":
            audio_attr = attr
        elif name == "DocumentAttributeImageSize":
            width = int(getattr(attr, "w", 0) or 0)
            height = int(getattr(attr, "h", 0) or 0)
    if video_attr is not None:
        duration = int(getattr(video_attr, "duration", 0) or 0)
        width = int(getattr(video_attr, "w", 0) or 0) or width
        height = int(getattr(video_attr, "h", 0) or 0) or height
    if audio_attr is not None and not duration:
        duration = int(getattr(audio_attr, "duration", 0) or 0)

    if mime == "application/x-tgsticker":
        kind = "sticker_tgs"
    elif has_sticker:
        kind = "video_sticker" if mime == "video/webm" else "sticker"
    elif mime == "image/webp":
        kind = "sticker"
    elif video_attr is not None and getattr(
            video_attr, "round_message", False):
        kind = "video_message"
    elif audio_attr is not None and getattr(audio_attr, "voice", False):
        kind = "voice"
    elif has_animated or mime == "image/gif":
        kind = "gif"
    elif video_attr is not None or mime.startswith("video/"):
        kind = "video"
    elif audio_attr is not None or mime.startswith("audio/"):
        kind = "audio"
    else:
        kind = "file"

    name = filename
    if not name and kind == "audio" and audio_attr is not None:
        title = getattr(audio_attr, "title", "") or ""
        performer = getattr(audio_attr, "performer", "") or ""
        if title and performer:
            name = "{} - {}".format(performer, title)
        elif title:
            name = title
    if not name:
        name = "{}_{}{}".format(
            kind, msg_id, _MIME_EXT.get(mime, ""))
    return {
        "kind": kind,
        "name": name,
        "file_name": filename or name,
        "mime": mime,
        "mime_type": mime,
        "size": int(getattr(doc, "size", 0) or 0),
        "duration": duration,
        "width": width,
        "height": height,
        "emoji": emoji,
    }


_MEDIA_LABELS = {
    "photo": "[Photo]",
    "video": "[Video]",
    "video_message": "[Video message]",
    "voice": "[Voice message]",
    "audio": "[Audio]",
    "sticker": "[Sticker]",
    "sticker_tgs": "[Sticker]",
    "video_sticker": "[Sticker]",
    "gif": "[GIF]",
    "file": "[File]",
}

_OTHER_MEDIA_LABELS = {
    "MessageMediaPoll": "[Poll]",
    "MessageMediaGeo": "[Location]",
    "MessageMediaGeoLive": "[Live location]",
    "MessageMediaVenue": "[Location]",
    "MessageMediaContact": "[Contact]",
    "MessageMediaGame": "[Game]",
    "MessageMediaStory": "[Story]",
    "MessageMediaGiveaway": "[Giveaway]",
    "MessageMediaGiveawayResults": "[Giveaway]",
}


def _media_label(message):
    if message is None:
        return ""
    media = _media_obj(message)
    if media:
        return _MEDIA_LABELS.get(media["kind"], "[File]")
    media_cls = _cls(getattr(message, "media", None))
    if media_cls == "MessageMediaDice":
        return getattr(getattr(message, "media", None),
                       "emoticon", "") or "[Dice]"
    if media_cls in _OTHER_MEDIA_LABELS:
        return _OTHER_MEDIA_LABELS[media_cls]
    action = getattr(message, "action", None)
    if action is not None:
        return _service_text(message)
    return ""


def _service_text(message):
    """Best-effort human text for service messages (join/pin/...)."""
    action = getattr(message, "action", None)
    name = _cls(action)
    if name in ("MessageActionChatAddUser",
                "MessageActionChatJoinedByLink",
                "MessageActionChatJoinedByRequest"):
        return "joined the group"
    if name == "MessageActionChatDeleteUser":
        return "left the group"
    if name == "MessageActionChatCreate":
        return "created the group"
    if name == "MessageActionChannelCreate":
        return "created the channel"
    if name == "MessageActionChatEditTitle":
        title = getattr(action, "title", "") or ""
        return "renamed to \"{}\"".format(title) if title \
            else "renamed the chat"
    if name == "MessageActionChatEditPhoto":
        return "changed the chat photo"
    if name == "MessageActionChatDeletePhoto":
        return "removed the chat photo"
    if name == "MessageActionPinMessage":
        return "pinned a message"
    if name == "MessageActionPhoneCall":
        return "phone call"
    if name == "MessageActionScreenshotTaken":
        return "took a screenshot"
    if name == "MessageActionContactSignUp":
        return "joined Telegram"
    return ""


def _reactions_obj(message):
    out = []
    reactions = getattr(message, "reactions", None)
    for result in getattr(reactions, "results", None) or []:
        reaction = getattr(result, "reaction", None)
        if _cls(reaction) != "ReactionEmoji":
            continue  # custom emoji reactions have no emoji string
        out.append({
            "emoji": getattr(reaction, "emoticon", "") or "",
            "count": int(getattr(result, "count", 0) or 0),
            "chosen": getattr(result, "chosen_order", None) is not None,
        })
    return out


def _buttons_obj(message):
    """-> (buttons, reply_keyboard) per contract."""
    markup = getattr(message, "reply_markup", None)
    markup_cls = _cls(markup)
    if markup_cls not in ("ReplyInlineMarkup", "ReplyKeyboardMarkup"):
        return [], []
    buttons = []
    reply_keyboard = []
    for row in getattr(markup, "rows", None) or []:
        btn_row = []
        kb_row = []
        for btn in getattr(row, "buttons", None) or []:
            btn_cls = _cls(btn)
            text = getattr(btn, "text", "") or ""
            if markup_cls == "ReplyKeyboardMarkup":
                kb_row.append({"text": text})
                continue
            if btn_cls == "KeyboardButtonUrl":
                btn_row.append({
                    "text": text, "type": "url",
                    "url": getattr(btn, "url", "") or "",
                    "data_b64": "",
                })
            elif btn_cls == "KeyboardButtonCallback":
                data = getattr(btn, "data", b"") or b""
                btn_row.append({
                    "text": text, "type": "callback", "url": "",
                    "data_b64": base64.b64encode(
                        bytes(data)).decode("ascii"),
                })
            elif btn_cls == "KeyboardButtonSwitchInline":
                # No dedicated field in the contract: the inline
                # query rides in "url" so it is not lost.
                btn_row.append({
                    "text": text, "type": "switch",
                    "url": getattr(btn, "query", "") or "",
                    "data_b64": "",
                })
            elif getattr(btn, "url", None):
                # WebView / UrlAuth / SimpleWebView etc.
                btn_row.append({
                    "text": text, "type": "url",
                    "url": btn.url, "data_b64": "",
                })
            else:
                btn_row.append({
                    "text": text, "type": "text",
                    "url": "", "data_b64": "",
                })
        if btn_row:
            buttons.append(btn_row)
        if kb_row:
            reply_keyboard.append(kb_row)
    return buttons, reply_keyboard


def _text_with_entities_text(value):
    if isinstance(value, str):
        return value
    return getattr(value, "text", "") or ""


def _poll_obj(message):
    """MessageMediaPoll -> contract poll obj (or None). Answer
    option bytes ride base64: SendVoteRequest wants the exact
    bytes back, and they are not printable in general."""
    media = getattr(message, "media", None)
    if _cls(media) != "MessageMediaPoll":
        return None
    poll = getattr(media, "poll", None)
    results = getattr(media, "results", None)
    return _poll_obj_from(poll, results)


def _poll_obj_from(poll, results):
    if poll is None:
        return None
    by_option = {}
    for r in getattr(results, "results", None) or []:
        by_option[bytes(getattr(r, "option", b"") or b"")] = r
    total = int(getattr(results, "total_voters", 0) or 0)
    answers = []
    for ans in getattr(poll, "answers", None) or []:
        option = bytes(getattr(ans, "option", b"") or b"")
        r = by_option.get(option)
        voters = int(getattr(r, "voters", 0) or 0) if r else 0
        answers.append({
            "text": _text_with_entities_text(
                getattr(ans, "text", "")),
            "option_b64": base64.b64encode(option).decode("ascii"),
            "voters": voters,
            "percent": int(round(voters * 100.0 / total))
                if total > 0 else 0,
            "chosen": bool(getattr(r, "chosen", False)) if r
                else False,
            "correct": bool(getattr(r, "correct", False)) if r
                else False,
        })
    if not total:
        total = sum(a["voters"] for a in answers)
        for a in answers:
            a["percent"] = int(round(a["voters"] * 100.0 / total)) \
                if total > 0 else 0
    return {
        "question": _text_with_entities_text(
            getattr(poll, "question", "")),
        "answers": answers,
        "total_voters": total,
        "closed": bool(getattr(poll, "closed", False)),
        "multiple_choice": bool(
            getattr(poll, "multiple_choice", False)),
        "quiz": bool(getattr(poll, "quiz", False)),
        "public_voters": bool(
            getattr(poll, "public_voters", False)),
        "voted": any(a["chosen"] for a in answers),
    }


def _contact_obj(entity, mutual=False):
    return {
        "id": _marked_entity_id(entity),
        "first_name": getattr(entity, "first_name", None) or "",
        "last_name": getattr(entity, "last_name", None) or "",
        "name": _display_name(entity),
        "username": getattr(entity, "username", None) or "",
        "phone": getattr(entity, "phone", None) or "",
        "online": _entity_online(entity),
        "mutual": bool(mutual),
        "verified": bool(getattr(entity, "verified", False)),
        "kind": _entity_kind(entity),
    }


def _message_obj(message):
    raw_text = _raw_text(message)
    text = raw_text
    if not text:
        # Service message: the synthesized text is not what any
        # entities index into, so entities must not ride along
        # (see the "entities" field below).
        text = _service_text(message)
    sender_id = 0
    try:
        sender_id = int(getattr(message, "sender_id", 0) or 0)
    except Exception:
        sender_id = 0
    if not sender_id:
        sender_id = _marked_peer_id(getattr(message, "from_id", None))
    sender_name = getattr(message, "post_author", None) or ""
    if not sender_name:
        try:
            sender_name = _display_name(
                getattr(message, "sender", None))
        except Exception:
            sender_name = ""
    reply_to_id = 0
    try:
        reply_to_id = int(
            getattr(message, "reply_to_msg_id", 0) or 0)
    except Exception:
        reply_to = getattr(message, "reply_to", None)
        reply_to_id = int(
            getattr(reply_to, "reply_to_msg_id", 0) or 0)
    # Forum topic root id: reply_to_top_id when the reply header
    # carries it; a direct reply to the topic root message has
    # only reply_to_msg_id (Kotlin treats topic_id==reply target
    # the same when filtering, see tgMessageInTopic).
    topic_id = 0
    reply_header = getattr(message, "reply_to", None)
    if reply_header is not None:
        topic_id = int(getattr(
            reply_header, "reply_to_top_id", 0) or 0)
    forward_from = ""
    fwd = getattr(message, "fwd_from", None)
    if fwd is not None:
        forward_from = (getattr(fwd, "from_name", None)
                        or getattr(fwd, "post_author", None) or "")
    buttons, reply_keyboard = _buttons_obj(message)
    return {
        "id": int(getattr(message, "id", 0) or 0),
        "text": text,
        "outgoing": bool(getattr(message, "out", False)),
        "date": _epoch(getattr(message, "date", None)),
        "sender_id": sender_id,
        "sender_name": sender_name,
        "reply_to_id": reply_to_id,
        "topic_id": topic_id,
        # Filled by _Client._serialize (needs an RPC / cache);
        # "" when not a reply or resolution failed.
        "reply_to_text": "",
        "reply_to_sender": "",
        "forward_from": forward_from,
        "views": int(getattr(message, "views", 0) or 0),
        "entities": _entities_obj(message, raw_text)
        if raw_text else [],
        "media": _media_obj(message),
        "reactions": _reactions_obj(message),
        "poll": _poll_obj(message),
        "buttons": buttons,
        "reply_keyboard": reply_keyboard,
    }


def _dialog_field(dialog, name, default=None):
    """Dialog attribute, falling back to the raw TL dialog
    (dialog.dialog) Telethon wraps: pinned / folder_id /
    notify_settings / unread_mentions_count live there, while
    the custom Dialog only surfaces some of them."""
    value = getattr(dialog, name, None)
    if value is None:
        value = getattr(getattr(dialog, "dialog", None), name, None)
    return default if value is None else value


def _dialog_muted(dialog):
    settings = _dialog_field(dialog, "notify_settings")
    if settings is None:
        return False
    mute_until = getattr(settings, "mute_until", None)
    if isinstance(mute_until, bool):
        return mute_until
    if mute_until is not None:
        # int epoch (2147483647 = forever) or datetime.
        return _epoch(mute_until) > int(time.time())
    return bool(getattr(settings, "silent", False))


def _entity_online(entity):
    status = getattr(entity, "status", None)
    if _cls(status) != "UserStatusOnline":
        return False
    expires = getattr(status, "expires", None)
    return expires is None or _epoch(expires) > int(time.time())


def _dialog_draft(dialog):
    """Server draft text. Telethon's custom Draft exposes
    .text; the raw TL DraftMessage carries .message."""
    draft = getattr(dialog, "draft", None)
    if draft is None:
        draft = getattr(getattr(dialog, "dialog", None),
                        "draft", None)
    if draft is None:
        return ""
    for attr in ("text", "message"):
        value = getattr(draft, attr, None)
        if isinstance(value, str) and value:
            return value
    return ""


def _dialog_obj(dialog, archived_hint=False):
    entity = getattr(dialog, "entity", None)
    last = getattr(dialog, "message", None)
    last_raw = _raw_text(last) if last is not None else ""
    last_text = last_raw or (
        _media_label(last) if last is not None else "")
    folder_raw = _dialog_field(dialog, "folder_id", None)
    folder_id = int(folder_raw or 0)
    return {
        "id": int(getattr(dialog, "id", 0) or 0)
        or _marked_entity_id(entity),
        "title": getattr(dialog, "name", None)
        or _display_name(entity) or "Chat",
        "last": last_text,
        "unread": int(getattr(dialog, "unread_count", 0) or 0),
        "kind": _entity_kind(entity),
        "username": getattr(entity, "username", None) or "",
        "pinned": bool(_dialog_field(dialog, "pinned", False)),
        # Archived iff folder_id == 1. Never trust
        # dialog.archived: the archive-folder response also
        # carries pinned main-list dialogs and Telethon marks
        # the whole page archived, which showed pinned chats
        # as archived. Hint only when folder_id is unknown.
        "archived": folder_id == 1 or (
            folder_raw is None and bool(archived_hint)
            and not bool(_dialog_field(dialog, "pinned", False))),
        "muted": _dialog_muted(dialog),
        "verified": bool(getattr(entity, "verified", False)),
        "online": _entity_online(entity),
        "last_date": _epoch(getattr(last, "date", None))
        if last is not None else 0,
        "last_outgoing": bool(getattr(last, "out", False))
        if last is not None else False,
        # Entities only when the preview IS the raw text; a
        # synthesized "[Photo]" label has no valid offsets.
        # (This field missing entirely was why rich text never
        # rendered in the chat list.)
        "last_entities": _entities_obj(last, last_raw)
        if last_raw else [],
        "mention_unread": int(
            _dialog_field(dialog, "unread_mentions_count", 0)
            or 0),
        # Read marks: inbox = peer messages I have read up to,
        # outbox = my messages the peer has read up to. The
        # outgoing tick is top_message_id <= read_outbox_max_id;
        # unread_count alone says nothing about outgoing state
        # (that mix-up tinted the old list tick).
        "read_inbox_max_id": int(
            _dialog_field(dialog, "read_inbox_max_id", 0) or 0),
        "read_outbox_max_id": int(
            _dialog_field(dialog, "read_outbox_max_id", 0) or 0),
        "top_message_id": int(
            _dialog_field(dialog, "top_message", 0) or 0)
            or (int(getattr(last, "id", 0) or 0)
                if last is not None else 0),
        "draft": _dialog_draft(dialog),
        # Typing is a live update, not dialog state; Kotlin
        # owns it locally. Always "" from here.
        "typing": "",
        "is_saved": bool(getattr(entity, "is_self", False)),
        # Forum supergroup (topics): Channel.forum.
        "forum": bool(getattr(entity, "forum", False)),
        # Filled by _Client._dialogs from the folder filters.
        "folder_ids": [],
    }


def _entity_dialog_obj(entity):
    return {
        "id": _marked_entity_id(entity),
        "title": _display_name(entity) or "Chat",
        "last": "",
        "unread": 0,
        "kind": _entity_kind(entity),
        "username": getattr(entity, "username", None) or "",
        "pinned": False,
        "archived": False,
        "muted": False,
        "verified": bool(getattr(entity, "verified", False)),
        "online": _entity_online(entity),
        "last_date": 0,
        "last_outgoing": False,
        "last_entities": [],
        "mention_unread": 0,
        "read_inbox_max_id": 0,
        "read_outbox_max_id": 0,
        "top_message_id": 0,
        "draft": "",
        "typing": "",
        "is_saved": bool(getattr(entity, "is_self", False)),
        "forum": bool(getattr(entity, "forum", False)),
        "folder_ids": [],
    }


def _parse_ids(ids_csv):
    ids = []
    for part in str(ids_csv or "").split(","):
        part = part.strip()
        if part:
            ids.append(int(part))
    return ids


_INVITE_RE = re.compile(
    r"(?:t\.me/|telegram\.me/)?(?:joinchat/|\+)([A-Za-z0-9_-]+)")
_USERNAME_RE = re.compile(
    r"^(?:https?://)?(?:t\.me/|telegram\.me/)?@?([A-Za-z0-9_]+)"
    r"(?:/.*)?$")


def _parse_target(target):
    """-> ('invite', hash) | ('entity', username-or-int-id)."""
    target = str(target or "").strip()
    m = _INVITE_RE.search(target)
    # "+hash" / "joinchat/hash" anywhere; a bare username never
    # contains '+' or '/', so this cannot swallow a plain username.
    if m and ("+" in target or "joinchat/" in target):
        return "invite", m.group(1)
    if re.fullmatch(r"-?\d+", target):
        return "entity", int(target)
    m = _USERNAME_RE.match(target)
    if m:
        return "entity", m.group(1)
    return "entity", target


def _snippet(text, limit=120):
    text = " ".join(str(text or "").split())
    if len(text) > limit:
        text = text[:limit - 1].rstrip() + "…"
    return text


def _contract_entities(entity_dicts):
    """Parser entity dicts -> contract entity objs."""
    return [{
        "type": e["type"], "offset": e["offset"],
        "length": e["length"], "url": e.get("url") or "",
        "user_id": int(e.get("user_id") or 0),
    } for e in entity_dicts or []]


def _chat_id_of(message):
    try:
        chat_id = int(getattr(message, "chat_id", 0) or 0)
    except Exception:
        chat_id = 0
    if chat_id:
        return chat_id
    return _marked_peer_id(getattr(message, "peer_id", None))


# ----------------------------------------------------------------------
# Fast download (v0.13.3).
#
# Bottleneck analysis: every MTProto packet is one relay POST
# (Apps Script + Worker, ~2-3s). Telethon's download_media is
# strictly sequential and picks its part size from
# utils.get_appropriated_part_size(): 128KB for files <=100MB
# (256KB <=750MB, 512KB above). So a normal file moved 128KB per
# ~2.5s POST = ~50KB/s, and the relay RTT, not bandwidth, was the
# limit. upload.GetFile allows limit up to 512KB with offset a
# multiple of the limit, so:
#
#   * part size 512KB (4x fewer POSTs than 128KB), and
#   * DOWNLOAD_CONCURRENCY GetFile requests per wave, sent as ONE
#     list call client._call(sender, [req, ...]). Telethon's
#     MTProtoSender.send(list) extends the MessagePacker deque
#     atomically, so the whole wave packs into a single MTProto
#     container = a single relay POST whose response container
#     carries all rpc_results. (asyncio.gather of single calls
#     would race the packer: the send loop can drain the deque
#     after the first append, splitting the wave over 2 POSTs.)
#
# One wave therefore moves up to 4 x 512KB = 2MB per relay POST
# (~16x the old bytes/POST). Real speedup is bounded by how fast
# the relay path can move a ~2.7MB base64 envelope, so expect
# several-x, not a guaranteed 16x; the wave size is the knob if
# huge envelopes prove fragile (any fast-path failure falls back
# to the old sequential download_media/download_file).
#
# Cross-DC: files often live on another DC. Telethon's stock path
# discovers that via FILE_MIGRATE and borrows an exported sender
# (auth export/import); we do the same up front when the
# document/photo dc_id differs from the session DC, using
# client._borrow_exported_sender/_return_exported_sender. The
# borrowed sender's RelayConnection is constructed with that
# dc_id, so its packets POST to the right web DC. A FILE_MIGRATE
# mid-download (stale dc_id) re-borrows once. FILE_REFERENCE_
# EXPIRED / FILEREF_UPGRADE_NEEDED refreshes the location once
# via a caller-supplied refetch (message media only; profile
# music has no refetch source and falls back). A FileCdnRedirect
# result also falls back (cdn_supported is never set, matching
# Telethon, so this should not occur).
#
# Progress: JSON {"bytes","total","speed_bps"} written to
# path + ".progress", throttled to ~500ms, atomically replaced,
# deleted when the download finishes (success or failure).
# Kotlin polls that file; see TelegramManager.downloadProgress.
# ----------------------------------------------------------------------

DOWNLOAD_PART_SIZE = 512 * 1024
DOWNLOAD_CONCURRENCY = 4
_PROGRESS_INTERVAL = 0.5


class _ProgressWriter:
    """Throttled path+'.progress' JSON writer (see above)."""

    def __init__(self, path, total):
        self.path = str(path) + ".progress"
        self.total = int(total or 0)
        self.done = 0
        self._started = time.monotonic()
        self._last_write = 0.0
        self.update(0, force=True)

    def update(self, done, force=False):
        self.done = int(done or 0)
        now = time.monotonic()
        if not force and now - self._last_write < _PROGRESS_INTERVAL:
            return
        self._last_write = now
        elapsed = max(now - self._started, 0.001)
        payload = json.dumps({
            "bytes": self.done,
            "total": self.total,
            "speed_bps": int(self.done / elapsed),
        })
        try:
            tmp = self.path + ".tmp"
            with open(tmp, "w") as f:
                f.write(payload)
            os.replace(tmp, self.path)
        except Exception:
            pass  # progress is best-effort, never fails a download

    def callback(self, done, total):
        """Telethon progress_callback(done, total) adapter."""
        if total:
            self.total = int(total)
        self.update(done)

    def finish(self):
        for p in (self.path, self.path + ".tmp"):
            try:
                os.remove(p)
            except Exception:
                pass


async def _parallel_download(fetch_wave, path, total, progress,
                             part_size=DOWNLOAD_PART_SIZE,
                             concurrency=DOWNLOAD_CONCURRENCY):
    """Download `total` bytes to `path` in waves.

    fetch_wave(offsets) -> awaitable of [bytes, ...] aligned with
    offsets, each part part_size long except possibly the last.
    Parts are written at their offsets, so completion order does
    not matter. Raises on any short/long/missing part; the caller
    falls back to a sequential download (which overwrites path).
    """
    total = int(total or 0)
    if total <= 0:
        raise ValueError("fast download needs a known size")
    offsets = list(range(0, total, part_size))
    done = 0
    with open(path, "wb") as f:
        f.truncate(total)
        for i in range(0, len(offsets), concurrency):
            wave = offsets[i:i + concurrency]
            parts = await fetch_wave(wave)
            if parts is None or len(parts) != len(wave):
                raise ValueError(
                    "fast download: wave returned {} parts for {} "
                    "offsets".format(
                        0 if parts is None else len(parts), len(wave)))
            for offset, part in zip(wave, parts):
                part = bytes(part or b"")
                expected = min(part_size, total - offset)
                if len(part) > expected:
                    part = part[:expected]
                if len(part) != expected:
                    raise ValueError(
                        "fast download: short part at {} "
                        "({} of {} bytes)".format(
                            offset, len(part), expected))
                f.seek(offset)
                f.write(part)
                done += len(part)
            progress.update(done)
    if os.path.getsize(path) != total:
        raise ValueError("fast download: size mismatch")
    progress.update(done, force=True)
    return done


def _file_location(media):
    """Message media / Document -> (input_location, dc_id, total)
    or None when the fast path cannot handle it (unknown size,
    cached/stripped photo size, webpage/poll/...). Mirrors
    telethon.utils._get_file_info, except photos use the largest
    entry of photo.sizes (the size _media_obj reports), never a
    video size."""
    types = _tl["types"]
    cls = _cls(media)
    if cls == "MessageMediaDocument":
        media = getattr(media, "document", None)
        cls = _cls(media)
    elif cls == "MessageMediaPhoto":
        media = getattr(media, "photo", None)
        cls = _cls(media)
    if cls == "Document":
        total = int(getattr(media, "size", 0) or 0)
        if total <= 0:
            return None
        return (
            types.InputDocumentFileLocation(
                id=int(media.id),
                access_hash=int(media.access_hash),
                file_reference=bytes(media.file_reference or b""),
                thumb_size="",
            ),
            int(getattr(media, "dc_id", 0) or 0),
            total,
        )
    if cls == "Photo":
        best = None
        best_area = -1
        for s in getattr(media, "sizes", None) or []:
            if _cls(s) not in ("PhotoSize", "PhotoSizeProgressive"):
                continue  # cached/stripped/empty: fallback path
            area = int(getattr(s, "w", 0) or 0) \
                * int(getattr(s, "h", 0) or 0)
            if area >= best_area:
                best, best_area = s, area
        if best is None or not getattr(best, "type", ""):
            return None
        total = int(getattr(best, "size", 0) or 0)
        if not total:
            sizes = getattr(best, "sizes", None) or []
            total = int(max(sizes)) if sizes else 0
        if total <= 0:
            return None
        return (
            types.InputPhotoFileLocation(
                id=int(media.id),
                access_hash=int(media.access_hash),
                file_reference=bytes(media.file_reference or b""),
                thumb_size=best.type,
            ),
            int(getattr(media, "dc_id", 0) or 0),
            total,
        )
    return None


def _is_file_ref_error(exc):
    name = _cls(exc)
    text = str(exc)
    return name in ("FileReferenceExpiredError",
                    "FilerefUpgradeNeededError") \
        or "FILE_REFERENCE_EXPIRED" in text \
        or "FILEREF_UPGRADE_NEEDED" in text


def _migrate_dc(exc):
    if _cls(exc) == "FileMigrateError" \
            or "FILE_MIGRATE" in str(exc):
        return int(getattr(exc, "new_dc", 0) or 0)
    return 0


def _wave_errors(exc):
    """Exceptions carried by a Telethon MultiError, else [exc]."""
    inner = getattr(exc, "exceptions", None)
    if inner:
        return [e for e in inner if e is not None]
    return [exc]


class _Client:
    def __init__(self):
        self.loop = None
        self.thread = None
        self.client = None
        self.phone = None
        self.phone_code_hash = None
        self.poll_task = None
        self.polling = False
        self._poll_gen = 0
        self.inflight = 0  # _call RPCs currently running
        self._name_cache = {}  # marked peer id -> display name
        # marked peer id -> monotonic time of a failed lookup,
        # so an unresolvable sender does not cost an RPC on
        # every history load.
        self._name_miss_cache = {}
        # Ghost mode: while True, mark_read is a no-op and no read
        # acknowledgement is ever sent. Survives start/stop; Kotlin
        # re-applies it via set_ghost_mode. Default off.
        self.ghost_mode = False
        # (chat_id, msg_id) -> (reply snippet, sender name), for
        # reply_to_text/reply_to_sender without refetching.
        self._reply_cache = {}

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
            app_version="0.15.1",
        )
        # Never let Telethon format text: serializers emit
        # raw text + entities and Kotlin renders them.
        # Telethon 1.46: parse_mode is a client property, NOT a
        # constructor kwarg (passing it there raises TypeError).
        try:
            self.client.parse_mode = None
        except Exception:
            pass
        self.client.add_event_handler(
            self._on_new_message, tl["events"].NewMessage)
        self.client.add_event_handler(
            self._on_message_edited, tl["events"].MessageEdited)
        self.client.add_event_handler(
            self._on_message_deleted, tl["events"].MessageDeleted)
        # Read marks arrive as raw updates (no Telethon event
        # class): peer read my messages (outbox), I/other device
        # read incoming (inbox). Without this handler a poll tick
        # fetched them and threw them away, so ticks/badges only
        # moved on a full dialogs refetch.
        read_types = [
            getattr(tl["types"], name) for name in (
                "UpdateReadHistoryInbox",
                "UpdateReadHistoryOutbox",
                "UpdateReadChannelInbox",
                "UpdateReadChannelOutbox",
            ) if hasattr(tl["types"], name)
        ]
        if read_types:
            self.client.add_event_handler(
                self._on_read_update,
                tl["events"].Raw(types=read_types))
        await self.client.connect()
        authorized = await self.client.is_user_authorized()
        result = {
            "auth": "ready" if authorized else "wait_phone",
            "session": self.client.session.save(),
        }
        if authorized:
            # "me" lets Kotlin persist account name/id/username in
            # its cache meta and render it instantly on reopen,
            # before the next connect completes. Best-effort.
            me = await self._me_obj()
            if me:
                result["me"] = me
        return result

    async def _me_obj(self):
        try:
            me = await self.client.get_me()
        except Exception:
            return None
        if me is None:
            return None
        return {
            "id": int(getattr(me, "id", 0) or 0),
            "name": _display_name(me),
            "username": getattr(me, "username", None) or "",
        }

    async def _ready_result(self):
        result = {"auth": "ready", "session": self._session()}
        me = await self._me_obj()
        if me:
            result["me"] = me
        return result

    def stop(self):
        self.polling = False
        self._poll_gen += 1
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
        self._poll_gen += 1
        if self.client is not None:
            await self.client.disconnect()

    def _call(self, coro, timeout=300):
        if self.loop is None:
            coro.close()
            raise RuntimeError("Telegram client not started")
        self.inflight += 1
        try:
            future = asyncio.run_coroutine_threadsafe(coro, self.loop)
            return future.result(timeout=timeout)
        finally:
            self.inflight -= 1

    def _session(self):
        # Never raises: also called from _wrap's error path.
        try:
            return self.client.session.save() if self.client else ""
        except Exception:
            return ""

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
        return await self._ready_result()

    async def _sign_in_password(self, password):
        await self.client.sign_in(password=password)
        return await self._ready_result()

    async def _sign_up(self, code, first_name, last_name):
        await self.client.sign_up(
            code, first_name, last_name,
            phone=self.phone,
            phone_code_hash=self.phone_code_hash)
        return await self._ready_result()

    async def _log_out(self):
        await self.client.log_out()
        return {"auth": "wait_phone", "session": ""}

    # -- serialization with best-effort name resolution ----------------
    async def _serialize(self, messages):
        """Message list -> contract objs, filling missing sender /
        forward names from cache, resolving unknown peers best-effort
        (get_entity is cache/session-first; failures leave "").
        Also fills reply_to_text / reply_to_sender: cache first
        (every serialized message seeds it), else one batched
        get_messages(ids=[...]) per chat, best-effort."""
        messages = [m for m in messages if m is not None]
        objs = [_message_obj(m) for m in messages]
        wanted = {}  # marked id -> [(obj, field)]
        for message, obj in zip(messages, objs):
            if obj["sender_name"] and obj["sender_id"]:
                self._name_cache[obj["sender_id"]] = obj["sender_name"]
            elif obj["sender_id"]:
                wanted.setdefault(obj["sender_id"], []).append(
                    (obj, "sender_name"))
            if not obj["forward_from"]:
                fwd = getattr(message, "fwd_from", None)
                peer_id = _marked_peer_id(
                    getattr(fwd, "from_id", None)) if fwd else 0
                if peer_id:
                    wanted.setdefault(peer_id, []).append(
                        (obj, "forward_from"))
            # Seed the reply cache with this message itself, so a
            # later reply to a visible message needs no RPC.
            chat_id = _chat_id_of(message)
            if chat_id and obj["id"]:
                self._reply_cache[(chat_id, obj["id"])] = (
                    _snippet(obj["text"] or _media_label(message)),
                    obj["sender_name"], obj["sender_id"])
        await self._resolve_replies(messages, objs, wanted)
        # Name resolution, batched: one get_entity([...]) for
        # every unknown peer instead of one sequential RPC per
        # peer (each RPC is a full relay round trip, so a group
        # history with 20 unknown senders used to cost 20).
        # Reply targets are likewise one get_messages(ids=[...])
        # per chat in _resolve_replies, with positive and
        # negative caching -- no per-message RPC remains.
        now = time.monotonic()
        unknown = []
        for peer_id in list(wanted)[:30]:
            if peer_id in self._name_cache:
                continue
            missed_at = self._name_miss_cache.get(peer_id, 0)
            if missed_at and now - missed_at < 600:
                continue
            unknown.append(peer_id)
        if unknown and self.client is not None:
            resolved = {}
            try:
                entities = await self.client.get_entity(unknown)
                if not isinstance(entities, (list, tuple)):
                    entities = [entities]
                for entity in entities:
                    if entity is not None:
                        resolved[_marked_entity_id(entity)] = \
                            _display_name(entity)
            except Exception:
                resolved = {}
            if not resolved and len(unknown) > 1:
                # Batched lookup unsupported / failed wholesale:
                # fall back to per-peer, still capped.
                for peer_id in unknown:
                    try:
                        entity = await self.client.get_entity(
                            peer_id)
                        name = _display_name(entity)
                    except Exception:
                        name = ""
                    if name:
                        resolved[peer_id] = name
            for peer_id in unknown:
                name = resolved.get(peer_id, "")
                if name:
                    self._name_cache[peer_id] = name
                    self._name_miss_cache.pop(peer_id, None)
                else:
                    self._name_miss_cache[peer_id] = now
        for peer_id, slots in wanted.items():
            name = self._name_cache.get(peer_id, "")
            if name:
                for obj, field in slots:
                    obj[field] = name
        for obj in objs:
            if len(obj["text"] or "") > 500:
                self._log(
                    "rich msg id={} text_len={} entities={} "
                    "types={}".format(
                        obj["id"], len(obj["text"]),
                        len(obj["entities"]),
                        sorted({e["type"]
                                for e in obj["entities"]})))
        with_entities = sum(
            1 for obj in objs if obj["entities"])
        if with_entities:
            self._log(
                "serialize {} msgs, {} with entities".format(
                    len(objs), with_entities))
        return objs

    async def _serialize_one(self, message):
        return (await self._serialize([message]))[0]

    async def _resolve_replies(self, messages, objs, wanted):
        """Fill reply_to_text/reply_to_sender on objs in place.
        Unknown sender names are queued into `wanted` for the
        caller's name-resolution pass. Never raises."""
        pending = {}  # chat_id -> {reply_id: [obj, ...]}
        for message, obj in zip(messages, objs):
            reply_id = obj["reply_to_id"]
            if not reply_id:
                continue
            reply_to = getattr(message, "reply_to", None)
            quote = getattr(reply_to, "quote_text", None) or ""
            if quote:
                obj["reply_to_text"] = _snippet(quote)
            # Discussion replies point at another chat's message.
            chat_id = _marked_peer_id(
                getattr(reply_to, "reply_to_peer_id", None)) \
                or _chat_id_of(message)
            if not chat_id:
                continue
            cached = self._reply_cache.get((chat_id, reply_id))
            if cached is not None:
                text, sender, sender_id = cached
                if not obj["reply_to_text"]:
                    obj["reply_to_text"] = text
                obj["reply_to_sender"] = sender
                if not sender and sender_id:
                    wanted.setdefault(sender_id, []).append(
                        (obj, "reply_to_sender"))
            else:
                pending.setdefault(chat_id, {}).setdefault(
                    reply_id, []).append(obj)
        if not pending or self.client is None \
                or not hasattr(self.client, "get_messages"):
            return
        if len(self._reply_cache) > 1000:
            self._reply_cache.clear()
        for chat_id, by_id in pending.items():
            fetched = {}
            try:
                result = await self.client.get_messages(
                    chat_id, ids=list(by_id.keys()))
                if result is None:
                    result = []
                elif not isinstance(result, (list, tuple)):
                    result = [result]
                for m in result:
                    if m is not None:
                        fetched[int(getattr(m, "id", 0) or 0)] = m
            except Exception:
                fetched = {}
            for reply_id, slots in by_id.items():
                target = fetched.get(reply_id)
                if target is None:
                    # Negative-cache: deleted / inaccessible reply
                    # targets must not cost an RPC on every load.
                    self._reply_cache[(chat_id, reply_id)] = ("", "", 0)
                    continue
                tobj = _message_obj(target)
                text = _snippet(
                    tobj["text"] or _media_label(target))
                sender = tobj["sender_name"]
                sender_id = tobj["sender_id"]
                if sender and sender_id:
                    self._name_cache[sender_id] = sender
                self._reply_cache[(chat_id, reply_id)] = (
                    text, sender, sender_id)
                for obj in slots:
                    if not obj["reply_to_text"]:
                        obj["reply_to_text"] = text
                    obj["reply_to_sender"] = sender
                    if not sender and sender_id:
                        wanted.setdefault(sender_id, []).append(
                            (obj, "reply_to_sender"))

    # -- ghost mode / read acknowledgements ------------------------------
    def set_ghost_mode(self, enabled):
        self.ghost_mode = bool(enabled)
        if self.client is not None:
            try:
                self.client._gnet_ghost_mode = self.ghost_mode
            except Exception:
                pass
        return {"ok": True, "ghost": self.ghost_mode,
                "session": self._session()}

    async def _mark_read(self, chat_id, max_id=0, force=False):
        # The ONLY read-acknowledgement path in this module.
        # _dialogs / _history / polling never ack (iter_dialogs and
        # get_messages don't mark read), so ghost mode only has to
        # gate this one call. force=True is the explicit
        # user-tapped "mark as read" (Kotlin markChatRead): that
        # tap is consent for this chat even in ghost mode.
        # Automatic paths (open chat, new message) never force.
        if self.ghost_mode and not force:
            return {"ok": True, "ghost": True,
                    "session": self._session()}
        # clear_mentions/clear_reactions: without them the
        # mention badge was cleared only locally and resurrected
        # on the next dialogs fetch.
        await self.client.send_read_acknowledge(
            int(chat_id), max_id=int(max_id or 0) or None,
            clear_mentions=True, clear_reactions=True)
        return {"ok": True, "ghost": False,
                "chat_id": int(chat_id),
                "read_inbox_max_id": int(max_id or 0),
                "session": self._session()}

    # -- dialogs / history ---------------------------------------------
    # Neither acks reads; see _mark_read.
    async def _dialogs(self, limit):
        """Dialogs + folders + stories + archived, merged.

        The main list is the only essential part; folders,
        stories and archived are each best-effort (own
        try/except, logged) so a failure there can never fail
        the chat list. Each extra is one RPC over the relay.
        limit is clamped: iter_dialogs pages at 100, so a
        larger limit silently multiplies relay round trips."""
        limit = max(1, min(int(limit or 100), 200))
        out = []
        by_id = {}
        async for dialog in self.client.iter_dialogs(limit=limit):
            obj = _dialog_obj(dialog)
            if obj["id"] and obj["title"]:
                self._name_cache[obj["id"]] = obj["title"]
            if obj["id"] and obj["id"] not in by_id:
                by_id[obj["id"]] = obj
                out.append(obj)
        # Archived chats are a separate folder server-side and
        # never appear in the main list.
        try:
            async for dialog in self.client.iter_dialogs(
                    limit=limit, archived=True):
                obj = _dialog_obj(dialog, archived_hint=True)
                if not obj["id"]:
                    continue
                # Only folder_id==1 dialogs are archived. The
                # archive-folder response also carries pinned
                # main-list dialogs; those keep archived=False
                # (and are added below only if the main page
                # missed them). Never force archived=True here.
                if obj["id"] in by_id:
                    if obj["archived"]:
                        by_id[obj["id"]]["archived"] = True
                    continue
                else:
                    by_id[obj["id"]] = obj
                    out.append(obj)
                    if obj["title"]:
                        self._name_cache[obj["id"]] = obj["title"]
        except Exception as e:
            self._log("archived dialogs failed: {}".format(e))
        # folders/stories keys are present only when their
        # fetch succeeded (possibly empty), so Kotlin can tell
        # "none" from "failed" and keep its cached copy on
        # failure instead of wiping the tray/folder tabs.
        self._log(
            "dialogs {} archived={} pinned={} muted={}".format(
                len(out),
                sum(1 for o in out if o["archived"]),
                sum(1 for o in out if o["pinned"]),
                sum(1 for o in out if o["muted"])))
        result = {"dialogs": out, "session": self._session()}
        try:
            result["folders"] = await self._folders(out)
        except Exception as e:
            self._log("dialog folders failed: {}".format(e))
        try:
            result["stories"] = await self._stories()
        except Exception as e:
            self._log("stories failed: {}".format(e))
        return result

    async def _folders(self, dialogs):
        """Real chat folders via messages.GetDialogFilters.
        Fills each dialog obj's folder_ids in place (include +
        pinned peers, minus exclude peers, plus the category
        flags groups/broadcasts/bots/contacts/non_contacts
        matched against kind) and returns [{id, title}].
        The default "All chats" filter has no id/title and is
        skipped; folder 1 is Archive, not a filter."""
        functions = _tl["functions"]
        result = await self.client(
            functions.messages.GetDialogFiltersRequest())
        # Newer layers wrap the list: dialogFilters.filters.
        filters = getattr(result, "filters", None) or result or []
        folders = []
        for dialog_filter in filters:
            if _cls(dialog_filter) == "DialogFilterDefault":
                continue
            folder_id = int(
                getattr(dialog_filter, "id", 0) or 0)
            if not folder_id or folder_id == 1:
                continue  # 1 = Archive, not a folder tab
            title = getattr(dialog_filter, "title", "")
            if not isinstance(title, str):
                # TextWithEntities in newer layers.
                title = getattr(title, "text", "") or ""
            folders.append({"id": folder_id, "title": title})
            include = set()
            for attr in ("include_peers", "pinned_peers"):
                for peer in getattr(dialog_filter, attr, None) \
                        or []:
                    peer_id = _marked_peer_id(peer)
                    if peer_id:
                        include.add(peer_id)
            exclude = set()
            for peer in getattr(dialog_filter, "exclude_peers",
                                None) or []:
                peer_id = _marked_peer_id(peer)
                if peer_id:
                    exclude.add(peer_id)
            for obj in dialogs:
                if obj["id"] in exclude:
                    continue
                member = obj["id"] in include
                if not member:
                    kind = obj.get("kind", "")
                    if kind == "group" and getattr(
                            dialog_filter, "groups", False):
                        member = True
                    elif kind == "channel" and getattr(
                            dialog_filter, "broadcasts", False):
                        member = True
                    elif kind == "bot" and getattr(
                            dialog_filter, "bots", False):
                        member = True
                    elif kind == "user" and (
                            getattr(dialog_filter, "contacts",
                                    False)
                            or getattr(dialog_filter,
                                       "non_contacts", False)):
                        # Contact-ness is not in the dialog obj;
                        # including all users in a contacts-only
                        # folder would be wrong, so only an
                        # explicit include_peers entry counts.
                        member = False
                if member and folder_id not in obj["folder_ids"]:
                    obj["folder_ids"].append(folder_id)
        return folders

    async def _stories(self):
        """Story tray via stories.GetAllStories, best-effort.
        Returns [{chat_id, title, unread}]; unread = any story
        newer than the peer's max_read_id."""
        functions = _tl["functions"]
        result = await self.client(
            functions.stories.GetAllStoriesRequest())
        titles = {}
        for entity in list(getattr(result, "users", None) or []) \
                + list(getattr(result, "chats", None) or []):
            entity_id = _marked_entity_id(entity)
            if entity_id:
                titles[entity_id] = _display_name(entity)
        stories = []
        for peer_stories in getattr(result, "peer_stories",
                                    None) or []:
            chat_id = _marked_peer_id(
                getattr(peer_stories, "peer", None))
            if not chat_id:
                continue
            max_read_id = int(
                getattr(peer_stories, "max_read_id", 0) or 0)
            items = getattr(peer_stories, "stories", None) or []
            unread = any(
                int(getattr(item, "id", 0) or 0) > max_read_id
                for item in items)
            title = titles.get(chat_id) \
                or self._name_cache.get(chat_id, "")
            if title:
                self._name_cache[chat_id] = title
            stories.append({
                "chat_id": chat_id,
                "title": title,
                "unread": bool(unread),
            })
        return stories

    # -- chat actions (pin / archive / mute / delete / clear) -------
    async def _pin_chat(self, chat_id, pinned):
        functions = _tl["functions"]
        peer = await self.client.get_input_entity(int(chat_id))
        await self.client(functions.messages.ToggleDialogPinRequest(
            peer=peer, pinned=bool(pinned)))
        return {"ok": True, "session": self._session()}

    async def _archive_chat(self, chat_id, archived):
        functions = _tl["functions"]
        types = _tl["types"]
        peer = await self.client.get_input_entity(int(chat_id))
        await self.client(functions.folders.EditPeerFoldersRequest(
            folder_peers=[types.InputFolderPeer(
                peer=peer,
                folder_id=1 if archived else 0)]))
        return {"ok": True, "session": self._session()}

    async def _mute_chat(self, chat_id, muted):
        functions = _tl["functions"]
        types = _tl["types"]
        peer = await self.client.get_input_entity(int(chat_id))
        # Only mute_until is set, so show_previews/silent/sound
        # keep their server values. 2147483647 = muted forever.
        await self.client(
            functions.account.UpdateNotifySettingsRequest(
                peer=types.InputNotifyPeer(peer=peer),
                settings=types.InputPeerNotifySettings(
                    mute_until=2147483647 if muted else 0)))
        return {"ok": True, "session": self._session()}

    async def _delete_chat(self, chat_id):
        # revoke=False: delete for me / leave the group, never
        # delete for everyone.
        await self.client.delete_dialog(
            int(chat_id), revoke=False)
        return {"ok": True, "session": self._session()}

    async def _clear_history(self, chat_id):
        functions = _tl["functions"]
        peer = await self.client.get_input_entity(int(chat_id))
        try:
            # just_clear keeps the dialog, empties the history.
            await self.client(
                functions.messages.DeleteHistoryRequest(
                    peer=peer, max_id=0, just_clear=True,
                    revoke=False))
        except Exception:
            # Megagroups/channels reject messages.deleteHistory;
            # channels.deleteHistory is their equivalent (it
            # clears for everyone in a megagroup -- that is the
            # only server semantics there). Reraise if this
            # also fails so Kotlin reverts.
            await self.client(
                functions.channels.DeleteHistoryRequest(
                    channel=peer, max_id=0))
        return {"ok": True, "session": self._session()}

    async def _search_all(self, query):
        """Global message search -> {hits: [{chat_id,
        chat_title, message_id, text, date, entities}]}."""
        query = (query or "").strip()
        if not query:
            return {"hits": [], "session": self._session()}
        hits = []
        async for message in self.client.iter_messages(
                None, search=query, limit=50):
            if message is None:
                continue
            chat_id = _chat_id_of(message)
            raw_text = _raw_text(message)
            text = raw_text or _media_label(message)
            if not chat_id or not text:
                continue
            # message.chat is the cached entity from the search
            # result bundle (no RPC); fall back to name cache.
            title = ""
            try:
                title = _display_name(
                    getattr(message, "chat", None))
            except Exception:
                title = ""
            if not title:
                title = self._name_cache.get(chat_id, "")
            hits.append({
                "chat_id": chat_id,
                "chat_title": title,
                "message_id": int(
                    getattr(message, "id", 0) or 0),
                "text": text,
                "date": _epoch(getattr(message, "date", None)),
                "entities": _entities_obj(message, raw_text)
                if raw_text else [],
            })
        return {"hits": hits, "session": self._session()}

    async def _history(self, chat_id, limit, offset_id,
                       topic_id=0):
        limit = max(1, int(limit))
        # Fetch one extra to know whether older history exists.
        # offset_id=0 -> latest; otherwise messages older than it
        # (Telethon offset_id is exclusive). Forum topic: reply_to
        # = topic root id fetches that topic's thread only.
        kwargs = {}
        if int(topic_id or 0):
            kwargs["reply_to"] = int(topic_id)
        fetched = await self.client.get_messages(
            int(chat_id), limit=limit + 1,
            offset_id=int(offset_id or 0), **kwargs)
        fetched = [m for m in fetched if m is not None]
        has_more = len(fetched) > limit
        messages = list(reversed(fetched[:limit]))  # ascending
        result = {
            "messages": await self._serialize(messages),
            "has_more": has_more,
            "session": self._session(),
        }
        # Fresh read marks for the open chat (first page only;
        # older pages must not rewind them). Best-effort: the
        # dialogs payload + raw read updates also carry these.
        if not int(offset_id or 0):
            try:
                result.update(await self._peer_read_state(chat_id))
            except Exception as e:
                self._log("peer read state failed: {}".format(e))
        result["session"] = self._session()
        return result

    async def _peer_read_state(self, chat_id):
        functions = _tl["functions"]
        types = _tl["types"]
        peer = await self.client.get_input_entity(int(chat_id))
        result = await self.client(
            functions.messages.GetPeerDialogsRequest(
                peers=[types.InputDialogPeer(peer=peer)]))
        for dialog in getattr(result, "dialogs", None) or []:
            return {
                "read_inbox_max_id": int(getattr(
                    dialog, "read_inbox_max_id", 0) or 0),
                "read_outbox_max_id": int(getattr(
                    dialog, "read_outbox_max_id", 0) or 0),
                "unread": int(getattr(
                    dialog, "unread_count", 0) or 0),
                "mention_unread": int(getattr(
                    dialog, "unread_mentions_count", 0) or 0),
            }
        return {}

    # -- sending ---------------------------------------------------------
    def _fallback_sent_obj(self, plain, entity_dicts, reply_to_id,
                           msg_id=0):
        return {
            "id": int(msg_id or 0),
            "text": plain,
            "outgoing": True,
            "date": int(time.time()),
            "sender_id": 0,
            "sender_name": "",
            "reply_to_id": int(reply_to_id or 0),
            "reply_to_text": "",
            "reply_to_sender": "",
            "forward_from": "",
            "views": 0,
            "entities": _contract_entities(entity_dicts),
            "media": None,
            "reactions": [],
            "poll": None,
            "buttons": [],
            "reply_keyboard": [],
        }

    async def _serialize_sent(self, message, plain, entity_dicts):
        """Serialize a just-sent/edited message, guaranteeing the
        entities we sent are present so it renders formatted
        immediately even if the server echo omits them."""
        obj = await self._serialize_one(message)
        if entity_dicts and not obj["entities"] \
                and obj["text"] == plain:
            obj["entities"] = _contract_entities(entity_dicts)
        return obj

    async def _send_message(self, chat_id, text, reply_to_id,
                            quote_text, topic_id=0):
        chat_id = int(chat_id)
        reply_to_id = int(reply_to_id or 0)
        topic_id = int(topic_id or 0)
        plain, entity_dicts = parse_markdown(text or "")
        tl_entities = _entity_dicts_to_tl(entity_dicts)
        if quote_text and reply_to_id:
            functions = _tl["functions"]
            types = _tl["types"]
            request = functions.messages.SendMessageRequest(
                peer=chat_id,
                message=plain,
                entities=tl_entities or None,
                reply_to=types.InputReplyToMessage(
                    reply_to_msg_id=reply_to_id,
                    top_msg_id=topic_id or None,
                    quote_text=quote_text),
            )
            result = await self.client(request)
            if _cls(result) == "UpdateShortSentMessage":
                obj = self._fallback_sent_obj(
                    plain, entity_dicts, reply_to_id,
                    msg_id=getattr(result, "id", 0))
                if getattr(result, "date", None):
                    obj["date"] = _epoch(result.date)
                return {"message": obj, "session": self._session()}
            message = None
            try:
                input_chat = await self.client.get_input_entity(chat_id)
                message = self.client._get_response_message(
                    request, result, input_chat)
            except Exception:
                message = None
            if message is None:
                obj = self._fallback_sent_obj(
                    plain, entity_dicts, reply_to_id)
                return {"message": obj, "session": self._session()}
            return {
                "message": await self._serialize_sent(
                    message, plain, entity_dicts),
                "session": self._session(),
            }
        message = await self.client.send_message(
            chat_id, plain,
            # In a forum topic with no specific reply target,
            # replying to the topic root posts into the topic.
            reply_to=reply_to_id or topic_id or None,
            formatting_entities=tl_entities,
            parse_mode=None,
        )
        return {
            "message": await self._serialize_sent(
                message, plain, entity_dicts),
            "session": self._session(),
        }

    async def _edit_message(self, chat_id, msg_id, text):
        plain, entity_dicts = parse_markdown(text or "")
        message = await self.client.edit_message(
            int(chat_id), int(msg_id), plain,
            formatting_entities=_entity_dicts_to_tl(entity_dicts),
            parse_mode=None,
        )
        if message is None:
            obj = self._fallback_sent_obj(
                plain, entity_dicts, 0, msg_id=int(msg_id))
            return {"message": obj, "session": self._session()}
        return {
            "message": await self._serialize_sent(
                message, plain, entity_dicts),
            "session": self._session(),
        }

    async def _react(self, chat_id, msg_id, emoji):
        functions = _tl["functions"]
        types = _tl["types"]
        emoji = (emoji or "").strip()
        reaction = [types.ReactionEmoji(emoji)] if emoji else []
        await self.client(functions.messages.SendReactionRequest(
            peer=int(chat_id), msg_id=int(msg_id), reaction=reaction))
        reactions = []
        try:
            message = await self.client.get_messages(
                int(chat_id), ids=int(msg_id))
            if message is not None:
                reactions = _reactions_obj(message)
        except Exception:
            reactions = []
        return {
            "ok": True,
            "reactions": reactions,
            "session": self._session(),
        }

    async def _delete_messages(self, chat_id, ids_csv, revoke):
        ids = _parse_ids(ids_csv)
        if ids:
            await self.client.delete_messages(
                int(chat_id), ids, revoke=bool(revoke))
        return {"ok": True, "session": self._session()}

    async def _forward_messages(self, from_id, to_id, ids_csv,
                                hide_sender=False, no_caption=False):
        from_id = int(from_id)
        to_id = int(to_id)
        ids = _parse_ids(ids_csv)
        hide_sender = bool(hide_sender)
        no_caption = bool(no_caption)
        if not ids:
            return {"messages": [], "session": self._session()}
        # Telethon 1.46 forward_messages supports both drop_author
        # and drop_media_captions (1.36 lacked the latter, hence
        # the raw-request fallback below). Inspect instead of
        # assuming, so either version takes a correct path.
        try:
            params = inspect.signature(
                self.client.forward_messages).parameters
        except (TypeError, ValueError):
            params = {}
        kwargs = {}
        if "drop_author" in params:
            kwargs["drop_author"] = hide_sender
        if "drop_media_captions" in params:
            kwargs["drop_media_captions"] = no_caption
        needs_drop_captions = no_caption \
            and "drop_media_captions" not in params
        needs_drop_author = hide_sender and "drop_author" not in params
        if needs_drop_captions or needs_drop_author:
            sent = await self._forward_raw_or_manual(
                from_id, to_id, ids, hide_sender, no_caption)
        else:
            sent = await self.client.forward_messages(
                to_id, ids, from_peer=from_id, **kwargs)
        if not isinstance(sent, (list, tuple)):
            sent = [sent]
        return {
            "messages": await self._serialize(
                [m for m in sent if m is not None]),
            "session": self._session(),
        }

    async def _forward_raw_or_manual(self, from_id, to_id, ids,
                                     hide_sender, no_caption):
        """Forward flags the high-level API lacks. Preferred: the
        raw TL ForwardMessagesRequest (drop_author +
        drop_media_captions, server-side, no re-upload over the
        relay). Only when that is unavailable (no TL loaded / no
        input-peer resolution) fall back to manual re-send:
        media re-sent with an empty caption, text re-sent with its
        entities. Manual loses album grouping and forward metadata
        (which hide_sender/no_caption want gone anyway) and may
        re-upload; it is best-effort. A raw-request failure is NOT
        retried manually: the forward may have landed server-side
        and a manual retry would duplicate it."""
        if _tl is not None and callable(self.client) \
                and hasattr(self.client, "get_input_entity"):
            functions = _tl["functions"]
            from_peer = await self.client.get_input_entity(from_id)
            to_peer = await self.client.get_input_entity(to_id)
            request = functions.messages.ForwardMessagesRequest(
                from_peer=from_peer,
                id=list(ids),
                to_peer=to_peer,
                drop_author=True if hide_sender else None,
                drop_media_captions=True if no_caption else None,
                random_id=[random.getrandbits(63) for _ in ids],
            )
            result = await self.client(request)
            getter = getattr(
                self.client, "_get_response_message", None)
            if getter is not None:
                sent = getter(request, result, to_peer)
                if sent is not None:
                    return sent if isinstance(sent, list) else [sent]
            # Fall through to update extraction.
            updates = getattr(result, "updates", None) or []
            return [u.message for u in updates
                    if getattr(u, "message", None) is not None]
        originals = await self.client.get_messages(
            from_id, ids=list(ids))
        if originals is None:
            originals = []
        elif not isinstance(originals, (list, tuple)):
            originals = [originals]
        sent = []
        for message in originals:
            if message is None:
                continue
            media = getattr(message, "media", None)
            if media is not None and _media_obj(message) is not None:
                sent.append(await self.client.send_file(
                    to_id, media, caption="",
                    formatting_entities=[], parse_mode=None))
            else:
                sent.append(await self.client.send_message(
                    to_id, getattr(message, "message", "") or "",
                    formatting_entities=list(
                        getattr(message, "entities", None) or []),
                    parse_mode=None))
        return sent

    # -- media -----------------------------------------------------------
    def _log(self, message):
        if _bridge is not None:
            try:
                _bridge.log(message)
            except Exception:
                pass

    async def _fast_download(self, location, dc_id, total, path,
                             progress, refresh_location=None):
        """512KB parts, DOWNLOAD_CONCURRENCY per wave, one list
        call (= one MTProto container = one relay POST) per wave.
        See the fast-download notes above _ProgressWriter.
        refresh_location: async () -> (location, dc_id, total)|None,
        used once on FILE_REFERENCE_EXPIRED. Raises on any failure;
        callers fall back to download_media/download_file."""
        client = self.client
        get_file = _tl["functions"].upload.GetFileRequest
        state = {"location": location, "refreshed": False,
                 "migrated": False}
        borrowed = []

        async def sender_for(target_dc):
            session_dc = 0
            try:
                session_dc = int(client.session.dc_id or 0)
            except Exception:
                pass
            if target_dc and session_dc and target_dc != session_dc:
                sender = await client._borrow_exported_sender(
                    target_dc)
                borrowed.append(sender)
                return sender
            return client._sender

        sender = await sender_for(int(dc_id or 0))

        async def fetch_wave(offsets):
            nonlocal sender
            while True:
                requests = [
                    get_file(state["location"], offset=offset,
                             limit=DOWNLOAD_PART_SIZE)
                    for offset in offsets
                ]
                try:
                    # One list call: sender.send(list) extends the
                    # packer deque atomically -> one container ->
                    # one relay POST for the whole wave.
                    results = await client._call(sender, requests)
                except Exception as e:
                    errors = _wave_errors(e)
                    migrate = next(
                        (_migrate_dc(x) for x in errors
                         if _migrate_dc(x)), 0)
                    if migrate and not state["migrated"]:
                        state["migrated"] = True
                        sender = await sender_for(migrate)
                        continue
                    if any(_is_file_ref_error(x) for x in errors) \
                            and not state["refreshed"] \
                            and refresh_location is not None:
                        state["refreshed"] = True
                        fresh = await refresh_location()
                        if fresh:
                            state["location"] = fresh[0]
                            if fresh[1]:
                                sender = await sender_for(fresh[1])
                            continue
                    raise
                parts = []
                for result in results or []:
                    if _cls(result) == "FileCdnRedirect":
                        raise ValueError(
                            "fast download: CDN redirect")
                    data = getattr(result, "bytes", None)
                    if data is None:
                        raise ValueError(
                            "fast download: empty GetFile result")
                    parts.append(bytes(data))
                return parts

        try:
            await _parallel_download(
                fetch_wave, path, total, progress)
        finally:
            for borrowed_sender in borrowed:
                try:
                    await client._return_exported_sender(
                        borrowed_sender)
                except Exception:
                    pass

    async def _download_media(self, chat_id, msg_id, path):
        message = await self.client.get_messages(
            int(chat_id), ids=int(msg_id))
        if message is None or _media_obj(message) is None:
            raise ValueError("Message has no downloadable media")
        parent = os.path.dirname(os.path.abspath(path))
        if parent:
            os.makedirs(parent, exist_ok=True)
        media = _media_obj(message)
        progress = _ProgressWriter(
            path, media["size"] if media else 0)
        fast = False
        try:
            located = _file_location(
                getattr(message, "media", None))
            if located is not None:
                location, dc_id, total = located
                progress.total = total
                doc_id = int(getattr(location, "id", 0) or 0)

                async def refresh_location():
                    fresh_msg = await self.client.get_messages(
                        int(chat_id), ids=int(msg_id))
                    if fresh_msg is None:
                        return None
                    fresh = _file_location(
                        getattr(fresh_msg, "media", None))
                    # Media edited to a different file: do not
                    # silently download the replacement.
                    if fresh is None or int(
                            getattr(fresh[0], "id", 0) or 0) != doc_id:
                        return None
                    return fresh

                try:
                    await self._fast_download(
                        location, dc_id, total, path, progress,
                        refresh_location=refresh_location)
                    fast = True
                except Exception as e:
                    self._log(
                        "fast download failed, falling back: "
                        "{}: {}".format(type(e).__name__, e))
            if not fast:
                saved = await self.client.download_media(
                    message, file=path,
                    progress_callback=progress.callback)
                if not saved:
                    raise ValueError("Download failed")
                path = saved
        finally:
            progress.finish()
        return {
            "path": path,
            "size": os.path.getsize(path),
            "name": os.path.basename(path),
            "mime": media["mime"] if media else "",
            "fast": fast,
            "session": self._session(),
        }

    async def _download_music(self, ref, path):
        """Download a profile-music document by its opaque ref
        (see _encode_music_ref). Fast path first (no file-reference
        refresh source exists for a bare ref, so an expired ref
        falls back); fallback reconstructs the Document and uses
        download_media, then a raw InputDocumentFileLocation +
        download_file."""
        info = _decode_music_ref(ref)
        types = _tl["types"]
        parent = os.path.dirname(os.path.abspath(path))
        if parent:
            os.makedirs(parent, exist_ok=True)
        attributes = []
        if info.get("file_name"):
            attributes.append(types.DocumentAttributeFilename(
                info["file_name"]))
        document = types.Document(
            id=int(info["id"]),
            access_hash=int(info["access_hash"]),
            file_reference=base64.b64decode(
                info.get("file_reference") or ""),
            date=None,
            mime_type=info.get("mime") or "audio/mpeg",
            size=int(info.get("size") or 0),
            dc_id=int(info.get("dc_id") or 0),
            attributes=attributes,
        )
        progress = _ProgressWriter(path, document.size)
        fast = False
        saved = None
        try:
            located = _file_location(document)
            if located is not None:
                location, dc_id, total = located
                try:
                    await self._fast_download(
                        location, dc_id, total, path, progress)
                    fast = True
                    saved = path
                except Exception as e:
                    self._log(
                        "fast music download failed, falling "
                        "back: {}: {}".format(
                            type(e).__name__, e))
            if not fast:
                try:
                    saved = await self.client.download_media(
                        document, file=path,
                        progress_callback=progress.callback)
                except Exception:
                    saved = None
                if not saved:
                    location = types.InputDocumentFileLocation(
                        id=document.id,
                        access_hash=document.access_hash,
                        file_reference=document.file_reference,
                        thumb_size="",
                    )
                    await self.client.download_file(
                        location, file=path,
                        dc_id=document.dc_id or None,
                        file_size=document.size or None,
                        progress_callback=progress.callback)
                    saved = path
        finally:
            progress.finish()
        if not saved or not os.path.exists(saved):
            raise ValueError("Download failed")
        return {
            "path": saved,
            "size": os.path.getsize(saved),
            "name": os.path.basename(saved),
            "mime": document.mime_type,
            "fast": fast,
            "session": self._session(),
        }

    async def _upload_file(self, chat_id, path, caption):
        plain, entity_dicts = parse_markdown(caption or "")
        message = await self.client.send_file(
            int(chat_id), path,
            caption=plain,
            formatting_entities=_entity_dicts_to_tl(entity_dicts),
            parse_mode=None,
            force_document=False,
        )
        return {
            "message": await self._serialize_sent(
                message, plain, entity_dicts),
            "session": self._session(),
        }

    async def _download_avatar(self, chat_id, path):
        parent = os.path.dirname(os.path.abspath(path))
        if parent:
            os.makedirs(parent, exist_ok=True)
        saved = await self.client.download_profile_photo(
            int(chat_id), file=path)
        if not saved:
            raise ValueError("No profile photo")
        return {
            "path": saved,
            "size": os.path.getsize(saved),
            "session": self._session(),
        }

    async def _saved_music_items(self, entity):
        """Profile saved music via users.GetSavedMusicRequest
        (Telethon 1.46 / TL layer 233; absent in 1.36, whose stub
        here also called it with the wrong arity). Returns
        users.SavedMusic(count, documents) — or
        SavedMusicNotModified(count) when hash matches, which
        hash=0 never does — parsed by _music_items via its
        .documents. Best-effort: any failure (privacy, flood,
        old layer) logs and returns []."""
        if _tl is None or self.client is None:
            return []
        request_cls = getattr(
            _tl["functions"].users, "GetSavedMusicRequest", None)
        if request_cls is None:
            return []
        try:
            # Request wants an InputUser; get_input_entity gives an
            # InputPeerUser, utils.get_input_user converts it (the
            # request's resolve() would too, but be explicit).
            # Fall back to the entity itself, which resolve()
            # also accepts.
            try:
                input_user = _tl["utils"].get_input_user(
                    await self.client.get_input_entity(entity))
            except Exception:
                input_user = entity
            result = await self.client(request_cls(
                id=input_user, offset=0, limit=100, hash=0))
        except Exception as e:
            if _bridge is not None:
                try:
                    _bridge.log("saved music fetch failed: {}: {}"
                                .format(type(e).__name__, e))
                except Exception:
                    pass
            return []
        return _music_items(result)

    # -- profile -----------------------------------------------------------
    async def _profile(self, chat_id):
        functions = _tl["functions"]
        entity = await self.client.get_entity(int(chat_id))
        kind = _entity_kind(entity)
        photo = getattr(entity, "photo", None)
        result = {
            "id": _marked_entity_id(entity),
            "title": _display_name(entity) or "Chat",
            "kind": kind,
            "username": getattr(entity, "username", None) or "",
            "bio": "",
            "phone": getattr(entity, "phone", None) or "",
            "birthday": "",
            "members": int(
                getattr(entity, "participants_count", 0) or 0),
            "online": "",
            "verified": bool(getattr(entity, "verified", False)),
            "bot_commands": [],
            "common_chats": 0,
            "has_avatar": photo is not None
            and not _cls(photo).endswith("Empty"),
            "music": "",
            "music_items": [],
            "profile_videos": 0,
            "blocked": False,
            "is_self": bool(getattr(entity, "is_self", False)),
            "first_name": getattr(entity, "first_name", None) or "",
            "last_name": getattr(entity, "last_name", None) or "",
            "has_public_photo": False,
            "session": self._session(),
        }
        status = getattr(entity, "status", None)
        status_cls = _cls(status)
        if status_cls == "UserStatusOnline":
            result["online"] = "online"
        elif status_cls == "UserStatusRecently":
            result["online"] = "recently"
        elif status_cls == "UserStatusLastWeek":
            result["online"] = "last week"
        elif status_cls == "UserStatusLastMonth":
            result["online"] = "last month"
        elif status_cls == "UserStatusOffline":
            was = _epoch(getattr(status, "was_online", None))
            result["online"] = "last seen {}".format(
                time.strftime("%d.%m.%Y %H:%M",
                              time.localtime(was))) if was else "offline"
        try:
            if _cls(entity) == "User":
                full = await self.client(
                    functions.users.GetFullUserRequest(entity))
                fu = full.full_user
                result["bio"] = getattr(fu, "about", None) or ""
                result["common_chats"] = int(
                    getattr(fu, "common_chats_count", 0) or 0)
                birthday = getattr(fu, "birthday", None)
                if birthday is not None:
                    result["birthday"] = "{:02d}.{:02d}".format(
                        int(birthday.day), int(birthday.month))
                    if getattr(birthday, "year", None):
                        result["birthday"] += ".{}".format(
                            int(birthday.year))
                # UserFull.saved_music is a single Document (the
                # headline track); GetSavedMusicRequest returns the
                # full list. Fetch the list and merge the single
                # item in (deduped by document id) so a failed /
                # empty list fetch still shows the headline track.
                music = getattr(fu, "saved_music", None)
                single = []
                if music is not None:
                    result["music"] = _music_title(music)
                    single = _music_items(music)
                result["music_items"] = _merge_music_items(
                    await self._saved_music_items(entity), single)
                if result["music_items"] and not result["music"]:
                    first = result["music_items"][0]
                    result["music"] = " - ".join(
                        p for p in (first["performer"],
                                    first["title"]) if p)
                bot_info = getattr(fu, "bot_info", None)
                result["bot_commands"] = _bot_commands(bot_info)
                if getattr(fu, "profile_photo", None) is not None:
                    result["has_avatar"] = True
                result["blocked"] = bool(
                    getattr(fu, "blocked", False))
                # fallback_photo is the PUBLIC photo: shown to
                # people who may not see the main profile photo.
                result["has_public_photo"] = getattr(
                    fu, "fallback_photo", None) is not None
            elif _cls(entity) == "Channel":
                full = await self.client(
                    functions.channels.GetFullChannelRequest(entity))
                fc = full.full_chat
                result["bio"] = getattr(fc, "about", None) or ""
                result["members"] = int(
                    getattr(fc, "participants_count", 0)
                    or result["members"] or 0)
                online_count = getattr(fc, "online_count", None)
                if online_count:
                    result["online"] = "{} online".format(
                        int(online_count))
            elif _cls(entity) == "Chat":
                full = await self.client(
                    functions.messages.GetFullChatRequest(
                        int(entity.id)))
                fc = full.full_chat
                result["bio"] = getattr(fc, "about", None) or ""
                participants = getattr(fc, "participants", None)
                members = getattr(participants, "participants", None)
                if members:
                    result["members"] = len(members)
        except Exception:
            pass  # best-effort: entity-level fields already filled
        result["session"] = self._session()
        return result

    # -- profile photos / forum topics ------------------------------------
    async def _profile_photos(self, chat_id, limit=100):
        """All profile photos, newest first (index 0 = current).
        Each: {id,date,has_video,width,height,current}. Video
        profile photos are Photo objects with video_sizes; the
        still sizes are only the poster frame."""
        entity = await self.client.get_entity(int(chat_id))
        try:
            photos = await self.client.get_profile_photos(
                entity,
                limit=max(1, min(int(limit or 100), 100)))
        except Exception as e:
            # get_profile_photos is user-only (GetUserPhotos);
            # channels/groups expose only the current photo.
            self._log("profile_photos {}: {}: {}".format(
                _cls(entity), type(e).__name__, e))
            photos = []
            photo = getattr(entity, "photo", None)
            if photo is not None and not _cls(photo).endswith(
                    "Empty"):
                photos = [photo]
        out = []
        for index, photo in enumerate(photos or []):
            width = height = 0
            for size in getattr(photo, "sizes", None) or []:
                w = int(getattr(size, "w", 0) or 0)
                h = int(getattr(size, "h", 0) or 0)
                if w * h >= width * height:
                    width, height = w, h
            out.append({
                "id": str(int(getattr(photo, "id", 0) or 0)),
                "date": _epoch(getattr(photo, "date", None)),
                "has_video": bool(
                    getattr(photo, "video_sizes", None)),
                "width": width,
                "height": height,
                "current": index == 0,
            })
        self._log("profile_photos chat={} count={} video={}"
                  .format(chat_id, len(out),
                          sum(1 for o in out if o["has_video"])))
        return {"photos": out, "session": self._session()}

    async def _download_profile_photo(self, chat_id, photo_id,
                                      path):
        """Download one profile photo by id (photo_id ""/0 =
        current). Video profile photos download the MP4 via
        upload.GetFile on the video size's thumb type, so the
        viewer plays motion instead of the poster frame; any
        failure there falls back to the still."""
        entity = await self.client.get_entity(int(chat_id))
        photos = await self.client.get_profile_photos(
            entity, limit=100)
        wanted = str(photo_id or "")
        photo = None
        for candidate in photos or []:
            if not wanted or wanted == "0" or str(int(
                    getattr(candidate, "id", 0) or 0)) == wanted:
                photo = candidate
                break
        if photo is None and len(photos or []) == 1:
            photo = photos[0]  # channel/group current photo
        if photo is None:
            raise ValueError("Profile photo not found")
        parent = os.path.dirname(os.path.abspath(path))
        if parent:
            os.makedirs(parent, exist_ok=True)
        video_sizes = [
            v for v in (getattr(photo, "video_sizes", None) or [])
            if int(getattr(v, "size", 0) or 0) > 0
            and getattr(v, "type", "")]
        if video_sizes:
            video = max(video_sizes, key=lambda v: int(v.size))
            try:
                types = _tl["types"]
                functions = _tl["functions"]
                location = types.InputPhotoFileLocation(
                    id=int(photo.id),
                    access_hash=int(photo.access_hash),
                    file_reference=bytes(photo.file_reference),
                    thumb_size=str(video.type))
                offset = 0
                total = int(video.size)
                with open(path, "wb") as handle:
                    while offset < total:
                        result = await self.client(
                            functions.upload.GetFileRequest(
                                location=location, offset=offset,
                                limit=512 * 1024))
                        chunk = getattr(result, "bytes", b"") or b""
                        if not chunk:
                            break
                        handle.write(chunk)
                        offset += len(chunk)
                # Validate MP4 magic: a poster JPEG saved as
                # .mp4 played as a static/black video.
                head = b""
                if os.path.exists(path):
                    with open(path, "rb") as fh:
                        head = fh.read(12)
                if offset > 0 and head[4:8] == b"ftyp":
                    self._log(
                        "profile video chat={} bytes={}/{}"
                        .format(chat_id, offset, total))
                    return {
                        "path": path,
                        "size": os.path.getsize(path),
                        "mime": "video/mp4",
                        "is_video": True,
                        "photo_id": str(int(photo.id)),
                        "session": self._session(),
                    }
            except Exception as e:
                self._log(
                    "profile video download failed, still "
                    "fallback: {}: {}".format(type(e).__name__, e))
        saved = await self.client.download_media(photo, file=path)
        if not saved:
            raise ValueError("Profile photo download failed")
        return {
            "path": saved,
            "size": os.path.getsize(saved),
            "mime": "image/jpeg",
            "is_video": False,
            "photo_id": str(int(getattr(photo, "id", 0) or 0)),
            "session": self._session(),
        }

    async def _topics(self, chat_id, limit=100):
        """Forum topics via messages.GetForumTopics. Each:
        {id,title,unread,pinned,closed,last_date,last,
        last_entities,icon_emoji_id}. Pinned first, then newest
        activity (server order is already that; keep it)."""
        functions = _tl["functions"]
        peer = await self.client.get_input_entity(int(chat_id))
        page_limit = max(1, min(int(limit or 100), 100))
        raw_topics = []
        top_messages = {}
        offset_date = offset_id = offset_topic = 0
        seen_topics = set()
        for _page in range(3):
            result = await self.client(
                functions.messages.GetForumTopicsRequest(
                    peer=peer, offset_date=offset_date,
                    offset_id=offset_id,
                    offset_topic=offset_topic,
                    limit=page_limit))
            for message in getattr(result, "messages", None) \
                    or []:
                if message is not None:
                    top_messages[int(getattr(message, "id", 0)
                                     or 0)] = message
            page_topics = [
                t for t in getattr(result, "topics", None) or []
                if _cls(t) == "ForumTopic"
                and int(getattr(t, "id", 0) or 0)
                not in seen_topics]
            for t in page_topics:
                seen_topics.add(int(getattr(t, "id", 0) or 0))
            raw_topics.extend(page_topics)
            if len(page_topics) < page_limit or not page_topics:
                break
            last = page_topics[-1]
            offset_topic = int(getattr(last, "id", 0) or 0)
            offset_id = int(getattr(last, "top_message", 0) or 0)
            top = top_messages.get(offset_id)
            offset_date = _epoch(getattr(top, "date", None)) \
                if top is not None else 0
            if not offset_topic:
                break
        self._log("topics chat={} count={}".format(
            chat_id, len(raw_topics)))
        out = []
        for topic in raw_topics:
            if _cls(topic) != "ForumTopic":
                continue
            top = top_messages.get(int(
                getattr(topic, "top_message", 0) or 0))
            last_raw = _raw_text(top) if top is not None else ""
            out.append({
                "id": int(getattr(topic, "id", 0) or 0),
                "title": getattr(topic, "title", "") or "Topic",
                "unread": int(getattr(
                    topic, "unread_count", 0) or 0),
                "pinned": bool(getattr(topic, "pinned", False)),
                "closed": bool(getattr(topic, "closed", False)),
                "icon_emoji_id": str(int(getattr(
                    topic, "icon_emoji_id", 0) or 0)),
                "last_date": _epoch(getattr(top, "date", None))
                if top is not None else 0,
                "last": last_raw or (
                    _media_label(top) if top is not None else ""),
                "last_entities": _entities_obj(top, last_raw)
                if last_raw else [],
            })
        return {"topics": out, "session": self._session()}

    # -- join / bots / callbacks -------------------------------------------
    async def _join(self, target):
        functions = _tl["functions"]
        kind, value = _parse_target(target)
        if kind == "invite":
            result = await self.client(
                functions.messages.ImportChatInviteRequest(value))
            chats = getattr(result, "chats", None) or []
            if not chats:
                raise ValueError(
                    "Invite accepted but no chat was returned")
            entity = chats[-1]
            return {
                "chat": _entity_dialog_obj(entity),
                "session": self._session(),
            }
        entity = await self.client.get_entity(value)
        if _cls(entity) == "Channel":
            result = await self.client(
                functions.channels.JoinChannelRequest(entity))
            chats = getattr(result, "chats", None) or []
            if chats:
                entity = chats[-1]
        # Basic groups / users / bots: nothing to join, just open.
        return {
            "chat": _entity_dialog_obj(entity),
            "session": self._session(),
        }

    async def _start_bot(self, target, param):
        functions = _tl["functions"]
        kind, value = _parse_target(target)
        if kind == "invite":
            raise ValueError("start_bot target is an invite link")
        entity = await self.client.get_entity(value)
        param = (param or "").strip()
        if param:
            await self.client(functions.messages.StartBotRequest(
                bot=entity, peer=entity, start_param=param))
        else:
            await self.client.send_message(
                entity, "/start",
                formatting_entities=[], parse_mode=None)
        return {
            "chat": _entity_dialog_obj(entity),
            "session": self._session(),
        }

    async def _callback(self, chat_id, msg_id, data_b64):
        functions = _tl["functions"]
        data = base64.b64decode(data_b64 or "")
        # peer must be an InputPeer: a raw marked int is not
        # resolved by the request and the callback silently
        # failed for bots/channels.
        peer = await self.client.get_input_entity(int(chat_id))
        result = await self.client(
            functions.messages.GetBotCallbackAnswerRequest(
                peer=peer, msg_id=int(msg_id), data=data))
        self._log("callback chat={} msg={} answer_len={} "
                  "alert={} url={}".format(
                      chat_id, msg_id,
                      len(getattr(result, "message", None) or ""),
                      bool(getattr(result, "alert", False)),
                      bool(getattr(result, "url", None))))
        return {
            "answer": getattr(result, "message", None) or "",
            # alert=True wants a modal, not a toast.
            "alert": bool(getattr(result, "alert", False)),
            "url": getattr(result, "url", None) or "",
            "session": self._session(),
        }

    # -- contacts ----------------------------------------------------------
    async def _contacts_list(self):
        functions = _tl["functions"]
        result = await self.client(
            functions.contacts.GetContactsRequest(hash=0))
        users = {int(getattr(u, "id", 0) or 0): u
                 for u in getattr(result, "users", None) or []}
        contacts = []
        for contact in getattr(result, "contacts", None) or []:
            user = users.get(int(
                getattr(contact, "user_id", 0) or 0))
            if user is not None:
                contacts.append(_contact_obj(
                    user, getattr(contact, "mutual", False)))
        if not contacts:  # shape drift: fall back to users
            contacts = [_contact_obj(u) for u in users.values()
                        if not getattr(u, "is_self", False)]
        contacts.sort(key=lambda c: c["name"].lower())
        return {"contacts": contacts, "session": self._session()}

    async def _contacts_search(self, query):
        """Server search (contacts.Search): my contacts first,
        then global results. Local filtering happens in Kotlin
        too, so a slow/failed search still narrows the list."""
        functions = _tl["functions"]
        query = (query or "").strip()
        if not query:
            return await self._contacts_list()
        result = await self.client(functions.contacts.SearchRequest(
            q=query, limit=50))
        users = {int(getattr(u, "id", 0) or 0): u
                 for u in getattr(result, "users", None) or []}
        seen = set()
        contacts = []
        for peer in list(getattr(result, "my_results", None) or []) \
                + list(getattr(result, "results", None) or []):
            uid = _marked_peer_id(peer)
            user = users.get(uid)
            if user is not None and uid not in seen:
                seen.add(uid)
                contacts.append(_contact_obj(user))
        return {"contacts": contacts, "session": self._session()}

    async def _contact_add(self, phone, first_name, last_name):
        """Add by phone: import first (resolves the number to a
        user; empty import = not on Telegram or phone privacy),
        then AddContact to set the name I want."""
        functions = _tl["functions"]
        types = _tl["types"]
        phone = (phone or "").strip()
        if not phone:
            raise ValueError("Enter a phone number")
        result = await self.client(
            functions.contacts.ImportContactsRequest(contacts=[
                types.InputPhoneContact(
                    client_id=random.getrandbits(62),
                    phone=phone,
                    first_name=first_name or "",
                    last_name=last_name or "")]))
        users = [u for u in getattr(result, "users", None) or []
                 if not getattr(u, "is_self", False)]
        if not users:
            raise ValueError(
                "No Telegram account found for that number "
                "(or its phone-number privacy hides it)")
        user = users[0]
        await self.client(functions.contacts.AddContactRequest(
            id=_tl["utils"].get_input_user(user),
            first_name=first_name or "",
            last_name=last_name or "",
            phone=phone,
            add_phone_privacy_exception=True))
        return {"contact": _contact_obj(user),
                "session": self._session()}

    async def _contact_edit(self, user_id, first_name, last_name,
                            phone):
        functions = _tl["functions"]
        entity = await self.client.get_entity(int(user_id))
        await self.client(functions.contacts.AddContactRequest(
            id=_tl["utils"].get_input_user(entity),
            first_name=first_name or "",
            last_name=last_name or "",
            phone=phone or getattr(entity, "phone", None) or "",
            add_phone_privacy_exception=True))
        obj = _contact_obj(entity)
        obj["first_name"] = first_name or ""
        obj["last_name"] = last_name or ""
        obj["name"] = ((first_name or "") + " "
                       + (last_name or "")).strip() or obj["name"]
        if phone:
            obj["phone"] = phone
        return {"contact": obj, "session": self._session()}

    async def _contact_delete(self, user_id):
        functions = _tl["functions"]
        entity = await self.client.get_entity(int(user_id))
        await self.client(functions.contacts.DeleteContactsRequest(
            id=[_tl["utils"].get_input_user(entity)]))
        return {"ok": True, "session": self._session()}

    # -- own profile ---------------------------------------------------------
    async def _own_profile(self):
        functions = _tl["functions"]
        me = await self.client.get_me()
        result = {
            "id": int(getattr(me, "id", 0) or 0),
            "first_name": getattr(me, "first_name", None) or "",
            "last_name": getattr(me, "last_name", None) or "",
            "name": _display_name(me),
            "username": getattr(me, "username", None) or "",
            "phone": getattr(me, "phone", None) or "",
            "bio": "",
            "has_photo": getattr(me, "photo", None) is not None,
            "has_public_photo": False,
            "session": self._session(),
        }
        try:
            full = await self.client(
                functions.users.GetFullUserRequest(me))
            fu = full.full_user
            result["bio"] = getattr(fu, "about", None) or ""
            result["has_photo"] = result["has_photo"] or getattr(
                fu, "profile_photo", None) is not None
            result["has_public_photo"] = getattr(
                fu, "fallback_photo", None) is not None
        except Exception:
            pass
        result["session"] = self._session()
        return result

    async def _update_own_profile(self, first_name, last_name,
                                  bio, username):
        functions = _tl["functions"]
        me = await self.client.get_me()
        await self.client(functions.account.UpdateProfileRequest(
            first_name=first_name or "",
            last_name=last_name or "",
            about=bio or ""))
        username = (username or "").strip().lstrip("@")
        current = getattr(me, "username", None) or ""
        if username != current:
            if username:
                available = await self.client(
                    functions.account.CheckUsernameRequest(
                        username=username))
                if not available:
                    raise ValueError(
                        "Username @{} is taken or invalid".format(
                            username))
            await self.client(
                functions.account.UpdateUsernameRequest(
                    username=username))
        return await self._own_profile()

    async def _set_profile_photo(self, path, public):
        """public=True sets the fallback (public) photo via
        photos.UploadProfilePhoto(fallback=True): the photo
        people see when the main one is hidden from them.
        Telethon 1.46 / layer 233, verified by inspect."""
        functions = _tl["functions"]
        uploaded = await self.client.upload_file(path)
        await self.client(functions.photos.UploadProfilePhotoRequest(
            fallback=True if public else None, file=uploaded))
        return await self._own_profile()

    async def _delete_profile_photo(self, public):
        functions = _tl["functions"]
        types = _tl["types"]
        me = await self.client.get_me()
        photo = None
        if public:
            full = await self.client(
                functions.users.GetFullUserRequest(me))
            photo = getattr(full.full_user, "fallback_photo", None)
            if photo is None:
                raise ValueError("No public profile photo set")
        else:
            result = await self.client(
                functions.photos.GetUserPhotosRequest(
                    user_id=_tl["utils"].get_input_user(me),
                    offset=0, max_id=0, limit=1))
            photos = getattr(result, "photos", None) or []
            if not photos:
                raise ValueError("No profile photo set")
            photo = photos[0]
        await self.client(functions.photos.DeletePhotosRequest(
            id=[types.InputPhoto(
                id=int(photo.id),
                access_hash=int(photo.access_hash),
                file_reference=bytes(photo.file_reference))]))
        return await self._own_profile()

    # -- scheduled messages / reminders --------------------------------------
    async def _schedule_message(self, chat_id, text, epoch,
                                reply_to_id=0):
        plain, entity_dicts = parse_markdown(text or "")
        when = datetime.datetime.fromtimestamp(
            int(epoch), tz=datetime.timezone.utc)
        if when <= datetime.datetime.now(datetime.timezone.utc):
            raise ValueError("Scheduled time must be in the future")
        message = await self.client.send_message(
            int(chat_id), plain,
            reply_to=int(reply_to_id or 0) or None,
            formatting_entities=_entity_dicts_to_tl(entity_dicts),
            parse_mode=None, schedule=when)
        return {"message": await self._serialize_sent(
                    message, plain, entity_dicts),
                "scheduled": True, "session": self._session()}

    async def _reminder(self, text, epoch):
        """A reminder is a scheduled message to Saved Messages:
        Telegram delivers it (with its notification) at the
        chosen time, no local alarm needed."""
        me = await self.client.get_me()
        return await self._schedule_message(
            int(me.id), text, epoch)

    async def _scheduled_list(self, chat_id):
        functions = _tl["functions"]
        peer = await self.client.get_input_entity(int(chat_id))
        result = await self.client(
            functions.messages.GetScheduledHistoryRequest(
                peer=peer, hash=0))
        messages = [m for m in getattr(result, "messages", None)
                    or [] if m is not None]
        messages.sort(key=lambda m: _epoch(
            getattr(m, "date", None)))
        return {"messages": await self._serialize(messages),
                "session": self._session()}

    async def _scheduled_delete(self, chat_id, ids_csv):
        functions = _tl["functions"]
        ids = _parse_ids(ids_csv)
        if ids:
            peer = await self.client.get_input_entity(int(chat_id))
            await self.client(
                functions.messages.DeleteScheduledMessagesRequest(
                    peer=peer, id=ids))
        return {"ok": True, "session": self._session()}

    async def _scheduled_send_now(self, chat_id, ids_csv):
        functions = _tl["functions"]
        ids = _parse_ids(ids_csv)
        if ids:
            peer = await self.client.get_input_entity(int(chat_id))
            await self.client(
                functions.messages.SendScheduledMessagesRequest(
                    peer=peer, id=ids))
        return {"ok": True, "session": self._session()}

    # -- polls ---------------------------------------------------------------
    async def _create_poll(self, chat_id, question, options_text,
                           multiple, anonymous, quiz,
                           correct_index):
        functions = _tl["functions"]
        types = _tl["types"]
        options = [o.strip() for o in
                   str(options_text or "").split("\n") if o.strip()]
        if not (question or "").strip():
            raise ValueError("Poll question is empty")
        if len(options) < 2:
            raise ValueError("A poll needs at least 2 options")
        if len(options) > 10:
            raise ValueError("A poll allows at most 10 options")
        poll = types.Poll(
            id=0,
            question=types.TextWithEntities(
                text=question.strip(), entities=[]),
            answers=[types.PollAnswer(
                text=types.TextWithEntities(text=o, entities=[]),
                option=bytes([i]))
                for i, o in enumerate(options)],
            hash=0,
            public_voters=not anonymous,
            multiple_choice=bool(multiple) and not quiz,
            quiz=bool(quiz))
        media = types.InputMediaPoll(
            poll=poll,
            correct_answers=[int(correct_index)]
                if quiz and 0 <= int(correct_index) < len(options)
                else None)
        peer = await self.client.get_input_entity(int(chat_id))
        request = functions.messages.SendMediaRequest(
            peer=peer, media=media, message="",
            random_id=random.getrandbits(63))
        result = await self.client(request)
        message = None
        try:
            message = self.client._get_response_message(
                request, result, peer)
        except Exception:
            message = None
        if message is None:
            for update in getattr(result, "updates", None) or []:
                if getattr(update, "message", None) is not None:
                    message = update.message
                    break
        if message is None:
            return {"ok": True, "session": self._session()}
        return {"message": await self._serialize_one(message),
                "session": self._session()}

    async def _vote_poll(self, chat_id, msg_id, options_b64_csv):
        functions = _tl["functions"]
        options = [base64.b64decode(p) for p in
                   str(options_b64_csv or "").split(",") if p.strip()]
        peer = await self.client.get_input_entity(int(chat_id))
        await self.client(functions.messages.SendVoteRequest(
            peer=peer, msg_id=int(msg_id), options=options))
        return await self._poll_message(chat_id, msg_id)

    async def _poll_results(self, chat_id, msg_id):
        functions = _tl["functions"]
        peer = await self.client.get_input_entity(int(chat_id))
        try:
            result = await self.client(
                functions.messages.GetPollResultsRequest(
                    peer=peer, msg_id=int(msg_id), poll_hash=0))
            for update in getattr(result, "updates", None) or []:
                if _cls(update) == "UpdateMessagePoll":
                    poll = _poll_obj_from(
                        getattr(update, "poll", None),
                        getattr(update, "results", None))
                    if poll is not None:
                        return {"poll": poll,
                                "session": self._session()}
        except Exception as e:
            self._log("poll results failed: {}".format(e))
        return await self._poll_message(chat_id, msg_id)

    async def _poll_message(self, chat_id, msg_id):
        message = await self.client.get_messages(
            int(chat_id), ids=int(msg_id))
        if message is None:
            raise ValueError("Poll message not found")
        obj = await self._serialize_one(message)
        return {"message": obj, "poll": obj.get("poll"),
                "session": self._session()}

    # -- translate -------------------------------------------------------------
    async def _translate_message(self, chat_id, msg_id, to_lang):
        """Telegram's own translate (messages.TranslateText):
        server-side, no AI quota. May be Premium-gated for some
        accounts/languages; the server error surfaces as-is."""
        functions = _tl["functions"]
        peer = await self.client.get_input_entity(int(chat_id))
        result = await self.client(
            functions.messages.TranslateTextRequest(
                peer=peer, id=[int(msg_id)],
                to_lang=(to_lang or "en").strip() or "en"))
        texts = getattr(result, "result", None) or []
        text = _text_with_entities_text(texts[0]) if texts else ""
        if not text:
            raise ValueError("Translation returned nothing")
        return {"text": text, "to_lang": to_lang,
                "session": self._session()}

    # -- voice / video notes ---------------------------------------------------
    async def _send_voice(self, chat_id, path, duration):
        types = _tl["types"]
        message = await self.client.send_file(
            int(chat_id), path, voice_note=True,
            attributes=[types.DocumentAttributeAudio(
                duration=max(1, int(duration or 0)), voice=True)],
            parse_mode=None)
        return {"message": await self._serialize_one(message),
                "session": self._session()}

    async def _send_video_note(self, chat_id, path):
        # Round video note. Telethon sets round_message; the
        # file should be square MP4 (Telegram re-encodes /
        # may reject otherwise -- that error surfaces).
        message = await self.client.send_file(
            int(chat_id), path, video_note=True, parse_mode=None)
        return {"message": await self._serialize_one(message),
                "session": self._session()}

    # -- privacy ---------------------------------------------------------------
    _PRIVACY_KEYS = {
        "last_seen": "InputPrivacyKeyStatusTimestamp",
        "photo": "InputPrivacyKeyProfilePhoto",
        "calls": "InputPrivacyKeyPhoneCall",
        "forwards": "InputPrivacyKeyForwards",
    }

    def _privacy_value_name(self, rules):
        names = [_cls(r) for r in rules or []]
        if "PrivacyValueAllowAll" in names:
            return "everyone"
        if "PrivacyValueAllowContacts" in names:
            return "contacts"
        if "PrivacyValueDisallowAll" in names:
            return "nobody"
        return "custom"

    async def _privacy_get(self):
        functions = _tl["functions"]
        types = _tl["types"]
        out = {}
        for key, cls_name in self._PRIVACY_KEYS.items():
            try:
                result = await self.client(
                    functions.account.GetPrivacyRequest(
                        key=getattr(types, cls_name)()))
                out[key] = self._privacy_value_name(
                    getattr(result, "rules", None))
            except Exception as e:
                self._log("privacy {} failed: {}".format(key, e))
                out[key] = "unknown"
        return {"privacy": out, "session": self._session()}

    async def _privacy_set(self, key, value):
        functions = _tl["functions"]
        types = _tl["types"]
        cls_name = self._PRIVACY_KEYS.get(key)
        if cls_name is None:
            raise ValueError("Unknown privacy key: {}".format(key))
        rule_cls = {
            "everyone": "InputPrivacyValueAllowAll",
            "contacts": "InputPrivacyValueAllowContacts",
            "nobody": "InputPrivacyValueDisallowAll",
        }.get(value)
        if rule_cls is None:
            raise ValueError("Unknown privacy value: {}".format(value))
        # Replaces the whole rule list, including per-user
        # exceptions set in other clients (same as picking the
        # base option there).
        await self.client(functions.account.SetPrivacyRequest(
            key=getattr(types, cls_name)(),
            rules=[getattr(types, rule_cls)()]))
        return {"privacy": {key: value},
                "session": self._session()}

    # -- sessions --------------------------------------------------------------
    async def _sessions_list(self):
        functions = _tl["functions"]
        result = await self.client(
            functions.account.GetAuthorizationsRequest())
        sessions = []
        for auth in getattr(result, "authorizations", None) or []:
            sessions.append({
                # Hash as string: it can exceed Kotlin/JSON
                # exact-integer comfort in other layers.
                "hash": str(int(getattr(auth, "hash", 0) or 0)),
                "device": getattr(auth, "device_model", "") or "",
                "platform": getattr(auth, "platform", "") or "",
                "system": getattr(auth, "system_version", "") or "",
                "app_name": getattr(auth, "app_name", "") or "",
                "app_version": getattr(auth, "app_version", "") or "",
                "created": _epoch(getattr(auth, "date_created", None)),
                "active": _epoch(getattr(auth, "date_active", None)),
                "ip": getattr(auth, "ip", "") or "",
                "country": getattr(auth, "country", "") or "",
                "region": getattr(auth, "region", "") or "",
                "current": bool(getattr(auth, "current", False)),
                "official": bool(getattr(auth, "official_app", False)),
            })
        sessions.sort(key=lambda s: (not s["current"], -s["active"]))
        return {"sessions": sessions, "session": self._session()}

    async def _session_terminate(self, hash_value):
        functions = _tl["functions"]
        await self.client(
            functions.account.ResetAuthorizationRequest(
                hash=int(hash_value)))
        return {"ok": True, "session": self._session()}

    async def _sessions_terminate_others(self):
        functions = _tl["functions"]
        result = await self.client(
            functions.account.GetAuthorizationsRequest())
        terminated = 0
        for auth in getattr(result, "authorizations", None) or []:
            if getattr(auth, "current", False):
                continue
            await self.client(
                functions.account.ResetAuthorizationRequest(
                    hash=int(auth.hash)))
            terminated += 1
        return {"ok": True, "terminated": terminated,
                "session": self._session()}

    # -- blocked users -----------------------------------------------------------
    async def _blocked_list(self):
        functions = _tl["functions"]
        result = await self.client(
            functions.contacts.GetBlockedRequest(
                offset=0, limit=100))
        users = {int(getattr(u, "id", 0) or 0): u
                 for u in getattr(result, "users", None) or []}
        chats = {_marked_entity_id(c): c
                 for c in getattr(result, "chats", None) or []}
        blocked = []
        for entry in getattr(result, "blocked", None) or []:
            peer_id = _marked_peer_id(
                getattr(entry, "peer_id", None))
            entity = users.get(peer_id) or chats.get(peer_id)
            blocked.append({
                "id": peer_id,
                "name": _display_name(entity) if entity else "",
                "username": getattr(entity, "username", None) or ""
                    if entity else "",
                "kind": _entity_kind(entity) if entity else "user",
                "date": _epoch(getattr(entry, "date", None)),
            })
        return {"blocked": blocked, "session": self._session()}

    async def _block_user(self, chat_id, blocked):
        functions = _tl["functions"]
        peer = await self.client.get_input_entity(int(chat_id))
        request_cls = (functions.contacts.BlockRequest if blocked
                       else functions.contacts.UnblockRequest)
        await self.client(request_cls(id=peer))
        return {"ok": True, "blocked": bool(blocked),
                "session": self._session()}

    # -- updates polling -----------------------------------------------------
    async def _sleep_poll(self, seconds, gen):
        # Chunked so set_polling(False) / a newer generation stops
        # this loop within a second instead of after the interval.
        deadline = time.monotonic() + seconds
        while self.polling and gen == self._poll_gen:
            remaining = deadline - time.monotonic()
            if remaining <= 0:
                return
            await asyncio.sleep(min(1.0, remaining))

    async def _poll_loop(self, gen):
        errors = 0
        while self.polling and gen == self._poll_gen:
            if self.inflight > 0 or _bridge_inflight > 0:
                # A real RPC is already carrying updates back; a
                # GetState now would only burn relay quota.
                await self._sleep_poll(POLL_INTERVAL, gen)
                continue
            # Report every tick to Kotlin: the last-fetch tag,
            # its spinner and the poll log all hang off these
            # events. Without them polling was invisible and
            # the tag aged even while ticks succeeded.
            self._emit({"type": "poll", "state": "start"})
            try:
                await self.client(
                    _tl["functions"].updates.GetStateRequest())
                errors = 0
                self._emit({"type": "poll", "state": "ok"})
            except asyncio.CancelledError:
                self._emit({"type": "poll", "state": "stopped"})
                raise
            except Exception as e:
                errors += 1  # next tick retries; errors surface on real calls
                self._emit({
                    "type": "poll", "state": "error",
                    "error": "{}: {}".format(type(e).__name__, e),
                    "errors": errors,
                })
            interval = POLL_BACKOFF_INTERVAL \
                if errors >= POLL_ERRORS_BEFORE_BACKOFF \
                else POLL_INTERVAL
            await self._sleep_poll(interval, gen)

    def set_polling(self, active):
        if self.loop is None or self.client is None:
            return {"ok": False, "session": self._session()}
        if active:
            # Guard duplicates: one poll task only, ever. A live
            # task from an earlier set_polling(True) is kept.
            if self.polling and self.poll_task is not None \
                    and not self.poll_task.done():
                return {"ok": True, "session": self._session()}
            self.polling = True
            self._poll_gen += 1
            self.poll_task = asyncio.run_coroutine_threadsafe(
                self._poll_loop(self._poll_gen), self.loop)
        elif self.polling:
            self.polling = False
            self._poll_gen += 1  # retire the sleeping loop
        return {"ok": True, "session": self._session()}

    # -- event handlers -------------------------------------------------------
    def _emit(self, payload):
        if _bridge is None:
            return
        try:
            _bridge.on_event(json.dumps(payload))
        except Exception:
            pass

    async def _on_new_message(self, event):
        message = event.message
        self._emit({
            "type": "new",
            "chat_id": event.chat_id,
            "message": await self._serialize_one(message),
        })

    async def _on_message_edited(self, event):
        message = event.message
        self._emit({
            "type": "edit",
            "chat_id": event.chat_id,
            "message": await self._serialize_one(message),
        })

    async def _on_message_deleted(self, event):
        self._emit({
            "type": "delete",
            "chat_id": event.chat_id or 0,
            "ids": [int(i) for i in (event.deleted_ids or [])],
        })

    async def _on_read_update(self, update):
        name = _cls(update)
        if name in ("UpdateReadChannelInbox",
                    "UpdateReadChannelOutbox"):
            chat_id = -(1000000000000 + int(
                getattr(update, "channel_id", 0) or 0))
        else:
            chat_id = _marked_peer_id(getattr(update, "peer", None))
        if not chat_id:
            return
        self._emit({
            "type": "read_inbox" if name.endswith("Inbox")
                else "read_outbox",
            "chat_id": chat_id,
            "max_id": int(getattr(update, "max_id", 0) or 0),
            "still_unread": int(getattr(
                update, "still_unread_count", -1)
                if getattr(update, "still_unread_count", None)
                is not None else -1),
        })


def _bot_commands(bot_info):
    commands = getattr(bot_info, "commands", None) or []
    return [{
        "command": getattr(c, "command", "") or "",
        "description": getattr(c, "description", "") or "",
    } for c in commands]


def _encode_music_ref(document, file_name=""):
    """Opaque ref carrying everything download_music needs to
    reconstruct the Document: id/access_hash/file_reference/dc."""
    payload = {
        "v": 1,
        "id": int(getattr(document, "id", 0) or 0),
        "access_hash": int(getattr(document, "access_hash", 0) or 0),
        "dc_id": int(getattr(document, "dc_id", 0) or 0),
        "mime": getattr(document, "mime_type", "") or "",
        "size": int(getattr(document, "size", 0) or 0),
        "file_name": file_name or "",
        "file_reference": base64.b64encode(
            bytes(getattr(document, "file_reference", b"") or b"")
        ).decode("ascii"),
    }
    return base64.urlsafe_b64encode(
        json.dumps(payload).encode("utf-8")).decode("ascii")


def _decode_music_ref(ref):
    try:
        payload = json.loads(base64.urlsafe_b64decode(
            str(ref or "").encode("ascii")).decode("utf-8"))
    except Exception:
        raise ValueError("Invalid music ref")
    if not isinstance(payload, dict) or not payload.get("id"):
        raise ValueError("Invalid music ref")
    return payload


def _music_item(document):
    if _cls(document) != "Document":
        return None
    title = performer = file_name = ""
    duration = 0
    for attr in getattr(document, "attributes", None) or []:
        name = _cls(attr)
        if name == "DocumentAttributeAudio":
            title = getattr(attr, "title", "") or ""
            performer = getattr(attr, "performer", "") or ""
            duration = int(getattr(attr, "duration", 0) or 0)
        elif name == "DocumentAttributeFilename":
            file_name = getattr(attr, "file_name", "") or ""
    return {
        "title": title,
        "performer": performer,
        "duration": duration,
        "size": int(getattr(document, "size", 0) or 0),
        "file_name": file_name,
        "ref": _encode_music_ref(document, file_name),
    }


def _music_items(value):
    """Document | [Document] | result-with-documents -> items."""
    if value is None:
        return []
    if _cls(value) == "Document":
        item = _music_item(value)
        return [item] if item else []
    docs = None
    if isinstance(value, (list, tuple)):
        docs = value
    else:
        for attr in ("documents", "music", "items", "saved_music"):
            docs = getattr(value, attr, None)
            if docs:
                break
    items = []
    for doc in docs or []:
        # Entries may wrap the document (e.g. SavedMusic-like).
        inner = getattr(doc, "document", None) or doc
        item = _music_item(inner)
        if item:
            items.append(item)
    return items


def _merge_music_items(primary, extra):
    """primary items (GetSavedMusic list order) + any extra items
    (UserFull.saved_music single) not already present, deduped by
    document id decoded from the ref (file_reference can differ
    between fetches of the same document, so refs may not match
    even when the document does)."""
    merged = list(primary or [])
    seen = set()
    for item in merged:
        try:
            seen.add(int(_decode_music_ref(item["ref"])["id"]))
        except Exception:
            pass
    for item in extra or []:
        try:
            doc_id = int(_decode_music_ref(item["ref"])["id"])
        except Exception:
            doc_id = 0
        if doc_id and doc_id in seen:
            continue
        if doc_id:
            seen.add(doc_id)
        merged.append(item)
    return merged


def _music_title(music):
    if isinstance(music, str):
        return music
    for attr in getattr(music, "attributes", None) or []:
        if _cls(attr) == "DocumentAttributeAudio":
            title = getattr(attr, "title", "") or ""
            performer = getattr(attr, "performer", "") or ""
            if title and performer:
                return "{} - {}".format(performer, title)
            if title:
                return title
        if _cls(attr) == "DocumentAttributeFilename":
            return getattr(attr, "file_name", "") or ""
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
    def _stop():
        # Capture before teardown: after stop() the live session is
        # gone and returning "" could make Kotlin wipe the stored one.
        session = _client._session()
        _client.stop()
        return {"ok": True, "session": session}
    return _wrap(_stop)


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


def history(chat_id, limit, offset_id=0, topic_id=0):
    return _wrap(lambda: _client._call(
        _client._history(chat_id, int(limit), int(offset_id or 0), int(topic_id or 0))))


def send_message(chat_id, text, reply_to_id=0, quote_text="",
                 topic_id=0):
    return _wrap(lambda: _client._call(_client._send_message(
        chat_id, text, reply_to_id, quote_text or "",
        int(topic_id or 0))))


def edit_message(chat_id, msg_id, text):
    return _wrap(lambda: _client._call(
        _client._edit_message(chat_id, msg_id, text or "")))


def mark_read(chat_id, max_id=0, force=False):
    return _wrap(lambda: _client._call(
        _client._mark_read(chat_id, int(max_id or 0),
                           bool(force))))


def pin_chat(chat_id, pinned):
    return _wrap(lambda: _client._call(
        _client._pin_chat(chat_id, bool(pinned))))


def archive_chat(chat_id, archived):
    return _wrap(lambda: _client._call(
        _client._archive_chat(chat_id, bool(archived))))


def mute_chat(chat_id, muted):
    return _wrap(lambda: _client._call(
        _client._mute_chat(chat_id, bool(muted))))


def delete_chat(chat_id):
    return _wrap(lambda: _client._call(
        _client._delete_chat(chat_id)))


def clear_history(chat_id):
    return _wrap(lambda: _client._call(
        _client._clear_history(chat_id)))


def search_all(query):
    return _wrap(lambda: _client._call(
        _client._search_all(query or "")))


def set_ghost_mode(enabled):
    return _wrap(lambda: _client.set_ghost_mode(bool(enabled)))


def react(chat_id, msg_id, emoji):
    return _wrap(lambda: _client._call(
        _client._react(chat_id, msg_id, emoji)))


def delete_messages(chat_id, ids_csv, revoke):
    return _wrap(lambda: _client._call(
        _client._delete_messages(chat_id, ids_csv, revoke)))


def forward_messages(from_id, to_id, ids_csv,
                     hide_sender=False, no_caption=False):
    return _wrap(lambda: _client._call(_client._forward_messages(
        from_id, to_id, ids_csv,
        bool(hide_sender), bool(no_caption))))


def download_media(chat_id, msg_id, path):
    return _wrap(lambda: _client._call(
        _client._download_media(chat_id, msg_id, path)))


def download_music(ref, path):
    return _wrap(lambda: _client._call(
        _client._download_music(ref, path)))


def upload_file(chat_id, path, caption):
    return _wrap(lambda: _client._call(
        _client._upload_file(chat_id, path, caption or "")))


def profile(chat_id):
    return _wrap(lambda: _client._call(_client._profile(chat_id)))


def download_avatar(chat_id, path):
    return _wrap(lambda: _client._call(
        _client._download_avatar(chat_id, path)))


def join(target):
    return _wrap(lambda: _client._call(_client._join(target)))


def start_bot(target, param=""):
    return _wrap(lambda: _client._call(
        _client._start_bot(target, param or "")))


def callback(chat_id, msg_id, data_b64):
    return _wrap(lambda: _client._call(
        _client._callback(chat_id, msg_id, data_b64)))


def set_polling(active):
    return _wrap(lambda: _client.set_polling(bool(active)))

def contacts_list():
    return _wrap(lambda: _client._call(_client._contacts_list()))


def contacts_search(query):
    return _wrap(lambda: _client._call(
        _client._contacts_search(query or "")))


def contact_add(phone, first_name, last_name):
    return _wrap(lambda: _client._call(_client._contact_add(
        phone or "", first_name or "", last_name or "")))


def contact_edit(user_id, first_name, last_name, phone):
    return _wrap(lambda: _client._call(_client._contact_edit(
        user_id, first_name or "", last_name or "", phone or "")))


def contact_delete(user_id):
    return _wrap(lambda: _client._call(
        _client._contact_delete(user_id)))


def own_profile():
    return _wrap(lambda: _client._call(_client._own_profile()))


def update_own_profile(first_name, last_name, bio, username):
    return _wrap(lambda: _client._call(_client._update_own_profile(
        first_name or "", last_name or "", bio or "",
        username or "")))


def set_profile_photo(path, public):
    return _wrap(lambda: _client._call(
        _client._set_profile_photo(path, bool(public))))


def delete_profile_photo(public):
    return _wrap(lambda: _client._call(
        _client._delete_profile_photo(bool(public))))


def schedule_message(chat_id, text, epoch, reply_to_id=0):
    return _wrap(lambda: _client._call(_client._schedule_message(
        chat_id, text or "", int(epoch), int(reply_to_id or 0))))


def reminder(text, epoch):
    return _wrap(lambda: _client._call(
        _client._reminder(text or "", int(epoch))))


def scheduled_list(chat_id):
    return _wrap(lambda: _client._call(
        _client._scheduled_list(chat_id)))


def scheduled_delete(chat_id, ids_csv):
    return _wrap(lambda: _client._call(
        _client._scheduled_delete(chat_id, ids_csv or "")))


def scheduled_send_now(chat_id, ids_csv):
    return _wrap(lambda: _client._call(
        _client._scheduled_send_now(chat_id, ids_csv or "")))


def create_poll(chat_id, question, options_text, multiple,
                anonymous, quiz, correct_index):
    return _wrap(lambda: _client._call(_client._create_poll(
        chat_id, question or "", options_text or "",
        bool(multiple), bool(anonymous), bool(quiz),
        int(correct_index))))


def vote_poll(chat_id, msg_id, options_b64_csv):
    return _wrap(lambda: _client._call(_client._vote_poll(
        chat_id, msg_id, options_b64_csv or "")))


def poll_results(chat_id, msg_id):
    return _wrap(lambda: _client._call(
        _client._poll_results(chat_id, msg_id)))


def translate_message(chat_id, msg_id, to_lang):
    return _wrap(lambda: _client._call(_client._translate_message(
        chat_id, msg_id, to_lang or "en")))


def send_voice(chat_id, path, duration):
    return _wrap(lambda: _client._call(
        _client._send_voice(chat_id, path, int(duration or 0))))


def send_video_note(chat_id, path):
    return _wrap(lambda: _client._call(
        _client._send_video_note(chat_id, path)))


def privacy_get():
    return _wrap(lambda: _client._call(_client._privacy_get()))


def privacy_set(key, value):
    return _wrap(lambda: _client._call(
        _client._privacy_set(key or "", value or "")))


def sessions_list():
    return _wrap(lambda: _client._call(_client._sessions_list()))


def session_terminate(hash_value):
    return _wrap(lambda: _client._call(
        _client._session_terminate(str(hash_value))))


def sessions_terminate_others():
    return _wrap(lambda: _client._call(
        _client._sessions_terminate_others()))


def blocked_list():
    return _wrap(lambda: _client._call(_client._blocked_list()))


def block_user(chat_id, blocked):
    return _wrap(lambda: _client._call(
        _client._block_user(chat_id, bool(blocked))))


def profile_photos(chat_id):
    return _wrap(lambda: _client._call(
        _client._profile_photos(chat_id)))


def download_profile_photo(chat_id, photo_id, path):
    return _wrap(lambda: _client._call(
        _client._download_profile_photo(
            chat_id, str(photo_id or ""), path or "")))


def topics(chat_id):
    return _wrap(lambda: _client._call(_client._topics(chat_id)))
