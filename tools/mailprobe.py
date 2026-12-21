#!/usr/bin/env python3
# mailprobe - probe free disposable-mail providers one by one.
#
# For each provider it creates an inbox, reads it once, and reports what
# actually worked, with the raw error when it did not. This is the debugging
# companion for the engine's mailbox rotation: run it on the phone (same
# network as the app) before trusting a provider.
#
#   python3 tools/mailprobe.py                # all providers
#   python3 tools/mailprobe.py --only temp-mail.io,maildrop.cc
#   python3 tools/mailprobe.py --json         # machine-readable
#
# No third-party packages: urllib + json only.

import argparse
import json
import sys
import time
import urllib.error
import urllib.request
import uuid

UA = ("Mozilla/5.0 (Linux; Android 13; SM-A536B) AppleWebKit/537.36 "
      "(KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36")
TIMEOUT = 25


class ProbeError(Exception):
    pass


def http(method, url, body=None, bearer=None, headers=None):
    data = None
    if body is not None:
        data = body.encode() if isinstance(body, str) else body
    req = urllib.request.Request(url, data=data, method=method)
    req.add_header("User-Agent", UA)
    req.add_header("Accept", "application/json, text/plain, */*")
    if data is not None:
        req.add_header("Content-Type", "application/json")
    if bearer:
        req.add_header("Authorization", "Bearer " + bearer)
    for key, value in (headers or {}).items():
        req.add_header(key, value)
    try:
        with urllib.request.urlopen(req, timeout=TIMEOUT) as res:
            return res.status, res.read().decode("utf-8", "replace")
    except urllib.error.HTTPError as error:
        return error.code, error.read().decode("utf-8", "replace")
    except Exception as error:
        raise ProbeError("{}: {}".format(type(error).__name__, error))


def jbody(status, body, expect=(200, 201)):
    if status not in expect:
        raise ProbeError("http {}: {}".format(status, body.strip()[:120]))
    try:
        return json.loads(body)
    except Exception:
        raise ProbeError("not json: {}".format(body.strip()[:120]))


# ------------------------------------------------------------------ providers
# Each probe returns a dict: {"inbox": address, "read": "ok", "detail": ...}
# and raises ProbeError with the real failure otherwise.

def probe_zeon(host):
    status, body = http("GET", "https://{}/domains".format(host))
    data = jbody(status, body)
    domains = [d.get("domain") for d in data.get("hydra:member", [])
               if d.get("domain") and not d.get("isPrivate") and d.get("isActive", True)]
    if not domains:
        raise ProbeError("no public domains")
    address = "probe{}@{}".format(uuid.uuid4().hex[:10], domains[0])
    password = "Pb-" + uuid.uuid4().hex
    payload = json.dumps({"address": address, "password": password})
    status, body = http("POST", "https://{}/accounts".format(host), payload)
    jbody(status, body)
    status, body = http("POST", "https://{}/token".format(host), payload)
    token = jbody(status, body).get("token", "")
    if not token:
        raise ProbeError("no token")
    status, body = http("GET", "https://{}/messages?page=1".format(host), bearer=token)
    msgs = jbody(status, body)
    return {"inbox": address, "read": "ok", "detail": "domains={} messages={}".format(
        len(domains), len(msgs) if isinstance(msgs, list) else "?")}


def probe_temp_mail_io():
    status, body = http("POST", "https://api.internal.temp-mail.io/api/v3/email/new",
                        json.dumps({"min_name_length": 10, "max_name_length": 10}))
    data = jbody(status, body)
    address, token = data.get("email", ""), data.get("token", "")
    if not address or not token:
        raise ProbeError("no email/token")
    status, body = http("GET", "https://api.internal.temp-mail.io/api/v3/email/{}/messages"
                        .format(address))
    msgs = jbody(status, body)
    return {"inbox": address, "read": "ok", "detail": "messages={}".format(
        len(msgs) if isinstance(msgs, list) else "?")}


def probe_temp_mail_org():
    status, body = http("POST", "https://web2.temp-mail.org/mailbox", "")
    data = jbody(status, body)
    address, token = data.get("mailbox", ""), data.get("token", "")
    if not address or not token:
        raise ProbeError("no mailbox/token")
    status, body = http("GET", "https://web2.temp-mail.org/messages", bearer=token)
    data = jbody(status, body)
    return {"inbox": address, "read": "ok", "detail": "messages={}".format(
        len(data.get("messages", [])))}


def probe_maildrop():
    address = "probe{}@maildrop.cc".format(uuid.uuid4().hex[:10])
    alias = address.split("@")[0]
    query = {"query": "query {{ inbox(mailbox:\"{}\") {{ id subject }} }}".format(alias)}
    status, body = http("POST", "https://api.maildrop.cc/graphql", json.dumps(query))
    data = jbody(status, body)
    return {"inbox": address, "read": "ok", "detail": "messages={}".format(
        len(data.get("data", {}).get("inbox") or []))}


def probe_guerrilla():
    status, body = http("GET", "https://api.guerrillamail.com/ajax.php"
                               "?f=get_email_address&lang=en&site=guerrillamail.com")
    data = jbody(status, body)
    address, sid = data.get("email_addr", ""), data.get("sid_token", "")
    if not address or not sid:
        raise ProbeError("no email/sid")
    status, body = http("GET", "https://api.guerrillamail.com/ajax.php"
                               "?f=check_email&seq=0&sid_token=" + sid)
    jbody(status, body)
    return {"inbox": address, "read": "ok", "detail": "domain={}".format(address.split("@")[-1])}


def probe_tempmail_plus():
    address = "probe{}@rover.info".format(uuid.uuid4().hex[:10])
    pin = "1234"
    status, body = http("GET", "https://tempmail.plus/api/mails?email={}&epin={}".format(
        address, pin))
    data = jbody(status, body)
    if not data.get("result"):
        raise ProbeError("api refused: {}".format(body.strip()[:120]))
    return {"inbox": address, "read": "ok", "detail": "count={}".format(data.get("count"))}


def probe_inboxkitten():
    address = "probe{}@inboxkitten.com".format(uuid.uuid4().hex[:10])
    recipient = address.split("@")[0]
    status, body = http("GET", "https://inboxkitten.com/api/v1/mail/list?recipient=" + recipient)
    msgs = jbody(status, body)
    return {"inbox": address, "read": "ok", "detail": "messages={}".format(
        len(msgs) if isinstance(msgs, list) else "?")}


def probe_1secmail():
    status, body = http("GET", "https://www.1secmail.com/api/v1/?action=getDomainList")
    data = jbody(status, body)
    if not data:
        raise ProbeError("no domains")
    address = "probe{}@{}".format(uuid.uuid4().hex[:10], data[0])
    status, body = http("GET", "https://www.1secmail.com/api/v1/?action=getMessages"
                               "&login={}&domain={}".format(
                                   address.split("@")[0], address.split("@")[1]))
    msgs = jbody(status, body)
    return {"inbox": address, "read": "ok", "detail": "messages={}".format(len(msgs))}


def probe_dropmail():
    session = "probe" + uuid.uuid4().hex[:10]
    query = {"query": "mutation { introduceSession { id addresses { address } } }"}
    status, body = http("POST", "https://dropmail.me/api/graphql/" + session,
                        json.dumps(query))
    data = json.loads(body) if body else {}
    if status != 200 or data.get("errors") or not data.get("data"):
        raise ProbeError("http {}: {}".format(status, body.strip()[:140]))
    addresses = data["data"]["introduceSession"].get("addresses") or []
    if not addresses:
        raise ProbeError("no address")
    return {"inbox": addresses[0].get("address", ""), "read": "ok", "detail": "session created"}


def probe_mailsac():
    address = "probe{}@mailsac.com".format(uuid.uuid4().hex[:10])
    status, body = http("GET", "https://mailsac.com/api/addresses/{}/messages".format(address))
    jbody(status, body)
    return {"inbox": address, "read": "ok", "detail": "public inbox"}


def probe_tempmail_lol():
    status, body = http("POST", "https://api.tempmail.lol/v2/inbox/create")
    data = jbody(status, body)
    address, token = data.get("address", ""), data.get("token", "")
    if not address or not token:
        raise ProbeError("no address/token")
    status, body = http("GET", "https://api.tempmail.lol/v2/inbox?token=" + token)
    jbody(status, body)
    return {"inbox": address, "read": "ok", "detail": "inbox ok"}


PROVIDERS = [
    ("mail.tm", lambda: probe_zeon("api.mail.tm")),
    ("mail.gw", lambda: probe_zeon("api.mail.gw")),
    ("temp-mail.io", probe_temp_mail_io),
    ("temp-mail.org", probe_temp_mail_org),
    ("maildrop.cc", probe_maildrop),
    ("guerrillamail", probe_guerrilla),
    ("tempmail.plus", probe_tempmail_plus),
    ("inboxkitten", probe_inboxkitten),
    ("1secmail", probe_1secmail),
    ("dropmail.me", probe_dropmail),
    ("mailsac", probe_mailsac),
    ("tempmail.lol", probe_tempmail_lol),
]


def main():
    parser = argparse.ArgumentParser(description="probe free disposable-mail providers")
    parser.add_argument("--only", help="comma-separated provider names")
    parser.add_argument("--json", action="store_true", help="machine-readable output")
    args = parser.parse_args()

    wanted = set(args.only.split(",")) if args.only else None
    results = []
    for name, probe in PROVIDERS:
        if wanted is not None and name not in wanted:
            continue
        started = time.time()
        try:
            info = probe()
            info.update({"provider": name, "ok": True, "seconds": round(time.time() - started, 2)})
        except ProbeError as error:
            info = {"provider": name, "ok": False, "error": str(error),
                    "seconds": round(time.time() - started, 2)}
        except Exception as error:
            info = {"provider": name, "ok": False,
                    "error": "{}: {}".format(type(error).__name__, error),
                    "seconds": round(time.time() - started, 2)}
        results.append(info)
        if not args.json:
            if info["ok"]:
                print("[ ok ] {:<14} {:<34} read={} {}s {}".format(
                    name, info["inbox"], info["read"], info["seconds"], info.get("detail", "")))
            else:
                print("[fail] {:<14} {}s {}".format(name, info["seconds"], info["error"]))
            sys.stdout.flush()

    if args.json:
        print(json.dumps(results, indent=2))
    else:
        ok = sum(1 for r in results if r["ok"])
        print("\n{} ok / {} failed of {}".format(ok, len(results) - ok, len(results)))
    return 0 if any(r["ok"] for r in results) else 1


if __name__ == "__main__":
    sys.exit(main())
