/**
 * Server-side layout planner (P3): deterministic hotel-style ops without
 * execution. Semantics are kept 1:1 with the Java PlanLayout
 * (mcai.core.control.PlanLayout) — fit rules, op order and estimates must
 * match exactly so both servers return the same plan for the same params.
 */
export type Vec3 = [number, number, number];
export type PlanBox = { min: Vec3; max: Vec3 };

export type PlanOpening = { offset: number; width: number; height: number; type: "window" | "door" };

export type PlanParams = {
  origin: Vec3;
  footprint: { dx: number; dz: number };
  floors: number;
  floor_height: number;
  materials: { wall: string; floor: string; column?: string; window?: string };
  corridor_width: number;
  room: { dx: number; dz: number };
  window_spacing?: number;
  door?: { w: number; h: number };
  stair_core?: { dx: number; dz: number; position: "nw" | "ne" | "sw" | "se" };
  roof?: boolean;
  confirm?: boolean;
};

export type PlanOp =
  | { op: "floor_slab"; box: PlanBox; material: string }
  | { op: "wall_run"; from: Vec3; to: Vec3; axis: "x" | "z"; height: number; material: string; openings?: PlanOpening[] }
  | { op: "fill_box"; box: PlanBox; block: string };

export type PlanSummary = {
  floors: number;
  floor_height: number;
  columns_per_row: number;
  rooms_per_floor: number;
  total_rooms: number;
  rooms_skipped_for_stair: number;
  corridor_width: number;
  height: number;
  ops_count: number;
  batches: number;
  blocks_estimate: number;
};

/** One param outside the recommended envelope: value wins over recommended. */
export type PlanWarning = { param: string; value: number; recommended: number };

export type PlanResult =
  | { ok: true; ops?: PlanOp[]; ops_batches?: PlanOp[][]; summary: PlanSummary; warnings?: PlanWarning[] }
  | { ok: false; code: "fit"; error: string; suggestions?: Record<string, number | string> }
  | { ok: false; code: "needs_confirmation"; error: string; beyond: PlanWarning[]; blocks_estimate: number; advice: string }
  | { ok: false; code: "too_large"; error: string; blocks_estimate?: number };

/** Advisory envelope for one plan (the pre-v0.13 hard maxima); confirm to exceed. */
export const RECOMMENDED_LIMITS = {
  footprint: 256, floors: 64, floor_height: 16, corridor_width: 16, room: 64,
  window_spacing: 32, stair: 32, blocks_estimate: 300_000,
} as const;

/** Hard ceiling enforced by the compute; confirm cannot bypass. */
export const HARD_LIMITS = {
  footprint: 1024, floors: 256, floor_height: 32, corridor_width: 64, room: 256,
  window_spacing: 64, stair: 128, blocks_estimate: 2_000_000,
} as const;

export const CONFIRM_ADVICE =
  "Ask the user whether a build this large is intended before proceeding. Re-call with confirm:true to build it anyway, or reduce the params to the recommended envelope (footprint<=256/side, floors<=64, floor_height<=16, corridor_width<=16, room<=64, window_spacing<=32, stair<=32, blocks_estimate<=300000).";

const WINDOW_MAX_OPENINGS = 32;
const WINDOW_W = 1;
const WINDOW_H = 2;
const OPS_MAX = 256;

const vol = (b: PlanBox): number =>
  (b.max[0] - b.min[0] + 1) * (b.max[1] - b.min[1] + 1) * (b.max[2] - b.min[2] + 1);

const slab = (box: PlanBox, material: string): PlanOp => ({ op: "floor_slab", box, material });

const wall = (from: Vec3, to: Vec3, axis: "x" | "z", height: number, material: string, openings?: PlanOpening[]): PlanOp =>
  ({ op: "wall_run", from, to, axis, height, material, ...(openings && openings.length ? { openings } : {}) });

/** Even window offsets along a wall of `length`, skipping the door span when given. */
function windows(length: number, spacing: number, doorStart = -1, doorW = 0): PlanOpening[] {
  const out: PlanOpening[] = [];
  for (let o = 1; o <= length - 2; o += spacing) {
    if (doorW > 0 && o >= doorStart && o <= doorStart + doorW - 1) continue;
    out.push({ offset: o, width: WINDOW_W, height: WINDOW_H, type: "window" });
  }
  return out;
}

function openingsVolume(openings?: PlanOpening[]): number {
  return (openings ?? []).reduce((n, o) => n + o.width * o.height, 0);
}

function wallVolume(length: number, height: number, openings?: PlanOpening[]): number {
  return length * height - openingsVolume(openings);
}

type StairRect = { x0: number; x1: number; z0: number; z1: number; northRow: boolean; west: boolean };

function stairRect(p: PlanParams, ix0: number, ix1: number, iz0: number, iz1: number): StairRect | null {
  const sc = p.stair_core;
  if (!sc) return null;
  const northRow = sc.position[0] === "n";
  const west = sc.position[1] === "w";
  const x0 = west ? ix0 : ix1 - sc.dx + 1;
  const z0 = northRow ? iz0 : iz1 - sc.dz + 1;
  return { x0, x1: x0 + sc.dx - 1, z0, z1: z0 + sc.dz - 1, northRow, west };
}

function overlaps(r: StairRect, x0: number, x1: number, z0: number, z1: number): boolean {
  return !(x1 < r.x0 || r.x1 < x0 || z1 < r.z0 || r.z1 < z0);
}

const fail = (error: string, suggestions?: Record<string, number | string>): PlanResult =>
  ({ ok: false, code: "fit", error, ...(suggestions ? { suggestions } : {}) });

function hardViolations(p: PlanParams): string[] {
  const out: string[] = [];
  const over = (param: string, value: number, max: number) => {
    if (value > max) out.push(`${param}=${value} (max ${max})`);
  };
  over("footprint.dx", p.footprint.dx, HARD_LIMITS.footprint);
  over("footprint.dz", p.footprint.dz, HARD_LIMITS.footprint);
  over("floors", p.floors, HARD_LIMITS.floors);
  over("floor_height", p.floor_height, HARD_LIMITS.floor_height);
  over("corridor_width", p.corridor_width, HARD_LIMITS.corridor_width);
  over("room.dx", p.room.dx, HARD_LIMITS.room);
  over("room.dz", p.room.dz, HARD_LIMITS.room);
  if (p.window_spacing !== undefined) over("window_spacing", p.window_spacing, HARD_LIMITS.window_spacing);
  if (p.stair_core) {
    over("stair_core.dx", p.stair_core.dx, HARD_LIMITS.stair);
    over("stair_core.dz", p.stair_core.dz, HARD_LIMITS.stair);
  }
  return out;
}

export function computePlan(p: PlanParams): PlanResult {
  const violations = hardViolations(p);
  if (violations.length) {
    return {
      ok: false,
      code: "too_large",
      error: `plan exceeds hard limits: ${violations.join(", ")}; confirm cannot bypass - split the build or reduce the parameters`,
    };
  }
  const confirm = p.confirm === true;
  const spacing = p.window_spacing ?? 3;
  const doorW = p.door?.w ?? 1;
  const doorH = p.door?.h ?? 2;
  const mWall = p.materials.wall;
  const mFloor = p.materials.floor;
  const mCol = p.materials.column ?? mWall;
  const mWin = p.materials.window ?? "minecraft:glass";
  const [ox, oy, oz] = p.origin;
  const { dx, dz } = p.footprint;
  const F = p.floors;
  const FH = p.floor_height;
  const CW = p.corridor_width;
  const rdx = p.room.dx;
  const rdz = p.room.dz;
  const roof = p.roof === true;

  const ix = dx - 2;
  const iz = dz - 2;
  if (ix < 3 || iz < 3) {
    return fail(`footprint ${dx}x${dz} leaves interior ${ix}x${iz}; need at least 5x5`, { footprint_dx: 5, footprint_dz: 5 });
  }
  if (FH < 3) return fail(`floor_height ${FH} must be >= 3 (door/window rows)`, { floor_height: 3 });
  if (doorH > FH) return fail(`door height ${doorH} exceeds floor_height ${FH}`, { floor_height: doorH });
  if (doorW > rdx) return fail(`door width ${doorW} wider than room.dx ${rdx}`, { room_dx: doorW });

  const needZ = CW + 2 * rdz;
  if (iz !== needZ) {
    const sug: Record<string, number | string> = { footprint_dz: needZ + 2 };
    const altRoom = (iz - CW) / 2;
    if (Number.isInteger(altRoom) && altRoom >= 2) sug.room_dz = altRoom;
    if (dz > RECOMMENDED_LIMITS.footprint) sug.compose = "split along z into segments with footprint.dz<=256";
    return fail(
      `interior depth ${iz} must equal corridor_width ${CW} + 2*room.dz ${rdz} = ${needZ}` +
        ` (suggest footprint.dz=${needZ + 2}${sug.room_dz ? ` or room.dz=${sug.room_dz}` : ""})`,
      sug,
    );
  }

  const cols = Math.floor(ix / rdx);
  if (cols < 1) {
    const sug: Record<string, number | string> = { room_dx: ix, footprint_dx: rdx + 2 };
    if (dx > RECOMMENDED_LIMITS.footprint) sug.compose = "split along x into segments with footprint.dx<=256";
    return fail(`interior width ${ix} fits no room of ${rdx}`, sug);
  }
  if (cols > WINDOW_MAX_OPENINGS) {
    const sug: Record<string, number | string> = { room_dx: Math.ceil(ix / WINDOW_MAX_OPENINGS) };
    if (dx > RECOMMENDED_LIMITS.footprint) sug.compose = "split along x into segments with footprint.dx<=256";
    return fail(`interior width ${ix} fits ${cols} rooms; corridor walls allow <= ${WINDOW_MAX_OPENINGS} doors`, sug);
  }

  const doorStart = Math.floor((dx - doorW) / 2);
  const frontWinUpper = windows(dx, spacing);
  const frontWinGround = windows(dx, spacing, doorStart, doorW);
  const sideWin = windows(dz, spacing);
  for (const [name, len, wins] of [["front", dx, frontWinUpper], ["side", dz, sideWin]] as const) {
    if (wins.length > WINDOW_MAX_OPENINGS) {
      const sug: Record<string, number | string> = { window_spacing: Math.ceil((len - 2) / WINDOW_MAX_OPENINGS) };
      if (name === "front" && dx > RECOMMENDED_LIMITS.footprint) sug.compose = "split along x into segments with footprint.dx<=256";
      if (name === "side" && dz > RECOMMENDED_LIMITS.footprint) sug.compose = "split along z into segments with footprint.dz<=256";
      return fail(`${name} wall windows ${wins.length} exceed ${WINDOW_MAX_OPENINGS}`, sug);
    }
  }

  const ix0 = ox + 1;
  const ix1 = ox + dx - 2;
  const iz0 = oz + 1;
  const iz1 = oz + dz - 2;
  const cz0 = oz + 1 + rdz;
  const cz1 = cz0 + CW - 1;

  const sc = p.stair_core;
  if (sc) {
    if (sc.dx > ix) return fail(`stair_core.dx ${sc.dx} exceeds interior width ${ix}`, { stair_dx: ix });
    if (sc.dz > iz) return fail(`stair_core.dz ${sc.dz} exceeds interior depth ${iz}`, { stair_dz: iz });
    if (sc.dz > rdz) {
      return fail(`stair_core.dz ${sc.dz} must fit inside one room row (room.dz ${rdz})`, { stair_dz: rdz });
    }
  }
  const sr = stairRect(p, ix0, ix1, iz0, iz1);

  let skipped = 0;
  const roomExists: boolean[][] = []; // [row][col], row 0 = north
  for (let row = 0; row < 2; row++) {
    const zLo = row === 0 ? iz0 : cz1 + 1;
    const zHi = row === 0 ? cz0 - 1 : iz1;
    roomExists[row] = [];
    for (let i = 0; i < cols; i++) {
      const xLo = ix0 + i * rdx;
      const xHi = xLo + rdx - 1;
      const hit = sr !== null && overlaps(sr, xLo, xHi, zLo, zHi);
      roomExists[row][i] = !hit;
      if (hit) skipped++;
    }
  }
  const roomsPerFloor = 2 * cols - skipped;
  if (roomsPerFloor < 1) return fail("stair_core removes every room slot", { stair_dx: 2, stair_dz: 2 });

  const corridorDoors: PlanOpening[] = [];
  for (let i = 0; i < cols; i++) {
    corridorDoors.push({ offset: i * rdx + Math.floor((rdx - doorW) / 2), width: doorW, height: doorH, type: "door" });
  }
  const frontGround: PlanOpening[] = [...frontWinGround, { offset: doorStart, width: doorW, height: doorH, type: "door" as const }]
    .sort((a, b) => a.offset - b.offset);

  // Analytic block estimate computed BEFORE any op generation or advisory/ops gating.
  let blocksEstimate = 0;
  for (let f = 0; f < F; f++) {
    blocksEstimate += dx * dz;
    blocksEstimate += wallVolume(dx, FH, f === 0 ? frontGround : frontWinUpper);
    blocksEstimate += wallVolume(dx, FH, frontWinUpper);
    blocksEstimate += wallVolume(dz, FH, sideWin);
    blocksEstimate += wallVolume(dz, FH, sideWin);
    blocksEstimate += wallVolume(ix, FH, corridorDoors);
    blocksEstimate += wallVolume(ix, FH, corridorDoors);
    for (let row = 0; row < 2; row++) {
      const zLo = row === 0 ? iz0 : cz1 + 1;
      const zHi = row === 0 ? cz0 - 1 : iz1;
      for (let b = 1; b < cols; b++) {
        const x = ix0 + b * rdx;
        const inStair = sr !== null && sr.northRow === (row === 0) && x >= sr.x0 && x <= sr.x1;
        if (inStair) continue;
        blocksEstimate += wallVolume(zHi - zLo + 1, FH);
      }
    }
    if (sr) {
      blocksEstimate += wallVolume(sr.z1 - sr.z0 + 1, FH);
      const faceZ = sr.northRow ? cz0 - 1 : cz1 + 1;
      const faceAt = sr.northRow ? sr.z1 + 1 : sr.z0 - 1;
      if (faceAt !== faceZ) {
        const stairDoor: PlanOpening[] = [{ offset: Math.floor((sc!.dx - 1) / 2), width: 1, height: doorH, type: "door" }];
        blocksEstimate += wallVolume(sc!.dx, FH, stairDoor);
      }
    }
    blocksEstimate += 4 * FH;
  }
  if (roof) blocksEstimate += dx * dz;

  if (blocksEstimate > HARD_LIMITS.blocks_estimate) {
    return {
      ok: false,
      code: "too_large",
      error: `plan needs ${blocksEstimate} blocks > hard limit ${HARD_LIMITS.blocks_estimate}; confirm cannot bypass - split the build into smaller plans`,
      blocks_estimate: blocksEstimate,
    };
  }

  const beyond: PlanWarning[] = [];
  const warn = (param: string, value: number, recommended: number) => {
    if (value > recommended) beyond.push({ param, value, recommended });
  };
  warn("footprint.dx", dx, RECOMMENDED_LIMITS.footprint);
  warn("footprint.dz", dz, RECOMMENDED_LIMITS.footprint);
  warn("floors", F, RECOMMENDED_LIMITS.floors);
  warn("floor_height", FH, RECOMMENDED_LIMITS.floor_height);
  warn("corridor_width", CW, RECOMMENDED_LIMITS.corridor_width);
  warn("room.dx", rdx, RECOMMENDED_LIMITS.room);
  warn("room.dz", rdz, RECOMMENDED_LIMITS.room);
  if (p.window_spacing !== undefined) warn("window_spacing", spacing, RECOMMENDED_LIMITS.window_spacing);
  if (sc) {
    warn("stair_core.dx", sc.dx, RECOMMENDED_LIMITS.stair);
    warn("stair_core.dz", sc.dz, RECOMMENDED_LIMITS.stair);
  }
  warn("blocks_estimate", blocksEstimate, RECOMMENDED_LIMITS.blocks_estimate);

  if (beyond.length && !confirm) {
    return {
      ok: false,
      code: "needs_confirmation",
      error: "plan exceeds recommended limits; re-call with confirm:true to proceed or reduce the parameters",
      beyond,
      blocks_estimate: blocksEstimate,
      advice: CONFIRM_ADVICE,
    };
  }

  const ops: PlanOp[] = [];
  let blocks = 0;
  const add = (op: PlanOp, n: number) => { ops.push(op); blocks += n; };

  for (let f = 0; f < F; f++) {
    const y = oy + f * FH;
    add(slab({ min: [ox, y, oz], max: [ox + dx - 1, y, oz + dz - 1] }, mFloor), dx * dz);

    const frontOpenings: PlanOpening[] = f === 0 ? frontGround : frontWinUpper;
    add(wall([ox, y, oz], [ox + dx - 1, y, oz], "x", FH, mWall, frontOpenings), wallVolume(dx, FH, frontOpenings));
    add(wall([ox, y, oz + dz - 1], [ox + dx - 1, y, oz + dz - 1], "x", FH, mWall, frontWinUpper), wallVolume(dx, FH, frontWinUpper));
    add(wall([ox, y, oz], [ox, y, oz + dz - 1], "z", FH, mWall, sideWin), wallVolume(dz, FH, sideWin));
    add(wall([ox + dx - 1, y, oz], [ox + dx - 1, y, oz + dz - 1], "z", FH, mWall, sideWin), wallVolume(dz, FH, sideWin));

    add(wall([ix0, y, cz0 - 1], [ix1, y, cz0 - 1], "x", FH, mWall, corridorDoors), wallVolume(ix, FH, corridorDoors));
    add(wall([ix0, y, cz1 + 1], [ix1, y, cz1 + 1], "x", FH, mWall, corridorDoors), wallVolume(ix, FH, corridorDoors));

    for (let row = 0; row < 2; row++) {
      const zLo = row === 0 ? iz0 : cz1 + 1;
      const zHi = row === 0 ? cz0 - 1 : iz1;
      for (let b = 1; b < cols; b++) {
        const x = ix0 + b * rdx;
        const inStair = sr !== null && sr.northRow === (row === 0) && x >= sr.x0 && x <= sr.x1;
        if (inStair) continue;
        add(wall([x, y, zLo], [x, y, zHi], "z", FH, mWall), wallVolume(zHi - zLo + 1, FH));
      }
    }

    if (sr) {
      const faceZ = sr.northRow ? cz0 - 1 : cz1 + 1; // corridor-side wall of the row holding the stair
      const sideX = sr.west ? sr.x1 + 1 : sr.x0 - 1;
      add(wall([sideX, y, sr.z0], [sideX, y, sr.z1], "z", FH, mWall), wallVolume(sr.z1 - sr.z0 + 1, FH));
      const faceAt = sr.northRow ? sr.z1 + 1 : sr.z0 - 1;
      if (faceAt !== faceZ) {
        const stairDoor: PlanOpening[] = [{ offset: Math.floor((sc!.dx - 1) / 2), width: 1, height: doorH, type: "door" }];
        add(wall([sr.x0, y, faceAt], [sr.x1, y, faceAt], "x", FH, mWall, stairDoor), wallVolume(sc!.dx, FH, stairDoor));
      }
    }

    for (const [cx, czz] of [[ox, oz], [ox + dx - 1, oz], [ox, oz + dz - 1], [ox + dx - 1, oz + dz - 1]] as const) {
      add({ op: "fill_box", box: { min: [cx, y, czz], max: [cx, y + FH - 1, czz] }, block: mCol }, FH);
    }
  }

  if (roof) {
    const y = oy + F * FH;
    add(slab({ min: [ox, y, oz], max: [ox + dx - 1, y, oz + dz - 1] }, mFloor), dx * dz);
  }

  const total = ops.length;
  const batches = Math.ceil(total / OPS_MAX);
  const summary: PlanSummary = {
    floors: F,
    floor_height: FH,
    columns_per_row: cols,
    rooms_per_floor: roomsPerFloor,
    total_rooms: roomsPerFloor * F,
    rooms_skipped_for_stair: skipped,
    corridor_width: CW,
    height: F * FH + (roof ? 1 : 0),
    ops_count: total,
    batches,
    blocks_estimate: blocks,
  };
  const warnings = beyond.length ? { warnings: beyond } : {};
  if (total <= OPS_MAX) return { ok: true, ops, summary, ...warnings };
  const ops_batches: PlanOp[][] = [];
  for (let i = 0; i < total; i += OPS_MAX) ops_batches.push(ops.slice(i, i + OPS_MAX));
  return { ok: true, ops_batches, summary, ...warnings };
}

