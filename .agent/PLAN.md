# .agent/PLAN.md — Milestones (mc-ai-mcp)

Source of truth ของรายละเอียด: `docs/specs/2026-12-05-mc-ai-mcp-design.md` §6 + §12

## Phase v0.2 — Easy-Install (ก่อน Fabric/NeoForge ตาม ADR-014)

- [ ] **T-015 Embedded MCP host** — java/core control plane parity (SessionManager, OpQueue in-memory+watermark file, tool router 14 tools, guardrail ชั้น 1) + plugin เปิด `http://<host>:8877/mcp` (JDK HttpServer, bearer) ; fixture เดียวกับ TS ต้องได้ผล identical
- [ ] **T-016 In-game setup** — `/aibuild setup|config json|test` (admin-only, masked, no-log), generate/rotate token, พิมพ์ MCP JSON หลายรูปแบบ (Claude/Cursor/Codex/VS Code) + `mcp.json.example`
- [ ] **T-017 Direct-AI mode** — opt-in (`ai.mode=direct`): OpenAI-compatible client (async), plan→ops ผ่าน core validator, effort capability table (Java), vision ir/heightmap; warnings + token cap + rate limit; key ใน `plugins/mc-ai-mcp/config.properties` (ADR-011)
- [ ] **T-018 Docs + v0.2.0** — README EN/TH update, security warnings, MCP JSON docs, bump 0.2.0 + release jar
- [ ] **T-019 (Phase 4 dep)** — Bedrock one-click bridge script (ห่อ Phase 4 bridge เป็น one-command) + docs ข้อจำกัด BDS

**Acceptance v0.2:** ลง plugin → `/aibuild setup` → agent ภายนอกเรียก MCP ผ่าน JSON ได้สร้างบ้านโดยไม่ต้องมี broker; direct mode สร้างบ้านจากในเกมได้ด้วย key ที่ตั้งในเกม; CI เขียว + gate fixture ผ่าน

## Phase 0a — Repo Gate (อดีต — เสร็จแล้ว v0.1.0)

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
