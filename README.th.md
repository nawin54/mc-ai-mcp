# mc-ai-mcp (ไทย)

**ภาษาไทย** · [Read this in English](README.md)

สะพานสร้างโลก Minecraft แบบ MCP-first ให้ AI agent (Claude, Codex, Cursor, Qoder
หรือ MCP host ใด ๆ) เรียก **51 MCP tools ที่มี guardrail** เพื่อวางสิ่งก่อสร้างใหญ่
บนเซิร์ฟเวอร์ Paper family, Fabric หรือ NeoForge

รุ่นที่เผยแพร่ล่าสุด: **v0.18.0** — plugin jar หลักของตระกูล Paper + legacy
1.16.5/1.18.2/1.20.1, jar แยกตามเวอร์ชันของ Fabric/NeoForge (legacy islands +
ทุก patch 1.21.x), jar series 26.X, Bedrock (BDS) pack พร้อม one-click bridge
และ `mcstructure-cli` สำหรับ Bedrock client world/Realms (ส่งโครงสร้างแบบ
offline) — v0.18.0 เพิ่ม **`scan_light`** (block/sky/effective light 0-15, min/max/avg + histogram, จุดมืดต่ำกว่า threshold ค่าเริ่มต้น 8, dark สูงสุด 256 + `dark_total`/`truncated`; Paper/Fabric/NeoForge มี block+sky, Bedrock total-only, adapter ที่ไม่มี `read_light` ตอบ `light_unsupported`) และแก้ NBT error ฝั่ง Paper ให้ SNBT ผิดตอบ `nbt_parse` แทน `deep read unavailable` — รวม **51 tools** ดู [docs/adapters/light.md](docs/adapters/light.md); ของเดิมจาก v0.17.0 ยังอยู่ครบ: `clear_entities` (ลบ item drop, XP orb และ entity อื่นที่ไม่ใช่ผู้เล่นตาม type ใน session extent หรือ `box`; เก็บ entity ที่ตั้งชื่อไว้เป็นค่าเริ่มต้น; อ้างอิงคือ Paper embedded) ดู [docs/adapters/clear-entities.md](docs/adapters/clear-entities.md); ของเดิมจาก v0.16.0 ยังอยู่ครบ: region transform แบบ WorldEdit 3 ตัว (`copy_region`/`paste_clipboard`/`move_region` พร้อม rotation, mirror และ state mapping) และ debug-stick 2 ตัว (`edit_block_states` patch แบบ merge คง block id + `list_block_states` catalog ของ property/ค่า; อ้างอิงคือ Paper embedded) ดู [docs/region-transforms.md](docs/region-transforms.md) และ [docs/block-states.md](docs/block-states.md); ของเดิมจาก v0.15.0 ยังอยู่ครบ: **access modes**
(`/aibuild access askeverytime|autoapprove|fullaccess`; ค่าเริ่มต้นคือ
`askeverytime` ทำให้ tool ที่แก้โลกต้องมีแผนที่อนุมัติแล้ว), **plan approval
ในเกม** (`submit_plan`/`plan_status`, ผู้ขอเห็นปุ่ม ACCEPT/CANCEL ในแชต,
เซิร์ฟเวอร์เป็นผู้รัน, TTL 120 วินาที), **NBT อ่าน/เขียน** (`get_nbt`/`set_nbt`,
เน้น Paper, gate ตาม mode พร้อม allowlist ในแผน) และ `search_registry`
เพิ่ม kind item/dimension; ของเดิมจาก v0.14.x ยังอยู่ครบ
ทั้ง bugfix (`plan_layout` advisory-first พร้อม `ops_batches`, `summon_mob`
ทนทานขึ้น, กำแพงช่องเปิดเกิน 16) และ capability wave v0.14.0/v0.13.0:
deep read (`find_blocks`/`get_entities`/`get_biome`), `build_guide` เช็กลิสต์
ความสวยงาม, **action tools 6 ตัว** (teleport/give/message/time/weather/sound;
**เปิดเป็นค่าเริ่มต้นตั้งแต่ v0.15.0**, ตั้ง `enable-actions=false` เพื่อปิด)
พร้อม audit ต่อ call, **deny-list บล็อก** ที่ตั้งค่าได้ (ค่าเริ่มต้น
bedrock/barrier/command_block บังคับที่ router, executor และ pack ของ Bedrock)
และ **plan preview + Accept/Cancel** สำหรับ direct-AI (auto-cancel 60 วินาที) —
ไฟล์ทุกตัวใส่ `v` หน้า version (`mc-ai-mcp-<loader>-<mc>-v0.18.0.jar`)

[![License: Apache-2.0](https://img.shields.io/badge/License-Apache_2.0-blue.svg)](LICENSE)
[![Release](https://img.shields.io/github/v/release/nawin54/mc-ai-mcp)](https://github.com/nawin54/mc-ai-mcp/releases)

## เริ่มเร็ว (ปลั๊กอิน, โหมด embedded)

1. เอา `mc-ai-mcp-paper-v0.18.0.jar` จาก
   [Releases](https://github.com/nawin54/mc-ai-mcp/releases) ใส่ `plugins/`
2. เริ่มครั้งแรกโดยเปิด embedded:
   `MC_AI_EMBEDDED=true MC_AI_EMBEDDED_HOST=0.0.0.0 java -Xmx2G -jar paper.jar nogui`
   (เปิด TCP **8877** หากแอป AI อยู่อีกเครื่อง)
3. เข้าเกมด้วยสิทธิ์แอดมิน พิมพ์ `/aibuild setup` — จะพิมพ์ URL ของ endpoint,
   ตัวเลือก LAN และ JSON ที่มี bearer token พร้อมแปะ
   `/aibuild setup rotate` ยกเลิก token เดิมทันที
4. แปะ JSON ใน MCP client แล้วเริ่มสร้าง

## เลือกโหมด

| คุณมี | โหมด | วิธี |
|---|---|---|
| เซิร์ฟเวอร์ Paper family + แอป AI ที่พูด MCP ได้ | **Embedded** (ชิ้นส่วนน้อยสุด) | ปลั๊กอินตัวเดียว; `/aibuild setup` พิมพ์ JSON ให้ |
| ไม่มี inbound แต่เซิร์ฟเวอร์ออก HTTPS ได้ | **Direct-AI** (opt-in) | `/aibuild ai mode direct` ตั้ง `base_url`, `api_key`, `model` แล้ว `/aibuild build "..."` |
| หลายเซิร์ฟเวอร์ หรือกุญแจ AI ห้ามแตะเซิร์ฟเวอร์เกม | **Broker** | รัน MCP server แยก; ปลั๊กอิน dial-out ไปหา |

ใช้ร่วมกันได้ทั้งสามโหมด — Bedrock (BDS) ต้องใช้ broker/bridge เสมอ เพราะ
script ของ Bedrock เปิดพอร์ตเองไม่ได้

## Access modes (v0.15.0)

tool ที่แก้โลกใช้ policy เดียว สลับสดได้โดย op:

```
/aibuild access askeverytime|autoapprove|fullaccess     # ไม่ใส่ arg = พิมพ์ mode + source
```

- **`askeverytime` (ค่าเริ่มต้นตั้งแต่ v0.15.0)** — world ops, action ทั้งหก และ
  `set_nbt` แบบ direct ตอบ `needs_plan`; ส่งงานผ่าน `submit_plan`,
  ผู้เล่นผู้ขอเห็นปุ่ม ACCEPT/CANCEL ในแชต (TTL 120 วินาที) และ
  **เซิร์ฟเวอร์** เป็นผู้รันแผนที่เก็บไว้; `session_start` ต้องมี `requester`
- **`autoapprove`** — แผนเดียวกันรันทันที ไม่ต้องคลิกอนุมัติ
- **`fullaccess`** — พฤติกรรม direct call แบบ v0.14.x

deny-list บล็อกและ NBT deny floor บังคับทุก mode; env `MC_AI_ACCESS`
ชนะ `config.properties` รายละเอียด: [docs/adapters/access.md](docs/adapters/access.md),
[docs/adapters/nbt.md](docs/adapters/nbt.md)

## ติดตั้งมอด (Fabric / NeoForge)

MCP server และชุด tool เหมือนกัน เปลี่ยนแค่นามสกุล jar ของ adapter

1. เลือกไฟล์ตามรุ่นเกม: `mc-ai-mcp-fabric-1.21.1-v0.18.0.jar` (Loader 0.16+, ต้องมี
   Fabric API) หรือ `mc-ai-mcp-fabric-26.X-v0.18.0.jar` (Loader 0.20+, ไม่ต้องใช้ Fabric
   API); `mc-ai-mcp-neoforge-1.21.1-v0.18.0.jar` หรือ `mc-ai-mcp-neoforge-26.X-v0.18.0.jar`
   ใส่ใน `mods/`
2. เริ่มเซิร์ฟเวอร์หนึ่งครั้งเพื่อสร้าง `config/mc-ai-mcp/config.properties`
   ตั้ง `embedded-mcp=true` (เพิ่ม `embedded-host=0.0.0.0` หากแอป AI อยู่อีกเครื่อง)
   แล้วรีสตาร์ต
3. พิมพ์ `/aibuild setup` แล้วแปะ JSON ใน MCP client

## URL ที่ต้องใส่ใน JSON

ใช้ host ของเซิร์ฟเวอร์ที่ลงปลั๊กอิน พร้อมพอร์ต **8877**:
`http://YOUR-SERVER-ADDRESS:8877/mcp` — ปกติคือที่อยู่เดียวกับที่ผู้เล่นใช้ join;
ถ้าอยู่หลัง BungeeCord/Velocity ให้ใช้ host ของ backend ไม่ใช่ proxy

- เครื่องเดียวกัน: `http://127.0.0.1:8877/mcp`
- โดเมนที่มี SRV record: ใช้โดเมนได้ พอร์ตคงเป็น 8877
- `curl http://YOUR-SERVER-ADDRESS:8877/health` ควรได้ `{"ok":true}`

## โหมด Direct-AI (opt-in, ตั้งค่าในเกม)

สำหรับ host ที่ภายนอกเข้าไม่ถึง แต่เซิร์ฟเวอร์ออก HTTPS ได้:

```
/aibuild ai mode direct
/aibuild ai base_url https://api.your-provider.example/v1
/aibuild ai api_key sk-...        (echo ถูก mask; เก็บใน plugins/mc-ai-mcp/config.properties)
/aibuild ai model your-model
/aibuild ai effort med            (off|low|med|high|max)
/aibuild build "build a 10x10 stone hut with a door"
```

`api_key` ถูกเก็บ **plaintext** ใน `plugins/mc-ai-mcp/config.properties`
(ไฟล์สำหรับแอดมินเท่านั้น) — เลือก Embedded หรือ Broker ก่อนถ้าทำได้
ถ้า host บล็อก outbound ทั้งหมด โหมดนี้ใช้ไม่ได้

plan ต้องขออนุมัติก่อน: `/aibuild build "..."` จะแสดง preview (จำนวน ops,
bbox, palette) พร้อมปุ่ม [ACCEPT]/[CANCEL] ที่กดได้ และ fallback ทาง console
`/aibuild plan accept|cancel`; ถ้าไม่ตอบภายใน 60 วินาทีจะยกเลิกอัตโนมัติ และ
เฉพาะผู้ที่เริ่ม plan เท่านั้นที่ตัดสินได้ — ตั้ง `/aibuild ai approval false`
ถ้าต้องการให้สร้างทันที (`ai-approval=true` เป็นค่าเริ่มต้น)

## ตัวอย่าง MCP JSON

แบบ HTTP (Cursor / VS Code / Claude Code และ host ที่รองรับ HTTP):

```json
{"mcpServers":{"mc-ai-mcp":{"type":"http","url":"http://YOUR-SERVER-ADDRESS:8877/mcp","headers":{"Authorization":"Bearer TOKEN"}}}}
```

แบบ `command+args` (client ที่รองรับ stdio), ใส่ token inline:

```json
{"mcpServers":{"mc-ai-mcp":{"command":"node","args":["%LOCALAPPDATA%\\mc-ai-mcp\\mcp-bridge.mjs","--url","http://YOUR-SERVER-ADDRESS:8877/mcp","--token","TOKEN"]}}}
```

แบบ token file: `--token-file path\to\token.txt` เก็บ token ออกจาก process listings;
bridge อ่าน `MCP_TOKEN` ได้ด้วย — ดู `mcp.json.example`, `mcp.stdio.example`,
`mcp.stdio.tokenfile.example`

## โหมด Broker (หลายเซิร์ฟเวอร์)

```bash
npm ci
(cd mcp-server && npx tsc -p tsconfig.json)
MCP_PORT=8876 MCP_AUTH_TOKENS=<agent-token> ADAPTER_TOKENS='{"paper-1":"<adapter-token>"}' node mcp-server/dist/server.js
# per game server:
MC_AI_CONNECTOR_URL=ws://<broker>:8876/adapter MC_AI_ADAPTER_TOKEN=<adapter-token> MC_AI_ADAPTER_ID=paper-1 ...
```

หรือ `docker compose up` — agent ต่อที่ `http://<broker>:8876/mcp`
โหมดนี้กุญแจ AI ไม่แตะเซิร์ฟเวอร์เกมเลย

## MCP tools (51 ตัว)

| กลุ่ม | Tools |
|---|---|
| Session & QA | `session_start`, `session_end`, `get_status`, `get_heightmap` |
| Plans & approval | `submit_plan` (summary + สูงสุด 64 ชุด x 256 ops, 16 actions, 16 NBT writes; `askeverytime` -> ผู้ขอเห็น ACCEPT/CANCEL ในแชต TTL 120 วินาที; `autoapprove` รันทันที), `plan_status` (pending/approved/denied/expired/executed/failed + counters + first error; ไม่ echo payload) — direct call ที่แก้โลกนอก `fullaccess` ตอบ `needs_plan` |
| รับรู้โลก | `get_players` (ผู้เล่นออนไลน์ + พิกัด), `get_world_state` (เวลา, อากาศ), `search_registry` (คลัง block/entity/item/dimension id แบบแบ่งหน้า ไม่ต้องมี session), `scan_region` (palette top-12, min/max height, water/lava — ข้อความ ไม่ใช้ภาพ), `scan_light` (v0.18: block/sky/effective light 0-15, min/max/avg + histogram 16 ช่องต่อ channel, จุดมืดต่ำกว่า threshold ค่าเริ่มต้น 8 สูงสุด 256 + `dark_total`/`truncated`; Java effective=max(block,sky), Bedrock total-only, `light_unsupported` เมื่อ `read_light=false`), `get_block` (id + states ของบล็อกเดียว), `find_blocks` (ทุกพิกัดของ 1-16 id ในกล่อง, ตำแหน่ง ≤256 + total/truncated), `get_entities` (entity ที่ไม่ใช่ผู้เล่นในกล่อง: type/uuid/pos, ≤256), `get_biome` (biome เด่น + top-3 counts, สุ่มรายคอลัมน์), `verify_plan` (PASS/FAIL เทียบ ops/cells, mismatch ≤10, ตอบ ≤2KB) |
| NBT (เน้น Paper) | `get_nbt` (entity ตาม uuid/pos หรือ block entity ตาม pos -> SNBT <=32KB, depth <=32, เลือก subtree path ได้), `set_nbt` (merge/replace; deny-list + always-denied keys บังคับทุก mode; NBT ในแผนจำกัดที่ allowlist; audit แค่ target/size/hash) |
| คู่มือช่างก่อ | `build_guide` (เช็กลิสต์ความสวยงามแบบอ่านอย่างเดียว: composition, palette, lighting, proportions, detailing, build loop; ไม่ต้องมี session ไม่เรียก LLM) |
| Building | `apply_ops` (รวม 1-256 ops ต่อ call, journal แยกต่อ op + undo, หยุดที่ op ผิดตัวแรก), `fill_box`, `clone_region`, `copy_region` (clipboard ต่อ session, <=262,144 บล็อก, เก็บ block states), `paste_clipboard` (rotation 0/90/180/270, mirror x/z, `replace_air_only`, state mapping พร้อม reject `state_unsupported`, undo 1 snapshot), `move_region` (cut/move = copy+paste+clear แบบ guarded, undo คืนทั้งสองฝั่ง), `paste_template`, `compose_zone`, `save_template`, `list_templates`, `clear_foundation`, `set_block` (โควตา 512), `replace_blocks` (แทนที่เฉพาะบล็อกที่ตรง), `wall_run` (กำแพง + ช่องหน้าต่าง/ประตู), `floor_slab` (พื้นบาง), `plan_layout` (planner โรงแรมหลายชั้นฝั่ง server: dry-run ops + `summary`, `apply:true` enqueue ผ่าน apply_ops, ขีดจำกัดแบบ advisory — เกินช่วงแนะนำต้อง `confirm:true`, เกินเพดานตอบ `too_large`, fit-check พร้อมคำแนะนำตัวเลข) |
| Decoration | `spawn_armor_stand` (pose สำเร็จรูป), `spawn_display` (item/block/text, เซิร์ฟเวอร์ 1.19.4+), `spawn_item_frame`, `summon_mob` — ติดตามต่อ session สำหรับ `undo_last` / `session_end`, cap 512 entities/session |
| Entities | `clear_entities` (v0.17: ลบ entity ที่ไม่ใช่ผู้เล่นใน session extent หรือ `box` ตาม `types` — ค่าเริ่มต้น `minecraft:item` + `minecraft:experience_orb`; เก็บ entity ที่ตั้งชื่อไว้ เว้นแต่ `include_named:true`; `limit` 1..512 ค่าเริ่มต้น 256; คืน `{removed, by_type, truncated}`; ไม่ลบผู้เล่น; ไม่ journal/undo; อ้างอิง Paper embedded, broker/adapter อื่นตอบ `entity_clear_unsupported`; เรียกตรงนอก `fullaccess` ตอบ `needs_plan`) — ดู [docs/adapters/clear-entities.md](docs/adapters/clear-entities.md) |
| Actions | `teleport_player`, `give_item` (1-64, inventory เต็มถูกปฏิเสธ), `send_message` (≤256 ตัวอักษร, ส่วนตัว), `set_time` (day/night หรือ ticks), `set_weather` (clear/rain/thunder + duration), `play_sound` (player หรือพิกัด) — **เปิดเป็นค่าเริ่มต้นตั้งแต่ v0.15.0** (ตั้ง `enable-actions=false` เพื่อปิด); รับเฉพาะ typed args ไม่มีคำสั่งอิสระ; audit หนึ่งบรรทัดต่อ call (`action audit: who/tool/args/result/dur`) |
| Block states & guards | `set_block` / `fill_box` / `replace_blocks` รับ `states` / `to_states` แบบ optional; `fill_box` รับ `holes` (ข้าม 1..16 กล่องใน fill box เดียว) และ `wall_run` compile เป็น `fill_box`+`holes` (ผนังที่ช่องเกิน 16 จะถูกแบ่งเป็น segment ต่อเนื่อง กลุ่มละ <=16 holes); adapter ที่ไม่มี `block_states` จะปฏิเสธ states. Deny-list `denied-blocks` (ค่าเริ่มต้น `minecraft:bedrock,minecraft:barrier,minecraft:command_block`; ลิสต์ว่าง = ปิด) ปฏิเสธการวางที่ router + executor และบน Bedrock; `/aibuild config deny <list\|add <id>\|remove <id>>` มีผลทันทีไม่ต้องรีสตาร์ต |
| Safety & vision | `queue_control` (pause/resume/cancel), `undo_last`, `capture_view` (`ir`, `heightmap`, `topdown_png` PNG ทุก adapter) |

กฎ bulk: `fill_box` / `clone_region` / `paste_template` / `compose_zone`;
`fill_box` รับ `holes` (1..16 กล่องที่ข้ามใน op เดียว) — guardrail สองชั้น (tool router และ
world adapter) บังคับ extent, quota และ budget ต่อ tick

## งานใหญ่

- 1 call ครอบได้ถึง **262,144 บล็อก (64^3)**; router แบ่งเป็น **chunk ละ 2,048 บล็อก**
  และ adapter ทำตาม budget ต่อ tick — fill ใหญ่ไม่ทำให้ tick ค้าง
- prefab พร้อมใช้: `hut-8x8`, `tower-r6`, `walkway-4x16`; `list_templates`
  แสดงในช่อง `builtin`
- `compose_zone` วาง 1-64 โมดูลใน 1 call:

```json
{"session_id":"<uuid>","placements":[
  {"template":"hut-8x8","anchor":[0,64,0]},
  {"template":"walkway-4x16","anchor":[8,64,0]}
]}
```

แต่ละ placement จะกลายเป็น op `paste_template` หนึ่งรายการ ตรวจกับ extent ของ session;
`save_template` จำกัด region ≤ 8,192 บล็อก (ระดับโมดูล) และการเปลี่ยนพื้นที่ใหญ่
เป็น air จะกระตุ้น light update — แบ่งล้างเป็นส่วนเล็ก

## แพลตฟอร์มที่รองรับ

plugin jar เดียวครอบ Paper family; มอดแต่ละ loader มี jar ของตัวเอง
รุ่นด้านล่างผ่าน smoke บนเซิร์ฟเวอร์จริงแล้ว

| ครอบครัว | รุ่นที่ทดสอบ | หมายเหตุ |
|---|---|---|
| Paper / Purpur / Spigot / CraftBukkit | Paper 1.21.1, 1.21.4, 1.21.7, 1.21.9, 1.21.11; Spigot 1.21.1, 1.21.11; **legacy 1.16.5, 1.18.2, 1.20.1** | main jar เดียว; legacy ใช้ jar แยก (`platform-paper-<v>`, Java 17 bytecode; 1.16.5 ต้อง `-DPaper.IgnoreJavaVersion=true`) |
| Paper (ล่าสุด) | 26.1.2, 26.2, 26.3 (JDK 25) | plugin jar 1.x ตัวเดิม enable และรัน embedded mode |
| Folia | 1.21.4, 1.21.11, 26.2 | embedded mode; session อยู่ใน region เดียว (≤ 8 chunks); broker ปิดบน Folia ก่อน |
| Fabric | **legacy 1.16.5, 1.18.2, 1.20.1** + ทุก patch 1.21.x, 26.1.2–26.3 | jar legacy มี era forks (command API v1/v2, LiteralText, Registry.BLOCK, bundle slf4j ใน 1.16.5); 26.X เป็นไฟล์เดียว loader-only. fabric-api floors ที่ทดสอบแล้ว: 0.139.4+1.21.11, 0.92.13+1.20.1, 0.77.0+1.18.2, 0.42.0+1.16 (ไม่บังคับบน 1.16.5) |
| NeoForge | 21.1.77, 21.3.100, 21.4.161, 21.5.101, 21.8.57, 21.10.64, 21.11.48, 26.1.2.130–26.3 | jar แยกตามเวอร์ชันครบทุก patch ที่ NF ออกจริง (ไม่มี NF สำหรับ 1.21.2/6/7/9); เหลือ series ไฟล์เดียวคือ 26.X (range `[26.1,26.4)` / `[26.1.0,)`) |
| Bedrock (BDS) | 1.26.66.1 (setup.py เปิด beta APIs ให้อัตโนมัติ) | live mode: BDS เท่านั้น (`@minecraft/server-net` เป็น module ของ dedicated server); client world/Realms: offline ผ่าน `mcstructure-cli` (export template → `.mcstructure` → import ด้วย Structure Block) |

## Build และ test

Gradle 9.9.3 (wrapper) รันบน daemon **Java 25**; โมดูลคอมไพล์ด้วย toolchain
Java 21 — CI ติดตั้ง JDK 21 และ 25

```bash
npm test                                        # 192 เทสต์ JS (รวม stdio bridge)
bash ./gradlew build --no-daemon                # Java ทุกโมดูล
bash ./gradlew :java:platform-paper:shadowJar   # plugin jar
bash ./gradlew :java:platform-fabric:build           # Fabric 1.21.1
bash ./gradlew :java:platform-fabric-1.21.X:build    # Fabric series 1.21.X
bash ./gradlew :java:platform-fabric26:build         # Fabric series 26.X (26.3)
bash ./gradlew :java:platform-neoforge:build         # NeoForge 1.21.1
bash ./gradlew :java:platform-neoforge-1.21.X:build  # NeoForge series 1.21.X
bash ./gradlew :java:platform-neoforge26:build       # NeoForge series 26.X (26.3)
```

## หลักฐาน (รันจริง)

รุ่นที่เผยแพร่:

- v0.1.0, Paper 1.21.1: บ้าน 374 บล็อก; TPS 20.0 (60 samples ใน 10 นาที);
  `kill -9` แล้ว replay 98 บล็อก
- v0.2.0, embedded: JSON-RPC `initialize/tools/list/tools/call` บน `:8877`;
  fill จริง 64 บล็อก; rotate token ได้สด
- v0.3.0, Fabric 0.16.5 และ NeoForge 21.1.77: มอดโหลด, `initialize 2025-06-18`,
  14 tools, template 257 บล็อก (256 stone + 1 gold) จากโลกจริง
- v0.4.0: soak บน Purpur 1.21.1 วาง **442,368 บล็อก** (96x48x96) ใน 384 chunks
  บวกเขียนซ้ำอีกราว 3.5 ล้านบล็อก; TPS 20.0 ทุก sample ไม่มี tick warning ใหม่
  ในช่วงวัด; `compose_zone` วาง hut+tower+walkway และ template 320 บล็อกตรงกับโลกจริง

matrix v0.5.0 (ยืนยันแล้ว): plugin jar เดียวกันบน Paper 1.21.1,
Paper 1.21.11 (build 132), Paper 26.3 (build 273, JDK 25), Spigot 1.21.1 และ
1.21.11 (CraftBukkit 4598), Folia 1.21.4 และ 1.21.11 — ทุก smoke รัน 15 tools,
fill + `compose_zone` + `save_template` (hut 208 ops), queue 0, `/aibuild` ผ่าน RCON
Fabric 26.3 (loader-only mixin ไม่มี Fabric API) และ NeoForge 26.3 รัน smoke ชุดเดียวกัน;
เทสต์: common 24 + core 46 + JS 48

matrix v0.6.1 (ยืนยันแล้ว): jar ทั้ง 21 ไฟล์ถูกบูตบนเซิร์ฟเวอร์จริงของตัวเองและ
ผ่าน embedded smoke (15 tools, fill drain ถึง depth 0, export template): Paper
1.21.1; Fabric 1.21.1 ถึง 1.21.11 (แยกไฟล์ทุก patch); Fabric 26.X บน 26.2;
NeoForge 21.1.77, 21.3.100, 21.4.161, 21.5.101, 21.8.57, 21.10.64, 21.11.48;
NeoForge 26.X บน 26.2.0.95 — โค้ด paper ชุดเดียวกับ v0.6.0 ครอบเพิ่ม 1.21.4/
1.21.7/1.21.9/1.21.11/26.1.2/26.2/26.3 และ Folia 1.21.4/1.21.11/26.2 มาก่อนแล้ว
release notes: `docs/releases/v0.6.1.md`

Runbook/design: `docs/runbooks/phase1-gate.md`,
`docs/specs/2026-12-05-mc-ai-mcp-design.md`,
`docs/superpowers/plans/2026-12-05-mc-ai-mcp-v0.2.md`

## ความปลอดภัย

- Embedded/Broker: กุญแจ AI อยู่ฝั่งแอป AI; เกมถือเฉพาะ broker token (env)
  หรือ embedded token ที่สร้างอัตโนมัติและ rotate ได้
- Direct-AI (opt-in): เก็บ key แบบ plaintext ใน config ของปลั๊กอิน และ mask ในแชท
  แต่ Paper/Fabric/NeoForge จะ log คำสั่งที่ผู้เล่นพิมพ์ลง console เซิร์ฟเวอร์ —
  แนะนำแก้คีย์ใน `config.properties` เองแทนการพิมพ์ในแชท (tradeoff ที่บันทึกไว้, ADR-011)
- Repo hygiene: gitleaks ใน pre-commit และ CI, GitHub secret scanning + push
  protection, ไฟล์ SPDX Apache-2.0

## ร่วมพัฒนา

ใช้ DCO (`git commit -s`) — ดู `CONTRIBUTING.md`, `CODE_OF_CONDUCT.md`, `SECURITY.md`

## License & disclaimer

Apache-2.0 — ไม่ใช่ผลิตภัณฑ์ทางการของ Mojang Studios หรือ Microsoft;
"Minecraft" เป็นเครื่องหมายการค้าของ Mojang Studios และ repo นี้ไม่แจกจ่าย asset
ของเกม
