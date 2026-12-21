/**
 * tiny-jpeg.ts — minimál baseline JPEG encoder, Null Függőség (csak a node:zlib NÉLKÜL is megy,
 * mert a JPEG Huffman-kódolása nem használ tömörítést könyvtárból).
 *
 * Miért van ez? A demo szemtanú-fotói placeholder képek (színes négyzet + szöveg), és a repóban
 * nincs sharp/canvas. Ez a fájl egy kb. 300 soros, szabványos (ITU T.81 Annex K táblázatok)
 * baseline JFIF encodert ad, 4:4:4 mintavételezéssel (nincs kromal alulmintavételezés, így
 * egyszerű: 1 MCU = 8x8 pixel = 3 blokk).
 *
 * Csak demo/placeholder célokra készült — nem célja a méret- vagy minőségoptimalizálás.
 */

/** Zigzag sorrend: index (zigzag) -> természetes (sorfolytonos) 8x8 index. */
const ZIGZAG = [
  0, 1, 8, 16, 9, 2, 3, 10,
  17, 24, 32, 25, 18, 11, 4, 5,
  12, 19, 26, 33, 40, 48, 41, 34,
  27, 20, 13, 6, 7, 14, 21, 28,
  35, 42, 49, 56, 57, 50, 43, 36,
  29, 22, 15, 23, 30, 37, 44, 51,
  58, 59, 52, 45, 38, 31, 39, 46,
  53, 60, 61, 54, 47, 55, 62, 63,
];

/** Szabványos (K.1) kvantálási táblák, természetes sorrendben, minőség 50-hez. */
const STD_LUM_Q = [
  16, 11, 10, 16, 24, 40, 51, 61,
  12, 12, 14, 19, 26, 58, 60, 55,
  14, 13, 16, 24, 40, 57, 69, 56,
  14, 17, 22, 29, 51, 87, 80, 62,
  18, 22, 37, 56, 68, 109, 103, 77,
  24, 35, 55, 64, 81, 104, 113, 92,
  49, 64, 78, 87, 103, 121, 120, 101,
  72, 92, 95, 98, 112, 100, 103, 99,
];
const STD_CHR_Q = [
  17, 18, 24, 47, 99, 99, 99, 99,
  18, 21, 26, 66, 99, 99, 99, 99,
  24, 26, 56, 99, 99, 99, 99, 99,
  47, 66, 99, 99, 99, 99, 99, 99,
  99, 99, 99, 99, 99, 99, 99, 99,
  99, 99, 99, 99, 99, 99, 99, 99,
  99, 99, 99, 99, 99, 99, 99, 99,
  99, 99, 99, 99, 99, 99, 99, 99,
];

/** IJG minőség-skálázás: q 1..100 -> skálázott kvantálási tábla (1..255). */
function scaleQuantTable(std: number[], quality: number): number[] {
  const q = Math.max(1, Math.min(100, quality));
  const scale = q < 50 ? Math.floor(5000 / q) : 200 - q * 2;
  return std.map((s) => {
    const v = Math.floor((s * scale + 50) / 100);
    return Math.max(1, Math.min(255, v));
  });
}

/** Szabványos Huffman táblák (K.3). bits[i] = a (i+1) bites kódok száma. */
const DC_LUM_BITS = [0, 1, 5, 1, 1, 1, 1, 1, 1, 0, 0, 0, 0, 0, 0, 0];
const DC_LUM_VALS = [0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11];
const DC_CHR_BITS = [0, 3, 1, 1, 1, 1, 1, 1, 1, 1, 1, 0, 0, 0, 0, 0];
const DC_CHR_VALS = [0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11];
const AC_LUM_BITS = [0, 2, 1, 3, 3, 2, 4, 3, 5, 5, 4, 4, 0, 0, 1, 0x7d];
const AC_LUM_VALS = [
  0x01, 0x02, 0x03, 0x00, 0x04, 0x11, 0x05, 0x12, 0x21, 0x31, 0x41, 0x06, 0x13, 0x51, 0x61, 0x07,
  0x22, 0x71, 0x14, 0x32, 0x81, 0x91, 0xa1, 0x08, 0x23, 0x42, 0xb1, 0xc1, 0x15, 0x52, 0xd1, 0xf0,
  0x24, 0x33, 0x62, 0x72, 0x82, 0x09, 0x0a, 0x16, 0x17, 0x18, 0x19, 0x1a, 0x25, 0x26, 0x27, 0x28,
  0x29, 0x2a, 0x34, 0x35, 0x36, 0x37, 0x38, 0x39, 0x3a, 0x43, 0x44, 0x45, 0x46, 0x47, 0x48, 0x49,
  0x4a, 0x53, 0x54, 0x55, 0x56, 0x57, 0x58, 0x59, 0x5a, 0x63, 0x64, 0x65, 0x66, 0x67, 0x68, 0x69,
  0x6a, 0x73, 0x74, 0x75, 0x76, 0x77, 0x78, 0x79, 0x7a, 0x83, 0x84, 0x85, 0x86, 0x87, 0x88, 0x89,
  0x8a, 0x92, 0x93, 0x94, 0x95, 0x96, 0x97, 0x98, 0x99, 0x9a, 0xa2, 0xa3, 0xa4, 0xa5, 0xa6, 0xa7,
  0xa8, 0xa9, 0xaa, 0xb2, 0xb3, 0xb4, 0xb5, 0xb6, 0xb7, 0xb8, 0xb9, 0xba, 0xc2, 0xc3, 0xc4, 0xc5,
  0xc6, 0xc7, 0xc8, 0xc9, 0xca, 0xd2, 0xd3, 0xd4, 0xd5, 0xd6, 0xd7, 0xd8, 0xd9, 0xda, 0xe1, 0xe2,
  0xe3, 0xe4, 0xe5, 0xe6, 0xe7, 0xe8, 0xe9, 0xea, 0xf1, 0xf2, 0xf3, 0xf4, 0xf5, 0xf6, 0xf7, 0xf8,
  0xf9, 0xfa,
];
const AC_CHR_BITS = [0, 2, 1, 2, 4, 4, 3, 4, 7, 5, 4, 4, 0, 1, 2, 0x77];
const AC_CHR_VALS = [
  0x00, 0x01, 0x02, 0x03, 0x11, 0x04, 0x05, 0x21, 0x31, 0x06, 0x12, 0x41, 0x51, 0x07, 0x61, 0x71,
  0x13, 0x22, 0x32, 0x81, 0x08, 0x14, 0x42, 0x91, 0xa1, 0xb1, 0xc1, 0x09, 0x23, 0x33, 0x52, 0xf0,
  0x15, 0x62, 0x72, 0xd1, 0x0a, 0x16, 0x24, 0x34, 0xe1, 0x25, 0xf1, 0x17, 0x18, 0x19, 0x1a, 0x26,
  0x27, 0x28, 0x29, 0x2a, 0x35, 0x36, 0x37, 0x38, 0x39, 0x3a, 0x43, 0x44, 0x45, 0x46, 0x47, 0x48,
  0x49, 0x4a, 0x53, 0x54, 0x55, 0x56, 0x57, 0x58, 0x59, 0x5a, 0x63, 0x64, 0x65, 0x66, 0x67, 0x68,
  0x69, 0x6a, 0x73, 0x74, 0x75, 0x76, 0x77, 0x78, 0x79, 0x7a, 0x82, 0x83, 0x84, 0x85, 0x86, 0x87,
  0x88, 0x89, 0x8a, 0x92, 0x93, 0x94, 0x95, 0x96, 0x97, 0x98, 0x99, 0x9a, 0xa2, 0xa3, 0xa4, 0xa5,
  0xa6, 0xa7, 0xa8, 0xa9, 0xaa, 0xb2, 0xb3, 0xb4, 0xb5, 0xb6, 0xb7, 0xb8, 0xb9, 0xba, 0xc2, 0xc3,
  0xc4, 0xc5, 0xc6, 0xc7, 0xc8, 0xc9, 0xca, 0xd2, 0xd3, 0xd4, 0xd5, 0xd6, 0xd7, 0xd8, 0xd9, 0xda,
  0xe2, 0xe3, 0xe4, 0xe5, 0xe6, 0xe7, 0xe8, 0xe9, 0xea, 0xf2, 0xf3, 0xf4, 0xf5, 0xf6, 0xf7, 0xf8,
  0xf9, 0xfa,
];

interface HuffTable {
  /** code -> [length, value] lookup építéséhez: value -> {code, length}. */
  codes: Map<number, { code: number; length: number }>;
}

/** Kanonikus Huffman kódtábla építése a bits/vals párosból. */
function buildHuffTable(bits: number[], vals: number[]): HuffTable {
  const codes = new Map<number, { code: number; length: number }>();
  let code = 0;
  let k = 0;
  for (let len = 1; len <= 16; len++) {
    for (let j = 0; j < bits[len - 1]; j++) {
      codes.set(vals[k], { code, length: len });
      code++;
      k++;
    }
    code <<= 1;
  }
  return { codes };
}

/** MSB-first bitíró, 0xFF byte stuffinggal (utána 0x00). */
class BitWriter {
  private out: number[] = [];
  private acc = 0;
  private nbits = 0;

  write(code: number, length: number): void {
    for (let i = length - 1; i >= 0; i--) {
      this.acc = (this.acc << 1) | ((code >> i) & 1);
      this.nbits++;
      if (this.nbits === 8) this.flushByte();
    }
  }

  private flushByte(): void {
    const b = this.acc & 0xff;
    this.out.push(b);
    if (b === 0xff) this.out.push(0x00); // byte stuffing
    this.acc = 0;
    this.nbits = 0;
  }

  /** Lezárás: 1-esekkel tölt fel a byte határáig (JPEG pad). */
  finish(): number[] {
    if (this.nbits > 0) {
      // pad with 1s
      let pad = 8 - this.nbits;
      while (pad-- > 0) {
        this.acc = (this.acc << 1) | 1;
        this.nbits++;
        if (this.nbits === 8) this.flushByte();
      }
    }
    return this.out;
  }
}

/** Koszinusz tábla a FDCT-hez: COS[x][u] = cos((2x+1) * u * PI / 16). */
const COS: number[][] = [];
for (let x = 0; x < 8; x++) {
  COS[x] = [];
  for (let u = 0; u < 8; u++) COS[x][u] = Math.cos(((2 * x + 1) * u * Math.PI) / 16);
}

/** 8x8 blokk FDCT-je (lebegőpontos, egyszerű képlet). Bemenet: 64 level-shifted minta. */
function fdct(block: number[]): number[] {
  const out = new Array<number>(64).fill(0);
  for (let v = 0; v < 8; v++) {
    for (let u = 0; u < 8; u++) {
      let sum = 0;
      for (let y = 0; y < 8; y++) {
        for (let x = 0; x < 8; x++) {
          sum += block[y * 8 + x] * COS[x][u] * COS[y][v];
        }
      }
      const cu = u === 0 ? 1 / Math.SQRT2 : 1;
      const cv = v === 0 ? 1 / Math.SQRT2 : 1;
      out[v * 8 + u] = 0.25 * cu * cv * sum;
    }
  }
  return out;
}

/** A érték bit-kategóriája (hány bit kell a reprezentálásához). */
function category(value: number): number {
  let a = Math.abs(value);
  let n = 0;
  while (a > 0) {
    n++;
    a >>= 1;
  }
  return n;
}

export interface JpegImage {
  width: number;
  height: number;
  /** RGB, sorfolytonos, 3 byte/pixel. */
  data: Uint8Array;
}

/**
 * RGB kép -> baseline JFIF JPEG (4:4:4). Visszaadja a fájl byte-jait.
 * quality: 1..100 (IJG skála), alapértelmezés 85.
 */
export function encodeJpeg(img: JpegImage, quality = 85): Buffer {
  const { width, height, data } = img;
  const lumQ = scaleQuantTable(STD_LUM_Q, quality);
  const chrQ = scaleQuantTable(STD_CHR_Q, quality);

  const dcLum = buildHuffTable(DC_LUM_BITS, DC_LUM_VALS);
  const acLum = buildHuffTable(AC_LUM_BITS, AC_LUM_VALS);
  const dcChr = buildHuffTable(DC_CHR_BITS, DC_CHR_VALS);
  const acChr = buildHuffTable(AC_CHR_BITS, AC_CHR_VALS);

  const out: number[] = [];
  const push16 = (v: number) => {
    out.push((v >> 8) & 0xff, v & 0xff);
  };
  const pushSegment = (marker: number, payload: number[]) => {
    out.push(0xff, marker);
    push16(payload.length + 2);
    out.push(...payload);
  };

  // SOI
  out.push(0xff, 0xd8);
  // APP0 JFIF
  pushSegment(0xe0, [
    0x4a, 0x46, 0x49, 0x46, 0x00, // "JFIF\0"
    0x01, 0x01, // version 1.1
    0x00, // units: none
    0x00, 0x01, 0x00, 0x01, // density 1x1
    0x00, 0x00, // no thumbnail
  ]);

  // DQT — két tábla, zigzag sorrendben
  const dqtPayload: number[] = [];
  const writeDqt = (id: number, table: number[]) => {
    dqtPayload.push(id); // pq=0 (8 bit) <<4 | tq=id  -> id maga, mert pq=0
    for (let i = 0; i < 64; i++) dqtPayload.push(table[ZIGZAG[i]] & 0xff);
  };
  writeDqt(0, lumQ);
  writeDqt(1, chrQ);
  pushSegment(0xdb, dqtPayload);

  // SOF0 — baseline, 3 komponens, 4:4:4 (mindegyik sampling 0x11)
  pushSegment(0xc0, [
    0x08, // precision
    (height >> 8) & 0xff, height & 0xff,
    (width >> 8) & 0xff, width & 0xff,
    0x03, // 3 komponens
    0x01, 0x11, 0x00, // Y: id 1, sampling 1x1, qtable 0
    0x02, 0x11, 0x01, // Cb: id 2, sampling 1x1, qtable 1
    0x03, 0x11, 0x01, // Cr: id 3, sampling 1x1, qtable 1
  ]);

  // DHT — négy tábla
  const writeDht = (tcTh: number, bits: number[], vals: number[]) => {
    pushSegment(0xc4, [tcTh, ...bits, ...vals]);
  };
  writeDht(0x00, DC_LUM_BITS, DC_LUM_VALS); // DC0
  writeDht(0x10, AC_LUM_BITS, AC_LUM_VALS); // AC0
  writeDht(0x01, DC_CHR_BITS, DC_CHR_VALS); // DC1
  writeDht(0x11, AC_CHR_BITS, AC_CHR_VALS); // AC1

  // SOS
  pushSegment(0xda, [
    0x03, // 3 komponens
    0x01, 0x00, // Y: DC table 0, AC table 0
    0x02, 0x11, // Cb: DC 1, AC 1
    0x03, 0x11, // Cr: DC 1, AC 1
    0x00, 0x3f, 0x00, // Ss=0, Se=63, Ah/Al=0
  ]);

  // --- Entrópia-kódolt adat ---
  const bw = new BitWriter();
  const mcuCols = Math.ceil(width / 8);
  const mcuRows = Math.ceil(height / 8);

  // Komponens síkok (Y, Cb, Cr), level-shiftelve (‑128), blob padding az éleken.
  // Dimenziók: [komponens][mcuSor][mcuOszlop][64 együttható].
  const planes: number[][][][] = [0, 1, 2].map(() =>
    Array.from({ length: mcuRows }, () => Array.from({ length: mcuCols }, () => new Array<number>(64).fill(0))),
  );

  for (let my = 0; my < mcuRows; my++) {
    for (let mx = 0; mx < mcuCols; mx++) {
      for (let by = 0; by < 8; by++) {
        for (let bx = 0; bx < 8; bx++) {
          const px = Math.min(width - 1, mx * 8 + bx);
          const py = Math.min(height - 1, my * 8 + by);
          const idx = (py * width + px) * 3;
          const r = data[idx];
          const g = data[idx + 1];
          const b = data[idx + 2];
          const y = 0.299 * r + 0.587 * g + 0.114 * b;
          const cb = -0.1687 * r - 0.3313 * g + 0.5 * b + 128;
          const cr = 0.5 * r - 0.4187 * g - 0.0813 * b + 128;
          const o = by * 8 + bx;
          planes[0][my][mx][o] = y - 128;
          planes[1][my][mx][o] = cb - 128;
          planes[2][my][mx][o] = cr - 128;
        }
      }
    }
  }

  const prevDC = [0, 0, 0];

  const encodeBlock = (
    block: number[],
    qtable: number[],
    dcTable: HuffTable,
    acTable: HuffTable,
    compIdx: number,
  ) => {
    const f = fdct(block);
    // Kvantálás + zigzag
    const zz = new Array<number>(64).fill(0);
    for (let i = 0; i < 64; i++) {
      const nat = ZIGZAG[i];
      zz[i] = Math.round(f[nat] / qtable[nat]);
    }
    // DC
    const diff = zz[0] - prevDC[compIdx];
    prevDC[compIdx] = zz[0];
    const dcCat = category(diff);
    const dcEntry = dcTable.codes.get(dcCat)!;
    bw.write(dcEntry.code, dcEntry.length);
    if (dcCat > 0) {
      const bits = diff < 0 ? diff + (1 << dcCat) - 1 : diff;
      bw.write(bits, dcCat);
    }
    // AC
    let run = 0;
    for (let i = 1; i < 64; i++) {
      const v = zz[i];
      if (v === 0) {
        run++;
        continue;
      }
      while (run > 15) {
        const zrl = acTable.codes.get(0xf0)!;
        bw.write(zrl.code, zrl.length);
        run -= 16;
      }
      const cat = category(v);
      const sym = (run << 4) | cat;
      const entry = acTable.codes.get(sym)!;
      bw.write(entry.code, entry.length);
      const bits = v < 0 ? v + (1 << cat) - 1 : v;
      bw.write(bits, cat);
      run = 0;
    }
    if (run > 0) {
      const eob = acTable.codes.get(0x00)!;
      bw.write(eob.code, eob.length);
    }
  };

  for (let my = 0; my < mcuRows; my++) {
    for (let mx = 0; mx < mcuCols; mx++) {
      encodeBlock(planes[0][my][mx], lumQ, dcLum, acLum, 0);
      encodeBlock(planes[1][my][mx], chrQ, dcChr, acChr, 1);
      encodeBlock(planes[2][my][mx], chrQ, dcChr, acChr, 2);
    }
  }

  out.push(...bw.finish());
  // EOI
  out.push(0xff, 0xd9);
  return Buffer.from(out);
}
