"""Fixture tests for gnet_telegram serialization (no Telethon).

Run: python3 test/telegram_fixture.py
Covers rich-text entity serialization (bubbles + previews),
markdown composer offsets, dialog pinned/archived flags, bot
inline buttons, and forum topic id extraction.
"""
import importlib.util
import pathlib
import sys

ROOT = pathlib.Path(__file__).resolve().parent.parent
spec = importlib.util.spec_from_file_location(
    "gnet_telegram",
    ROOT / "android/app/src/main/python/gnet_telegram.py")
tg = importlib.util.module_from_spec(spec)
spec.loader.exec_module(tg)


def cls(cls_name, **attrs):
    return type(cls_name, (), attrs)()


def entity(name, offset, length, **kw):
    return cls(name, offset=offset, length=length, **kw)


# --- entities: every renderer type maps, offsets untouched ---
text = "hi bold and link!"
msg = cls("Message", message=text, entities=[
    entity("MessageEntityBold", 3, 4),
    entity("MessageEntityTextUrl", 12, 4, url="https://x.test"),
    entity("MessageEntityExpandableBlockquote", 0, 2),
    entity("MessageEntityMentionName", 0, 2, user_id=42),
    entity("MessageEntityBankCard", 0, 2),  # unknown: dropped
    entity("MessageEntitySpoiler", 16, 1),
])
ents = tg._entities_obj(msg, text)
# Sorted by offset (nested/overlapping spans kept).
assert [e["type"] for e in ents] == [
    "blockquote", "text_mention", "bold", "text_url", "spoiler",
], ents
bold=[e for e in ents if e["type"]=="bold"][0]
assert bold["offset"] == 3 and bold["length"] == 4
assert [e for e in ents if e["type"]=="text_url"][0]["url"] == "https://x.test"
assert [e for e in ents if e["type"]=="text_mention"][0]["user_id"] == 42

# Emoji before the span: offsets are UTF-16 units (emoji = 2).
plain, md_ents = tg.parse_markdown("😀 **bold** _it_ ||sp||")
assert plain == "😀 bold it sp", plain
by_type = {e["type"]: e for e in md_ents}
assert by_type["bold"]["offset"] == 3, md_ents  # emoji(2)+space
assert by_type["bold"]["length"] == 4
assert by_type["italic"]["offset"] == 8
assert by_type["spoiler"]["offset"] == 11

# --- message obj: raw text + entities + topic id ---
reply = cls("MessageReplyHeader", reply_to_msg_id=7,
            reply_to_top_id=99)
m = cls("Message", id=5, message=text, entities=msg.entities,
        out=False, date=None, sender_id=1, reply_to=reply,
        reply_to_msg_id=7, media=None, reply_markup=None,
        reactions=None, fwd_from=None, views=0, post_author=None)
obj = tg._message_obj(m)
assert obj["text"] == text
assert obj["topic_id"] == 99 and obj["reply_to_id"] == 7
assert any(e["type"] == "bold" for e in obj["entities"])

# --- dialog obj: pinned main-list vs archived ---
def dialog(folder_id, pinned):
    ent = cls("Channel", id=123, title="Grp", username="g",
              verified=False, is_self=False, forum=True,
              status=None)
    last = cls("Message", id=9, message="**hi**", out=False,
               date=None, media=None,
               entities=[entity("MessageEntityBold", 0, 6)])
    inner = cls("Dialog", pinned=pinned, folder_id=folder_id,
                notify_settings=None, unread_mentions_count=0,
                read_inbox_max_id=0, read_outbox_max_id=0,
                top_message=9, draft=None)
    return cls("Dialog", id=-1000000000123, entity=ent,
               message=last, name="Grp", unread_count=2,
               archived=(folder_id == 1), dialog=inner,
               draft=None)

pinned_main = tg._dialog_obj(dialog(folder_id=0, pinned=True))
assert pinned_main["pinned"] is True
assert pinned_main["archived"] is False, pinned_main
assert pinned_main["forum"] is True
assert pinned_main["last"] == "**hi**"
assert pinned_main["last_entities"][0]["type"] == "bold"

archived = tg._dialog_obj(dialog(folder_id=1, pinned=False))
assert archived["archived"] is True

# --- bot inline buttons: callback data round-trips base64 ---
btn = cls("KeyboardButtonCallback", text="Go", data=b"\x01\x02")
url_btn = cls("KeyboardButtonUrl", text="Open",
              url="https://x.test")
row = cls("KeyboardButtonRow", buttons=[btn, url_btn])
markup = cls("ReplyInlineMarkup", rows=[row])
buttons, kb = tg._buttons_obj(cls("Message", reply_markup=markup))
assert buttons[0][0]["type"] == "callback"
assert buttons[0][0]["data_b64"] == "AQI="
assert buttons[0][1] == {"text": "Open", "type": "url",
                         "url": "https://x.test", "data_b64": ""}
assert kb == []

# --- long catalog: bold/mono/link/emoji, UTF-16 offsets ---
# Emoji = 2 UTF-16 units; entities after it must not shift.
lines = []
catalog_ents = []
pos = 0  # UTF-16 units
for i in range(60):
    head = "\U0001F525 Item {} ".format(i)
    price = "`{}$`".format(i)
    link = "buy"
    line = head + price + " " + link + "\n"
    catalog_ents.append(entity(
        "MessageEntityBold", pos, tg._u16len(head)))
    catalog_ents.append(entity(
        "MessageEntityCode",
        pos + tg._u16len(head), tg._u16len(price)))
    catalog_ents.append(entity(
        "MessageEntityTextUrl",
        pos + tg._u16len(head + price + " "), 3,
        url="https://x.test/{}".format(i)))
    # Nested: bold over the whole line too (overlap kept).
    catalog_ents.append(entity(
        "MessageEntityBold", pos, tg._u16len(line) - 1))
    lines.append(line)
    pos += tg._u16len(line)
catalog = "".join(lines)
cmsg = cls("Message", id=99, message=catalog,
           entities=catalog_ents, out=False, date=None,
           sender_id=1, reply_to=None, reply_to_msg_id=0,
           media=None, reply_markup=None, reactions=None,
           fwd_from=None, views=0, post_author=None)
cobj = tg._message_obj(cmsg)
assert cobj["text"] == catalog and len(cobj["text"]) > 500
assert len(cobj["entities"]) == 240, len(cobj["entities"])
for e in cobj["entities"]:
    assert 0 <= e["offset"] < tg._u16len(catalog)
    assert e["offset"] + e["length"] <= tg._u16len(catalog)
code = [e for e in cobj["entities"]
        if e["type"] == "code"][1]
assert tg._u16slice(catalog, code["offset"],
                    code["length"]) == "`1$`"
# Out-of-range entity dropped, text never emptied.
bad = cls("Message", message="hello", entities=[
    entity("MessageEntityBold", 999, 10),
    entity("MessageEntityBold", 0, 999)])
bents = tg._entities_obj(bad, "hello")
assert len(bents) == 1 and bents[0]["length"] == 5, bents

# --- pinned main dialog in archive page is NOT archived ---
_d = dialog(folder_id=0, pinned=True)
_d.archived = True  # archive-page marking
pin_arch = tg._dialog_obj(_d, archived_hint=True)
assert pin_arch["archived"] is False, pin_arch
assert pin_arch["pinned"] is True
# Muted forever / unmuted.
d = dialog(folder_id=0, pinned=False)
d.dialog.notify_settings = cls(
    "PeerNotifySettings", mute_until=2147483647)
assert tg._dialog_obj(d)["muted"] is True
d.dialog.notify_settings = cls(
    "PeerNotifySettings", mute_until=0)
assert tg._dialog_obj(d)["muted"] is False

# --- reply keyboard + switch button shapes ---
kb_btn = cls("KeyboardButton", text="Menu")
kb = cls("ReplyKeyboardMarkup", rows=[
    cls("KeyboardButtonRow", buttons=[kb_btn])])
_, reply_kb = tg._buttons_obj(cls("Message", reply_markup=kb))
assert reply_kb == [[{"text": "Menu"}]], reply_kb

print("telegram_fixture: OK")
sys.exit(0)
