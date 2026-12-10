# mc-ai-mcp — Design Spec (MCP-First Architecture)

| รายการ | ค่า |
|---|---|
| วันที่ | 2026-12-05 |
| สถานะ | Draft v2 — รอ review ก่อนทำ implementation plan |
| License | Apache License 2.0 |
| Repo | `mc-ai-mcp` (GitHub ส่วนตัว, private → public ที่จบ Phase 1) |
| เป้าหมาย v1 | Paper/Purpur + Bedrock Script API 2.x (BDS) + Fabric + NeoForge |

---

## 1. ภาพรวม & ขอบเขต

เครื่องมือเชื่อม **AI / Agent Host** เข้ากับ Minecraft ผ่าน **MCP Protocol** เพื่อวางผังและสร้างสิ่งก่อสร้าง/สถานที่ (บ้าน โรงเรียน Lobby Server โซนต่างๆ) แบบงานสเกลใหญ่

**การเปลี่ยนหลักจากฉบับ v1 (Broker):** ไม่มี Broker REST API อีกต่อไป — **MCP Server เป็นแกนกลาง** และ **ไม่เรียก LLM เอง** (AI Host เป็นเจ้าของโมเดล) AI เชื่อมต่อผ่าน MCP Tools เพื่อสั่งสร้าง/ตรวจงานในโลกจริง

### หลักการ

1. AI Host (เจ้าของ LLM) ↔ MCP Server ↔ Connector/Bridge ↔ World Adapter — แยก control plane / data plane ชัดเจน
2. AI ทำงานผ่าน **MCP Tools ที่มี schema + guardrail 2 ชั้น** เท่านั้น — ไม่มี free-form protocol
3. **ห้าม AI ใช้ `set_block` ทีละก้อนเป็นเส้นทางหลักสำหรับงานใหญ่** — ต้องใช้ `fill_box` / `clone_region` / `paste_template`; `set_block` เป็น fine-edit ที่มีโควตา
4. `api_key` ของ AI provider **ไม่เคยเข้าเกม ไม่เคยเข้า repo** — อยู่ที่ AI Host / MCP client config เท่านั้น
5. งานใหญ่ = sections/modules + session lock + persistent op queue + checkpoint/resume

### Non-goals v1 (ล็อก explicit — ห้าม scope creep)

- Terraforming / terrain sculpting / worldgen ขนาดใหญ่ (ปรับพื้นผิวได้เฉพาะใน session extent)
- Redstone / entity / NBT-complete fidelity (blocks + palette เท่านั้น)
- In-game 3D preview GUI (preview = `capture_view` heightmap / ASCII + particle footprint outline)
- Multi-builder concurrent editing (หลายคนแก้ session เดียวกัน)
- Bedrock client companion (screenshot/upload จาก client)
- **Embedded LLM planner ใน MCP Server** (MCP Server ไม่เรียก LLM ใดๆ)
- Folia / Spigot-hard-compat / Forge legacy (1.20.1)
- Realms / console networking (Bedrock v1 = BDS เท่านั้น)

---

## 2. สถาปัตยกรรม MCP-First

### 2.1 ชั้นสถาปัตยกรรม

```
┌─────────────────────────────────────────────────────────┐
│ AI / Agent Host (เจ้าของ LLM: base_url, api_key,        │
│ model, effort — Claude Desktop / Codex / Qoder / custom) │
└──────────────────────┬──────────────────────────────────┘
                       │ MCP Protocol (Streamable HTTP;
                       │ stdio optional สำหรับ local)
┌──────────────────────▼──────────────────────────────────┐
│ MCP Server — CONTROL PLANE (Node 22, MCP SDK)           │
│ • MCP Tools (schema + guardrail ชั้น 1)                 │
│ • SessionManager / OpQueue (SQLite) / AuditLog          │
│ • Rate limit, auth token, adapter registry              │
│ • ไม่เรียก LLM, ไม่เก็บ AI key                           │
└──────────────────────┬──────────────────────────────────┘
                       │ Connector/Bridge — WebSocket JSON-RPC
                       │ (adapter dial-out + heartbeat + reconnect)
┌──────────────────────▼──────────────────────────────────┐
│ World Adapters — DATA PLANE (thin, ต่อแพลตฟอร์ม)         │
│ • WorldWriter (เขียนบล็อกจริง)                            │
│ • BuildScheduler (dual budget + MSPT adaptive)          │
│ • Session Lock / Snapshot / Undo (watermark ลงดิสก์)     │
│ • Template storage + native export (.schem/.mcstructure)│
│ • Guardrail ชั้น 2 (bounds/budget/permission)           │
│                                                         │
│  Paper/Purpur │ Fabric │ NeoForge │ Bedrock BDS (TS)    │
└─────────────────────────────────────────────────────────┘
```

**ขอบเขตความรับผิดชอบ (ชัดเจน)**

| องค์ประกอบ | เป็นอะไร | รับผิดชอบ | ห้ามทำ |
|---|---|---|---|
| AI Host | LLM + agent loop | ตั้ง base_url/api_key/model/effort, ออกแบบ, เรียก tools | เขียนโลกตรงๆ, ถือ token เกม |
| MCP Server | control plane | tool schema, validation ชั้น 1, session/queue state, routing, audit | เรียก LLM, เขียนบล็อกเอง |
| Connector | transport | WS multiplex, heartbeat, reconnect, backpressure | ตีความ op เชิงธุรกิจ |
| World Adapter | data plane | เขียนจริง, budget/TPS, lock, snapshot/undo, template files, validation ชั้น 2 | เรียก network ภายนอก, ถือ AI key |

### 2.2 Repo layout (monorepo, ชื่อ `mc-ai-mcp`)

```
mc-ai-mcp/
├─ LICENSE  NOTICE  README.md  README.th.md
├─ CONTRIBUTING.md  CODE_OF_CONDUCT.md  SECURITY.md
├─ AGENTS.md                      # pointer → .agent/
├─ .agent/                        # agent-handoff-protocol (ahp/2)
├─ .github/workflows/             # ci.yml, secret-scan.yml
├─ schema/
│  ├─ op.schema.json              # internal Op IR v1.0.0 (queue/template)
│  ├─ tools/                      # JSON schema ต่อ MCP tool
│  └─ templates/                  # portable template format (Op IR JSON)
├─ mcp-server/                    # Node 22 + @modelcontextprotocol/sdk + SQLite
├─ connector/                     # WS protocol framing, shared types (TS)
├─ java/
│  ├─ core/                       # Java 21 ล้วน ไม่มี platform dep
│  ├─ platform-paper/
│  ├─ platform-fabric/
│  └─ platform-neoforge/
├─ bedrock/
│  ├─ behavior_pack/              # TypeScript → esbuild (@minecraft/server 2.x)
│  └─ bridge/                     # WS client ผ่าน @minecraft/server-net (BDS, beta)
└─ testdata/                      # op fixtures, golden heightmaps, soak scripts
```

### 2.3 Shared vs Adapter

| ชั้น | แชร์ | แยกเฉพาะ |
|---|---|---|
| Tool schema + connector protocol + Op IR | ใช่ — ทุกแพลตฟอร์ม | — |
| Core (queue consumer, sampler, session guard, undo contract, template parser) | Java targets แชร์ `java/core` เป็น artifact เดียว | Bedrock เขียน TS ใหม่ (แชร์ contract) |
| WorldWriter / Scheduler | — | BukkitRunnable / ServerTickEvents / system.runInterval |
| Template native format | portable Op IR JSON (ใช้ข้ามแพลตฟอร์ม) | `.schem`/vanilla structure (Java), `.mcstructure` (Bedrock) |

### 2.4 SPI หลักของ Java core

```java
interface WorldWriter {
    void setBlock(int x, int y, int z, int paletteId);
    void fillBox(Bounds b, int paletteId);
    int  getBlock(int x, int y, int z);
    Heightmap getHeightmap(Bounds b);
    byte[] snapshot(Bounds b);            // undo
    void restore(byte[] snapshot, Bounds b);
}
interface BuildScheduler { void scheduleTick(Runnable batchTask); double currentMspt(); }
interface AuditSink      { void log(Event e); }
interface Capability     { boolean topdownPng(); boolean nativeTemplateExport(); }
```

### 2.5 Internal Op IR v1.0.0 (สัญญาภายใน ไม่ใช่ protocol ของ AI)

```json
{ "op": "fill_box", "box": {"x":0,"y":0,"z":0,"dx":16,"dy":4,"dz":16}, "palette": 0 }
{ "op": "clone_region", "src": {...}, "dst": [x,y,z], "mirror": "x" }
{ "op": "paste_template", "template": "dorm_wing", "anchor": [64,0,64], "rotation": 90 }
```

ทุก op อยู่ใน session extent; ใช้เป็นหน่วยของ queue, template, checkpoint และ audit — AI ไม่ต้องเห็น IR นี้ (AI เห็น MCP tool args)

### 2.6 Data flow

```
1. AI Host ตั้ง base_url/api_key/model/effort ที่ฝั่งตัวเอง (ไม่เกี่ยวกับเกม)
2. AI เรียก session_start(name, origin, rotation, extent) → session_id
3. AI วางงานเป็นชุด tool calls: fill_box / clone_region / paste_template / ...
   → MCP Server validate ชั้น 1 → enqueue Op → คืน ticket_id (async, default)
4. MCP Server route ผ่าน Connector → Adapter (WS + heartbeat)
5. Adapter validate ชั้น 2 → execute ตาม dual budget → persist watermark
6. AI poll get_status / queue_control; ตรวจงานด้วย get_heightmap / capture_view
7. จบงาน: session_end(session_id, commit|keep) → ปลด lock; undo_last ย้อนได้ตาม config
```

Job/op states: `queued → validating → placing → applied | rejected | canceled` (rejected ต้องมี reason code)

---

## 3. MCP Tools — รายชื่อและสัญญา

**หลักการเรียก:** mutating tools คืน `ticket_id` ทันที (async) และมี `wait: bool` option สำหรับ op เล็ก; AI ใช้ `get_status` ตรวจความคืบหน้า — ห้ามรอแบบ blocking งานใหญ่

### 3.1 Session & Plan

| Tool | Input → Output | หมายเหตุ |
|---|---|---|
| `session_start` | `{name, origin[x,y,z], rotation(0/90/180/270), extent{dx,dy,dz}, fine_edit?}` → `{session_id, capabilities{topdown_png,native_templates,entity_decor,block_states}, budget}` | จอง footprint แบบ absolute + particle outline; extent ≤ `budget.max_extent` |
| `session_end` | `{session_id, keep_blocks: bool, release_lock: bool}` → `{summary}` | `keep_blocks=false` → revert จาก snapshot + despawn entity ที่ session สร้าง (ถ้า adapter รองรับ) |
| `get_status` | `{session_id?}` → `{sessions[], adapters[], queue{depth,current}, tps/mspt, capabilities}` | read-only, rate-friendly |
| `get_heightmap` | `{session_id, region?, scale?(≤128)}` → text grid (compact) | ทุกแพลตฟอร์ม |

### 3.2 Building & Modules

| Tool | Input → Output | หมายเหตุ |
|---|---|---|
| `fill_box` | `{session_id, box, palette_ref, states?}` → ticket | primitive หลักของ bulk; `states` = block-state override (adapter ที่ไม่มี `block_states` → rejected) |
| `set_block` | `{session_id, pos, palette_ref, states?}` → ticket | **fine-edit เท่านั้น** — โควตา default 512 calls/session (config); เกิน → rejected |
| `clone_region` | `{session_id, src, dst, mirror?}` → ticket | คัดลอกภายใน extent |
| `paste_template` | `{session_id, template, anchor, rotation?}` → ticket | วาง module ซ้ำ (เช่น dorm wing ×4) |
| `save_template` | `{session_id, name, region, export_native?}` → `{template_id, formats[]}` | portable Op IR JSON + `.schem`/`.mcstructure` ตาม capability |
| `list_templates` | `{}` → `[{name, format, dimensions}]` | read-only (aux — ให้ AI ค้นของที่มี) |
| `clear_foundation` | `{session_id, region, depth?}` → ticket | เคลียร์/ปรับพื้น **เฉพาะใน extent** (ไม่ใช่ terrain sculpting) |

### 3.2b Decoration entities (v0.12.0)

| Tool | Input → Output | หมายเหตุ |
|---|---|---|
| `spawn_armor_stand` | `{session_id, pos, pose?(standing\|sitting\|salute\|sleeping\|reading), small?, invisible?, arms?, held_item?, rotation?}` → ticket | entity ถูก track ต่อ session สำหรับ `undo_last` + `session_end`; cap 512/session → `entity_limit` |
| `spawn_display` | `{session_id, kind: item\|block\|text, pos, scale?, rotation?, item?/block?/text?, billboard?}` → ticket | ต้องมี capability `entity_decor`; เวอร์ชันที่ไม่มี Display → `display_unsupported` |
| `spawn_item_frame` | `{session_id, pos, facing?, item?}` → ticket | best-effort (Bedrock spawns an empty frame) |
| `summon_mob` | `{session_id, type, pos, name?}` → ticket | namespaced entity type เช่น `minecraft:pig`; tracked ต่อ session |

### 3.3 Safety & Control

| Tool | Input → Output | หมายเหตุ |
|---|---|---|
| `queue_control` | `{session_id, action: pause\|resume\|cancel}` → `{state}` | cancel ไม่ปลด lock — ปลดด้วย `session_end` |
| `undo_last` | `{session_id, ops?: n}` → `{reverted_ops}` | ย้อนจาก adapter snapshot ring buffer |
| `capture_view` | `{session_id, mode: ir\|heightmap\|topdown_png, region?}` → text digest / text grid / image content | `topdown_png` = Java Phase 4; provider ไม่รับภาพ → fallback อัตโนมัติ |

### 3.4 Guardrail สองชั้น (บังคับ)

| ชั้น | ที่อยู่ | ตรวจอะไร |
|---|---|---|
| 1 — Tool validation | MCP Server | schema, session มีจริง/ยังไม่จบ, op อยู่ใน extent, palette whitelist, per-call op cap, rate limit, set_block โควตา, template มีจริง, state machine (ห้าม write ก่อน session_start), auth token |
| 2 — Adapter validation | World Adapter | re-check bounds, dual budget (ops + ms/tick), MSPT adaptive throttle, permission scope ของ token, physics-off policy, snapshot ก่อนเขียน, disk watermark, capability check |

**กฎ set_block:** tool description ต้องเขียนเตือนชัดว่า "ห้ามใช้สำหรับงาน bulk — ใช้ fill_box/clone_region/paste_template"; enforcement ฝั่ง server (โควตา + reject เมื่อ session ถูก flag ว่า bulk) ไม่พึ่งวินัยของ LLM อย่างเดียว

---

## 4. Config, `base_url`/`api_key`/`model`/`effort`/`vision` และความปลอดภัย

### 4.1 ที่ตั้งของ 5 ค่า (สำคัญสุดของสเปกนี้)

| ค่า | อยู่ที่ | เกมเห็น? | Repo เห็น? |
|---|---|---|---|
| `base_url` (AI provider endpoint) | AI Host / MCP client config | ไม่ | ไม่ |
| `api_key` (AI provider) | AI Host env / keychain / secret manager | **ไม่** | **ไม่** |
| `model` | AI Host config | ไม่ | ไม่ |
| `effort` | AI Host reasoning setting (host-side) | ไม่ | ไม่ |
| `vision` | per-call arg ของ `capture_view` + capability จาก adapter | เกมรายงาน capability เท่านั้น | ไม่มี secret |

**MCP Server ไม่แปลง effort per-provider อีกต่อไป** (เพราะไม่เรียก LLM) — ค่า effort เป็นเรื่องของ AI Host ทั้งหมด; MCP Server ทำได้แค่ใส่คำแนะนำใน tool description (เช่น "งานใหญ่ใช้ clone_region/paste_template ไม่ใช่ set_block")

### 4.2 MCP Server env (secret)

| Key | ความหมาย |
|---|---|
| `MCP_AUTH_TOKENS` | token ของ AI client (bearer, rotatable, scope: tools) |
| `ADAPTER_TOKENS` | token ต่อ world adapter (scope: register/execute เท่านั้น) |
| `MC_AI_DB_PATH`, `MC_AI_MAX_EXTENT`, `MC_AI_RATE_*` | ค่า operational (ไม่ใช่ secret) |

### 4.3 Adapter config (ฝั่งเกม)

| Key | ตั้งจาก | หมายเหตุ |
|---|---|---|
| `connector_url` | ไฟล์ config | URL ของ MCP Server WS |
| `server_token` | **console/env เท่านั้น** | Paper/Fabric/NeoForge; Bedrock = `@minecraft/server-admin` variables นอก pack |
| `budget.ops_per_tick` | ไฟล์/คำสั่ง | 8192 (Java) / 2048 (Bedrock) |
| `budget.ms_per_tick` | ไฟล์/คำสั่ง | 8ms |
| `session.lock_ttl`, `fine_edit.max_calls` | ไฟล์/คำสั่ง | 30 นาที / 512 |

Precedence: **env > ไฟล์ config > ค่าที่ตั้งผ่านคำสั่ง**

### 4.4 In-game commands (emergency control panel — admin-only)

```
/aibuild status | queue pause|resume|cancel | session end <id> | undo | config reload | version
```

การสร้าง/แก้ world หลักทำผ่าน MCP Tools จาก AI Host — slash commands เหลือไว้สำหรับมนุษย์คุมเหตุฉุกเฉินเท่านั้น (admin-only ทั้งหมด)

### 4.5 Security matrix

| ชั้น | ถือ secret อะไร | ห้าม |
|---|---|---|
| AI Host | `api_key`, `base_url`, `model` | ส่ง AI key ลง tool args / เกม / repo |
| MCP Server | `MCP_AUTH_TOKENS`, `ADAPTER_TOKENS` | เรียก LLM, เก็บ AI key |
| Connector | — (อยู่ใน process MCP Server) | — |
| Game Adapter | `server_token` (scoped) | HTTP ออกนอก, รับ token ที่ scope ไม่ใช่ execute |
| Bedrock pack | — | secret ทุกชนิดใน pack/JSON |
| Repo | — | `.env` จริง, token, private host |

---

## 5. งานสเกลใหญ่ & Vision

### 5.1 Sections / Modules / Session

- AI แตกงานเป็น modules (เช่น `dorm_wing`) แล้ว `save_template` ครั้งเดียว + `paste_template` วางซ้ำ 4 ครั้ง — ไม่ generate ซ้ำ
- AI วางลำดับ foundation (`clear_foundation`/`fill_box`) → walls → roof → interior ตามลำดับ calls (queue FIFO ต่อ session รับประกัน)
- **Session lock**: origin + rotation + extent จอง absolute; particle outline; op นอก extent ถูก reject ทั้งสองชั้น; lock TTL กันค้าง
- ปรับพื้นผิวได้เฉพาะใน extent (`clear_foundation`) — ไม่มี terrain sculpting นอกกรอบ

### 5.2 Queue / Budget / Checkpoint / Undo

- Dual budget/tick: `ops` + `ms`; MSPT > 40 → throttle ครึ่ง; lag หายคืนปกติ
- Block writes ปิด physics/fire default; neighbor update เป็น pass แยกเมื่อสั่ง
- **Checkpoint/resume**: MCP Server เก็บ Op log ต่อ session (SQLite); adapter persist watermark (last applied op seq) — adapter หลุด/reconnect → รายงาน watermark → server ส่งต่อจากจุดนั้น
- Snapshot ต่อ region ก่อนเขียน (ring buffer, cap ตาม config) → `undo_last` / `session_end(revert)`

### 5.3 Vision

| Mode (`capture_view`) | คืนอะไร | แพลตฟอร์ม |
|---|---|---|
| `ir` | digest ของ ops ที่ applied เทียบกับ queued (QA diff) | ทุกแพลตฟอร์ม |
| `heightmap` | text grid 64×64 (สูงสุด 128) | ทุกแพลตฟอร์ม |
| `topdown_png` | MCP image content | Java เท่านั้น (Phase 4) |

Adapter รายงาน capability ตอน `session_start`; mode ที่ไม่รองรับ → fallback `heightmap` → `ir` + warning; AI Host ที่โมเดลไม่รับภาพก็ยังใช้ text modes ได้ (fallback อยู่ฝั่ง host prompt ไม่ใช่ระบบเรา)

---

## 6. Roadmap & เกณฑ์ผ่าน

| เฟส | ขอบเขต | เกณฑ์ผ่าน |
|---|---|---|
| **0a. Repo Gate** | GitHub repo `mc-ai-mcp` (private), Apache 2.0, SECURITY.md, gitleaks + Push Protection + branch protection, `.agent/` init + AGENTS.md | push แรกผ่าน push protection; CI เขียว; `agent-handoff doctor` สะอาด |
| **0. MCP Server + Tool Contracts** | MCP SDK, tool schemas ครบ 14 ตัว, SessionManager/OpQueue (SQLite), mock adapter in-memory, connector protocol v1, docker-compose | contract tests ผ่านทุก tool; mock adapter วางบ้านจาก tool calls ได้; ไม่มี secret ใน repo |
| **1. Paper MVP** | WS connector + platform-paper adapter ครบ (WorldWriter/Scheduler/lock/snapshot/undo/template) | AI Host จริงสร้างบ้าน ≤32³ ผ่าน tools สำเร็จ ±1 block; TPS ≥ 19.5; kill -9 adapter → resume ด้วย watermark; set_block โควตาทำงาน; permission tests; **flip repo public** |
| **2. งานใหญ่ + Templates** | modules, `save_template`/`paste_template`/`clone_region`, soak | โรงเรียน 128×64×128 จบใน extent; soak 2 ชม. TPS ≥ 19; template ×4 heightmap ตรง; undo/revert ทั้ง region |
| **3. Fabric + NeoForge** | port core 2 loaders + integrated server | fixtures เดียวกัน → heightmap identical ทั้ง 3 Java targets |
| **4. Bedrock BDS + PNG** | behavior pack, WS bridge ผ่าน server-net, watermark; `topdown_png` Java-only | shed ≤16³ บน BDS ผ่าน tools; restart resume; allow-list ทำงาน; PNG + fallback ถูก |

วิธีทดสอบ: op fixtures + heightmap diff + tool contract tests + soak (MSPT sampling) + forced-restart/kill tests

---

## 7. ความเสี่ยง & วิธีแก้

| ความเสี่ยง | วิธีลด |
|---|---|
| LLM เรียก `set_block` ถล่ม (tool-loop abuse) | โควตา fine-edit + bulk flag + tool description แนะนำ primitives + rate limit ชั้น MCP |
| MCP protocol/SDK version churn | pin SDK + schema version ใน CI; contract tests เป็นด่าน |
| Adapter หลุดระหว่างงาน | WS heartbeat + reconnect + watermark replay จาก Op log |
| Control plane ล่ม ระหว่าง placing | adapter ทำงานที่ enqueued แล้วจบ batch ปัจจุบันได้ต่อ; reconnect แล้ว replay ที่เหลือ |
| Main thread/TPS ตก | dual budget + MSPT adaptive + physics-off + snapshot cap |
| Fabric/NeoForge API churn | เลี่ยง mixin, ใช้ events ทางการ, pin version matrix |
| Bedrock `server-net` beta เปลี่ยน signature | pin dependency + feature flag; BDS only |
| Bedrock storage จำกัด | เก็บแค่ watermark; Op log อยู่ MCP Server |
| Key leakage | AI key อยู่ Host เท่านั้น; adapter token scoped; gitleaks/push protection/AHP doctor |
| โลกเสียหาย | extent enforcement 2 ชั้น + snapshot ก่อนเขียน + `session_end(revert)` |

---

## 8. GitHub & Open Source

- **Repo**: `mc-ai-mcp` ใต้บัญชี GitHub ส่วนตัวผู้ใช้ (ยืนยัน account จริงตอน Phase 0a); **private → public ที่จบ Phase 1**
- **License**: Apache 2.0 ทุกไฟล์ + SPDX header; `NOTICE` มี disclaimer ไม่ใช่ผลิตภัณฑ์ทางการของ Mojang/Microsoft; ห้าม commit game assets
- **Community**: README.md (EN) + README.th.md, CONTRIBUTING.md (DCO `Signed-off-by`), CODE_OF_CONDUCT.md (Contributor Covenant v2.1), SECURITY.md (private disclosure), issue/PR templates, dependabot
- **Branch protection main**: CI required + PR review + ห้าม force-push + linear history
- **Release**: tag `vX.Y.Z` → GitHub Releases (MCP server image, adapter jars, `.mcpack`)
- **AHP (ahp/2)**: `.agent/` committed (INDEX/RULES/PLAN/DECISIONS/KNOWN_ISSUES + journal append-only + generated views), `AGENTS.md` pointer, handoff trailers, `doctor` ใน DoD

---

## 9. Secret Hygiene (กฎเหล็ก)

| ชั้น | มาตรการ |
|---|---|
| Pre-commit | gitleaks hook + ตรวจ staged diff ใน DoD |
| GitHub | Secret Scanning + Push Protection ก่อน push แรก; branch protection |
| ไฟล์ | `.gitignore`: `.env`, `.env.*` (ยกเว้น `.env.example`), `*.local.*`, `config/local/`, `*.secrets.*`, `.agent/.session`, `.agent/.lock`, `.agent/tmp/`; `.dockerignore` แยก |
| ตัวอย่าง | `.env.example` = placeholder เท่านั้น |
| MCP Server | tokens ผ่าน env/compose secret; ห้าม bake image |
| เกม | ถือแค่ `server_token` (scoped) |
| Bedrock | server-admin variables นอก pack เท่านั้น |
| AHP | journal ห้ามเก็บ token/host/IP; doctor รายงานแค่ event ID |
| Incident | rotate token → `git filter-repo` ล้าง history → บันทึกใน `.agent/DECISIONS.md` |

---

## 10. Decision Log

| # | การตัดสินใจ | ค่า |
|---|---|---|
| 1 | เป้าหมาย v1 | Paper/Purpur + Bedrock BDS (Script API 2.x) + Fabric + NeoForge |
| 2 | แกนกลาง | **MCP Server** (control plane) — ไม่มี Broker, ไม่เรียก LLM เอง |
| 3 | Protocol | MCP Tools (schema ต่อ tool) + internal Op IR สำหรับ queue/template |
| 4 | สิทธิ์การสร้าง | AI ผ่าน MCP tools เท่านั้น; slash commands = emergency panel (admin) |
| 5 | Bulk rule | `fill_box`/`clone_region`/`paste_template` เป็นหลัก; `set_block` โควตา fine-edit |
| 6 | Guardrail | 2 ชั้น: MCP tool validation + adapter bounds/budget/permission |
| 7 | Vision v1 | `ir` + `heightmap` ทุกแพลตฟอร์ม; `topdown_png` Java-only Phase 4; client companion = non-goal |
| 8 | Config 5 ค่า | `base_url`/`api_key`/`model`/`effort` = AI Host; `vision` = per-call + capability |
| 9 | Batch | Persistent Op log + watermark resume + dual budget + MSPT adaptive |
| 10 | Session | origin/rotation/extent lock + snapshot/undo + lock TTL |
| 11 | Repo | **`mc-ai-mcp`**, private → public จบ Phase 1, Apache 2.0, DCO |
| 12 | Secret scan | gitleaks pre-commit + CI + Push Protection + AHP doctor |
| 13 | Broker host (dev) | Docker local (สำหรับ MCP Server + mock adapter) |
| 14 | ชื่อโปรเจกต์ | เปลี่ยนจาก `mc-ai-builder` → **`mc-ai-mcp`** |
| 15 | (v0.2) โหมดติดตั้ง | **Embedded mode เป็นค่าเริ่มต้นของ easy-install**: plugin host MCP endpoint ในตัว (JDK HttpServer) + in-game `/aibuild setup` พิมพ์ MCP JSON ให้ agent/IDE |
| 16 | (v0.2) Direct-AI | **opt-in exception**: plugin เรียก LLM เองได้ด้วย `base_url/api_key/model/effort` ที่ตั้ง **ในเกม** (เดิมเป็น non-goal — เปลี่ยนเป็น allowed-with-warnings) |
| 17 | (v0.2) key storage | เก็บใน `plugins/mc-ai-mcp/config.properties` (plaintext) + warning/masked/no-log; env ยัง override ได้; broker mode ยังแนะนำสำหรับ production |
| 18 | (v0.2) MCP JSON | แจก snippet สำเร็จรูป (Claude/Cursor/Codex/VS Code) ทั้งใน command output + `mcp.json.example` + README |
| 19 | (v0.2) ลำดับ roadmap | **v0.2 (embedded+direct+docs) ก่อน Phase 3 Fabric/NeoForge** |
| 20 | (v0.2) Bedrock | ยังต้อง bridge ภายนอก (ข้อจำกัด script) — จะมี **one-click bridge script** ตอน Phase 4 |

---

## 12. Amendment v3 — v0.2 Easy-Install Modes (2026-12-05, user-approved)

### 12.1 โหมดการใช้งาน (3 โหมด, coexist)

| โหมด | ใครถือ api_key | ใช้เมื่อ |
|---|---|---|
| **Broker mode** (เดิม, default แนะนำ production) | AI Host | มี agent/IDE ภายนอก; หลาย server/หลายโลก |
| **Embedded mode** (ใหม่, default ของ easy-install) | AI Host (เหมือนเดิม) | host ที่ติดตั้งง่ายสุด: ลง plugin → เปิด MCP endpoint ในเกม → วาง JSON ให้ agent |
| **Direct-AI mode** (ใหม่, opt-in) | plugin config ในเกม | host ที่ agent ภายนอกเข้าไม่ได้/ถูกบล็อค egress เข้า MCP พอร์ต — ใช้ `/aibuild build "..."` ในเกม |

### 12.2 Embedded mode

- `java/core` เพิ่ม control plane เวอร์ชัน Java: SessionManager, OpQueue (in-memory + watermark file), tool router ครบ 14 tools, guardrail ชั้น 1 — parity กับ TS server (fixtures เดียวกัน)
- Plugin เปิด MCP endpoint `http://<host>:8877/mcp` (JDK `com.sun.net.httpserver`, zero-dep) แบบ Streamable HTTP + Bearer token ที่ generate/rotate จาก command
- `/aibuild setup` → สร้าง token + แสดง **MCP JSON** พร้อมแปะ:
  ```json
  {"mcpServers":{"mc-ai-mcp":{"type":"http","url":"http://<host>:8877/mcp","headers":{"Authorization":"Bearer <token>"}}}}
  ```
- `/aibuild config json` → พิมพ์ snippet หลายรูปแบบ (Claude/Cursor/Codex/VS Code)
- `/aibuild test` → ping endpoint + tools/list (self-check)

### 12.3 Direct-AI mode (opt-in)

- Config ในเกม: `/aibuild setup <base_url> <api_key> <model> [effort] [vision]` (admin-only; echo แบบ masked)
- Plugin เรียก OpenAI-compatible endpoint (async, java.net.http): structured JSON plan → validate ด้วย core validator → enqueue ผ่าน queue เดิม (dual budget/watermark ทำงานเหมือนกัน)
- `effort` map per-provider ใน Java capability table (parity กับ broker); `vision` v1 = `ir`/`heightmap` เท่านั้น
- Safety: warning ตอนตั้งค่า (plaintext ในไฟล์ plugin), ห้าม log key, token cap, rate limit, `ai.mode` ต้องเปิด explicitly; broker mode ยังเป็นค่าแนะนำ
- ข้อจำกัดจริง: host ที่ block **egress** ออก internet → direct mode ใช้ไม่ได้ (ต้อง whitelist โดเมน LLM)

### 12.4 Platform limits (ย้ำ)

- Fabric/NeoForge: ได้ embedded+direct เหมือน Paper (core เดียวกัน)
- Bedrock BDS: script เปิด TCP server/เรียก HTTP เองไม่ได้ → embedded/direct ทำไม่ได้; ยังใช้ bridge ภายนอก + **one-click bridge script** (Phase 4 deliverable)

### 12.5 Roadmap ปรับใหม่

`v0.1.0 (เสร็จ)` → **`v0.2.0: T-015 embedded host + T-016 in-game setup/JSON + T-017 direct-AI + T-018 docs/release`** → `Phase 2 งานใหญ่/templates` → `Phase 3 Fabric+NeoForge (reuse embedded host)` → `Phase 4 Bedrock BDS + one-click bridge + topdown_png`

---

## 11. Definition of Done (spec นี้)

1. ผู้ใช้ review spec ไฟล์นี้และอนุมัติ
2. ต่อด้วย implementation plan (writing-plans) แยกตามเฟสข้อ 6
3. Phase 0a เริ่มจาก: ยืนยัน GitHub account → สร้าง repo `mc-ai-mcp` (private) → เปิด protections → `.agent/` + CI ก่อน push แรก
