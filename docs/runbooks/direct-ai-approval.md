# Direct-AI plan approval (T-078)

Direct-AI mode (ADR-011) turns a `/aibuild build "<prompt>"` request into tool
calls. Since v0.13.0, plans do **not** execute immediately: the plugin shows a
short preview and waits for the player to accept or cancel. The MCP tool path is
not affected — MCP hosts run their own human-in-the-loop flow.

## Flow

1. `/aibuild build "<prompt>"` — the LLM returns a plan (`{"ops":[...]}`), which
   is parsed but **not enqueued**.
2. Chat preview (<=6 lines), for example:

   ```
   mc-ai-mcp: plan ready - 7 ops - bbox 64,64,0..95,79,31 (32x16x32)
   mc-ai-mcp: palette: minecraft:stone x4, minecraft:glass x2
   mc-ai-mcp: [ACCEPT]  [CANCEL]  (auto-cancel 60s)
   ```

   Clickable `[ACCEPT]` / `[CANCEL]` are shown to players; console and other
   senders get the command fallback instead.
3. Accept — `/aibuild plan accept` (or click) enqueues the ops through the
   normal dual-budget queue and layer-1 guardrails.
4. Cancel — `/aibuild plan cancel` (or click) discards the plan; no world
   changes, no queue entries.
5. Timeout — after 60 seconds the plan auto-cancels and chat says so.

The pending plan is owned by the requesting player (UUID) or `console`; another
player's command or click can never accept/cancel someone else's plan.

## Config

| Env | config.properties | Default | Meaning |
|---|---|---|---|
| `MC_AI_AI_APPROVAL` | `ai-approval` | `true` | `true` = preview + Accept/Cancel; `false` = legacy behavior (enqueue immediately) |

Set in-game with `/aibuild ai approval true|false` (env overrides the file).

## Test hook (no LLM key needed)

`/aibuild plan demo` injects a deterministic 2-op plan (2x2 stone platform +
gold block at the session corner) through the exact same preview/accept/cancel
flow. Used by the live gate; harmless in production (admin permission only).

## Limits

- The direct-AI plan allowlist is unchanged (`fill_box`, `set_block`,
  `clone_region`, `paste_template`, `clear_foundation`, `save_template`,
  `undo_last`, `queue_control`). Plans that ask for spawn/entity tools are
  counted in the preview and rejected on accept (`tool_not_allowed`).
- Approval applies only to direct-AI mode; MCP tool calls are never gated here.
