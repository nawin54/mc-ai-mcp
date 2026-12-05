# mc-ai-mcp (ไทย)

**ภาษาไทย** · [Read this in English](README.md)

> สะพานสร้างโลก Minecraft แบบ **MCP-first** — ให้ AI agent (Claude, Codex, Qoder หรือ MCP host ใดก็ได้) สร้างสิ่งก่อสร้างขนาดใหญ่ผ่าน MCP tools ที่มี guardrail ครบ รองรับ **Paper/Purpur**, **Fabric**, **NeoForge** และ **Bedrock (BDS)**

[![License: Apache-2.0](https://img.shields.io/badge/License-Apache_2.0-blue.svg)](LICENSE)
[![Release](https://img.shields.io/github/v/release/nawin54/mc-ai-mcp)](https://github.com/nawin54/mc-ai-mcp/releases)

**Phase 1 MVP (v0.1.0)** มาพร้อม control plane เต็ม + data plane ฝั่ง Paper — ผ่านการทดสอบจริงบน Paper 1.21.1: สร้างบ้านผ่าน MCP tools สำเร็จ, TPS ทรงตัว ~20.0 ระหว่างใช้งาน, และ `kill -9` กลางการวางแล้วระบบ resume จาก watermark เอง

---

## สถาปัตยกรรม

```
AI / Agent Host (LLM, api_key, model, effort)      <- กุญแจอยู่ชั้นนี้เท่านั้น
        │ MCP protocol (Streamable HTTP + bearer)
        ▼
MCP Server (Node 22 + SQLite)                      <- control plane: 14 tools,
        │ WebSocket (adapter ต่อออก)                 session, คิว, guardrail ชั้น 1
        ▼
World Adapter (data plane)                         <- เขียนบล็อกจริง, dual budget,
  Paper/Purpur │ Fabric* │ NeoForge* │ Bedrock*      snapshot/undo, watermark resume
```

- **MCP Server ไม่เรียก LLM เอง** — `base_url` / `api_key` / `model` / `effort` อยู่ฝั่ง agent host; ตัวเกมถือแค่ token ชั่วคราวต่อเซิร์ฟเวอร์
- **Guardrail สองชั้น:** ตรวจทุก tool call ที่ server (schema, session, extent, quota, rate limit) + ตรวจซ้ำที่ adapter (bounds, budget, เขียนแบบ physics-off)
- **กฎ bulk:** AI ต้องใช้ `fill_box` / `clone_region` / `paste_template` เป็นหลัก; `set_block` เป็น fine-edit ที่มีโควตา

## MCP tools (14 ตัว)

| กลุ่ม | Tools |
|---|---|
| Session & QA | `session_start`, `session_end`, `get_status`, `get_heightmap` |
| Building | `fill_box`, `clone_region`, `paste_template`, `save_template`, `list_templates`, `clear_foundation`, `set_block` (โควตา) |
| Safety & vision | `queue_control`, `undo_last`, `capture_view` (`ir` / `heightmap`; `topdown_png` = Java Phase 4) |

## เริ่มต้นเร็ว (Paper)

1. **รัน broker** (เครื่องไหนก็ได้ที่มี Node 22):

   ```bash
   npm ci
   (cd mcp-server && npx tsc -p tsconfig.json)
   MCP_PORT=8876 MCP_AUTH_TOKENS=<agent-token> \
   ADAPTER_TOKENS='{"paper-1":"<adapter-token>"}' \
   node mcp-server/dist/server.js
   ```

   หรือใช้ `docker compose up` (ดู `docker-compose.yml`, `.env.example`)

2. **ติดตั้งปลั๊กอิน** — ดาวน์โหลด `mc-ai-mcp-paper-0.1.0.jar` จาก [release v0.1.0](https://github.com/nawin54/mc-ai-mcp/releases/tag/v0.1.0) ไปไว้ใน `plugins/` แล้วเริ่ม Paper 1.21.x ด้วย:

   ```bash
   MC_AI_CONNECTOR_URL=ws://127.0.0.1:8876/adapter \
   MC_AI_ADAPTER_TOKEN=<adapter-token> MC_AI_ADAPTER_ID=paper-1 \
   java -Xmx2G -jar paper.jar nogui
   ```

   ต้องเห็น log `[mc-ai-mcp] mc-ai-mcp adapter connected as paper-1`

3. **เชื่อม agent host** ไปที่ `http://<broker>:8876/mcp` แนบ `Authorization: Bearer <agent-token>` (Streamable HTTP MCP) แล้วเรียก `session_start` → `fill_box` → `get_heightmap` → `session_end`

ลำดับ config: **env > ไฟล์ config** (`plugins/mc-ai-mcp/config.properties`); adapter token รับจาก env เท่านั้น ห้ามอยู่ในไฟล์; คำสั่ง `/aibuild` ในเกมเป็น admin-only (`mc-ai-mcp.admin`)

## Build & test

```bash
npm test                                        # 42 เทสต์ JS
bash ./gradlew build --no-daemon                # java core + paper adapter (+ shadow jar)
bash ./gradlew :java:platform-paper:shadowJar   # jar สำหรับ plugins/
```

## หลักฐาน Phase 1 exit gate (รันจริง)

| เกณฑ์ | ผลลัพธ์ |
|---|---|
| สร้างบ้านผ่าน MCP | template `shed` = **374 บล็อกจริง** (stone bricks 200, planks 105, torches 4) |
| TPS soak (10 นาที, 3 หลัง) | 60 samples, **TPS ≈ 20.0**, MSPT ≈ 0.13 |
| `kill -9` resume | reconnect 24 วิ → คิวระบายจนหมด → **98 บล็อกที่ replay จริง** ที่ far pad |
| Guardrails | `out_of_extent` + `fine_edit_quota` บังคับใช้จริง |
| ตรวจ secret | gitleaks ทั้ง history (65 commits): **ไม่พบ**; เปิด push protection แล้ว |
| Release | v0.1.0, repo **public** |

Runbook: [`docs/runbooks/phase1-gate.md`](docs/runbooks/phase1-gate.md) · ดีไซน์: [`docs/specs/2026-12-05-mc-ai-mcp-design.md`](docs/specs/2026-12-05-mc-ai-mcp-design.md)

## Roadmap

- **Phase 2** — งานใหญ่: module/template ระดับใหญ่, extent ใหญ่ขึ้น, ชุด soak/stress
- **Phase 3** — Fabric + NeoForge adapter (`*.jar` ใช้ core เดียวกัน) — *จะแนบ asset ใน release ของเฟสนั้น; ยังไม่ได้สร้าง*
- **Phase 4** — Bedrock BDS (`.mcaddon` + WS bridge) และ `topdown_png` เฉพาะ Java — *ยังไม่ได้สร้าง; `.mcaddon` จะแนบเมื่อถึง Phase 4*

> Asset ใน v0.1.0: **มีเฉพาะ Paper plugin jar** — Fabric/NeoForge jar และ `.mcaddon` ของ Bedrock เป็นของ Phase 3/4 โดยตั้งใจ **ไม่แนบไฟล์หลอก**

## ความปลอดภัย

- API key ของ AI provider อยู่ **เฉพาะฝั่ง agent host** (env/keychain) — ไม่เข้าเกม ไม่เข้า repo นี้
- Adapter ถือ broker token แบบ scoped/rotatable (env เท่านั้น); Bedrock จะใช้ BDS server-admin variables
- Repo hygiene: gitleaks pre-commit + CI, GitHub Secret Scanning + Push Protection, ไฟล์ Apache-2.0 SPDX และ `.agent/` (AHP) ที่ journal แบบ hash-chain ไม่มี secret

## ร่วมพัฒนา

ยินดีรับ PR ภายใต้ **DCO** (`git commit -s`) — ดู `CONTRIBUTING.md`, `CODE_OF_CONDUCT.md`, `SECURITY.md`

## License & disclaimer

Apache-2.0 — ดู `LICENSE` / `NOTICE`
ไม่ใช่ผลิตภัณฑ์ทางการของ Mojang Studios หรือ Microsoft; “Minecraft” เป็นเครื่องหมายการค้าของ Mojang Studios และ repo นี้ไม่แจกจ่าย asset ของเกมใด ๆ
