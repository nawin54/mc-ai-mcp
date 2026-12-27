# AGENTS.md — mc-ai-mcp

| รายการ | ค่า |
|---|---|
| Repo | `mc-ai-mcp` |
| License | Apache-2.0 |
| Spec | [docs/specs/2026-12-05-mc-ai-mcp-design.md](docs/specs/2026-12-05-mc-ai-mcp-design.md) |

## Agent handoff (local-only)
`.agent/` is **not committed** (see `.gitignore`). If `.agent/INDEX.md` exists locally, read it and `.agent/HANDOFF.md` before editing. Snapshot เต็มล่าสุด: `.agent/STATUS-2026-12-09.md`.

## กติกาหลัก (บังคับทุก agent ทุก harness)

1. **Read budget:** อ่าน `.agent/INDEX.md` → `.agent/HANDOFF.md` → `.agent/RULES.md` → milestone ที่จะแตะใน `.agent/PLAN.md` ก่อนแก้โค้ด
2. **ห้าม commit secret:** `.env`, `*.local.*`, `*.secrets.*`, token, key ทุกชนิด — ดู `.gitignore`; ตรวจ staged diff ก่อน commit เสมอ
3. **ห้ามบันทึก token / secret / ข้อมูลส่วนตัว** ลงใน log, `.agent/journal/`, commit message หรือ git trailer — journal เก็บได้เฉพาะ context capsule และ reference
4. **ทำงานตาม Phase ใน `.agent/PLAN.md`** — ห้ามข้ามเกณฑ์ผ่านเฟส; เฟสปัจจุบัน = v0.12.0 (T-065) / v0.12.1 (P-series)
5. **Handoff (ahp/2):** จบ session งาน → append journal event (hash chain) + rebuild `.agent/HANDOFF.md` / `PROGRESS.md`; ห้าม hand-edit ไฟล์ generated. หมายเหตุ: AHP CLI parse journal นี้ไม่ได้ (KI-014) — render views จาก journal summary ด้วยมือ
6. **สถาปัตยกรรม MCP-first:** MCP Server ไม่เรียก LLM; `api_key` อยู่ฝั่ง AI Host เท่านั้น; bulk builds ใช้ `fill_box` / `clone_region` / `paste_template` — ห้าม loop `set_block`
7. **Definition of Done:** มี evidence จริง (command + exit code) — ห้ามอ้างว่า test ผ่านโดยไม่รัน
8. **Delegated worker discipline (ADR-017):** worker ต้อง commit WIP checkpoint ทุก phase; ถ้า child session ตาย/จบเทิร์นด้วย "执行失败" → pause attempt แล้ว retry 1 ครั้งด้วย recovery prompt ชี้ checkpoint; ตายซ้ำ → main session ทำ inline ห้าม restart loop
9. **Migration-ready (standing, 2026-12-10):** ทุก milestone/commit สำคัญ → append journal event + อัปเดต `.agent/JOURNEY.md` (narrative), `HANDOFF.md`, `STATUS` ให้พร้อมย้าย Harness/Session ทันที — ห้ามรอจบ session (บทเรียน: Qoder child sessions ล่ม 2 ครั้งระหว่าง T-065)
10. **อัปเดต Agent Protocol ทุกครั้ง (standing, 2026-12-27 — owner):** หลังทำงานสำคัญ แก้ไฟล์ ตัดสินใจ เจอ bug/ปัญหา หรือจบงานย่อย ให้บันทึกข้อมูลล่าสุดลง `.agent/` (โฟลเดอร์ protocol ของ agent) **ทันที** ไม่รอจบ session (รอบทำงาน) — append event (เพิ่มบันทึกต่อท้าย) ใน `.agent/journal/<session>.jsonl` ซึ่งเป็น source of truth (แหล่งข้อมูลหลัก) แบบ append-only (เพิ่มได้อย่างเดียว ห้ามแก้ย้อนหลัง) แล้วอัปเดต `.agent/JOURNEY.md` (บันทึกเล่าเรื่อง), `.agent/HANDOFF.md`, `.agent/PROGRESS.md` และ `.agent/STATUS-*.md` ตามความเกี่ยวข้อง; views (ไฟล์สรุปที่สร้างจาก journal) ให้ rebuild (สร้างใหม่) ก่อน ถ้า AHP CLI (โปรแกรมพิมพ์คำสั่งสร้าง handoff) parse (อ่านโครงสร้างข้อมูล) journal ไม่ได้ ให้ render (สร้างไฟล์สรุป) จาก journal summary ด้วยมือได้ แต่ห้ามเดาข้อมูลนอกหลักฐาน. เขียนแบบอธิบายคนใหม่ให้เข้าใจง่าย: "ถ้า context (ความจำชั่วคราวของ AI) ถูก compact (บีบประวัติให้สั้นลง) หรือเปลี่ยน session ตอนนี้ คนถัดไปเปิด `.agent/` ต้องรู้ทันทีว่าทำถึงไหน เหลืออะไร ต้องทำต่ออย่างไร" — ห้ามใช้ข้ออ้าง context เต็ม/compact เพื่อข้ามการอัปเดต; ถ้าพลาดให้ย้อนไปเติมทันที. คำศัพท์ IT ให้วงเล็บความหมายไทยสั้น ๆ และในการตอบกลับไม่ต้องประกาศว่า "จะอธิบายให้เด็ก 12 ปีเข้าใจ" — แค่เขียนให้ชัดและง่าย.
