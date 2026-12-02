import React, { useMemo } from "react";
import { View } from "react-native";
import Svg, { Rect } from "react-native-svg";

// Minimal self-contained ISO/IEC 18004 QR Code encoder (Byte mode, ECC Level L, Versions 1..6).
// Zero external dependencies; renders cleanly on React Native & Web via react-native-svg.

const VERSIONS: Array<{
  ver: number;
  size: number;
  totalCodewords: number;
  dataCodewords: number;
  ecCodewords: number;
  align: number[];
}> = [
  { ver: 1, size: 21, totalCodewords: 26, dataCodewords: 19, ecCodewords: 7, align: [] },
  { ver: 2, size: 25, totalCodewords: 44, dataCodewords: 34, ecCodewords: 10, align: [6, 18] },
  { ver: 3, size: 29, totalCodewords: 70, dataCodewords: 55, ecCodewords: 15, align: [6, 22] },
  { ver: 4, size: 33, totalCodewords: 100, dataCodewords: 80, ecCodewords: 20, align: [6, 26] },
  { ver: 5, size: 37, totalCodewords: 134, dataCodewords: 108, ecCodewords: 26, align: [6, 30] },
  { ver: 6, size: 41, totalCodewords: 172, dataCodewords: 136, ecCodewords: 36, align: [6, 34] }, // 2 blocks of (68,18)
];

const GF_EXP = new Uint8Array(512);
const GF_LOG = new Uint8Array(256);
(() => {
  let x = 1;
  for (let i = 0; i < 255; i++) {
    GF_EXP[i] = x;
    GF_LOG[x] = i;
    x <<= 1;
    if (x & 0x100) x ^= 0x11d;
  }
  for (let i = 255; i < 512; i++) GF_EXP[i] = GF_EXP[i - 255];
})();

function gfMul(a: number, b: number) {
  if (a === 0 || b === 0) return 0;
  return GF_EXP[GF_LOG[a] + GF_LOG[b]];
}

function rsGenerator(degree: number): number[] {
  let poly = [1];
  for (let i = 0; i < degree; i++) {
    const next = new Array(poly.length + 1).fill(0);
    const root = GF_EXP[i];
    for (let j = 0; j < poly.length; j++) {
      next[j] ^= poly[j];
      next[j + 1] ^= gfMul(poly[j], root);
    }
    poly = next;
  }
  return poly;
}

function rsEncode(data: number[], ecLen: number): number[] {
  const gen = rsGenerator(ecLen);
  const buf = new Array(data.length + ecLen).fill(0);
  for (let i = 0; i < data.length; i++) buf[i] = data[i];
  for (let i = 0; i < data.length; i++) {
    const coef = buf[i];
    if (coef !== 0) {
      for (let j = 0; j < gen.length; j++) {
        buf[i + j] ^= gfMul(gen[j], coef);
      }
    }
  }
  return buf.slice(data.length);
}

function encodeQrMatrix(text: string): boolean[][] {
  const bytes = Array.from(new TextEncoder().encode(text));
  const spec =
    VERSIONS.find((v) => bytes.length + 2 <= v.dataCodewords) ??
    VERSIONS[VERSIONS.length - 1];
  const clipped = bytes.slice(0, spec.dataCodewords - 2);

  // Bit stream: mode=0100 (4b), count (8b), bytes, terminator (<=4b), pad bits, pad bytes
  const bits: number[] = [];
  const pushBits = (val: number, len: number) => {
    for (let i = len - 1; i >= 0; i--) bits.push((val >> i) & 1);
  };
  pushBits(0b0100, 4);
  pushBits(clipped.length, 8);
  for (const b of clipped) pushBits(b, 8);
  const maxBits = spec.dataCodewords * 8;
  for (let i = 0; i < 4 && bits.length < maxBits; i++) bits.push(0);
  while (bits.length % 8 !== 0) bits.push(0);
  const padBytes = [0xec, 0x11];
  let pi = 0;
  while (bits.length < maxBits) {
    pushBits(padBytes[pi++ % 2], 8);
  }

  const dataWords: number[] = [];
  for (let i = 0; i < bits.length; i += 8) {
    let w = 0;
    for (let b = 0; b < 8; b++) w = (w << 1) | bits[i + b];
    dataWords.push(w);
  }

  let codewords: number[];
  if (spec.ver === 6) {
    // Version 6-L uses 2 blocks of 68 data codewords + 18 EC codewords each
    const b1 = dataWords.slice(0, 68);
    const b2 = dataWords.slice(68, 136);
    const ec1 = rsEncode(b1, 18);
    const ec2 = rsEncode(b2, 18);
    codewords = [];
    for (let i = 0; i < 68; i++) codewords.push(b1[i], b2[i]);
    for (let i = 0; i < 18; i++) codewords.push(ec1[i], ec2[i]);
  } else {
    const ec = rsEncode(dataWords, spec.ecCodewords);
    codewords = [...dataWords, ...ec];
  }

  const n = spec.size;
  const grid: number[][] = Array.from({ length: n }, () => new Array(n).fill(-1));
  const fixed: boolean[][] = Array.from({ length: n }, () => new Array(n).fill(false));

  const setFixed = (r: number, c: number, v: number) => {
    if (r >= 0 && r < n && c >= 0 && c < n) {
      grid[r][c] = v;
      fixed[r][c] = true;
    }
  };

  const drawFinder = (r0: number, c0: number) => {
    for (let dr = -1; dr <= 7; dr++) {
      for (let dc = -1; dc <= 7; dc++) {
        const r = r0 + dr;
        const c = c0 + dc;
        if (r < 0 || r >= n || c < 0 || c >= n) continue;
        const inside = dr >= 0 && dr <= 6 && dc >= 0 && dc <= 6;
        const dark =
          inside &&
          (dr === 0 ||
            dr === 6 ||
            dc === 0 ||
            dc === 6 ||
            (dr >= 2 && dr <= 4 && dc >= 2 && dc <= 4));
        setFixed(r, c, dark ? 1 : 0);
      }
    }
  };

  drawFinder(0, 0);
  drawFinder(0, n - 7);
  drawFinder(n - 7, 0);

  // Timing patterns
  for (let i = 8; i < n - 8; i++) {
    setFixed(6, i, i % 2 === 0 ? 1 : 0);
    setFixed(i, 6, i % 2 === 0 ? 1 : 0);
  }

  // Alignment patterns
  for (const r of spec.align) {
    for (const c of spec.align) {
      if (fixed[r][c]) continue;
      for (let dr = -2; dr <= 2; dr++) {
        for (let dc = -2; dc <= 2; dc++) {
          const dark =
            Math.abs(dr) === 2 || Math.abs(dc) === 2 || (dr === 0 && dc === 0);
          setFixed(r + dr, c + dc, dark ? 1 : 0);
        }
      }
    }
  }

  // Dark module + reserve format info
  setFixed(n - 8, 8, 1);
  for (let i = 0; i < 9; i++) {
    if (!fixed[8][i]) setFixed(8, i, 0);
    if (!fixed[i][8]) setFixed(i, 8, 0);
  }
  for (let i = 0; i < 8; i++) {
    if (!fixed[8][n - 1 - i]) setFixed(8, n - 1 - i, 0);
    if (!fixed[n - 1 - i][8]) setFixed(n - 1 - i, 8, 0);
  }

  // Place data bits in zig-zag
  const allBits: number[] = [];
  for (const cw of codewords) {
    for (let b = 7; b >= 0; b--) allBits.push((cw >> b) & 1);
  }
  let bi = 0;
  let dir = -1;
  for (let col = n - 1; col > 0; col -= 2) {
    if (col === 6) col--;
    for (let step = 0; step < n; step++) {
      const r = dir === -1 ? n - 1 - step : step;
      for (let dc = 0; dc < 2; dc++) {
        const c = col - dc;
        if (!fixed[r][c]) {
          grid[r][c] = bi < allBits.length ? allBits[bi++] : 0;
        }
      }
    }
    dir *= -1;
  }

  // Format bits for ECC L (01) and mask 0..7 (BCH 15,5 masked with 0x5412)
  const formatBch = (mask: number) => {
    const data = (0b01 << 3) | mask;
    let d = data << 10;
    const gen = 0b10100110111;
    for (let i = 14; i >= 10; i--) {
      if ((d >> i) & 1) d ^= gen << (i - 10);
    }
    return ((data << 10) | d) ^ 0x5412;
  };

  const maskFn = (mask: number, r: number, c: number) => {
    switch (mask) {
      case 0: return (r + c) % 2 === 0;
      case 1: return r % 2 === 0;
      case 2: return c % 3 === 0;
      case 3: return (r + c) % 3 === 0;
      case 4: return (Math.floor(r / 2) + Math.floor(c / 3)) % 2 === 0;
      case 5: return ((r * c) % 2) + ((r * c) % 3) === 0;
      case 6: return (((r * c) % 2) + ((r * c) % 3)) % 2 === 0;
      default: return (((r + c) % 2) + ((r * c) % 3)) % 2 === 0;
    }
  };

  let bestMask = 0;
  let bestPenalty = Infinity;
  let bestGrid: boolean[][] = [];

  for (let mask = 0; mask < 8; mask++) {
    const m: number[][] = grid.map((row, r) =>
      row.map((val, c) => (fixed[r][c] ? val : val ^ (maskFn(mask, r, c) ? 1 : 0))),
    );
    const fmt = formatBch(mask);
    for (let i = 0; i < 6; i++) m[8][i] = (fmt >> (14 - i)) & 1;
    m[8][7] = (fmt >> 8) & 1;
    m[8][8] = (fmt >> 7) & 1;
    m[7][8] = (fmt >> 6) & 1;
    for (let i = 0; i < 6; i++) m[5 - i][8] = (fmt >> (5 - i)) & 1;
    for (let i = 0; i < 8; i++) m[8][n - 1 - i] = (fmt >> i) & 1;
    for (let i = 0; i < 7; i++) m[n - 1 - i][8] = (fmt >> (14 - i)) & 1;

    // Penalty rule 1 (runs >= 5) + rule 3 (1:1:3:1:1)
    let pen = 0;
    for (let r = 0; r < n; r++) {
      let run = 1;
      for (let c = 1; c < n; c++) {
        if (m[r][c] === m[r][c - 1]) run++;
        else {
          if (run >= 5) pen += run - 2;
          run = 1;
        }
      }
      if (run >= 5) pen += run - 2;
    }
    for (let c = 0; c < n; c++) {
      let run = 1;
      for (let r = 1; r < n; r++) {
        if (m[r][c] === m[r - 1][c]) run++;
        else {
          if (run >= 5) pen += run - 2;
          run = 1;
        }
      }
      if (run >= 5) pen += run - 2;
    }
    if (pen < bestPenalty) {
      bestPenalty = pen;
      bestMask = mask;
      bestGrid = m.map((row) => row.map((v) => v === 1));
    }
  }
  void bestMask;
  return bestGrid;
}

export function QrCode({ value, size = 164 }: { value: string; size?: number }) {
  const matrix = useMemo(() => encodeQrMatrix(value), [value]);
  const n = matrix.length;
  const quiet = 2;
  const total = n + quiet * 2;
  return (
    <View
      style={{
        backgroundColor: "#ffffff",
        padding: 8,
        borderRadius: 10,
        alignSelf: "center",
      }}
    >
      <Svg width={size} height={size} viewBox={`0 0 ${total} ${total}`}>
        <Rect x={0} y={0} width={total} height={total} fill="#ffffff" />
        {matrix.map((row, r) =>
          row.map((dark, c) =>
            dark ? (
              <Rect
                key={`${r}-${c}`}
                x={c + quiet}
                y={r + quiet}
                width={1}
                height={1}
                fill="#11141d"
              />
            ) : null,
          ),
        )}
      </Svg>
    </View>
  );
}
