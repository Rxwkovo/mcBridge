import assert from "node:assert/strict";
import { test } from "node:test";
import { deflateSync } from "node:zlib";

import {
  decodePng,
  drawMarks,
  encodePng,
  MAX_MARK_COORD,
  MAX_MARK_ID,
  MAX_PNG_DIMENSION,
  pngSize,
  type Mark,
} from "../src/marks.js";

function raster(width: number, height: number): { width: number; height: number; data: Buffer } {
  const data = Buffer.alloc(width * height * 4);
  for (let i = 0; i < width * height; i++) {
    data[i * 4] = (i * 7) & 255;
    data[i * 4 + 1] = (i * 13) & 255;
    data[i * 4 + 2] = (i * 29) & 255;
    data[i * 4 + 3] = 255;
  }
  return { width, height, data };
}

/** A PNG written with every filter type in turn, RGB (like the game's screenshots, without alpha). */
function filteredRgbPng(r: { width: number; height: number; data: Buffer }): Buffer {
  const bpp = 3;
  const stride = r.width * bpp;
  const rows: Buffer[] = [];
  let prev = Buffer.alloc(stride);
  for (let y = 0; y < r.height; y++) {
    const line = Buffer.alloc(stride);
    for (let x = 0; x < r.width; x++) r.data.copy(line, x * 3, (y * r.width + x) * 4, (y * r.width + x) * 4 + 3);
    const filter = y % 5;
    const out = Buffer.alloc(stride + 1);
    out[0] = filter;
    for (let i = 0; i < stride; i++) {
      const a = i >= bpp ? line[i - bpp]! : 0;
      const b = prev[i]!;
      const c = i >= bpp ? prev[i - bpp]! : 0;
      let pred = 0;
      if (filter === 1) pred = a;
      else if (filter === 2) pred = b;
      else if (filter === 3) pred = (a + b) >> 1;
      else if (filter === 4) {
        const p = a + b - c;
        const pa = Math.abs(p - a);
        const pb = Math.abs(p - b);
        const pc = Math.abs(p - c);
        pred = pa <= pb && pa <= pc ? a : pb <= pc ? b : c;
      }
      out[i + 1] = (line[i]! - pred) & 255;
    }
    rows.push(out);
    prev = line;
  }
  const png = encodePng(r);
  // Swap the IDAT for the filtered RGB data, and the colour type for RGB.
  const ihdr = Buffer.from(png.subarray(8, 8 + 25));
  ihdr[8 + 9] = 2;
  const body = deflateSync(Buffer.concat(rows));
  const chunk = (type: string, data: Buffer) => {
    const len = Buffer.alloc(4);
    len.writeUInt32BE(data.length);
    return Buffer.concat([len, Buffer.from(type), data, Buffer.alloc(4)]); // CRC is not checked by the decoder
  };
  return Buffer.concat([png.subarray(0, 8), chunk("IHDR", ihdr.subarray(8, 21)), chunk("IDAT", body), chunk("IEND", Buffer.alloc(0))]);
}

test("decode undoes every PNG filter and the encoder round-trips", () => {
  const r = raster(23, 17);
  assert.deepEqual(decodePng(encodePng(r)).data, r.data);
  assert.deepEqual(decodePng(filteredRgbPng(r)).data, r.data);
});

test("marks are drawn where they are asked for, the rest of the image stays", () => {
  const r = raster(540, 300);
  const png = drawMarks(encodePng(r), [{ id: 3, x: 100, y: 100 }]);
  const out = decodePng(png);
  assert.equal(out.width, 540);
  const px = (x: number, y: number) => [...out.data.subarray((y * 540 + x) * 4, (y * 540 + x) * 4 + 3)];
  // The label box (red with white text and outline) covers the centre area...
  const centre = px(100, 100);
  assert.ok(String(centre) === "200,30,30" || String(centre) === "255,255,255", `centre is ${centre}`);
  // ...and a far pixel is untouched.
  assert.deepEqual(px(400, 250), [...r.data.subarray((250 * 540 + 400) * 4, (250 * 540 + 400) * 4 + 3)]);
});

test("marks at the edge are clipped instead of failing", () => {
  const png = drawMarks(encodePng(raster(64, 48)), [{ id: 12, x: 0, y: 0 }, { id: 7, x: 63, y: 47 }, { id: 99, x: -50, y: 900 }]);
  assert.equal(decodePng(png).height, 48);
});

test("pngSize reads the header only", () => {
  assert.deepEqual(pngSize(encodePng(raster(31, 9))), { width: 31, height: 9 });
});

function buildRawPng(width: number, height: number, idatBody: Buffer): Buffer {
  const sig = Buffer.from([0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a]);
  const chunk = (type: string, data: Buffer) => {
    const len = Buffer.alloc(4);
    len.writeUInt32BE(data.length);
    return Buffer.concat([len, Buffer.from(type, "ascii"), data, Buffer.alloc(4)]);
  };
  const ihdr = Buffer.alloc(13);
  ihdr.writeUInt32BE(width >>> 0, 0);
  ihdr.writeUInt32BE(height >>> 0, 4);
  ihdr[8] = 8;
  ihdr[9] = 6;
  return Buffer.concat([sig, chunk("IHDR", ihdr), chunk("IDAT", idatBody), chunk("IEND", Buffer.alloc(0))]);
}

test("rejects truncated PNGs, oversized dimensions, and inflated-byte bombs", () => {
  assert.throws(() => pngSize(Buffer.from([0x89, 0x50, 0x4e, 0x47])), /not a PNG/);
  assert.throws(() => decodePng(Buffer.from([0x89, 0x50, 0x4e, 0x47])), /not a PNG/);

  // Zero dimension and dimension > MAX_PNG_DIMENSION
  assert.throws(() => pngSize(buildRawPng(0, 10, Buffer.alloc(0))), /out of bounds/);
  assert.throws(() => pngSize(buildRawPng(MAX_PNG_DIMENSION + 1, 1, Buffer.alloc(0))), /out of bounds/);
  // Total decoded bytes > 64 MiB budget (8192 x 4096 x 4 = 128 MiB)
  assert.throws(() => pngSize(buildRawPng(8192, 4096, Buffer.alloc(0))), /budget/);
  assert.throws(() => decodePng(buildRawPng(8192, 4096, deflateSync(Buffer.alloc(10)))), /budget/);

  // Decompression bomb: 1x1 image whose IDAT inflates to more bytes than expected (1 * (4 + 1) = 5 bytes).
  const bombIdat = deflateSync(Buffer.alloc(1024 * 1024));
  assert.throws(() => decodePng(buildRawPng(1, 1, bombIdat)), /maxOutputLength|buffer|invalid/i);

  // Truncated chunk length exceeding buffer
  const base = encodePng(raster(4, 4));
  const truncated = Buffer.from(base);
  truncated.writeUInt32BE(0x100000, 33); // corrupt IDAT chunk length
  assert.throws(() => decodePng(truncated), /truncated/);
});

test("drawMarks rejects invalid mark IDs and out-of-bounds coordinates without crashing", () => {
  const png = encodePng(raster(32, 32));
  for (const badId of [-1, 1.5, Number.NaN, Number.POSITIVE_INFINITY, MAX_MARK_ID + 1, "3" as unknown as number]) {
    assert.throws(() => drawMarks(png, [{ id: badId, x: 10, y: 10 }]), /invalid mark id/);
  }
  for (const badCoord of [
    { id: 1, x: Number.NaN, y: 10 },
    { id: 1, x: 10, y: Number.POSITIVE_INFINITY },
    { id: 1, x: MAX_MARK_COORD + 1, y: 10 },
    { id: 1, x: 10, y: -MAX_MARK_COORD - 1 },
    { id: 1, x: "10" as unknown as number, y: 10 },
  ] satisfies Mark[]) {
    assert.throws(() => drawMarks(png, [badCoord]), /invalid mark coordinates/);
  }
});
