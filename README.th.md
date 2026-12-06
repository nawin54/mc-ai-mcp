# mc-ai-mcp (ไทย)

**ภาษาไทย** · [Read this in English](README.md)

> สะพานสร้างโลก Minecraft แบบ MCP-first — ให้ AI agent (Claude, Codex, Cursor, Qoder หรือ MCP host ใด ๆ) สร้างสิ่งก่อสร้างใหญ่ผ่าน 15 MCP tools ที่มี guardrail ครบ เวอร์ชัน **0.4.0** เพิ่มงานใหญ่แบบแบ่งชิ้น (chunk 2,048 บล็อก, สูงสุด 64^3 ต่อ call), คลัง prefab พร้อมใช้ และ tool `compose_zone`

[![License: Apache-2.0](https://img.shields.io/badge/License-Apache_2.0-blue.svg)](LICENSE)
[![Release](https://img.shields.io/github/v/release/nawin54/mc-ai-mcp)](https://github.com/nawin54/mc-ai-mcp/releases)

---

## เลือกโหมดของคุณ (30 วินาที)

| คุณมี... | ใช้โหมด | วิธี |
|---|---|---|
| เซิร์ฟเวอร์ Paper/Purpur 1.21.x + แอป AI ที่รองรับ MCP | **Embedded (ง่ายสุด)** | วางปลั๊กอิน → ในเกมพิมพ์ `/aibuild setup` → แปะ JSON ที่ได้ลงแอป AI |
| เซิร์ฟเวอร์ที่ AI ภายนอกเข้าไม่ถึง (ไม่มี inbound) แต่เซิร์ฟเวอร์ออกเน็ตได้ | **Direct-AI (opt-in)** | `/aibuild ai mode direct` แล้วตั้ง `base_url`, `api_key`, `model` → `/aibuild build "..."` |
| หลายเซิร์ฟเวอร์ หรืออยากให้กุญแจ AI ไม่แตะเซิร์ฟเวอร์เกมเลย | **Broker (ขั้นสูง)** | รัน MCP server แยก; ปลั๊กอิน dial-out ไปหา |

ใช้ร่วมกันได้ทั้ง 3 โหมด — Bedrock (BDS) ยังต้องใช้ broker/bridge เสมอ เพราะ script เปิดพอร์ตเองไม่ได้

## ติดตั้งง่าย (ปลั๊กอินตัวเดียว)

1. ดาวน์โหลด `mc-ai-mcp-paper-0.4.0.jar` จาก [Releases](https://github.com/nawin54/mc-ai-mcp/releases) ใส่ `plugins/`
2. เริ่ม Paper ครั้งแรกด้วยโหมด embedded:
   `MC_AI_EMBEDDED=true MC_AI_EMBEDDED_HOST=0.0.0.0 java -Xmx2G -jar paper.jar nogui`
   (เปิดพอร์ต TCP **8877** หากแอป AI อยู่คนละเครื่อง)
3. เข้าเกมด้วยสิทธิ์แอดมิน พิมพ์ `/aibuild setup` จะได้:
   - URL ของ MCP endpoint + ตัวเลือก LAN
   - JSON พร้อม token สำหรับแปะในแอป AI
   - `/aibuild setup rotate` เพื่อเปลี่ยนกุญแจ (ของเก่าใช้ไม่ได้ทันที)
4. แปะ JSON ใน MCP client (ดูตัวอย่างด้านล่าง) แล้วเริ่มสั่งสร้างด้วย 15 tools

### มอด Fabric / NeoForge

MCP server ชุดเดียวกันใช้ได้กับมอด Fabric และ NeoForge — เปลี่ยนแค่นามสกุล jar ของ adapter

1. ดาวน์โหลด `mc-ai-mcp-fabric-0.4.0.jar` (ต้องมี Fabric Loader 0.16+ และ Fabric API สำหรับ MC 1.21.1) หรือ
   `mc-ai-mcp-neoforge-0.4.0.jar` (NeoForge 21.1.77+, MC 1.21.1) ใส่ `mods/`
2. เริ่มเซิร์ฟเวอร์หนึ่งครั้งเพื่อสร้าง `config/mc-ai-mcp/config.properties` แล้วตั้ง
   `embedded-mcp=true` (และ `embedded-host=0.0.0.0` หากแอป AI อยู่คนละเครื่อง) จากนั้นรีสตาร์ต
3. พิมพ์ `/aibuild setup` ในเกม แล้วแปะ JSON ที่พิมพ์ออกมาใน MCP client

### URL ใน JSON ใช้อะไร?

ใช้ **ที่อยู่เดียวกับที่ผู้เล่นใช้เข้าเกม** แต่พอร์ตเป็น 8877:
`http://ที่อยู่เซิร์ฟเวอร์:8877/mcp`

- AI อยู่เครื่องเดียวกับเซิร์ฟเวอร์: `http://127.0.0.1:8877/mcp`
- โดเมนแบบมี SRV: ใช้โดเมนเดิมได้ แต่พอร์ต HTTP ยังเป็น 8877
- หลัง BungeeCord/Velocity: ใช้โฮสต์จริงของเครื่องที่ลงปลั๊กอิน ไม่ใช่ proxy
- จากเครื่อง AI ลอง `curl http://ที่อยู่เซิร์ฟเวอร์:8877/health` ต้องได้ `{"ok":true}`

## Direct-AI mode (opt-in ตั้งค่าในเกม)

สำหรับ host ที่ไม่มีใครต่อเข้ามาได้ (เช่น free host ที่ไม่ให้เปิดพอร์ต) แต่เซิร์ฟเวอร์ออก HTTPS ได้:

```
/aibuild ai mode direct
/aibuild ai base_url https://api.provider.example/v1
/aibuild ai api_key sk-...        (echo แบบ masked; เก็บใน plugins/mc-ai-mcp/config.properties)
/aibuild ai model ชื่อโมเดล
/aibuild ai effort med            (off|low|med|high|max)
/aibuild build "สร้างบ้านหิน 10x10 มีประตู"
```

คำเตือนโดยดีไซน์: กุญแจถูกเก็บ **plaintext** ในไฟล์ config ของปลั๊กอิน (ไฟล์เฉพาะแอดมิน) — แนะนำ Embedded/Broker เมื่อทำได้; ถ้า host บล็อค outbound ด้วย จะใช้ direct mode ไม่ได้เลย

## ตัวอย่าง MCP JSON

Native HTTP (Cursor / VS Code / Claude Code และ host ที่รองรับ HTTP):

```json
{"mcpServers":{"mc-ai-mcp":{"type":"http","url":"http://ที่อยู่เซิร์ฟเวอร์:8877/mcp","headers":{"Authorization":"Bearer TOKEN"}}}}
```

Universal command+args (client ที่รองรับ stdio) token inline:

```json
{"mcpServers":{"mc-ai-mcp":{"command":"node","args":["%LOCALAPPDATA%\\mc-ai-mcp\\mcp-bridge.mjs","--url","http://ที่อยู่เซิร์ฟเวอร์:8877/mcp","--token","TOKEN"]}}}
```

แบบ token-file (token ไม่โผล่ใน process list): `--token-file path\to\token.txt`; bridge รับ env `MCP_TOKEN` ด้วย — ดูไฟล์ `mcp.json.example`, `mcp.stdio.example`, `mcp.stdio.tokenfile.example`

## โหมดขั้นสูง: Broker (หลายเซิร์ฟเวอร์)

```bash
npm ci
(cd mcp-server && npx tsc -p tsconfig.json)
MCP_PORT=8876 MCP_AUTH_TOKENS=<agent-token> ADAPTER_TOKENS='{"paper-1":"<adapter-token>"}' node mcp-server/dist/server.js
# ฝั่งเกม:
MC_AI_CONNECTOR_URL=ws://<broker>:8876/adapter MC_AI_ADAPTER_TOKEN=<adapter-token> MC_AI_ADAPTER_ID=paper-1 ...
```

หรือ `docker compose up` — agent ต่อที่ `http://<broker>:8876/mcp`; กุญแจ AI ไม่แตะเซิร์ฟเวอร์เกมเลย

## MCP tools (15 ตัว)

| กลุ่ม | Tools |
|---|---|
| Session & QA | `session_start`, `session_end`, `get_status`, `get_heightmap` |
| Building | `fill_box`, `clone_region`, `paste_template`, `compose_zone`, `save_template`, `list_templates`, `clear_foundation`, `set_block` (โควตา 512) |
| Safety & vision | `queue_control`, `undo_last`, `capture_view` (`ir`, `heightmap`; `topdown_png` = Phase 4) |

กฎ bulk: ใช้ `fill_box`/`clone_region`/`paste_template`/`compose_zone` เป็นหลัก; `set_block` เป็น fine-edit มีโควต้าแข็ง — guardrail สองชั้น (router + adapter) บังคับ extent/quota/budget

## งานใหญ่ (large builds)

- 1 call ครอบได้สูงสุด **262,144 บล็อก (64^3)**; router จะแบ่งเป็น **chunk ละ 2,048 บล็อก** และ adapter ทยอยทำตาม budget ต่อ tick — fill ใหญ่ไม่ทำให้ tick ค้าง
- prefab พร้อมใช้ 3 ตัว: `hut-8x8`, `tower-r6`, `walkway-4x16`; `list_templates` จะแสดงในช่อง `builtin`
- `compose_zone` วางหลายโมดูลใน 1 call (1-64 placements):

```json
{"session_id":"<uuid>","placements":[
  {"template":"hut-8x8","anchor":[0,64,0]},
  {"template":"walkway-4x16","anchor":[8,64,0]}
]}
```

แต่ละ placement จะกลายเป็น op `paste_template` หนึ่งรายการ และ anchor ถูกตรวจกับ extent ของ session; `save_template` จำกัด region ≤ 8,192 บล็อก (ระดับโมดูล) และการเปลี่ยนพื้นที่ใหญ่เป็น air จะกระตุ้น light update — ควรแบ่งพื้นที่ล้างเป็นส่วนเล็ก

## Build & test

```bash
npm test                                        # 47 เทสต์ JS (รวม stdio bridge)
bash ./gradlew build --no-daemon                          # Java ทุกโมดูล (core, Paper, Fabric, NeoForge)
bash ./gradlew :java:platform-paper:shadowJar             # jar สำหรับ plugins/
bash ./gradlew :java:platform-fabric:build                # jar มอด Fabric
bash ./gradlew :java:platform-neoforge:build              # jar มอด NeoForge
```

## หลักฐาน (รันจริง)

- v0.1.0 gate บน Paper 1.21.1: บ้าน 374 บล็อกจริง; TPS ~20.0 (60 samples, 10 นาที); `kill -9` แล้ว replay 98 บล็อก; guardrail บังคับจริง; gitleaks ไม่พบ secret
- v0.2.0 embedded: JSON-RPC `initialize/tools/list/tools/call` บน `:8877` โดยไม่มี broker; fill จริง 64 บล็อก stone ในโลก; rotate token ได้สด; เส้นทาง direct-AI มี fake-provider tests ที่จบด้วย ops เข้า queue/applied จริง
- v0.3.0 Fabric + NeoForge: smoke บน dedicated server จริงทั้ง Fabric (loader 0.16.5) และ NeoForge 21.1.77 — มอด 0.3.0 โหลดขึ้น, embedded endpoint ตอบ `initialize 2025-06-18` + 14 tools, `fill_box`/`set_block`/`save_template` ได้ template 257 บล็อก (256 stone + 1 gold) จากโลกจริง; เทสต์ Java 19 common + 41 core เขียบบน CI
- v0.4.0 งานใหญ่: soak บน Purpur 1.21.1 วาง **442,368 บล็อก** (96x48x96) แบ่ง 384 chunks + เขียนซ้ำอีกราว 3.5 ล้านบล็อก โดย TPS 20.0 ทุก sample และไม่มี tick warning ใหม่; `compose_zone` วาง hut+tower+walkway และ template `soak-hut` (320 บล็อก) ตรงกับโลกจริง; Paper 1.21.1 smoke: 15 tools, compose + save (hut 208 ops) ไม่มี warning; เทสต์ 24 common + 45 core + 48 JS เขียว

ดู `docs/runbooks/phase1-gate.md`, `docs/specs/2026-12-05-mc-ai-mcp-design.md`, `docs/superpowers/plans/2026-12-05-mc-ai-mcp-v0.2.md`

## แพลตฟอร์มที่รองรับ

plugin jar เดียวใช้ได้ทั่วตระกูล Paper; มอดแต่ละ loader ใช้ jar ของตัวเอง
รุ่นด้านล่างคือรุ่นที่ทดสอบจริงบนเซิร์ฟเวอร์

| ครอบครัว | รุ่นที่ทดสอบ | หมายเหตุ |
|---|---|---|
| Paper / Purpur / Spigot / CraftBukkit | 1.21.1, 1.21.11 | plugin jar เดียว (`paper-plugin.yml` + `plugin.yml`); `/aibuild` ผ่าน lifecycle/Brigadier บน Paper และ executor บน Spigot |
| Paper (ล่าสุด) | 26.3 (build 273, JDK 25) | plugin jar 1.x ตัวเดียวกัน enable และรัน embedded mode ได้ |
| Folia | 1.21.4, 1.21.11 | embedded mode; session อยู่ใน region เดียว (≤ 8 chunks); broker ปิดบน Folia ก่อน |
| Fabric | 1.21.1 (loader 0.16.5) | รุ่น 26.x จะมาใน matrix v0.5.0 |
| NeoForge | 21.1.x (MC 1.21.1) | รุ่น 26.x จะมาใน matrix v0.5.0 |
| Bedrock (BDS) | — | แผน Phase 4; ต้องใช้ bridge, ยังไม่มีไฟล์ Bedrock |

หมายเหตุ: ไฟล์ release **v0.4.0** ที่เผยแพร่แล้วเก่ากว่าฟิกซ์ Spigot / Folia /
lifecycle-command — ตารางนี้สะท้อน `main` และจะรวมใน **v0.5.0**

## ความปลอดภัย

- Embedded/Broker: กุญแจ AI อยู่ฝั่งแอป AI; เกมถือเฉพาะ broker token (env) หรือ embedded token ที่สร้างอัตโนมัติ (rotate ได้)
- Direct-AI (opt-in): กุญแจในไฟล์ config ปลั๊กอิน (plaintext) — masked ในแชท, ไม่ log, คำสั่งแอดมินเท่านั้น; เป็น tradeoff ที่บันทึกไว้ (ADR-011)
- Repo hygiene: gitleaks pre-commit + CI, GitHub secret scanning + push protection, ไฟล์ SPDX Apache-2.0

## ร่วมพัฒนา

ใช้ DCO (`git commit -s`) — ดู `CONTRIBUTING.md`, `CODE_OF_CONDUCT.md`, `SECURITY.md`

## License & disclaimer

Apache-2.0 — ไม่ใช่ผลิตภัณฑ์ทางการของ Mojang Studios หรือ Microsoft; "Minecraft" เป็นเครื่องหมายการค้าของ Mojang Studios และ repo นี้ไม่แจกจ่าย asset ของเกม
