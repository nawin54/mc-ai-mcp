import { describe, it, expect } from "vitest";
import { opsToMcstructure } from "./mcstructure.js";

// minimal LE NBT reader for roundtrip validation
type Node = { type: number; name: string; value: unknown };
function readTag(b: Buffer, pos: number): [Node, number] {
  const type = b[pos++];
  const nlen = b.readUInt16LE(pos);
  pos += 2;
  const name = b.subarray(pos, pos + nlen).toString("utf8");
  pos += nlen;
  const [value, p2] = readPayload(b, pos, type);
  return [{ type, name, value }, p2];
}
function readPayload(b: Buffer, pos: number, type: number): [unknown, number] {
  switch (type) {
    case 1:
      return [b.readInt8(pos), pos + 1];
    case 3:
      return [b.readInt32LE(pos), pos + 4];
    case 8: {
      const n = b.readUInt16LE(pos);
      return [b.subarray(pos + 2, pos + 2 + n).toString("utf8"), pos + 2 + n];
    }
    case 9: {
      const et = b[pos++];
      const n = b.readInt32LE(pos);
      pos += 4;
      const out: unknown[] = [];
      for (let i = 0; i < n; i++) {
        const [v, p2] = readPayload(b, pos, et);
        out.push(v);
        pos = p2;
      }
      return [out, pos];
    }
    case 10: {
      const out: Record<string, Node> = {};
      for (;;) {
        if (b[pos] === 0) return [out, pos + 1];
        const [child, p2] = readTag(b, pos);
        out[child.name] = child;
        pos = p2;
      }
    }
    default:
      throw new Error("unsupported tag " + type + " @" + pos);
  }
}

const tpl = {
  name: "t",
  bounds: { min: [0, 0, 0] as [number, number, number], max: [1, 1, 1] as [number, number, number] },
  ops: [
    { op: "set_block" as const, x: 0, y: 0, z: 0, block: "minecraft:stone" },
    { op: "set_block" as const, x: 1, y: 0, z: 1, block: "minecraft:gold_block" },
  ],
};

describe("mcstructure writer", () => {
  it("roundtrips structure NBT", () => {
    const buf = opsToMcstructure(tpl);
    const [root, end] = readTag(buf, 0);
    expect(end).toBe(buf.length);
    expect(root.type).toBe(10);
    const rv = root.value as Record<string, Node>;
    expect((rv["format_version"].value as number)).toBe(1);
    expect(rv["size"].value).toEqual([2, 2, 2]);
    const st = rv["structure"].value as Record<string, Node>;
    const layers = st["block_indices"].value as number[][];
    expect(layers).toHaveLength(2);
    expect(layers[0]).toHaveLength(8);
    expect(layers[1].every((v) => v === -1)).toBe(true);
    // index = (x*dy + y)*dz + z -> (0,0,0)=0 ; (1,0,1)= (1*2+0)*2+1 = 5
    expect(layers[0][0]).toBe(0);
    expect(layers[0][5]).toBe(1);
    expect(layers[0][1]).toBe(-1);
    const pal = st["palette"].value as Record<string, Node>;
    const def = pal["default"].value as Record<string, Node>;
    const bp = def["block_palette"].value as Record<string, Node>[];
    expect(bp.map((e) => (e as unknown as Record<string, Node>)["name"].value)).toEqual([
      "minecraft:stone",
      "minecraft:gold_block",
    ]);
    expect((st["entities"].value as unknown[]).length).toBe(0);
    expect(rv["structure_world_origin"].value).toEqual([0, 0, 0]);
  });
});
