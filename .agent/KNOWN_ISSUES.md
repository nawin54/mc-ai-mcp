# .agent/KNOWN_ISSUES.md — Non-blocking debt / risks

| ID | เรื่อง | ผลกระทบ | แตะเมื่อ | สถานะ |
|---|---|---|---|---|
| KI-001 | `@minecraft/server-net` (BDS) ยัง beta — signature อาจเปลี่ยน | Bedrock bridge อาจต้องแก้ API | Phase 4 | เปิด |
| KI-002 | GitHub account ยืนยันแล้ว: **nawin54** (gh keyring, logged in) | — | — | ปิด |
| KI-006 | gh token ไม่มี scope `workflow` — push ไฟล์ `.github/workflows/*` จะถูกปฏิเสธ | Task 1 push ไม่ผ่าน | ก่อน Task 1 | เปิด — ต้องรัน `gh auth refresh -s workflow` (interactive, ผู้ใช้ต้องทำ) |
| KI-007 | gitleaks ยังไม่ติดตั้ง (exit 127) | pre-commit hook ของ Task 1 fail-closed | ก่อน Task 1 | เปิด — ติดตั้งด้วย `winget install gitleaks.gitleaks` |
| KI-003 | MCP SDK/protocol version ยังไม่ pin | contract tests อาจ flaky ข้ามเวอร์ชัน | Phase 0 | เปิด |
| KI-004 | Heightmap grid >128 ยังไม่รองรับ | งานใหญ่มากต้องตรวจเป็นช่วง region | Phase 2 | เปิด |
| KI-005 | Bedrock dynamic property มีขีดจำกัดขนาด | เก็บได้แค่ watermark — Op log ต้องอยู่ MCP Server | Phase 4 | รับทราบ (by design) |
