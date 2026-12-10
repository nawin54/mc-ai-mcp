# สุนทรียศาสตร์การก่อสร้าง — คู่มือสำหรับ AI Builder

อ่านฉบับภาษาอังกฤษ (canonical): [aesthetics.md](aesthetics.md)

คู่มือนี้เป็นฉบับมนุษย์อ่านของ skill `build-aesthetics` ที่อยู่ใน
[`skills/mc-ai-mcp/build-aesthetics/`](../skills/mc-ai-mcp/build-aesthetics/SKILL.md)
— ไฟล์นี้กับฉบับ EN มีเนื้อหาเดียวกันทุกหัวข้อและทุกตัวเลข ใช้ชื่อ tool ชุดเดียวกัน
และอ้างอิงขอบเขต **mc-ai-mcp v0.12.1 — 30 tools** เหมือนกัน

ชื่อ tool ทุกตัวในเอกสารนี้มีจริงและเรียกได้; ถ้า adapter ไม่รองรับ capability
ใด (block states, `spawn_display`, `fill_box.holes`) จะมีวิธี fallback ระบุไว้ในหัวข้อนั้น

## ทำไมต้องมี playbook

AI builder พลาดแบบเดียวกับมือใหม่: วางผนังหน้าตา "เสร็จแล้ว" ในรอบเดียว
วัสดุเดียว บนพื้นดินที่ไม่ได้ blend และผลลัพธ์ก็ดูเป็นของGenerated
มนุษย์สร้างเป็น pass — massing, verify, detail, polish — และตั้งข้อจำกัดให้ตัวเอง
(วัสดุน้อยชิ้น, สัดส่วนตายตัว, motif ซ้ำ) คู่มือนี้แปลง pass พวกนั้นเป็น workflow
ของ mc-ai-mcp: ปริมาตรหยาบด้วย `fill_box` / `wall_run` / `floor_slab`,
ตรวจด้วย text tools, แล้วลง detail เป็น wave สุดท้ายอย่างตั้งใจ

## Build loop

| เฟส | ทำอะไร | Tools |
|---|---|---|
| 1. Recon | จองพื้นที่; อ่าน terrain, เวลา, และ id | `session_start`, `get_heightmap`, `get_world_state`, `search_registry` |
| 2. Blockout | Massing เท่านั้น: พื้น ผนัง ช่องเปิด | `plan_layout` (dry run) หรือ ops ที่เขียนเอง |
| 3. Apply | หนึ่ง batch ต่อเฟส ตามลำดับ engine | `apply_ops` (≤256 ops/call): `clear_foundation` → `floor_slab` → `wall_run` → `fill_box` |
| 4. Verify | PASS/FAIL เทียบกับ plan ในรูปแบบ text | `verify_plan` (เทียบ block id; ไม่สน states) |
| 5. Detail | State blocks + decoration entities | `apply_ops` (`set_block` พร้อม `states`), `spawn_armor_stand`, `spawn_item_frame`, `spawn_display`, `summon_mob` |
| 6. Polish | Palette pass และเก็บงาน | `replace_blocks`, `undo_last` |
| 7. Evidence | ภาพเท่าที่จำเป็น — ต้นทางกับปลายทางเท่านั้น | `capture_view` เฉพาะเริ่มกับจบ |

ระหว่างเฟส 2 ถึง 6 ให้อ่านโลกด้วย `scan_region` (สรุป palette + ความสูง),
`get_block` (บล็อกเดียว + states) และ `verify_plan` — text ถูกกว่าภาพมาก
และตรวจด้วยเครื่องได้

## Composition

- **Silhouette ก่อนผิว.** ต้องอ่านออกที่ระยะ 64+ บล็อก: ทำ roofline ให้ต่าง
  (gable, ปล่องไฟ, dormer) และหัก facade ยาวด้วยปีกที่ยื่นออกมา ระเบียง หรือ tower
  — กล่องเรียบก้อนเดียวคือสัญญาณ AI ที่ชัดที่สุด
- **Rule of thirds.** วางทางเข้า/จุดเด่นที่ประมาณ 1/3 ของความกว้าง facade
  สมมาตรเป๊ะๆ ดูเหมือนพิมพ์จากแม่แบบ; massing ที่ไม่สมดุลดูเหมือนคนสร้าง
- **Scale.** 1 บล็อก = 1 เมตร; ผู้เล่นสูง ~1.8 บล็อก ห้อง cozy กว้าง 5–7 บล็อก
  หอโถง 9–12 ประตูจะ "รู้สึกเล็ก" เสมอที่ scale นี้ — เชื่อตัวเลข ไม่ใช่ความรู้สึก

## วินัยของ Palette

- เลือก **3–5 บล็อกฐาน + 1 accent** ก่อนวางอะไรทั้งนั้น แล้วอยู่กับชุดนั้น
  ตัวอย่าง: stone bricks + andesite + deepslate bricks เป็นฐาน, dark oak เป็น accent
- **Texture variance โดยไม่เพิ่มสี:** ใช้ stairs, slabs และ walls ของวัสดุ
  ครอบครัวเดียวกัน (เช่น stone bricks + stone brick stairs + wall) ให้มิติฟรี
- **เลี่ยง noise.** เกิน ~6 วัสดุบน facade เดียวอ่านเป็น static ให้ทำ motif ซ้ำ
  (window module, จังหวะ pilaster) แทนการโรยความหลากหลาย; 1 accent ต่อ sightline

## Depth และ layering

- **Inset 1 บล็อก.** หน้าต่างอยู่ลึกกว่าผนัง 1 บล็อก ประตูอยู่ในช่องลึก 1 บล็อก
  facade แบนอ่านเป็นกระดาษแข็ง
- **Overhang 1 บล็อก.** ชั้นบน ชายคา และขอบหลังคายื่นเลยผนังล่าง 1 บล็อก
  ใช้ stairs คว่ำใต้ชายคาเพื่อสร้างเงา
- **Frame ช่องเปิด.** trapdoor เป็นบาน shutter, stairs เป็นขอบหน้าต่าง/ทับหลัง,
  wall block พร้อม post — อย่าปล่อยกระจกลอยในผนังแบน

## Lighting design

- Lantern (หรือ torch ช่วงแรก) ทุก **6–8 บล็อก** ตามทางเดิน, corridor และใต้ชายคา
  ความสม่ำเสมอของจังหวะอ่านดีกว่าความหลากหลายของโคม
- **ซ่อนแสง.** Lantern ใต้ชายคา (`hanging: "true"`), light block ฝังหลัง stairs/slabs,
  โคมในพุ่มไม้ เป้าคือพื้นผิวที่สว่าง ไม่ใช่โคมที่มองเห็น — ยืนยัน id ของ light block
  ด้วย `search_registry` (kind `block`, query `light`) เพราะ Java กับ Bedrock ไม่เหมือนกัน
- **อ่านได้ตอนกลางคืน.** พื้นที่เดินได้และทางเดินควรถึง light level 8+
  ตรวจ `get_world_state` และสำหรับงาน exterior ตรวจ `capture_view` ตอนกลางคืนหนึ่งครั้ง
  ถ้า host รองรับ vision

## Environment integration

- **Terrain blending.** `clear_foundation` ปรับพื้นเฉพาะ INSIDE session extent
  — ไม่ใช่ terrain sculpting นอก pad ให้ blend ด้วย transition ring
  (coarse dirt, gravel, andesite, mossy variants) แทนการตัดขาด ใช้ `get_heightmap`
  เลือกที่ตั้ง; พื้นลาด 1–2 บล็อกลงฐานดีกว่าผาชัน 6 บล็อก
- **Path edging.** ขอบ 1 บล็อก (slabs, stairs, cobble) กันทางเดินละลายหายไปในหญ้า;
  `replace_blocks` grass→path สำหรับรอยทางที่ถูกใช้; ปล่อยให้ขอบโค้ง —
  สี่เหลี่ยมเป๊ะอ่านเป็นของGenerated
- **Foliage.** จัดเป็นกลุ่ม อย่าโรย: ใบ 2–3 ชนิดต่อพุ่มไม้หนึ่งก้อน, พุ่มที่มุม,
  ดอกไม้เป็นหย่อม ใบไม้ควรทับซ้อนกับสถาปัตยกรรม (เถาวัลย์, กระถางรก)
  ไม่ใช่วางข้างๆ อย่างสุภาพ

## สัดส่วน

| กติกา | ค่า | การเขียนด้วย tool |
|---|---|---|
| Floor height | **4–5** บล็อก floor-to-ceiling | `plan_layout` `floor_height: 4–5`; ผนังมือ `wall_run` โดยแถวพื้นอยู่ที่ฐาน |
| Doorway | **1×2** (กว้าง×สูง) | `wall_run` opening `{width:1, height:2, type:"door"}` |
| จังหวะหน้าต่าง | ทุก **3** บล็อก | `plan_layout` `window_spacing: 3`; `openings` ที่ offset 3, 6, 9… |
| ขนาดหน้าต่าง | 2×2 มาตรฐาน; สูง 2 ต้องผนัง ≥ 3 | `wall_run` `height` ≥ `opening.height + 1` |

ใน `wall_run` ช่องประตูเริ่มที่แถวฐานผนัง ส่วนหน้าต่างเริ่มเหนือขึ้นไปหนึ่งแถว
— ทั้งคู่ถูก compile เป็น `fill_box` + holes op เดียว ตั้งฐานผนังสูงกว่าบล็อกพื้นหนึ่งแถว
เพื่อให้ธรณีประตูเสมอกับผิวพื้น — ขั้นบันได 1 บล็อกที่ธรณีคือ proportion bug ที่พบบ่อยที่สุด

## Detailing pass

หลัง blockout ผ่าน `verify_plan` ให้ลงชั้นที่สองอย่างตั้งใจ:

- **Fences และ walls** เป็น trim และราวกันตก
- **Buttons** ที่ระดับศีรษะเป็น hardware ปลอม ทุก 3–4 บล็อก
- **Trapdoors** เป็นบาน shutter, ฝาช่องใต้พื้น และฝาถัง
- **Item frames** (`spawn_item_frame`): แผนที่ในร้าน, มุมที่ "มีคนอยู่" ห้องละหนึ่งมุม
- **Banners** ผ่าน block states (`minecraft:white_banner`,
  `states: {rotation:"8"}`) ข้างประตู
- **Armor stands** (`spawn_armor_stand`) พร้อม `arms:true`, pose
  (`standing|sitting|salute|sleeping|reading`) และ `held_item` สำหรับยามและ vignette
- **กฎง่ายๆ:** ลง detail ตาม sightline หลัก (ทางเข้าถึงประตู) หนึ่งชิ้นต่อ 3–4 บล็อก;
  ด้านหลังและด้านที่มองไม่เห็นปล่อยโล่ง

## วินัยของ workflow และ budget

| กติกา | เหตุผล |
|---|---|
| `search_registry` ก่อนใช้ id ใหม่ทุกครั้ง | id ที่เดาจะทำให้ทั้ง batch ล้ม |
| เจาะช่องเปิดด้วย `fill_box.holes` (≤16) หรือ `wall_run.openings` (≤32) | 1 op แทน air fill เป็นสิบๆ ครั้ง |
| Batch ด้วย `apply_ops` (1–256 ops ต่อ call) | ลด round trip; หยุดที่ error แรกและคืน `{executed, error_index, error, remaining}` |
| `set_block` เป็น fine-edit เท่านั้น: 512 calls/session | เก็บไว้สำหรับชิ้นส่วนสุดท้าย; ปรับได้ผ่าน `limits.fineEditMaxCalls` |
| Entities (stands, frames, displays, mobs): 512/session | ถูก track สำหรับ `undo_last` และ `session_end(keep_blocks:false)` |
| ทุก write อยู่ภายใน extent ที่ `session_start` จอง | op นอก extent ถูก reject |
| `undo_last` ย้อนได้ 1–64 ops ทีละ op | ทั้ง batch entries และ sugar ops ถูก journal ต่อ op |

## หมายเหตุต่อ adapter

- Adapter ที่ไม่รองรับ block states จะ reject `states` บน `fill_box` /
  `set_block` / `replace_blocks`
- `spawn_display` ต้องมี capability `entity_decor` (Java 1.20.2+);
  ที่อื่นใช้ item frame กับบล็อกแทน
- Bedrock v0.12.1 ไม่สนใจ `fill_box.holes` (known gap): เจาะประตู/หน้าต่าง
  ด้วย `fill_box` ของ `minecraft:air` หลังวางผนัง
- `capture_view` โหมด `topdown_png` มีเฉพาะ Java (Phase 4); โหมด `ir` และ
  `heightmap` มี fallback

## อ่านต่อ

- Skill: [`skills/mc-ai-mcp/build-aesthetics/SKILL.md`](../skills/mc-ai-mcp/build-aesthetics/SKILL.md)
- Tool map (ทั้ง 30 tools แบ่งกลุ่ม): [`references/tool-map.md`](../skills/mc-ai-mcp/build-aesthetics/references/tool-map.md)
- Recipes (inn, cottage, path + lighting, vignette, verify, error recovery):
  [`references/recipes.md`](../skills/mc-ai-mcp/build-aesthetics/references/recipes.md)
