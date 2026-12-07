import { describe, it, expect } from "vitest";
import zlib from "node:zlib";
import { renderHeightPng } from "./png.js";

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
});
