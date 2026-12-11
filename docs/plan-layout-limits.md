# plan_layout limits — advisory envelope + confirm

`plan_layout` computes a deterministic hotel-style plan from compact params and
returns ops without executing them (dry run by default). Since v0.13.x its size
limits are **advisory**: the schema accepts params up to a hard ceiling, and
anything beyond the recommended envelope requires an explicit `confirm: true`.
This keeps normal calls unchanged while letting an AI host plan much larger
buildings deliberately, with the user's agreement.

## Two tiers

| Param | Recommended (no confirm needed) | Hard ceiling (confirm cannot bypass) |
|---|---|---|
| `footprint.dx` / `footprint.dz` | <= 256 per side | <= 1024 per side |
| `floors` | <= 64 | <= 256 |
| `floor_height` | 3..16 | 3..32 |
| `corridor_width` | <= 16 | <= 64 |
| `room.dx` / `room.dz` | <= 64 | <= 256 |
| `window_spacing` | <= 32 (when given) | <= 64 |
| `stair_core.dx` / `stair_core.dz` | <= 32 (when given) | <= 128 |
| `blocks_estimate` (computed) | <= 300,000 | <= 2,000,000 |

Values above the hard ceiling are rejected by the MCP schema layer (`code:
schema`) before the compute runs; direct compute callers get `code: too_large`.

## Behavior

1. **Within the recommended envelope** — same as before: `{ok:true, ops,
   summary}`. Nothing changes for existing plans.
2. **Beyond recommended, no `confirm`** — the compute returns an error-shaped
   reply the host must act on:

   ```json
   {
     "ok": false,
     "code": "needs_confirmation",
     "error": "plan exceeds recommended limits; re-call with confirm:true to proceed or reduce the parameters",
     "beyond": [{ "param": "footprint.dx", "value": 300, "recommended": 256 }],
     "blocks_estimate": 16922,
     "advice": "Ask the user whether a build this large is intended before proceeding. ..."
   }
   ```

   The AI host should ask the user, then either lower the params or re-call with
   `confirm: true`.
3. **Beyond recommended with `confirm: true`** — the plan computes normally and
   the reply carries the same list as warnings:

   ```json
   { "ok": true, "ops": [...], "summary": {...},
     "warnings": [{ "param": "footprint.dx", "value": 300, "recommended": 256 }] }
   ```

   When every param is inside the recommended envelope, `warnings` is absent
   even with `confirm: true`.
4. **Beyond the hard ceiling, or `blocks_estimate` > 2,000,000** — always
   `{ok:false, code:"too_large", error}` (the blocks case also reports
   `blocks_estimate`). `confirm` cannot bypass this tier; split the build.

The `beyond` / `warnings` entries are ordered and cover the same param set every
time: `footprint.dx`, `footprint.dz`, `floors`, `floor_height`,
`corridor_width`, `room.dx`, `room.dz`, `window_spacing` (only when given),
`stair_core.dx`, `stair_core.dz` (only when given), `blocks_estimate`.

## Fit-check arithmetic is unchanged

Advisory limits do **not** relax the geometric fit rules. Rooms must still tile
the interior depth exactly (`interior depth = corridor_width + 2*room.dz`),
corridor walls still allow at most 32 door openings (room columns), each
perimeter wall still allows at most 32 windows, and the whole plan must still
fit `apply_ops` (<= 256 ops). A very long footprint can therefore exceed the
advisory envelope and still fail `code: "fit"` — the usual suggestions apply.
For those builds, **compose the site from several smaller plans** (e.g. repeat a
43x23 wing along X and paste/apply each plan), instead of forcing one oversized
plan.

## Apply path

`apply: true` still requires `session_id` and a live session whose extent
contains the whole plan; the plan is enqueued through the `apply_ops` path
(<= 256 ops per plan). Session extents are typically much smaller than the
advisory ceilings, so large plans are usually dry-run artifacts that the host
then splits into applyable batches.

## Example

```json
{ "origin": [0, 100, 0], "footprint": { "dx": 300, "dz": 23 },
  "floors": 1, "floor_height": 5, "corridor_width": 3,
  "room": { "dx": 10, "dz": 9 }, "window_spacing": 10,
  "materials": { "wall": "minecraft:white_concrete", "floor": "minecraft:smooth_stone" } }
```

First call returns `needs_confirmation` (`footprint.dx` 300 > 256). The agent
asks the user; on approval it re-calls the same params plus `"confirm": true`
and receives a normal plan with `warnings`.

---

## ภาษาไทย (สรุป)

ตั้งแต่ v0.13.x ขีดจำกัดของ `plan_layout` เป็นแบบ **advisory (คำแนะนำ)**:
ค่าที่อยู่ใน "ช่วงแนะนำ" (footprint <= 256/ด้าน, floors <= 64, floor_height
3..16, corridor_width <= 16, room <= 64, window_spacing <= 32, stair <= 32,
blocks_estimate <= 300,000) ทำงานเหมือนเดิมโดยไม่ต้องยืนยัน — แต่ถ้าเกินช่วง
แนะนำและยังไม่ส่ง `confirm: true` จะได้ error code `needs_confirmation` พร้อม
`beyond` (param/value/recommended), `blocks_estimate` และ `advice` เพื่อให้ AI
ถามผู้ใช้ก่อน; เมื่อผู้ใช้ตกลงแล้วเรียกซ้ำด้วย `confirm: true` จะได้แผนปกติพร้อม
`warnings` รายการเดียวกัน ส่วนค่าที่เกิน **hard ceiling** (footprint <= 1024/ด้าน,
floors <= 256, floor_height <= 32, corridor <= 64, room <= 256,
window_spacing <= 64, stair <= 128) หรือ `blocks_estimate` เกิน 2,000,000 จะถูก
ปฏิเสธด้วย `too_large` เสมอ — `confirm` ไม่ช่วย ต้องแบ่งเป็นหลายแผน

กติกา fit-check เดิมไม่เปลี่ยน (ห้องต้องเรียงเต็มความลึกพอดี, ผนังละไม่เกิน 32
ช่องหน้าต่าง/ประตู, ทั้งแผนไม่เกิน 256 ops) ดังนั้นอาคารที่ยาวมากอาจยัง fit ไม่ผ่าน
แนะนำให้ประกอบหลาย plan เล็กแทน และ `apply: true` ยังต้องมี session ที่ครอบ
พื้นที่ทั้งหมดตามเดิม
