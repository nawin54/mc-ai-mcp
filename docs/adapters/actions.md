# Opt-in world actions (v0.13.0)

Six typed MCP tools act on the live server instead of the build queue:

| Tool | Args | Notes |
|---|---|---|
| `teleport_player` | `{player, pos}` | online player name, block coords |
| `give_item` | `{player, item, count 1..64}` | namespaced item id; all-or-nothing |
| `send_message` | `{player, message <=256}` | private chat, never a broadcast |
| `set_time` | `{time: day\|noon\|night\|midnight\|0..24000}` | ticks resolved per adapter |
| `set_weather` | `{weather: clear\|rain\|thunder, duration_s? <=3600}` | duration = auto-revert to clear |
| `play_sound` | `{sound, player XOR pos}` | namespaced sound id |

There is no free-form command path: every argument is schema-validated in the
MCP layer and re-validated by the adapter (layer 2).

## Gating (default: OFF)

All adapters gate actions behind `enable-actions`:

- Java adapters (Paper/Fabric/NeoForge): `config.properties` key `enable-actions=true`,
  or env `MC_AI_ENABLE_ACTIONS=true`. Restart required.
- Bedrock behavior pack: `enable_actions: true` in `scripts/config.js`, or the pack
  property `mcai:enable_actions` = `true`.

The adapter advertises `capabilities.actions` in heartbeats and `session_start`.
When off (or the adapter has no capability), tools fail with `actions_disabled`
and a message naming the config key; nothing is executed.

Platform coverage: Paper (full, Folia excluded), Fabric 1.21.x (vanilla command
backend), NeoForge 1.21.x (vanilla command backend), Bedrock (best-effort:
teleport/give/message/time/sound; weather unsupported). Older standalone
adapters (Fabric 1.16.5/1.18.2/1.20.1, Fabric26/NeoForge26) do not wire actions
and report `actions=false`.

## Audit

Every action emits one INFO line, on the MCP server and on the adapter:

```
action audit: who=<host/session|broker> tool=<name> args=<summary> result=ok|error(<code>) dur=<ms>ms
```

`send_message` content is truncated to 40 chars in the summary; tokens and
player data are never logged.
