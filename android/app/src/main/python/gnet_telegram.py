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

Message object shape (v0.13.0 contract):
  {"id","text","outgoing","date","sender_id","sender_name",
   "reply_to_id","forward_from","views",
   "entities":[{"type","offset","length","url","user_id"}],
   "media": null | {"kind","name","mime","size","duration",
                    "width","height","emoji"},
   "reactions":[{"emoji","count","chosen"}],
   "buttons":[[{"text","type","url","data_b64"}]],
   "reply_keyboard":[[{"text"}]]}
Entity offsets/lengths are UTF-16 code units, which is what
Telegram (and Telethon) use natively; they pass through unchanged
and the markdown parser below computes offsets in UTF-16 units.
"""

import asyncio
import base64
import json
import os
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
#   **bold**  __italic__  `mono`  ```pre```  ||spoiler||
#   ~~strike~~  [label](url)  lines starting "> " = blockquote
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
    ("__", "italic"),
    ("||", "spoiler"),
    ("~~", "strike"),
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
                emit_formatted(m.group(1), "link", url=m.group(2))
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
        if type_ == "link":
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
    "MessageEntityStrike": "strike",
    "MessageEntityCode": "code",
    "MessageEntityPre": "pre",
    "MessageEntityBlockquote": "blockquote",
    "MessageEntityTextUrl": "link",
    "MessageEntityUrl": "link",
    "MessageEntityMention": "mention",
    "MessageEntityMentionName": "text_mention",
    "InputMessageEntityMentionName": "text_mention",
    "MessageEntitySpoiler": "spoiler",
    "MessageEntityEmail": "email",
    "MessageEntityPhone": "phone",
    "MessageEntityHashtag": "hashtag",
    "MessageEntityCashtag": "hashtag",
    "MessageEntityBotCommand": "bot_command",
}


def _entities_obj(message, text):
    out = []
    for e in getattr(message, "entities", None) or []:
        type_ = _ENTITY_TYPES.get(_cls(e))
        if type_ is None:
            continue  # custom emoji / bank card / unknown: not in contract
        url = getattr(e, "url", "") or ""
        if _cls(e) == "MessageEntityUrl" and not url and text:
            try:
                url = _u16slice(text, e.offset, e.length)
            except Exception:
                url = ""
        out.append({
            "type": type_,
            "offset": int(getattr(e, "offset", 0) or 0),
            "length": int(getattr(e, "length", 0) or 0),
            "url": url,
            "user_id": int(getattr(e, "user_id", 0) or 0),
        })
    return out


_MIME_EXT = {
    "image/jpeg": ".jpg", "image/png": ".png", "image/webp": ".webp",
    "image/gif": ".gif", "video/mp4": ".mp4", "video/webm": ".webm",
    "video/quicktime": ".mov", "audio/mpeg": ".mp3",
    "audio/ogg": ".ogg", "audio/mp4": ".m4a", "audio/wav": ".wav",
    "application/pdf": ".pdf", "application/zip": ".zip",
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
            "mime": "image/jpeg",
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

    if has_sticker:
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
        "mime": mime,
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


def _message_obj(message):
    text = getattr(message, "message", None) or ""
    if not text:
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
        "forward_from": forward_from,
        "views": int(getattr(message, "views", 0) or 0),
        "entities": _entities_obj(message, text),
        "media": _media_obj(message),
        "reactions": _reactions_obj(message),
        "buttons": buttons,
        "reply_keyboard": reply_keyboard,
    }


def _dialog_obj(dialog):
    entity = getattr(dialog, "entity", None)
    last = getattr(dialog, "message", None)
    last_text = ""
    if last is not None:
        last_text = (getattr(last, "message", None) or "") \
            or _media_label(last)
    return {
        "id": int(getattr(dialog, "id", 0) or 0)
        or _marked_entity_id(entity),
        "title": getattr(dialog, "name", None)
        or _display_name(entity) or "Chat",
        "last": last_text,
        "unread": int(getattr(dialog, "unread_count", 0) or 0),
        "kind": _entity_kind(entity),
        "username": getattr(entity, "username", None) or "",
    }


def _entity_dialog_obj(entity):
    return {
        "id": _marked_entity_id(entity),
        "title": _display_name(entity) or "Chat",
        "last": "",
        "unread": 0,
        "kind": _entity_kind(entity),
        "username": getattr(entity, "username", None) or "",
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
            app_version="0.13.0",
        )
        self.client.add_event_handler(
            self._on_new_message, tl["events"].NewMessage)
        self.client.add_event_handler(
            self._on_message_edited, tl["events"].MessageEdited)
        self.client.add_event_handler(
            self._on_message_deleted, tl["events"].MessageDeleted)
        await self.client.connect()
        authorized = await self.client.is_user_authorized()
        return {
            "auth": "ready" if authorized else "wait_phone",
            "session": self.client.session.save(),
        }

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

    # -- serialization with best-effort name resolution ----------------
    async def _serialize(self, messages):
        """Message list -> contract objs, filling missing sender /
        forward names from cache, resolving unknown peers best-effort
        (get_entity is cache/session-first; failures leave "")."""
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
        for peer_id, slots in list(wanted.items())[:30]:
            name = self._name_cache.get(peer_id, "")
            if not name:
                try:
                    entity = await self.client.get_entity(peer_id)
                    name = _display_name(entity)
                except Exception:
                    name = ""
                if name:
                    self._name_cache[peer_id] = name
            if name:
                for obj, field in slots:
                    obj[field] = name
        return objs

    async def _serialize_one(self, message):
        return (await self._serialize([message]))[0]

    # -- dialogs / history ---------------------------------------------
    async def _dialogs(self, limit):
        out = []
        async for dialog in self.client.iter_dialogs(limit=limit):
            obj = _dialog_obj(dialog)
            if obj["id"] and obj["title"]:
                self._name_cache[obj["id"]] = obj["title"]
            out.append(obj)
        return {"dialogs": out, "session": self._session()}

    async def _history(self, chat_id, limit, offset_id):
        limit = max(1, int(limit))
        # Fetch one extra to know whether older history exists.
        # offset_id=0 -> latest; otherwise messages older than it
        # (Telethon offset_id is exclusive).
        fetched = await self.client.get_messages(
            int(chat_id), limit=limit + 1,
            offset_id=int(offset_id or 0))
        fetched = [m for m in fetched if m is not None]
        has_more = len(fetched) > limit
        messages = list(reversed(fetched[:limit]))  # ascending
        return {
            "messages": await self._serialize(messages),
            "has_more": has_more,
            "session": self._session(),
        }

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
            "forward_from": "",
            "views": 0,
            "entities": [{
                "type": e["type"], "offset": e["offset"],
                "length": e["length"], "url": e.get("url") or "",
                "user_id": 0,
            } for e in entity_dicts],
            "media": None,
            "reactions": [],
            "buttons": [],
            "reply_keyboard": [],
        }

    async def _send_message(self, chat_id, text, reply_to_id,
                            quote_text):
        chat_id = int(chat_id)
        reply_to_id = int(reply_to_id or 0)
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
                "message": await self._serialize_one(message),
                "session": self._session(),
            }
        message = await self.client.send_message(
            chat_id, plain,
            reply_to=reply_to_id or None,
            formatting_entities=tl_entities,
            parse_mode=None,
        )
        return {
            "message": await self._serialize_one(message),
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

    async def _forward_messages(self, from_id, to_id, ids_csv):
        ids = _parse_ids(ids_csv)
        sent = await self.client.forward_messages(
            int(to_id), ids, from_peer=int(from_id))
        if not isinstance(sent, (list, tuple)):
            sent = [sent]
        return {
            "messages": await self._serialize(list(sent)),
            "session": self._session(),
        }

    # -- media -----------------------------------------------------------
    async def _download_media(self, chat_id, msg_id, path):
        message = await self.client.get_messages(
            int(chat_id), ids=int(msg_id))
        if message is None or _media_obj(message) is None:
            raise ValueError("Message has no downloadable media")
        parent = os.path.dirname(os.path.abspath(path))
        if parent:
            os.makedirs(parent, exist_ok=True)
        saved = await self.client.download_media(message, file=path)
        if not saved:
            raise ValueError("Download failed")
        media = _media_obj(message)
        return {
            "path": saved,
            "size": os.path.getsize(saved),
            "name": os.path.basename(saved),
            "mime": media["mime"] if media else "",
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
            "message": await self._serialize_one(message),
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
            "profile_videos": 0,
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
                # saved_music exists only on newer TL layers than
                # Telethon 1.36; getattr keeps this crash-free and
                # it lights up if the bundled Telethon gains it.
                music = getattr(fu, "saved_music", None)
                if music is not None:
                    result["music"] = _music_title(music)
                bot_info = getattr(fu, "bot_info", None)
                result["bot_commands"] = _bot_commands(bot_info)
                if getattr(fu, "profile_photo", None) is not None:
                    result["has_avatar"] = True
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
        result = await self.client(
            functions.messages.GetBotCallbackAnswerRequest(
                peer=int(chat_id), msg_id=int(msg_id), data=data))
        return {
            "answer": getattr(result, "message", None) or "",
            "url": getattr(result, "url", None) or "",
            "session": self._session(),
        }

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
            try:
                await self.client(
                    _tl["functions"].updates.GetStateRequest())
                errors = 0
            except asyncio.CancelledError:
                raise
            except Exception:
                errors += 1  # next tick retries; errors surface on real calls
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


def _bot_commands(bot_info):
    commands = getattr(bot_info, "commands", None) or []
    return [{
        "command": getattr(c, "command", "") or "",
        "description": getattr(c, "description", "") or "",
    } for c in commands]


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


def history(chat_id, limit, offset_id=0):
    return _wrap(lambda: _client._call(
        _client._history(chat_id, int(limit), int(offset_id or 0))))


def send_message(chat_id, text, reply_to_id=0, quote_text=""):
    return _wrap(lambda: _client._call(_client._send_message(
        chat_id, text, reply_to_id, quote_text or "")))


def react(chat_id, msg_id, emoji):
    return _wrap(lambda: _client._call(
        _client._react(chat_id, msg_id, emoji)))


def delete_messages(chat_id, ids_csv, revoke):
    return _wrap(lambda: _client._call(
        _client._delete_messages(chat_id, ids_csv, revoke)))


def forward_messages(from_id, to_id, ids_csv):
    return _wrap(lambda: _client._call(
        _client._forward_messages(from_id, to_id, ids_csv)))


def download_media(chat_id, msg_id, path):
    return _wrap(lambda: _client._call(
        _client._download_media(chat_id, msg_id, path)))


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
