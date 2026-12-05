# .agent/RULES.md — กติกาสถาปัตยกรรม & ความปลอดภัย

## 1. สถาปัตยกรรม (ล็อกตาม spec v2)

- **MCP-first:** AI Host ↔ MCP Server ↔ Connector ↔ World Adapters (Paper/Purpur, Fabric, NeoForge, Bedrock BDS)
- MCP Server = control plane (tools, session, queue, validation ชั้น 1) — **ไม่เรียก LLM ไม่เก็บ AI key**
- World Adapter = data plane (WorldWriter, Scheduler, lock, snapshot/undo, validation ชั้น 2)
- Internal Op IR (`schema/op.schema.json`) เป็นหน่วยของ queue/template — ไม่ใช่ protocol ของ AI
- Bulk rule: AI ใช้ `fill_box` / `clone_region` / `paste_template`; `set_block` = fine-edit โควตาจำกัด (default 512 calls/session)
- `base_url` / `api_key` / `model` / `effort` = ฝั่ง AI Host เท่านั้น; `vision` = per-call `capture_view` + adapter capability
- Guardrail 2 ชั้นต้องอยู่ทุก path: MCP tool validation + adapter bounds/budget/permission

## 2. ความปลอดภัยของ secret (ห้ามละเมิด)

- **ห้ามบันทึก token, secret, private host/IP หรือข้อมูลส่วนตัว** ลงใน:
  - `.agent/journal/*.jsonl`, `HANDOFF.md`, `PROGRESS.md`
  - log ไฟล์ใดๆ (`*.log`), stdout ที่ถูกเก็บ, commit message, git trailer
- Secret ที่อนุญาตให้มีได้ในเครื่อง (local เท่านั้น นอก repo): `.env`, `*.local.*`, `*.secrets.*`, `config/local/`
- `.env.example` ใส่ placeholder เท่านั้น (`sk-REPLACE_ME`) — ห้ามค่าจริงแม้แต่ค่าทดสอบ
- ถ้าพบ secret-like string ใน journal: รายงานเฉพาะ event ID ห้าม copy ค่า; incident → rotate secret → `git filter-repo` → บันทึกใน `DECISIONS.md`
- Provider `api_key` ของ AI **ห้าม**เข้า: ไฟล์เกม, tool args, pack/JSON ของ Bedrock, repo

## 3. Roles

| Role | เขียนได้ | ห้ามเขียน |
|---|---|---|
| Planner | `PLAN.md`, `DECISIONS.md`, `RULES.md`, `INDEX.md` | โค้ดแอป |
| Implementer | โค้ด, tests, checkbox ใน `PLAN.md`, journal events | เนื้อหา plan/spec, `DECISIONS.md` |
| Reviewer | `reviews/*`, `review` events | โค้ดแอป, plan |
| Solo | ทุก role แต่ต้อง log ทุกครั้งที่สลับ role | role ที่ยังไม่ประกาศ |

## 4. Evidence & Definition of Done

1. Acceptance criteria มีหลักฐาน (ไฟล์/assertion)
2. Test ผ่านพร้อม command + exit code จริงใน session ปัจจุบัน
3. Lint/type check ผ่านเมื่อมี config
4. Diff ถูกตรวจ: ไม่มีไฟล์หลง, debug artifact, หรือ secret
5. มี handoff event + views rebuild; `doctor` ผ่านหรืออธิบายทุก warning

## 5. Git hygiene

- `main` protected: CI + PR review + linear history + ห้าม force-push (เปิดตอน Phase 0a)
- Commit message ต้องไม่มี secret/PII; handoff commits ใส่ trailers `Agent-*` (ไม่ใส่ค่า sensitive)
