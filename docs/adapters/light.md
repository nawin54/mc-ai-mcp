# Light scan (`scan_light`, v0.18.0)

`scan_light` is a read-only QA tool for measuring light inside a box in the
session extent. It replaces guessing from lantern spacing with real block/sky
values, a histogram, and a bounded list of dark cells.

## Request

```json
{
  "session_id": "uuid",
  "box": { "min": [x, y, z], "max": [x, y, z] },
  "threshold": 8
}
```

- `threshold` is optional (integer `0..15`, default `8`); a cell is "dark" when
  `effective < threshold`.
- The box must stay inside the session extent and at most `1,048,576` cells
  (same cap as `scan_region`).
- Bedrock supports total-only light and caps a call at `8,192` cells (larger
  boxes return `op_too_large`).

## Response

```json
{
  "cells": 4096,
  "threshold": 8,
  "effective": { "min": 0, "max": 15, "avg": 7.25, "histogram": [16 numbers] },
  "block": { "min": 0, "max": 15, "avg": 4.5, "histogram": [16 numbers] },
  "sky": { "min": 0, "max": 15, "avg": 6.0, "histogram": [16 numbers] },
  "dark": [
    { "pos": [x, y, z], "effective": 0, "block": 0, "sky": 0 }
  ],
  "dark_total": 1200,
  "truncated": true
}
```

- Values are `0..15`; `avg` is rounded to 2 decimals.
- Java adapters return `block` and `sky`, and compute
  `effective = max(block, sky)`.
- Bedrock returns `block: null`, `sky: null`, and `effective` from
  `Block.getLightLevel()`.
- `dark` lists at most 256 cells; `dark_total` is the true count and
  `truncated` is true when rows were dropped.

## Errors and capability

- Adapters advertise `read_light` in capabilities/heartbeat/`session_start`.
- When the provider is unavailable the tool returns `light_unsupported`
  (not `adapter_unsupported`).
- Common errors: `session_inactive`, `schema`, `out_of_extent`, `op_too_large`.
- Broker mode and embedded Java share the same contract; the TS hub forwards
  `request_scan_light` and maps `scan_light_result`.

## Adapter support (v0.18.0)

| Adapter | Block + sky | Notes |
|---|---|---|
| Paper shared (1.21.x, 26.x, legacy 1.16.5-1.20.1) | yes | `Block#getLightFromBlocks()` + `getLightFromSky()` on main thread; chunks loaded before sampling |
| Folia (embedded) | no | `read_light=false` → `light_unsupported` |
| Fabric shared 1.21.x | yes | `ServerWorld#getLightLevel(LightType.BLOCK/SKY, BlockPos)` |
| Fabric 26.x | yes | `ServerLevel#getBrightness(LightLayer.BLOCK/SKY, BlockPos)` |
| NeoForge 21.x shared | yes | `ServerLevel#getBrightness(LightLayer.BLOCK/SKY, BlockPos)` |
| NeoForge 26.x | yes | same Mojang-mapped API |
| Bedrock BDS | total-only | `Block.getLightLevel()`; frames `block`/`sky` as `null`; box ≤8,192 cells |
| Legacy Fabric 1.16.5/1.18.2/1.20.1 | no | `read_light=false` → `light_unsupported` |

## QA usage

Query the full walkable interior or a specific room box with threshold 8 and
inspect `effective.dark` / `dark_total` plus the histogram. Paths and walkable
surfaces should be lit; any dark cells should be intentional or outside the
walkable area. The light engine can take a tick or two to settle after large
block edits; wait briefly (or re-scan) before judging a freshly carved room. On
adapters without `read_light`, fall back to visual/light spacing checks and note
the limitation.
