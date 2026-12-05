# Phase 1 Exit Gate Runbook (T-014)

รันบุ๊กนี้คือหลักฐานของ Phase 1 gate ตาม Task 14 ในแผน `docs/superpowers/plans/2026-12-05-mc-ai-mcp.md`
ทุก section บันทึก command จริงที่รัน, ผลลัพธ์จริง, และ path ของ evidence — ห้ามแก้ผลย้อนหลัง

สถานะ: **skeleton** (A–D รันแล้วใน Phase 1 setup; E–H เติมหลักฐานใน phase ถัดไป)

สภาพแวดล้อมอ้างอิง: Windows + Git Bash, Node 24, Java 21 (Temurin), repo `D:\Desktop\MC_AI_MCP`
Runtime ทั้งหมดอยู่ใต้ `.gate/` (gitignored) — token ในเอกสารนี้เป็น throwaway ของ gate เท่านั้น

---

## A. Preflight

```bash
cd /d/Desktop/MC_AI_MCP
git status --short          # ต้องสะอาด
git log --oneline -3
node -v                     # v24.x
java -version               # openjdk 21
```

Expected: working tree สะอาด, branch `main`, toolchain ครบ

- [ ] Evidence: (เติม output ใน phase ถัดไป)

## B. Broker (MCP server) — install, build, health

```bash
npm ci
npm run build --workspace @mc-ai-mcp/server   # fallback: npx tsc -p mcp-server/tsconfig.json
mkdir -p .gate
MCP_PORT=8765 MCP_AUTH_TOKENS=gate-token \
  ADAPTER_TOKENS='{"paper-1":"gate-adapter-token"}' \
  nohup node mcp-server/dist/server.js > .gate/broker.log 2>&1 &
curl -s http://127.0.0.1:8765/health          # ต้องได้ {"ok":true}
```

Expected: build exit 0; health = `{"ok":true}`; log ไม่มี error

- [ ] Evidence: (เติม output ใน phase ถัดไป)

## C. Paper 1.21.1 provisioning

```bash
mkdir -p .gate/paper
curl -s https://api.papermc.io/v2/projects/paper/versions/1.21.1   # เอา build ล่าสุด (ตัวสุดท้ายใน builds[])
curl -sL -o .gate/paper/paper.jar \
  https://api.papermc.io/v2/projects/paper/versions/1.21.1/builds/<n>/downloads/paper-1.21.1-<n>.jar
ls -la .gate/paper/paper.jar                  # ต้อง > 30 MB
echo 'eula=true' > .gate/paper/eula.txt
```

`.gate/paper/server.properties` (minimal):

```properties
online-mode=false
level-name=world
motd=mc-ai gate
```

Expected: jar > 30 MB, eula + properties ครบ

- [ ] Evidence: (เติม output ใน phase ถัดไป)

## D. Adapter plugin + Paper server start

```bash
./gradlew :java:platform-paper:build          # jar → java/platform-paper/build/libs/
mkdir -p .gate/paper/plugins
cp java/platform-paper/build/libs/*.jar .gate/paper/plugins/
# config ของ plugin: adapter id `paper-1`, token `gate-adapter-token`, ชี้ ws ไป broker 8765
cd .gate/paper && java -Xms1G -Xmx1G -jar paper.jar nogui
```

Expected: plugin enable, adapter เชื่อม broker (log ฝั่ง broker เห็น `paper-1` online), ไม่มี error ตอน boot

- [ ] Evidence: (เติม output ใน phase ถัดไป)

## E. Scripted house build (testdata/e2e/house.plan.ts)

```bash
npx tsx testdata/e2e/house.plan.ts
```

ลำดับที่สคริปต์ต้องเรียก: `session_start` (32×16×32) → `clear_foundation` → `fill_box` floor →
`fill_box` กำแพง 4 ด้านเว้นช่องประตู → `fill_box` หลังคาแบน → `set_block` torch ×4 →
`get_heightmap` → assert ≥ 30 คอลัมน์ non-air → `save_template("shed")` → `session_end(keep_blocks=true)`

Expected: บ้านปรากฏในโลกจริง; heightmap ตรงแพตเทิร์น ±1 บล็อก

- [ ] Evidence: (เติมใน Phase 2 — ยังไม่รันใน skeleton รอบนี้)

## F. TPS soak 10 นาที

รันแผนขยาย 3 หลังต่อเนื่อง พร้อม sample `get_status` ทุก 5 วินาที เป็นเวลา 10 นาที

Expected: TPS ≥ 19.5, MSPT < 40 ยกเว้น ≤ 2 ตัวอย่างชั่วคราว, queue depth กลับเป็น 0 ทุกหลัง

- [ ] Evidence: (เติมใน Phase 2)

## G. kill -9 resume test

เริ่ม build 64×64 → `kill -9 <paper-pid>` กลางการวางบล็อก → restart Paper + plugin

Expected: adapter reconnect, รายงาน watermark, server replay ส่วนที่เหลือ — ไม่มี op ซ้ำ/หาย
(เทียบ heightmap digest กับค่าคาดหวัง + log watermark progression)

- [ ] Evidence: (เติมใน Phase 2)

## H. Guardrails, secret audit, public flip, release, AHP handoff

```bash
# guardrails: non-OP /aibuild status → denied; set_block เกิน quota → fine_edit_quota;
# fill_box นอก extent → out_of_extent
gitleaks detect --no-banner                    # full history → no leaks
git log -p | grep -iE "sk-|token=" | head      # ต้องเจอแต่ placeholder

gh repo edit --visibility public --accept-visibility-change-consequences
REPO=$(gh repo view --json nameWithOwner -q .nameWithOwner)
gh api -X PATCH "repos/$REPO" --input - <<'JSON'
{"security_and_analysis":{"secret_scanning":{"status":"enabled"},"secret_scanning_push_protection":{"status":"enabled"}}}
JSON

git tag -a v0.1.0 -m "Phase 1 MVP: MCP server + Paper adapter"
git push origin main --tags
gh release create v0.1.0 --generate-notes
```

จากนั้น append AHP `handoff` event พร้อม evidence (TPS samples, gitleaks output, release URL),
rebuild `HANDOFF.md`/`PROGRESS.md`, ปิด KI-002 ใน `.agent/KNOWN_ISSUES.md`

Expected: repo PUBLIC + push protection enabled; release v0.1.0 มีจริง; AHP handoff ครบ

- [ ] Evidence: (เติมใน Phase 3)
