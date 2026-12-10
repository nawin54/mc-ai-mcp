/**
 * Sugar ops compile server-side to a fill_box(+holes) payload before enqueue,
 * so adapters only ever execute the base op IR. Semantics are kept 1:1 with
 * the Java ToolRouter (mcai.core.control.ToolRouter#compileSugar).
 */
export type Vec3 = [number, number, number];
export type SugarBox = { min: Vec3; max: Vec3 };

export type CompiledFill = { ok: true; box: SugarBox; block: string; holes?: SugarBox[] };
export type CompileResult = CompiledFill | { ok: false; error: string };

const span = (a: number, b: number): [number, number] => (a <= b ? [a, b] : [b, a]);

export function compileWallRun(v: any): CompileResult {
  const from: Vec3 = v.from;
  const to: Vec3 | undefined = v.to;
  if (!to) return { ok: false, error: "wall_run requires to [x,y,z]" };
  const axis: "x" | "z" = v.axis;
  const ai = axis === "x" ? 0 : 2;
  const pi = axis === "x" ? 2 : 0;
  const fy = from[1];
  if (fy !== to[1]) return { ok: false, error: "wall_run from/to must share the same base y" };
  if (from[pi] !== to[pi]) return { ok: false, error: `wall_run to must run along the ${axis} axis` };
  const [lo, hi] = span(from[ai], to[ai]);
  const length = hi - lo + 1;
  const perp = from[pi];
  const height: number = v.height;
  const dir = to[ai] >= from[ai] ? 1 : -1;
  const holes: SugarBox[] = [];
  for (const o of v.openings ?? []) {
    if (o.offset < 0 || o.width < 1 || o.offset + o.width > length) return { ok: false, error: "opening outside wall run" };
    if (o.type === "door" && o.height > height) return { ok: false, error: "door is taller than the wall" };
    if (o.type === "window" && o.height + 1 > height) return { ok: false, error: "window is taller than the wall" };
    const s0 = from[ai] + dir * o.offset;
    const s1 = s0 + dir * (o.width - 1);
    const [hlo, hhi] = span(s0, s1);
    const y0 = fy + (o.type === "door" ? 0 : 1);
    const y1 = y0 + o.height - 1;
    holes.push(axis === "x"
      ? { min: [hlo, y0, perp], max: [hhi, y1, perp] }
      : { min: [perp, y0, hlo], max: [perp, y1, hhi] });
  }
  const box: SugarBox = axis === "x"
    ? { min: [lo, fy, perp], max: [hi, fy + height - 1, perp] }
    : { min: [perp, fy, lo], max: [perp, fy + height - 1, hi] };
  return { ok: true, box, block: v.material, ...(holes.length ? { holes } : {}) };
}

export function compileFloorSlab(v: any): CompileResult {
  const b: SugarBox = v.box;
  const thickness: number = v.thickness ?? 1;
  for (let i = 0; i < 3; i++) {
    if (b.min[i] > b.max[i]) return { ok: false, error: "floor_slab box is inverted" };
  }
  return {
    ok: true,
    box: {
      min: [b.min[0], b.min[1] - thickness + 1, b.min[2]],
      max: [b.max[0], b.min[1], b.max[2]],
    },
    block: v.material,
  };
}

export function compileSugar(name: string, v: any): CompileResult {
  if (name === "wall_run") return compileWallRun(v);
  if (name === "floor_slab") return compileFloorSlab(v);
  return { ok: false, error: `not a sugar op: ${name}` };
}
