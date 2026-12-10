export const CHUNK_BLOCKS = 2048;

export type Box = { min: [number, number, number]; max: [number, number, number] };

function volume(b: { min: number[]; max: number[] }): number {
  return (b.max[0] - b.min[0] + 1) * (b.max[1] - b.min[1] + 1) * (b.max[2] - b.min[2] + 1);
}

/** Splits an inclusive box into sub-boxes of at most chunkBlocks; order x,y,z with z fastest. */
export function splitBox(min: [number, number, number], max: [number, number, number], chunkBlocks = CHUNK_BLOCKS): Box[] {
  const [minX, minY, minZ] = min;
  const [maxX, maxY, maxZ] = max;
  const dy = maxY - minY + 1;
  const dz = maxZ - minZ + 1;
  const slice = dy * dz;
  const takeX = slice > chunkBlocks ? 1 : Math.max(1, Math.floor(chunkBlocks / slice));
  const out: Box[] = [];
  for (let x0 = minX; x0 <= maxX; x0 += takeX) {
    const x1 = Math.min(maxX, x0 + takeX - 1);
    const spanX = x1 - x0 + 1;
    const perX = spanX * dy * dz;
    if (perX <= chunkBlocks) {
      out.push({ min: [x0, minY, minZ], max: [x1, maxY, maxZ] });
      continue;
    }
    if (dz <= chunkBlocks) {
      const takeY = Math.max(1, Math.floor(chunkBlocks / (spanX * dz)));
      for (let y0 = minY; y0 <= maxY; y0 += takeY) {
        const y1 = Math.min(maxY, y0 + takeY - 1);
        out.push({ min: [x0, y0, minZ], max: [x1, y1, maxZ] });
      }
    } else {
      for (let y0 = minY; y0 <= maxY; y0++) {
        for (let z0 = minZ; z0 <= maxZ; z0 += chunkBlocks) {
          const z1 = Math.min(maxZ, z0 + chunkBlocks - 1);
          out.push({ min: [x0, y0, z0], max: [x1, y0, z1] });
        }
      }
    }
  }
  return out;
}

/** Chunked payloads for fill_box / replace_blocks / clone_region; other tools pass through untouched. */
export function chunkPayload(name: string, value: any): any[] {
  if (name !== "fill_box" && name !== "replace_blocks" && name !== "clone_region") return [value];
  const b: Box = name === "clone_region" ? value.src : value.box;
  if (volume(b) <= CHUNK_BLOCKS) return [value];
  return splitBox(b.min, b.max).map((box) => {
    const p: any = { ...value, [name === "clone_region" ? "src" : "box"]: box };
    if (name === "clone_region") {
      p.dst = [
        value.dst[0] + (box.min[0] - b.min[0]),
        value.dst[1] + (box.min[1] - b.min[1]),
        value.dst[2] + (box.min[2] - b.min[2]),
      ];
    }
    if (name === "fill_box" && Array.isArray(value.holes) && value.holes.length > 0) {
      const clipped: Box[] = [];
      for (const h of value.holes) {
        const min: [number, number, number] = [
          Math.max(h.min[0], box.min[0]), Math.max(h.min[1], box.min[1]), Math.max(h.min[2], box.min[2]),
        ];
        const max: [number, number, number] = [
          Math.min(h.max[0], box.max[0]), Math.min(h.max[1], box.max[1]), Math.min(h.max[2], box.max[2]),
        ];
        if (min[0] <= max[0] && min[1] <= max[1] && min[2] <= max[2]) clipped.push({ min, max });
      }
      if (clipped.length > 0) p.holes = clipped;
      else delete p.holes;
    }
    return p;
  });
}
