import { describe, it, expect } from "vitest";
import zlib from "node:zlib";
import { DEFAULT_MAX_SIZE, renderHeightPng, renderHeightPngWithMeta } from "./png.js";

function map(rows: number, cols: number): string[] {
  return Array.from({ length: rows }, (_, z) =>
    Array.from({ length: cols }, (_, x) => (70 + ((x + z) % 5)).toString(36).padStart(2, "0")).join(""),
  );
}

describe("renderHeightPng", () => {
  it("emits a valid RGB PNG", () => {
    const lines = [
      "01" + "02",
      "03" + "04",
    ];
    const png = renderHeightPng(lines);
    expect(png.subarray(0, 4).toString("hex")).toBe("89504e47");
    const width = png.readUInt32BE(16);
    const height = png.readUInt32BE(20);
    expect(width).toBe(2 * 8);
    expect(height).toBe(2 * 8);
    // locate IDAT and inflate to verify scanline size (h * (1 + w*3))
    const idatLen = png.readUInt32BE(8 + 12 + 13 + 4); // header+IHDR chunk then IDAT len
    const idat = png.subarray(8 + 12 + 13 + 8, 8 + 12 + 13 + 8 + idatLen);
    const raw = zlib.inflateSync(idat);
    expect(raw.length).toBe(height * (1 + width * 3));
  });

  it("leaves small regions unchanged and reports metadata", () => {
    const meta = renderHeightPngWithMeta(map(16, 16));
    expect(meta.width).toBe(16 * 8);
    expect(meta.height).toBe(16 * 8);
    expect(meta.naturalWidth).toBe(16 * 8);
    expect(meta.naturalHeight).toBe(16 * 8);
    expect(meta.downsampled).toBe(false);
    expect(meta.png.readUInt32BE(16)).toBe(meta.width);
    expect(meta.png.readUInt32BE(20)).toBe(meta.height);
  });

  it("caps oversized regions to DEFAULT_MAX_SIZE on the longest side", () => {
    expect(DEFAULT_MAX_SIZE).toBe(512);
    const meta = renderHeightPngWithMeta(map(80, 80));
    expect(meta.naturalWidth).toBe(640);
    expect(meta.naturalHeight).toBe(640);
    expect(meta.width).toBe(512);
    expect(meta.height).toBe(512);
    expect(meta.downsampled).toBe(true);
    expect(meta.png.readUInt32BE(16)).toBe(512);
    expect(meta.png.readUInt32BE(20)).toBe(512);
    const idatLen = meta.png.readUInt32BE(8 + 12 + 13 + 4);
    const idat = meta.png.subarray(8 + 12 + 13 + 8, 8 + 12 + 13 + 8 + idatLen);
    expect(zlib.inflateSync(idat).length).toBe(512 * (1 + 512 * 3));
  });

  it("preserves aspect ratio with an explicit maxSize", () => {
    const wide = renderHeightPngWithMeta(map(10, 20), 100);
    expect([wide.naturalWidth, wide.naturalHeight]).toEqual([160, 80]);
    expect([wide.width, wide.height]).toEqual([100, 50]);

    const tall = renderHeightPngWithMeta(map(20, 10), 100);
    expect([tall.naturalWidth, tall.naturalHeight]).toEqual([80, 160]);
    expect([tall.width, tall.height]).toEqual([50, 100]);
  });

  it("treats non-positive maxSize as no cap", () => {
    const meta = renderHeightPngWithMeta(map(80, 80), 0);
    expect(meta.width).toBe(640);
    expect(meta.height).toBe(640);
    expect(meta.downsampled).toBe(false);
  });
});
