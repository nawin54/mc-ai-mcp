# .agent/PLAN.md — Milestones (mc-ai-mcp)

Source of truth ของรายละเอียด: `docs/specs/2026-12-05-mc-ai-mcp-design.md` §6

## Phase 0a — Repo Gate (ปัจจุบัน)

- [x] ยืนยัน GitHub account ผู้ใช้ (nawin54)
- [x] สร้าง repo `mc-ai-mcp` (private) — https://github.com/nawin54/mc-ai-mcp
- [ ] เปิด Secret Scanning + Push Protection + branch protection (main) — branch protection ✅ (ADR-009); GitHub secret scanning/push protection เลื่อน → KI-008 (Task 14)
- [x] ตั้ง CI skeleton (build/test) + gitleaks workflow — ci + secret-scan เขียว @ 3f46288
- [ ] push แรกผ่าน protection — push แรกผ่าน gitleaks pre-commit gate แล้ว; GitHub-side push protection รอ Task 14

**Acceptance:** push แรกผ่าน push protection; CI เขียว; `doctor` สะอาด

## Phase 0 — MCP Server + Tool Contracts

- [x] MCP SDK + tool schemas ครบ 14 tools — T-002 (14 JSON ใน `schema/tools/`, 3 tests เขียว, CI 47483808745)
- [ ] SessionManager / OpQueue (SQLite) / AuditLog
- [ ] Connector protocol v1 + mock adapter (in-memory)
- [ ] docker-compose + `.env.example`
- [ ] contract tests ทุก tool

**Acceptance:** mock adapter วางบ้านจาก tool calls ได้; contract tests เขียว; ไม่มี secret ใน repo

## Phase 1 — Paper MVP

- [ ] core (Java 21) + platform-paper adapter ครบ
- [ ] WS connector + heartbeat/reconnect + watermark resume
- [ ] fine-edit quota + guardrail 2 ชั้น
- [ ] AI Host จริงสร้างบ้าน ≤32³ ผ่าน tools

**Acceptance:** ±1 block จากแผน; TPS ≥ 19.5; kill -9 แล้ว resume ครบ; permission tests ผ่าน; **flip repo public**

## Phase 2 — งานใหญ่ + Templates

- [ ] modules + `save_template` / `paste_template` / `clone_region`
- [ ] โรงเรียน 128×64×128 + soak 2 ชม.

**Acceptance:** จบใน extent; TPS ≥ 19; template ×4 heightmap ตรง; undo/revert ทั้ง region

## Phase 3 — Fabric + NeoForge

- [ ] port core สอง loaders + integrated server

**Acceptance:** fixtures เดียวกัน → heightmap identical ทั้ง 3 Java targets

## Phase 4 — Bedrock BDS + PNG

- [ ] behavior pack + WS bridge (@minecraft/server-net) + watermark
- [ ] `topdown_png` (Java-only)

**Acceptance:** shed ≤16³ บน BDS; restart resume; allow-list ทำงาน; PNG + fallback ถูก
