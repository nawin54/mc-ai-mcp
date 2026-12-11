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

Check order matters. `plan_layout` evaluates: hard param caps → basic validity →
geometry fit → **analytic block estimate** → hard block ceiling → **advisory
envelope** → op generation → ops / ops_batches. The advisory envelope therefore
always runs before any op-count gating, so a plan whose op count would exceed
`apply_ops` limits still gets `needs_confirmation` (never a `fit` error about
ops).

1. **Within the recommended envelope** — `{ok:true, ops, summary}`. Nothing
   changes for existing plans up to 256 ops.
2. **Beyond recommended, no `confirm`** — the compute returns an error-shaped
   reply the host must act on:

   ```json
   {
     "ok": false,
     "code": "needs_confirmation",
     "error": "plan exceeds recommended limits; re-call with confirm:true to proceed or reduce the parameters",
     "beyond": [{ "param": "floors", "value": 80, "recommended": 64 }],
     "blocks_estimate": 262960,
     "advice": "Ask the user whether a build this large is intended before proceeding. ..."
   }
   ```

   `blocks_estimate` and the `beyond` list come from the analytic estimate, so
   they are present even when a plan would need far more than 256 ops (for
   example `floors: 80` on a 60x23 footprint needs ~1520 ops — the advisory
   still fires first). The AI host should ask the user, then either lower the
   params or re-call with `confirm: true`.
3. **Beyond recommended with `confirm: true`** — the plan computes normally and
   the reply carries the same list as warnings. When the plan needs more than
   256 ops it returns **chunked batches instead of one long list**:

   ```json
   { "ok": true, "ops_batches": [[...256 ops...], [...240 ops...]],
     "summary": { "ops_count": 1520, "batches": 6, "blocks_estimate": 262960, ... },
     "warnings": [{ "param": "floors", "value": 80, "recommended": 64 }] }
   ```

   `ops_batches` preserves op order; every batch has at most 256 ops so each one
   can be passed directly to `apply_ops`. The single `ops` array is returned
   only when the plan totals 256 ops or fewer (backward compatible); no op list
   longer than 256 is ever returned as executable. When every param is inside
   the recommended envelope, `warnings` is absent even with `confirm: true`
   (ops over 256 are still returned as `ops_batches`).
4. **Beyond the hard ceiling, or `blocks_estimate` > 2,000,000** — always
   `{ok:false, code:"too_large", error}` (the blocks case also reports
   `blocks_estimate`). `confirm` cannot bypass this tier; split the build.

The `beyond` / `warnings` entries are ordered and cover the same param set every
time: `footprint.dx`, `footprint.dz`, `floors`, `floor_height`,
`corridor_width`, `room.dx`, `room.dz`, `window_spacing` (only when given),
`stair_core.dx`, `stair_core.dz` (only when given), `blocks_estimate`.

## Fit checks and the compose hint

Advisory limits do **not** relax the geometric fit rules. Rooms must still tile
the interior depth exactly (`interior depth = corridor_width + 2*room.dz`),
corridor walls still allow at most 32 door openings (room columns), and each
perimeter wall still allows at most 32 windows. Geometry fit is checked before
the advisory envelope, so a plan that cannot fit never reports
`needs_confirmation`.

When a geometry fit failure involves a footprint side beyond the recommended
envelope, `suggestions` carries a machine-readable `compose` hint next to the
arithmetic numbers, e.g.:

```json
{ "ok": false, "code": "fit",
  "error": "interior depth 298 must equal ...",
  "suggestions": { "footprint_dz": 23,
    "compose": "split along z into segments with footprint.dz<=256" } }
```

The host should compose the site from several smaller plans (repeat a wing and
apply each plan / batch), instead of forcing one oversized plan.

## Walls with more than 16 openings

`wall_run` and the planner allow up to 32 openings per wall, but `fill_box`
carries at most 16 holes per op. The sugar compiler therefore splits a wall
with 17–32 openings into **multiple contiguous `fill_box` segments** along the
wall axis: boundaries sit after the last opening of each group, so no hole is
ever cut, segments join with no gaps or overlaps, and the union of segments
reproduces the wall exactly. Every segment is journaled separately, so
`undo_last` still reverts one compiled op at a time.

`summary.ops_count` and `applied.executed` keep counting **plan ops** (one per
wall); the journal/queue can hold more entries because of the split. Example: a
60-wide plan at `window_spacing: 3` gets a 21-opening ground front wall that
compiles to 2 fill segments (20 windows + center door). Plans no longer need
the old `window_spacing >= 10` workaround.

## Apply path

`apply: true` still requires `session_id` and a live session whose extent
contains the whole plan. Plans of 256 ops or fewer are enqueued through the
`apply_ops` path as before. Plans above 256 ops are applied **batch by batch**
from `ops_batches` (each batch is a valid `apply_ops` call), and `applied`
reports the combined `executed` count plus `batches`. Session extents are
typically much smaller than the advisory ceilings, so large plans often remain
dry-run artifacts that the host splits across sessions.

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

**ลำดับการตรวจ (v0.15.0/T-093):** hard caps → ตรวจความถูกต้องของค่า → fit-check
เรขาคณิต → ประเมิน `blocks_estimate` แบบ analytic → hard blocks ceiling →
advisory envelope → สร้าง ops → ตอบ `ops`/`ops_batches` ดังนั้นแผนที่ ops เกิน
256 จะไม่คืน `fit` จาก ops limit อีก แต่จะได้ `needs_confirmation` ก่อนเสมอ
(เช่น floors=80 บน footprint 60x23 = 1520 ops → `needs_confirmation` พร้อม
`beyond` floors 80 > 64)

**ops เกิน 256:** เมื่อ `confirm: true` แผนที่เกิน 256 ops จะคืน `ops_batches`
(ชุดละ <= 256 ops ตามลำดับเดิม) พร้อม `summary.ops_count` / `summary.batches`
แทน `ops` เดี่ยว — ผู้เรียกต้องส่งแต่ละ batch เข้า `apply_ops` ทีละชุด; แผนที่
<= 256 ops ยังคืน `ops` เดี่ยวเหมือนเดิม และ `apply: true` จะ enqueue แยก batch
ให้อัตโนมัติ

**compose hint:** ถ้า fit-check ล้มเหลวและด้าน footprint เกินช่วงแนะนำ
`suggestions` จะมี `compose` แบบ machine-readable เช่น
`{"footprint_dz": 23, "compose": "split along z into segments with footprint.dz<=256"}`
เพื่อให้ AI แนะนำผู้ใช้ประกอบหลายแผน/หลายปล้องแทน

กติกา fit-check เรขาคณิตเดิมไม่เปลี่ยน (ห้องต้องเรียงเต็มความลึกพอดี, ผนังละ
ไม่เกิน 32 ช่องหน้าต่าง/ประตู) และ `apply: true` ยังต้องมี session ที่ครอบ
พื้นที่ทั้งหมดตามเดิม

**ผนังที่มีช่องเกิน 16:** `wall_run`/planner อนุญาตสูงสุด 32 ช่องต่อผนัง แต่
`fill_box` รับ holes ได้ไม่เกิน 16 ต่อ op — compiler จะแบ่งผนังเป็นหลาย `fill_box`
segment ที่ต่อเนื่องกันตามแนวผนัง (ขอบอยู่หลังช่องสุดท้ายของแต่ละกลุ่ม ไม่ตัด hole,
ไม่มีช่องว่าง/ทับซ้อน) และ journal แยกต่อ segment เพื่อให้ `undo_last` ยังย้อนทีละ
op; `summary.ops_count` / `applied.executed` ยังนับเป็น ops ของแผน (ผนังละ 1)
ดังนั้นจำนวน op ที่ journal/queue อาจมากกว่า `ops_count` — และไม่ต้องใช้
`window_spacing ~10` หลบข้อจำกัดเดิมอีก (เช่น plan กว้าง 60 ที่ spacing 3 ได้ผนังหน้า
21 ช่อง แบ่งเป็น 2 segment)
