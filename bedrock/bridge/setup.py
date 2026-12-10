#!/usr/bin/env python3
"""One-click Bedrock (BDS) bridge setup for mc-ai-mcp.

Does everything a fresh Bedrock Dedicated Server needs:
  1. copies the behavior pack into <bds>/behavior_packs/mcai-adapter
  2. writes the pack config (broker URL + adapter token + adapter id)
  3. enables the Beta APIs experiment in <world>/level.dat (gametest=1)
  4. adds @minecraft/server-net / @minecraft/server-admin to permissions.json
  5. registers the pack in <world>/world_behavior_packs.json
  6. prints a paste-ready MCP client JSON block

Usage:
  python setup.py --bds "C:/bedrock-server" --broker ws://127.0.0.1:8787/adapter \
      --token bc-tok-001 [--adapter-id bedrock-1] [--mcp-url http://127.0.0.1:8787/mcp] \
      [--mcp-token mcp-tok] [--level-name "Bedrock level"]

Idempotent: safe to re-run. If the world does not exist yet, boot the server once
(or pass --boot) and re-run.
"""
import argparse
import json
import struct
import sys
import uuid
from pathlib import Path

PACK_NAME = "mcai-adapter"
PACK_SRC = Path(__file__).resolve().parent.parent / "behavior_pack"
PACK_UUID = "7a41d0c2-3f9e-4b21-8c6d-5e2f1b3a9001"
PACK_VERSION = [0, 1, 0]

# ---- minimal little-endian NBT (Bedrock level.dat payload; header is separate) ----

TAG_END, TAG_BYTE, TAG_SHORT, TAG_INT, TAG_LONG, TAG_FLOAT, TAG_DOUBLE, TAG_BYTE_ARRAY, TAG_STRING, TAG_LIST, TAG_COMPOUND, TAG_INT_ARRAY, TAG_LONG_ARRAY = range(13)

FIXED = {TAG_BYTE: 1, TAG_SHORT: 2, TAG_INT: 4, TAG_LONG: 8, TAG_FLOAT: 4, TAG_DOUBLE: 8}


def _read(fmt, data, pos, size=1):
    vals = struct.unpack_from(fmt, data, pos)
    return (vals[0] if size == 1 else vals), pos + struct.calcsize(fmt)


def parse_tag(data, pos):
    tag_id, pos = _read("<B", data, pos)
    name_len, pos = _read("<H", data, pos)
    name = data[pos : pos + name_len].decode("utf-8", "replace")
    pos += name_len
    value, pos = parse_payload(tag_id, data, pos)
    return (tag_id, name, value), pos


def parse_payload(tag_id, data, pos):
    if tag_id in FIXED:
        fmt = {TAG_BYTE: "<b", TAG_SHORT: "<h", TAG_INT: "<i", TAG_LONG: "<q", TAG_FLOAT: "<f", TAG_DOUBLE: "<d"}[tag_id]
        return _read(fmt, data, pos)
    if tag_id == TAG_BYTE_ARRAY:
        n, pos = _read("<i", data, pos)
        return data[pos : pos + n], pos + n
    if tag_id == TAG_STRING:
        n, pos = _read("<H", data, pos)
        return data[pos : pos + n].decode("utf-8", "replace"), pos + n
    if tag_id == TAG_LIST:
        et, pos = _read("<B", data, pos)
        n, pos = _read("<i", data, pos)
        items = []
        for _ in range(n):
            v, pos = parse_payload(et, data, pos)
            items.append(v)
        return (et, items), pos
    if tag_id == TAG_COMPOUND:
        fields = {}
        while True:
            cid, pos = _read("<B", data, pos)
            if cid == TAG_END:
                return fields, pos
            clen, pos = _read("<H", data, pos)
            cname = data[pos : pos + clen].decode("utf-8", "replace")
            pos += clen
            cval, pos = parse_payload(cid, data, pos)
            fields[cname] = (cid, cval)
        # unreachable
    if tag_id == TAG_INT_ARRAY:
        n, pos = _read("<i", data, pos)
        return list(struct.unpack_from("<%di" % n, data, pos)), pos + 4 * n
    if tag_id == TAG_LONG_ARRAY:
        n, pos = _read("<i", data, pos)
        return list(struct.unpack_from("<%dq" % n, data, pos)), pos + 8 * n
    raise ValueError("unknown tag %d" % tag_id)


def write_tag(tag_id, name, value):
    out = bytearray(struct.pack("<B", tag_id))
    nb = name.encode("utf-8")
    out += struct.pack("<H", len(nb)) + nb
    out += write_payload(tag_id, value)
    return bytes(out)


def write_payload(tag_id, value):
    if tag_id in FIXED:
        fmt = {TAG_BYTE: "<b", TAG_SHORT: "<h", TAG_INT: "<i", TAG_LONG: "<q", TAG_FLOAT: "<f", TAG_DOUBLE: "<d"}[tag_id]
        return struct.pack(fmt, value)
    if tag_id == TAG_BYTE_ARRAY:
        return struct.pack("<i", len(value)) + bytes(value)
    if tag_id == TAG_STRING:
        b = value.encode("utf-8")
        return struct.pack("<H", len(b)) + b
    if tag_id == TAG_LIST:
        et, items = value
        out = struct.pack("<Bi", et, len(items))
        for it in items:
            out += write_payload(et, it)
        return out
    if tag_id == TAG_COMPOUND:
        out = b""
        for cname, (cid, cval) in value.items():
            out += write_tag(cid, cname, cval)
        return out + b"\x00"
    if tag_id == TAG_INT_ARRAY:
        return struct.pack("<i", len(value)) + struct.pack("<%di" % len(value), *value)
    if tag_id == TAG_LONG_ARRAY:
        return struct.pack("<i", len(value)) + struct.pack("<%dq" % len(value), *value)
    raise ValueError("unknown tag %d" % tag_id)


def patch_level_dat(level_dat: Path) -> str:
    raw = level_dat.read_bytes()
    ver, length = struct.unpack_from("<II", raw, 0)
    if ver != 10 or length != len(raw) - 8:
        raise SystemExit("unexpected level.dat header (ver=%d len=%d file=%d)" % (ver, length, len(raw)))
    root, pos = parse_tag(raw[8:], 0)
    if root[0] != TAG_COMPOUND:
        raise SystemExit("level.dat root is not a compound")
    fields = root[2]
    exp = fields.get("experiments")
    if exp is None:
        fields["experiments"] = (TAG_COMPOUND, {})
        exp = fields["experiments"]
    efields = exp[1]
    changed = efields.get("gametest") != (TAG_BYTE, 1) or efields.get("saved_with_toggled_experiments") != (TAG_BYTE, 1)
    efields["gametest"] = (TAG_BYTE, 1)
    efields["saved_with_toggled_experiments"] = (TAG_BYTE, 1)
    payload = write_tag(TAG_COMPOUND, "", fields)
    level_dat.write_bytes(struct.pack("<II", 10, len(payload)) + payload)
    return "patched" if changed else "already-enabled"


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--bds", required=True, help="path to the bedrock_server install dir")
    ap.add_argument("--broker", default="ws://127.0.0.1:8787/adapter")
    ap.add_argument("--token", default="", help="adapter token (from ADAPTER_TOKENS on the MCP server)")
    ap.add_argument("--adapter-id", default="bedrock-1")
    ap.add_argument("--mcp-url", default="http://127.0.0.1:8787/mcp")
    ap.add_argument("--mcp-token", default="")
    ap.add_argument("--level-name", default="Bedrock level")
    ap.add_argument("--denied-blocks", default="minecraft:bedrock,minecraft:barrier,minecraft:command_block",
                    help="comma list of block ids that build ops must never place (\"none\" disables)")
    ap.add_argument("--boot", action="store_true", help="boot the server once to create the world, then patch")
    args = ap.parse_args()

    bds = Path(args.bds).resolve()
    if not (bds / "bedrock_server.exe").exists() and not (bds / "bedrock_server").exists():
        raise SystemExit("not a BDS install (bedrock_server missing): %s" % bds)

    world = bds / "worlds" / args.level_name
    if not (world / "level.dat").exists():
        if args.boot:
            import subprocess, time
            print("[..] world missing; booting BDS once to generate it")
            exe = bds / "bedrock_server.exe" if (bds / "bedrock_server.exe").exists() else bds / "bedrock_server"
            proc = subprocess.Popen([str(exe)], cwd=bds, stdin=subprocess.PIPE, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
            for _ in range(60):
                time.sleep(2)
                if (world / "level.dat").exists():
                    break
            time.sleep(8)
            proc.stdin.write(b"stop\n"); proc.stdin.flush()
            proc.wait(timeout=120)
        if not (world / "level.dat").exists():
            raise SystemExit("world not found: %s (boot the server once, then re-run)" % world)

    # 1. pack files + config
    dst = bds / "behavior_packs" / PACK_NAME
    if dst.exists():
        import shutil
        shutil.rmtree(dst)
    import shutil
    shutil.copytree(PACK_SRC, dst)
    denied = [s.strip() for s in args.denied_blocks.split(",") if s.strip() and s.strip() != "none"]
    (dst / "scripts" / "config.js").write_text(
        "export default {\n  brokerUrl: %s,\n  token: %s,\n  adapterId: %s,\n  deniedBlocks: %s,\n};\n"
        % (json.dumps(args.broker), json.dumps(args.token), json.dumps(args.adapter_id), json.dumps(denied)),
        encoding="utf-8",
    )

    # 2. permissions.json
    perms = bds / "config" / "default" / "permissions.json"
    if perms.exists():
        data = json.loads(perms.read_text(encoding="utf-8"))
    else:
        data = {"allowed_modules": []}
        perms.parent.mkdir(parents=True, exist_ok=True)
    mods = data.setdefault("allowed_modules", [])
    for m in ("@minecraft/server", "@minecraft/server-net", "@minecraft/server-admin"):
        if m not in mods:
            mods.append(m)
    perms.write_text(json.dumps(data, indent=2) + "\n", encoding="utf-8")

    # 3. level.dat experiments
    state = patch_level_dat(world / "level.dat")

    # 4. world_behavior_packs.json (merge, keep other packs)
    wbp = world / "world_behavior_packs.json"
    packs = []
    if wbp.exists():
        try:
            packs = [p for p in json.loads(wbp.read_text(encoding="utf-8")) if p.get("pack_id") != PACK_UUID]
        except Exception:
            packs = []
    packs.append({"pack_id": PACK_UUID, "version": PACK_VERSION})
    wbp.write_text(json.dumps(packs, indent=2) + "\n", encoding="utf-8")

    print("[ok] pack installed        -> %s" % dst)
    print("[ok] beta APIs experiment  -> %s" % state)
    print("[ok] permissions allowlist -> @minecraft/server-net enabled")
    print("[ok] world packs registered")
    print()
    print("MCP client JSON (paste into your AI host):")
    headers = {"Authorization": "Bearer %s" % (args.mcp_token or "MCP-TOKEN")}
    print(json.dumps({"mcpServers": {"mc-ai-mcp-bedrock": {"type": "http", "url": args.mcp_url, "headers": headers}}}, indent=2))
    print()
    print("Run the broker with matching ADAPTER_TOKENS, e.g.:")
    print('  MCP_PORT=8787 MCP_AUTH_TOKENS="<mcp-token>" ADAPTER_TOKENS=\'{"%s":"%s"}\' node mcp-server/dist/server.js' % (args.adapter_id, args.token or "ADAPTER-TOKEN"))
    return 0


if __name__ == "__main__":
    sys.exit(main())
