Translated from docs/specs/2026-12-19-benchmark-v32-v31-design.md @ 79af111

# benchmark 2026-12-19 — build-aesthetics v32 vs v31 (Paper → Fabric)

สถานะ: **อนุมัติแล้ว** (2026-12-19, owner "go") ฉบับภาษาอังกฤษ:
`docs/specs/2026-12-19-benchmark-v32-v31-design.md` — การลงมือทำเป็นไปตามแผนที่เขียนไว้

## 1. เป้าหมาย

รัน A/B benchmark แบบ blind ที่แฟร์ขึ้นของ `build-aesthetics` **v32** (`134a1ee`)
เทียบกับ **v31** (`6898d0f`) หลังปิดช่องว่าง read tool ของ Fabric adapter ที่ทำให้
Fabric round เมื่อ 2026-12-18 ไม่มีผลเปรียบเทียบ

- สองรอบ: **Round 1 Paper** (45 นาที), **Round 2 Fabric** (45 นาที)
- โจทย์คนละชุดในแต่ละรอบ:
  - Round 1: เคสที่ไม่มีใน skills ทั้งสอง version (สไตล์/โจทย์ใหม่)
  - Round 2: เคสที่มีอยู่ใน skills ทั้งสอง version (controlled style/brief)
- builder model เดียวกันทั้งสองฝั่ง (Deepseek Flash 1214 Tokenrouter) พร้อมกฎ
  pause/clear/restart เมื่อเจอ provider error
- กรรมการ blind 3 คน; J2 เปลี่ยนเป็น **gemini-helium** (smoke test ผ่านแล้ว)

## 2. Owner decisions ที่บันทึกไว้ (2026-12-19)

- แก้ Fabric `deep` + `map` read tools ก่อนเริ่ม benchmark
- Builder model: **Deepseek Flash 1214 Tokenrouter** ไม่ใช่ Sandbase
- Builder children เป็น child session ของ main session (inherit workspace) เริ่มผ่าน
  standby flow เพื่อให้ owner ตั้ง effort **High** ใน UI; main session ใช้ Tokenrouter
  ที่ **Max**
- โจทย์ Round 1: **Ancient Egyptian temple + sacred pool courtyard** (ไม่มีใน
  skills ทั้งสอง version)
- โจทย์ Round 2: **Byzantine chapel + walled courtyard** (มีในทั้งสอง version)
- เวลา: **45 นาทีต่อรอบ** (Paper 45 + Fabric 45; nominal ~90 นาทีรวม ทั้งสองฝั่ง
  สร้างพร้อมกันในแต่ละรอบ)
- กฎ error: pause นาฬิกา, เคลียร์เฉพาะฝั่งที่พัง, restart timer ฝั่งนั้นเป็น 45:00;
  อีกฝั่งเดินต่อจากเวลาที่เหลือ; สูงสุด 2 retries ต่อฝั่ง
- Retry session: resume child เดิม (`send_message_to_chat_session`) เพื่อคง effort
  High; บันทึก caveat เรื่อง context ของ attempt ที่ล้ม
- J2: **gemini-helium**; fallback `gemini-3.8-flash` → `gemini-3.7-flash`
- Paper world: archive world ปัจจุบัน (ที่มี build เดิม) ไป G cold แล้ว reset เป็น
  flatworld สะอาด
- rubric ของกรรมการ, blind protocol, แนวทางการ capture และรูปแบบรายงานคงเหมือน
  รอบ 2026-12-18

## 3. ตัวแปร

| ตัวแปร | Round 1 (Paper) | Round 2 (Fabric) |
|---|---|---|
| Brief | Ancient Egyptian temple + sacred pool courtyard (ใหม่) | Byzantine chapel + walled courtyard (มีอยู่แล้ว; ใช้ `BRIEF.md` เดิมไม่แก้) |
| Skills | v31 vs v32 | v31 vs v32 |
| Site A | v31 | v32 |
| Site B | v32 | v31 |
| เวลาสร้าง | 45 นาที เริ่มพร้อมกันทั้งคู่ | 45 นาที เริ่มพร้อมกันทั้งคู่ |
| Builder | Deepseek Flash 1214 Tokenrouter (High) | เหมือนกัน |
| กรรมการ | J1 luna High / J2 helium Medium / J3 Sandbase High | เหมือนกัน |

- Builder model key: `byok:qoder-custom-caf4d439-1fe4-4a16-ad91-e4b961ab0dbb/deepseek%2Fdeepseek-v4.1-flash-1214-free`
- J1: `byok:qoder-custom-ff414029-dc92-4be7-bb1a-b32d864f6a0a/gpt-6-luna`
- J2: `byok:qoder-custom-33835a25-2368-42d3-a210-83f4e9a3b47f/gemini-helium`
  (fallback: `byok:qoder-custom-af454f7a-6f9a-4e57-a52e-9484e5a0c390/gemini-3.8-flash`
  → `byok:qoder-custom-af454f7a-6f9a-4e57-a52e-9484e5a0c390/gemini-3.7-flash`)
- J3: `byok:qoder-custom-e59069f7-db45-48e0-aeb4-3a4e0b64508a/deepseek%2Fdeepseek-v4.1-flash-1214%3Afree`
  (fallback: `byok:qoder-custom-caf4d439-1fe4-4a16-ad91-e4b961ab0dbb/deepseek%2Fdeepseek-v4.1-flash-1214-free`)

### Skill snapshots (local-only)

- `build-aesthetics-v31` — ดึงจาก skill repo commit `6898d0f`
- `build-aesthetics-v32` — snapshot ของ commit `134a1ee`
- ทั้งสอง copy แก้ชื่อใน frontmatter ให้ตรงกับชื่อ directory เพื่อให้ child โหลดตามชื่อ
  ได้ตรง; global `build-aesthetics` ที่ติดตั้งไว้ยังเป็น v32; ลบ local copies ทั้งสอง
  หลังจบ benchmark

### Builder child sessions

1. Main สร้าง child sessions สองตัวด้วย `create_chat_session` **โดยไม่ส่ง
   `workspaceId`** (inherit location/workspace ของ session นี้), ระบุ model =
   Tokenrouter key ชัดเจน, `callbackMode: supervise`, prompt standby: ตอบ `READY`
   เท่านั้น, ห้ามใช้ tools, ห้ามอ่านไฟล์, รอข้อความถัดไป
2. Owner ตั้ง effort **High** ของแต่ละ child ใน Qoder UI
3. Main ส่ง build prompt จริงให้แต่ละ child ผ่าน `send_message_to_chat_session`;
   เริ่มจับเวลาทั้งคู่พร้อมกัน (45:00)
4. model/effort ของ main session เอง (Tokenrouter Max) owner เป็นผู้ควบคุม ไม่ถูก
   เปลี่ยนโดย benchmark tooling

No-peek rule: child ใช้ได้เฉพาะ assigned skill และ mc-ai-mcp tools ภายใน site extent
ของตัวเอง ห้ามอ่านไฟล์ workspace/project, `.agent/benchmark`, skill repo, session
อื่น, ห้าม `get_status`/session snooping หรือดูไซต์อีกฝั่ง; ตรวจ transcript ย้อนหลัง

## 4. Fabric read parity (prerequisite)

### Capabilities ที่ต้องได้บน Fabric 1.21.11

`session_start` ต้องรายงาน `read_deep=true`, `read_map=true`,
`read_entities=true` และ tools เหล่านี้ต้องทำงานผ่าน embedded MCP:
`scan_region`, `get_block`, `verify_plan`, `find_blocks`, `get_entities`,
`get_biome`

### การแก้ไข

- `java/platform-fabric/src/shared/java/mcai/fabric/FabricWorldOps.java`
  - ใช้ `blockStateAt()` เป็น `DeepRead.Source`
  - เพิ่ม helper อ่าน entity ใน box: โหลด chunk ที่จำเป็น, ตัดผู้เล่นออก, คืน
    `DeepRead.EntityRow` ตาม `DeepRead.ENTITY_LIMIT` พร้อม total
  - เพิ่มการสุ่ม biome ที่ความสูงกลาง box ด้วย `ServerWorld.getBiome(...)` และ
    registry ids
- `java/platform-fabric/src/shared/java/mcai/fabric/FabricMod.java`
  - สร้าง `Providers.Deep` (`scan`, `block`, `verify` ผ่าน `DeepRead`) และ
    `Providers.MapRead` (`findBlocks`, `entities`, `biome`) โดย marshal ไป
    server thread (`server.execute` + future timeout 5 s เหมือน `heightmapNow`)
  - Embedded wiring: `router.setDeepReader(deep)`,
    `router.setMapReader(mapReader)`, `router.setErrorProvider(executor::recentErrors)`
  - Broker wiring: `client.setDeepResponder(deep)`,
    `client.setMapResponder(mapReader)`
- ใช้ `DeepRead` และ `Providers` interfaces เดิมของ shared; ห้าม duplicate logic ของ
  Paper หรือเปลี่ยนพฤติกรรม Paper/NeoForge

### ไม่อยู่ในขอบเขต

- Fabric `state_edit`/`state_enum`, `nbt_read`/`nbt_write`, `clear_entities`
  ยังไม่รองรับ (ไม่จำเป็นต่อ recon path ของ benchmark; บันทึกถ้า child ไปเรียก)
- reflection permission bug ใน command variants `platform-fabric-1.21.2`–`1.21.10`
  เป็นงานถัดไปแยกต่างหาก

### การตรวจรับก่อนเริ่ม benchmark

1. `./gradlew :java:platform-fabric-1.21.11:build` และ `remapJar`
2. Deploy jar ไป `D:\Desktop\mc-test-fabric\mods\mc-ai-mcp-fabric-1.21.11-v0.17.0.jar`,
   restart Fabric
3. ผ่าน MCP: `session_start` capabilities เป็น true; `get_block` ที่ y=92 คืน
   `minecraft:grass_block`; `scan_region` เห็น palette ของ flatworld;
   `find_blocks` หา grass block เจอ; `get_entities` คืน list ว่าง; `get_biome` คืน
   plains; `verify_plan` ผ่าน; จบด้วย `session_end keep_blocks=false`
4. Commit/push ขึ้น `main`, รอ CI เขียว, อัปเดต `.agent` journal/HANDOFF/JOURNEY
   ห้ามสร้าง release tag เว้นแต่ถูกสั่ง

## 5. Sandbox และ preflight

- Paper: archive world ปัจจุบัน (ที่มี build เดิม) ไป
  `G:\mc-ai-mcp-cold\world-bench-20261218-paper\` แล้ว reset flatworld สะอาดด้วย
  settings ชุดเดิม (bedrock 1 + stone 150 + dirt 5 + grass 1, plains, ไม่มี
  structure, ปิด mob spawning, `keep_inventory`)
- Fabric: ตรวจว่า world ยังสะอาด (sessions ถูก revert หลัง Fabric round ที่ล้ม)
- รัน server ทีละตัว (ทั้งคู่ใช้ game port 25565 และ embedded MCP 8877):
  Paper สำหรับ Round 1, Fabric สำหรับ Round 2
- ต่อรอบ: forceload ทั้งสองไซต์, `time set noon`, weather clear, freeze
  `advance_time`/`advance_weather`; เอา forceload ออกหลัง capture
- Sites: extent 96×96, y 93..156, surface y=92, origin เดิม:
  A `(-176, 93, -112)`, B `(16, 93, -112)`; ห่างกัน 96 blocks
- Preflight gate ก่อนแต่ละรอบ: Fabric fix ตรวจแล้ว (ตามความเหมาะสม),
  capabilities/tools ใช้ได้, RCON, skill snapshots ทั้งคู่พร้อม, owner ตั้ง effort แล้ว,
  owner พูดว่า "เริ่มได้"

## 6. เวลา, error handling และความแฟร์

- เวลาฐาน: **45 นาทีต่อรอบ** (Paper 45 + Fabric 45 = nominal ~90 นาทีรวม);
  child ทั้งสองเริ่มพร้อมกัน; หยุดก่อนกำหนดถ้าทั้งคู่เสร็จ
- Provider หรือ runtime error ฝั่งใดก็ตาม:
  1. Pause นาฬิกาทั้งคู่
  2. เคลียร์เฉพาะไซต์ที่พัง (`session_end keep_blocks=false`; ตรวจว่าไซต์กลับเป็น
     flat/สะอาด)
  3. ส่ง prompt restart ใหม่ให้ **child เดิม** ผ่าน `send_message_to_chat_session`
     (เพื่อคง effort High): ระบุว่า world ถูกเคลียร์แล้ว ให้เริ่มจากศูนย์ และ
     ignore/เขียนทับ block state เดิม
  4. Reset timer ฝั่งนั้นเป็น 45:00; อีกฝั่งเดินต่อจากเวลาที่เหลือ
  5. สูงสุด 2 retries ต่อฝั่ง; ล้มครั้งที่ 3 ให้หยุดรอบและถาม owner
- บันทึกทุก attempt ใน `attempt-log.json` (เวลา, หลักฐาน error, active time,
  จำนวน retry) การ retry จาก error อาจทำให้รอบยาวเกิน 45 นาที; รวมสองรอบ ≥ 90 นาที
- ไม่มี continuation rule แยกแบบครั้งเดียว; fatal error ทุกกรณีใช้กฎ restart ข้างต้น
- Blind labels สุ่มแยกแต่ละรอบ; mapping เก็บใน `blind-map.json` และไม่ให้กรรมการเห็น
- การตัดสินเป็น blind, ดูภาพเท่านั้น, ไม่มี tools; `workspaceId: null`; rubric เดิม:
  10 aspects (1–10, ทศนิยม 2 ตำแหน่ง), overall, pairwise per-aspect/overall winner
  และ % better, improvement notes; J3 ใช้ provider/model คนละตัวกับ builder
  Tokenrouter; บันทึก caveat ของกรรมการที่เหลือ

## 7. Capture และการตัดสิน

- Capture จาก Minecraft client จริง (ซ่อน HUD), ใช้ camera rig protocol เดิมของรอบ
  2026-12-18: 4 elevated corners, 4 side elevations, aerial, interior views หลาย
  ระดับความสูง (เพิ่ม upper-interior views สำหรับ tall volumes; ตำแหน่ง/ความสูง
  กล้องเหมือนกันทั้งสองไซต์ในรอบเดียวกัน) และ `capture_view` topdown PNG ผ่าน MCP
- Retry capture จนผ่าน color/black-frame check; ถ้ามุมใด capture ไม่ได้ ให้ fallback
  เป็น topdown และบันทึก limitation
- Contact sheets: ≤3 ภาพต่อ build; กรรมการเห็นเฉพาะ label A/B ที่ anonymize
- กรรมการต่อรอบ:
  - J1 `gpt-6-luna` High
  - J2 `gemini-helium` Medium (smoke test ผ่านแล้ว; fallback 3.8 → 3.7)
  - J3 Deepseek Flash 1214 Sandbase High (fallback Tokenrouter)
- ถ้ากรรมการ error ให้ลอง fallback chain; ถ้าทุกตัวล้ม ให้หยุดและถาม owner
  (ห้ามลดจำนวนกรรมการเงียบ ๆ)

## 8. Artifacts และ deliverables

- Spec: ไฟล์นี้ (`docs/specs/2026-12-19-benchmark-v32-v31-design.md`)
- Implementation plan (หลัง spec อนุมัติ):
  `docs/superpowers/plans/2026-12-19-benchmark-v32-v31.md`
- Fabric fix commit บน `main` + CI เขียว + deployed test jar
- Benchmark artifacts: `.agent/benchmark/2026-12-19/`
  - `PLAN.md`, `BRIEFS/round1.md`, `BRIEFS/round2.md`, prompts
  - `paper/`, `fabric/` screenshots/sheets/topdowns
  - `judges/J1.json`, `J2.json`, `J3.json`, `aggregate.json`, `blind-map.json`,
    `attempt-log.json`, `REPORT.md`
  - สำเนา backup ที่ `G:\mc-ai-mcp-cold\bench-20261219\`
- Cleanup: save-all, stop server, เอา forceload ออก, ลบ local v31/v32 skill copies,
  เก็บ world, อัปเดต `.agent` journal/HANDOFF/JOURNEY; ห้ามแก้ skill เป็น v33 จนกว่า
  owner review report

## 9. เกณฑ์ผ่าน (Acceptance criteria)

- Fabric: capabilities ที่ต้องได้เป็น true; read tools ทั้งหกตัวทำงานกับ flatworld
  สำเร็จ; CI เขียว; ไม่มี secret ใน commits/logs
- Benchmark: หลักฐาน preflight ถูกเก็บ; ทั้งสองรอบเสร็จหรือถูกหยุดพร้อม decision
  ของ owner ที่บันทึกไว้; ตรวจ capture/transcript/no-peek แล้ว; judge JSON parse ได้;
  aggregate คำนวณใหม่จากคะแนนกรรมการ; report มีคะแนน, pairwise %, retry/caveat log
  และ improvement notes
- Handoff: journal event + HANDOFF + JOURNEY อัปเดตทุก milestone; backup บน G cold
  มีอยู่

## 10. ความเสี่ยงและ caveats

- n=1 build ต่อ skill ต่อ brief: ผลเป็น directional ไม่ใช่ข้อสรุปทางสถิติ
- ตัดสินจากภาพเท่านั้น; ข้อจำกัดเรื่อง framing/กล้องมีผลกับทั้งสองฝั่งเหมือนกัน
- Children ที่ retry ยังมี failed attempt อยู่ใน context (บันทึกเป็น caveat)
- Shared Fabric module ต้องยัง compile ได้กับ Fabric 1.21.x variants; CI full build
  เป็นตัวตรวจ
- Tokenrouter provider อาจไม่เสถียร; retry rule ช่วยบรรเทาแต่ยังทำให้รอบยาวขึ้นได้
- ห้ามมี secrets, tokens หรือข้อมูลส่วนตัวใน artifacts, logs, commits หรือ journal
