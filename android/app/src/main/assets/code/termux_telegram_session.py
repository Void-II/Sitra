#!/usr/bin/env python3
# Generate a Telegram Telethon StringSession in Termux, for
# pasting into Sitra (Telegram > login with session string).
#
# Setup in Termux:
#   pkg update
#   pkg install python
#   pip install telethon
#
# Then:
#   1. Fill in API_ID and API_HASH below with your own pair from
#      https://my.telegram.org (API development tools). Use the
#      same pair you enter in Sitra -- a session made with a
#      different api_id/api_hash will not log in there.
#   2. Run:  python termux_telegram_session.py
#   3. Enter your phone number (with country code, e.g.
#      +98912...), then the login code Telegram sends you, and
#      your two-step-verification password if you have one.
#   4. Copy the printed session string into Sitra.
#
# WARNING: the session string gives full access to your Telegram
# account, like being logged in. Keep it private, never share it
# with anyone, and only paste it into Sitra. Anyone who has it
# can read and send your messages. The same goes for the login
# code. If it ever leaks, terminate the session from Telegram
# (Settings > Devices) right away.
#
# This script only prints the session; it does not save it to a
# file.

import getpass
import sys

# Fill these in (see step 1 above).
API_ID = 0  # e.g. 1234567
API_HASH = ""  # e.g. "0123456789abcdef0123456789abcdef"


def main() -> int:
    if not API_ID or not API_HASH:
        print("Fill in API_ID and API_HASH at the top of this")
        print("script first (from https://my.telegram.org),")
        print("using the same pair you enter in Sitra.")
        return 1

    try:
        from telethon.errors import SessionPasswordNeededError
        from telethon.sessions import StringSession
        from telethon.sync import TelegramClient
    except ImportError:
        print("Telethon is not installed. In Termux run:")
        print("  pkg install python")
        print("  pip install telethon")
        return 1

    phone = input(
        "Phone number (with country code, e.g. +98912...): "
    ).strip()
    if not phone:
        print("No phone number entered.")
        return 1

    client = TelegramClient(StringSession(), API_ID, API_HASH)
    try:
        client.connect()
        sent = client.send_code_request(phone)
        code = input("Login code Telegram sent you: ").strip()
        try:
            client.sign_in(
                phone=phone,
                code=code,
                phone_code_hash=sent.phone_code_hash,
            )
        except SessionPasswordNeededError:
            password = getpass.getpass(
                "Two-step-verification password: "
            )
            client.sign_in(password=password)

        if not client.is_user_authorized():
            print("Login did not complete; no session created.")
            return 1

        session = client.session.save()
    except Exception as exc:  # noqa: BLE001 - report, don't crash
        print(f"Failed: {exc}")
        print("Check the phone number, code, and that API_ID /")
        print("API_HASH are your own pair, then try again.")
        return 1
    finally:
        client.disconnect()

    print()
    print("Your Telethon session string (keep it private,")
    print("never share it -- paste it only into Sitra):")
    print()
    print(session)
    return 0


if __name__ == "__main__":
    sys.exit(main())
