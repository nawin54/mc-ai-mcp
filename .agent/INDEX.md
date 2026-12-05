# .agent/INDEX.md — Agent Handoff Protocol (ahp/2)

> ไฟล์นี้คือจุดอ่านแรกของทุก session ก่อนแตะโค้ด/เอกสาร
> Protocol: agent-handoff-protocol (ahp/2) — journal เป็น source of truth, views เป็นไฟล์ generated

## แผนที่

| ไฟล์ | เนื้อหา | อ่านเมื่อ |
|---|---|---|
| `HANDOFF.md` | สถานะล่าสุด (generated) | ทุก session start |
| `RULES.md` | กติกาสถาปัตยกรรม + ความปลอดภัย + role | ก่อนแก้ไฟล์ใดๆ |
| `PLAN.md` | milestones + acceptance criteria | ก่อนวางแผน/ลงมือเฟสนั้น |
| `DECISIONS.md` | ADR + rationale | เมื่อตัดสินใจเรื่องที่เคยล็อกไว้ |
| `KNOWN_ISSUES.md` | หนี้เทคนิคที่ไม่บล็อก | ก่อนแตะพื้นที่ที่เกี่ยวข้อง |
| `journal/<session-id>.jsonl` | append-only, hash chain | เฉพาะตอน resume/debug |
| `reviews/Mxx-review.md` | ผล review ต่อ milestone | เมื่อถูกขอ review |

## Read budget

Session start: `INDEX.md` + `HANDOFF.md` เท่านั้น → `RULES.md` ก่อน edit → milestone ใน `PLAN.md` ก่อน planning → `DECISIONS.md`/`reviews/` เฉพาะเมื่ออ้างถึง

## กติกาเหล็ก 3 ข้อ (สรุปจาก RULES.md)

1. **ห้าม secret ลงทุกที่ที่ commit ได้** — รวมถึง journal, log, commit message, trailer
2. Views (`HANDOFF.md`, `PROGRESS.md`) เป็น generated — rebuild จาก journal เท่านั้น ห้าม hand-edit
3. Journal เป็น append-only — ห้ามลบ/แก้ย้อนหลัง; ถ้าประวัติแตกระหว่างสอง session ต้องให้มนุษย์เลือก

## Project pointers

- Spec: `docs/specs/2026-12-05-mc-ai-mcp-design.md` (v2, MCP-first)
- Repo: `mc-ai-mcp` (private → public จบ Phase 1) — License Apache-2.0
