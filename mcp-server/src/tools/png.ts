// Height-shaded top-down PNG renderer (pure Node, zlib + minimal PNG chunks).
// Mirrors mcai.core.mcp.TopdownPng so broker adapters get the same preview.
import zlib from "node:zlib";

const SCALE = 8;
/** Longest-side pixel cap used when the caller does not pass max_size. */
export const DEFAULT_MAX_SIZE = 512;
export const MIN_MAX_SIZE = 32;
export const MAX_MAX_SIZE = 1024;

export interface HeightPng {
  png: Buffer;
  width: number;
  height: number;
  naturalWidth: number;
  naturalHeight: number;
  downsampled: boolean;
}

let crcTable: number[] | null = null;
function crc32(buf: Buffer): number {
  if (!crcTable) {
    crcTable = [];
    for (let n = 0; n < 256; n++) {
      let c = n;
      for (let k = 0; k < 8; k++) c = c & 1 ? 0xedb88320 ^ (c >>> 1) : c >>> 1;
      crcTable[n] = c >>> 0;
    }
  }
  let crc = 0xffffffff;
  for (const b of buf) crc = crcTable[(crc ^ b) & 0xff] ^ (crc >>> 8);
  return (crc ^ 0xffffffff) >>> 0;
}

function chunk(type: string, data: Buffer): Buffer {
  const len = Buffer.alloc(4);
  len.writeUInt32BE(data.length);
  const body = Buffer.concat([Buffer.from(type, "ascii"), data]);
  const crc = Buffer.alloc(4);
  crc.writeUInt32BE(crc32(body));
  return Buffer.concat([len, body, crc]);
}

function shade(t: number): [number, number, number] {
  if (t < 0.5) {
    const u = t * 2;
    return [Math.round(30 * (1 - u) + 70 * u), Math.round(90 * (1 - u) + 160 * u), Math.round(200 * (1 - u) + 90 * u)];
  }
  const u = (t - 0.5) * 2;
  return [Math.round(70 * (1 - u) + 225 * u), Math.round(160 * (1 - u) + 215 * u), Math.round(90 * (1 - u) + 200 * u)];
}

export function renderHeightPng(lines: string[]): Buffer {
  return renderHeightPngWithMeta(lines).png;
}

/** Nearest-neighbour downsample to at most maxSize px on the longest side; maxSize<=0 means no cap. */
export function renderHeightPngWithMeta(lines: string[], maxSize = DEFAULT_MAX_SIZE): HeightPng {
  const rows = lines.length;
  const cols = rows ? lines[0].length / 2 : 0;
  if (!cols) throw new Error("empty heightmap");
  const h: number[][] = lines.map((line) =>
    Array.from({ length: cols }, (_, x) => parseInt(line.slice(x * 2, x * 2 + 2), 36)),
  );
  const flat = h.flat();
  const min = Math.min(...flat);
  const max = Math.max(...flat);
  const range = Math.max(1, max - min);
  const naturalW = cols * SCALE, naturalH = rows * SCALE;
  let w = naturalW, hgt = naturalH, downsampled = false;
  if (maxSize > 0 && Math.max(naturalW, naturalH) > maxSize) {
    if (naturalW >= naturalH) {
      w = maxSize;
      hgt = Math.max(1, Math.round((naturalH * maxSize) / naturalW));
    } else {
      hgt = maxSize;
      w = Math.max(1, Math.round((naturalW * maxSize) / naturalH));
    }
    downsampled = true;
  }
  const raw = Buffer.alloc(hgt * (1 + w * 3));
  let p = 0;
  for (let ty = 0; ty < hgt; ty++) {
    raw[p++] = 0;
    const srcY = Math.floor((ty * naturalH) / hgt);
    const z = Math.floor(srcY / SCALE);
    const py = srcY % SCALE;
    for (let tx = 0; tx < w; tx++) {
      const srcX = Math.floor((tx * naturalW) / w);
      const x = Math.floor(srcX / SCALE);
      const px = srcX % SCALE;
      const t = (h[z][x] - min) / range;
      let [r, g, b] = shade(t);
      if (py === 0) { r = (r * 3) >> 2; g = (g * 3) >> 2; b = (b * 3) >> 2; }
      if (px === 0) { r = (r * 3) >> 2; g = (g * 3) >> 2; b = (b * 3) >> 2; }
      raw[p++] = r; raw[p++] = g; raw[p++] = b;
    }
  }
  const ihdr = Buffer.alloc(13);
  ihdr.writeUInt32BE(w, 0);
  ihdr.writeUInt32BE(hgt, 4);
  ihdr[8] = 8; ihdr[9] = 2; ihdr[10] = 0; ihdr[11] = 0; ihdr[12] = 0;
  const png = Buffer.concat([
    Buffer.from([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]),
    chunk("IHDR", ihdr),
    chunk("IDAT", zlib.deflateSync(raw)),
    chunk("IEND", Buffer.alloc(0)),
  ]);
  return { png, width: w, height: hgt, naturalWidth: naturalW, naturalHeight: naturalH, downsampled };
}
