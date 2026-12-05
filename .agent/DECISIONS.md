# .agent/DECISIONS.md — ADR Summary

รูปแบบ: ADR ใหม่ต่อท้าย มีวันที่ + เหตุผล; ห้ามแก้ย้อนหลัง (เพิ่ม supersede แทน)

| ID | วันที่ | การตัดสินใจ | เหตุผลสรุป |
|---|---|---|---|
| ADR-001 | 2026-12-05 | **MCP Server เป็นแกนกลาง** แทน Broker กลาง; MCP Server ไม่เรียก LLM | AI Host เป็นเจ้าของโมเดล/คีย์; ลดชั้น API ที่ต้องดูแล; ตรง ecosystem MCP |
| ADR-002 | 2026-12-05 | Protocol = MCP Tools + internal Op IR (`schema/op.schema.json`) | Tool schema เป็นสัญญาเดียวที่ AI เห็น; IR ใช้ภายใน queue/template/undo |
| ADR-003 | 2026-12-05 | Bulk rule: `fill_box`/`clone_region`/`paste_template` เป็นหลัก; `set_block` โควตา fine-edit 512/session | กัน tool-loop abuse และ TPS collapse จาก LLM |
| ADR-004 | 2026-12-05 | Guardrail 2 ชั้น: MCP tool validation + adapter bounds/budget/permission | ไม่พึ่งวินัย LLM; adapter เป็น source of truth ของการปฏิเสธ |
| ADR-005 | 2026-12-05 | `base_url`/`api_key`/`model`/`effort` อยู่ฝั่ง AI Host; `vision` per-call + capability | AI key ห้ามเข้าเกม/repo; MCP Server ไม่แปลง effort (ไม่เรียก LLM) |
| ADR-006 | 2026-12-05 | Repo `mc-ai-mcp`, Apache-2.0, DCO, private → public จบ Phase 1 | เอกสาร/secret hygiene พร้อมก่อนเปิด; DCO เบาที่สุดสำหรับ OSS |
| ADR-007 | 2026-12-05 | Secret scan 4 ชั้น: gitleaks pre-commit + CI + GitHub Push Protection + AHP doctor | secret หลุดแล้วแพงที่สุด; ลงทุนชั้นป้องกันต่ำ |
| ADR-008 | 2026-12-05 | ลำดับงาน Phase 0a → 0 → 1 (Paper) ก่อน 3 (loaders) และ 4 (Bedrock) | Paper ให้ feedback เร็วสุดด้วย API เสถียรสุด |
| ADR-009 | 2026-12-05 | Branch protection: `enforce_admins:false` + ไม่บังคับ PR review ใน Phase 0–1 (คง required checks สำหรับ PR ไว้) | Solo maintainer ต้อง direct push ได้ระหว่างพัฒนา; จะทบทวนความเข้มอีกครั้งตอน public flip (Task 14) |

## Open questions (ติดตาม ไม่บล็อก)

- GitHub account owner จริง — ยืนยันตอน Phase 0a
- เวอร์ชัน MCP SDK ที่จะ pin — Phase 0
- `@minecraft/server-net` signature ล่าสุด — Phase 4
