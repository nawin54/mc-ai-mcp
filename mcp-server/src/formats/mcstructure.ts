// .mcstructure writer: portable Op IR (set_block ops) -> Bedrock structure NBT.
// Bedrock structures are plain little-endian NBT (u16 string lengths, i32 list counts).

export type SetBlockOp = { op: "set_block"; x: number; y: number; z: number; block: string };
export type PortableTemplate = {
  name: string;
  bounds: { min: [number, number, number]; max: [number, number, number] };
  ops: SetBlockOp[];
};

const BLOCK_VERSION = 17879555; // 1.20.50-era block palette version; the game upgrades states on import

const BEDROCK_BLOCK_MAP: Record<string, string> = {
  "minecraft:terracotta": "minecraft:hardened_clay",
  "minecraft:grass_block": "minecraft:grass_block",
};

export function bedrockBlockId(javaId: string): string {
  return BEDROCK_BLOCK_MAP[javaId] ?? javaId;
}

class LeWriter {
  private parts: number[] = [];
  u8(v: number) {
    this.parts.push(v & 0xff);
  }
  u16(v: number) {
    this.parts.push(v & 0xff, (v >> 8) & 0xff);
  }
  i32(v: number) {
    this.u16(v & 0xffff);
    this.u16((v >>> 16) & 0xffff);
  }
  str(s: string) {
    const b = Buffer.from(s, "utf8");
    this.u16(b.length);
    for (const c of b) this.parts.push(c);
  }
  buf(): Buffer {
    return Buffer.from(this.parts);
  }
}

const T_BYTE = 1, T_INT = 3, T_STRING = 8, T_LIST = 9, T_COMPOUND = 10;

function tagHeader(w: LeWriter, type: number, name: string) {
  w.u8(type);
  w.str(name);
}

function intTag(w: LeWriter, name: string, v: number) {
  tagHeader(w, T_INT, name);
  w.i32(v);
}

function stringTag(w: LeWriter, name: string, v: string) {
  tagHeader(w, T_STRING, name);
  w.str(v);
}

function listHeader(w: LeWriter, name: string, elemType: number, count: number) {
  tagHeader(w, T_LIST, name);
  w.u8(elemType);
  w.i32(count);
}

function emptyCompound(w: LeWriter, name: string) {
  tagHeader(w, T_COMPOUND, name);
  w.u8(0); // TAG_End
}

export function opsToMcstructure(tpl: PortableTemplate): Buffer {
  const [minX, minY, minZ] = tpl.bounds.min;
  const [maxX, maxY, maxZ] = tpl.bounds.max;
  const dx = maxX - minX + 1, dy = maxY - minY + 1, dz = maxZ - minZ + 1;
  const volume = dx * dy * dz;

  const palette: { id: string; index: number }[] = [];
  const paletteIndex = new Map<string, number>();
  const indices = new Int32Array(volume).fill(-1);

  for (const op of tpl.ops) {
    if (op.op !== "set_block") continue;
    const x = op.x - minX, y = op.y - minY, z = op.z - minZ;
    if (x < 0 || y < 0 || z < 0 || x >= dx || y >= dy || z >= dz) {
      throw new Error(`op out of bounds: (${op.x},${op.y},${op.z}) vs ${dx}x${dy}x${dz}`);
    }
    const id = bedrockBlockId(op.block);
    let pi = paletteIndex.get(id);
    if (pi === undefined) {
      pi = palette.length;
      palette.push({ id, index: pi });
      paletteIndex.set(id, pi);
    }
    indices[(x * dy + y) * dz + z] = pi;
  }

  const w = new LeWriter();
  tagHeader(w, T_COMPOUND, "");

  intTag(w, "format_version", 1);

  listHeader(w, "size", T_INT, 3);
  w.i32(dx);
  w.i32(dy);
  w.i32(dz);

  tagHeader(w, T_COMPOUND, "structure");

  listHeader(w, "block_indices", T_LIST, 2);
  // layer 0 (blocks)
  w.u8(T_INT);
  w.i32(volume);
  for (let i = 0; i < volume; i++) w.i32(indices[i]);
  // layer 1 (waterlogged etc.) — all air
  w.u8(T_INT);
  w.i32(volume);
  for (let i = 0; i < volume; i++) w.i32(-1);

  listHeader(w, "entities", T_COMPOUND, 0);

  tagHeader(w, T_COMPOUND, "palette");
  tagHeader(w, T_COMPOUND, "default");
  listHeader(w, "block_palette", T_COMPOUND, palette.length);
  for (const p of palette) {
    // list elements carry no tag header/name - just the compound payload
    stringTag(w, "name", p.id);
    emptyCompound(w, "states");
    intTag(w, "version", BLOCK_VERSION);
    w.u8(0); // end of palette entry compound
  }
  w.u8(0); // end palette.default
  // block_position_data is a structure-level map of per-block NBT (optional)
  emptyCompound(w, "block_position_data");
  w.u8(0); // end palette
  w.u8(0); // end structure

  listHeader(w, "structure_world_origin", T_INT, 3);
  w.i32(0);
  w.i32(0);
  w.i32(0);

  w.u8(0); // end root compound
  return w.buf();
}
