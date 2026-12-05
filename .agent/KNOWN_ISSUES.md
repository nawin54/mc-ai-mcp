# .agent/KNOWN_ISSUES.md — Non-blocking debt / risks

| ID | เรื่อง | ผลกระทบ | แตะเมื่อ | สถานะ |
|---|---|---|---|---|
| KI-001 | `@minecraft/server-net` (BDS) ยัง beta — signature อาจเปลี่ยน | Bedrock bridge อาจต้องแก้ API | Phase 4 | เปิด |
| KI-002 | GitHub account ยืนยันแล้ว: **nawin54** (gh keyring, logged in) | — | — | ปิด |
| KI-006 | gh token ไม่มี scope `workflow` | Task 1 push ไม่ผ่าน | ก่อน Task 1 | ปิด — พบ scope `workflow` ใน `gh auth status` ตอน T-001 (2026-12-05) |
| KI-007 | gitleaks ยังไม่ติดตั้ง | pre-commit hook fail-closed | ก่อน Task 1 | ปิด — gitleaks 8.30.1 บน PATH; staged scan "no leaks found" ทุก commit ของ T-001 |
| KI-003 | MCP SDK/protocol version ยังไม่ pin | contract tests อาจ flaky ข้ามเวอร์ชัน | Phase 0 | ปิด — T-002 exact-pin แล้ว: @modelcontextprotocol/sdk 1.32.2, zod 4.6.7, better-sqlite3 13.2.0, ws 8.23.1 (package-lock.json committed) |
| KI-004 | Heightmap grid >128 ยังไม่รองรับ | งานใหญ่มากต้องตรวจเป็นช่วง region | Phase 2 | เปิด |
| KI-005 | Bedrock dynamic property มีขีดจำกัดขนาด | เก็บได้แค่ watermark — Op log ต้องอยู่ MCP Server | Phase 4 | รับทราบ (by design) |
| KI-008 | Secret Scanning + Push Protection เปิดบน private repo ไม่ได้ — PATCH คืน HTTP 422 "Secret scanning is not available for this repository" (ต้องมี GHAS) | GitHub-side secret gate ยังไม่ทำงาน; gitleaks (pre-commit + CI) เป็น gate จริงแทน | Task 14 (public flip) | เปิด — re-run PATCH `security_and_analysis` ตอน flip public |
| KI-009 | Plan Task 2 snippets ไม่ตรง runtime จริง: zod v4 ไม่มี `z.ZodTypeAny`; `tsc -b` ต้องมี root tsconfig + `composite`; vitest.config.ts ไม่มีเนื้อหาใน plan; workspace `connector` ไม่มี package.json | ไม่บล็อก — T-002 adapt minimal: `z.ZodType`, root tsconfig.json (references→mcp-server, composite), vitest config ขั้นต่ำ (include mcp-server/connector tests), connector/package.json placeholder | เมื่อ parent แก้ plan / Task 6 เติม connector จริง | รับทราบ (adapt แล้ว, plan file เป็นของ parent) |
| KI-010 | Plan Task 3 import `node:crypto` แต่ Task 2 pin list ไม่มี `@types/node` → `tsc -b` fail TS2307 (Cannot find module 'node:crypto') | typecheck/CI แดงถ้าไม่แก้; กระทบทุก task ที่ใช้ node builtins (T-004 fs/sqlite, T-006 server) | แก้แล้ว T-003 | รับทราบ — exact-pin `@types/node@24.19.4` ที่ root devDependencies (adapt minimal, ทุก commit เขียว) |
| KI-011 | Plan Task 4 ใช้ better-sqlite3 แต่ตัว package ไม่มี bundled types และ Task 2 pin list ไม่มี `@types/better-sqlite3` → `tsc -b` fail TS7016 | typecheck/CI แดงถ้าไม่แก้; กระทบทุก task ที่ใช้ SQLite (T-005 queue consumers) | แก้แล้ว T-004 | รับทราบ — exact-pin `@types/better-sqlite3@9.6.0` ที่ root devDependencies (adapt minimal, ไม่มี install scripts) |
