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
| ADR-010 | 2026-12-05 | **Embedded mode**: plugin host MCP endpoint เอง (Java JDK HttpServer, zero-dep) เป็นค่าเริ่มต้นของ easy-install; `/aibuild setup` พิมพ์ MCP JSON | เป้าหมาย "ลง plugin ก็เริ่มใช้ได้เลย"; ตัด broker ออกจากเส้นทางง่ายสุด; broker ยังอยู่สำหรับ multi-server |
| ADR-011 | 2026-12-05 | **Direct-AI mode opt-in exception**: plugin เรียก LLM ได้ด้วย key ที่ตั้งในเกม; key เก็บ `plugins/mc-ai-mcp/config.properties` (plaintext) + warnings/masked/no-log; env override ยังชนะ | ผู้ใช้ยืนยันความจำเป็นสำหรับ host ที่ไม่มี console/root/agent ภายนอก; ยอมรับ tradeoff ชัดเจน; broker mode ยังแนะนำ production |
| ADR-012 | 2026-12-05 | แจก MCP JSON สำเร็จรูป (Claude/Cursor/Codex/VS Code) ผ่าน command + `mcp.json.example` + README | "agent/harness/IDE รองรับ MCP ใส่ JSON ได้ทันที" |
| ADR-013 | 2026-12-05 | Bedrock ยังต้อง bridge ภายนอก; **one-click bridge script** เป็น deliverable Phase 4 | script API เปิด server/เรียก HTTP เองไม่ได้ (ข้อจำกัดแพลตฟอร์มจริง) |
| ADR-014 | 2026-12-05 | Roadmap ใหม่: v0.2 (embedded+direct+docs) **ก่อน** Phase 3 Fabric/NeoForge | easy-install ให้คุณค่าเร็วสุด; Fabric/NeoForge reuse embedded host ทีหลังได้ทันที |

## Open questions (ติดตาม ไม่บล็อก)

- GitHub account owner จริง — ยืนยันตอน Phase 0a
- เวอร์ชัน MCP SDK ที่จะ pin — Phase 0
- `@minecraft/server-net` signature ล่าสุด — Phase 4
