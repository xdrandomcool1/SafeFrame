/**
 * make-demo-photos.ts — demo "szemtanú fotó" placeholderek generálása.
 *
 * Létrehoz 4 db JPEG képet a SafeFrame-Backend/data/witness-photos/ mappába:
 *   demo-1.jpg … demo-4.jpg  (640x480, színes háttér + "SZEMTANÚ FOTÓ n" felirat)
 *
 * Futtatás:  cd SafeFrame-Backend && npx tsx scripts/make-demo-photos.ts
 *
 * Nincs sharp/canvas függőség: a JPEG kódolást a scripts/lib/tiny-jpeg.ts végzi,
 * a szöveget egy beépített 5x9-es bitmap fonttal rajzoljuk (2 ékezet-sor + 7 betű-sor).
 * A generált fájlok commitolva vannak, így a demo-hoz nem kell újrafuttatni — a script
 * csak a reprodukálhatóság kedvéért van a repóban.
 */
import { mkdirSync, writeFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { encodeJpeg } from './lib/tiny-jpeg.js';

const HERE = dirname(fileURLToPath(import.meta.url));
const OUT_DIR = join(HERE, '..', 'data', 'witness-photos');

// --- 5x7-es betűtörzs (sorfolytonos, '#' = bekapcsolt pixel) ---
// Minden betű 7 sor, 5 oszlop. Az ékezetes betűk a base betű + 2 soros ékezet.
const LETTERS: Record<string, string[]> = {
  A: ['.###.', '#...#', '#...#', '#####', '#...#', '#...#', '#...#'],
  B: ['####.', '#...#', '#...#', '####.', '#...#', '#...#', '####.'],
  C: ['.###.', '#...#', '#....', '#....', '#....', '#...#', '.###.'],
  D: ['####.', '#...#', '#...#', '#...#', '#...#', '#...#', '####.'],
  E: ['#####', '#....', '#....', '####.', '#....', '#....', '#####'],
  F: ['#####', '#....', '#....', '####.', '#....', '#....', '#....'],
  G: ['.###.', '#...#', '#....', '#.###', '#...#', '#...#', '.###.'],
  H: ['#...#', '#...#', '#...#', '#####', '#...#', '#...#', '#...#'],
  I: ['.###.', '..#..', '..#..', '..#..', '..#..', '..#..', '.###.'],
  J: ['..###', '...#.', '...#.', '...#.', '...#.', '#..#.', '.##..'],
  K: ['#...#', '#..#.', '#.#..', '##...', '#.#..', '#..#.', '#...#'],
  L: ['#....', '#....', '#....', '#....', '#....', '#....', '#####'],
  M: ['#...#', '##.##', '#.#.#', '#.#.#', '#...#', '#...#', '#...#'],
  N: ['#...#', '##..#', '##..#', '#.#.#', '#..##', '#..##', '#...#'],
  O: ['.###.', '#...#', '#...#', '#...#', '#...#', '#...#', '.###.'],
  P: ['####.', '#...#', '#...#', '####.', '#....', '#....', '#....'],
  Q: ['.###.', '#...#', '#...#', '#...#', '#.#.#', '#..#.', '.##.#'],
  R: ['####.', '#...#', '#...#', '####.', '#.#..', '#..#.', '#...#'],
  S: ['.####', '#....', '#....', '.###.', '....#', '....#', '####.'],
  T: ['#####', '..#..', '..#..', '..#..', '..#..', '..#..', '..#..'],
  U: ['#...#', '#...#', '#...#', '#...#', '#...#', '#...#', '.###.'],
  V: ['#...#', '#...#', '#...#', '#...#', '#...#', '.#.#.', '..#..'],
  W: ['#...#', '#...#', '#...#', '#.#.#', '#.#.#', '##.##', '#...#'],
  X: ['#...#', '#...#', '.#.#.', '..#..', '.#.#.', '#...#', '#...#'],
  Y: ['#...#', '#...#', '.#.#.', '..#..', '..#..', '..#..', '..#..'],
  Z: ['#####', '....#', '...#.', '..#..', '.#...', '#....', '#####'],
  '0': ['.###.', '#...#', '#..##', '#.#.#', '##..#', '#...#', '.###.'],
  '1': ['..#..', '.##..', '..#..', '..#..', '..#..', '..#..', '.###.'],
  '2': ['.###.', '#...#', '....#', '...#.', '..#..', '.#...', '#####'],
  '3': ['####.', '....#', '....#', '.###.', '....#', '....#', '####.'],
  '4': ['...#.', '..##.', '.#.#.', '#..#.', '#####', '...#.', '...#.'],
  '5': ['#####', '#....', '####.', '....#', '....#', '#...#', '.###.'],
  '6': ['.###.', '#....', '#....', '####.', '#...#', '#...#', '.###.'],
  '7': ['#####', '....#', '...#.', '..#..', '..#..', '..#..', '..#..'],
  '8': ['.###.', '#...#', '#...#', '.###.', '#...#', '#...#', '.###.'],
  '9': ['.###.', '#...#', '#...#', '.####', '....#', '....#', '.###.'],
  ' ': ['.....', '.....', '.....', '.....', '.....', '.....', '.....'],
  '-': ['.....', '.....', '.....', '#####', '.....', '.....', '.....'],
  '.': ['.....', '.....', '.....', '.....', '.....', '.##..', '.##..'],
};

/** Ékezetek: 2 sor, a betű fölé rajzolva. */
const ACCENTS: Record<string, string[]> = {
  acute: ['...#.', '..#..'], // ´ (Á É Í Ó Ú)
  umlaut: ['.#.#.', '.....'], // ¨ (Ö Ü)
  doubleAcute: ['..#.#', '.#.#.'], // ˝ (Ő Ű)
};

/** Ékezetes nagybetűk -> (alapbetű, ékezet). */
const ACCENTED: Record<string, { base: string; accent: keyof typeof ACCENTS }> = {
  Á: { base: 'A', accent: 'acute' },
  É: { base: 'E', accent: 'acute' },
  Í: { base: 'I', accent: 'acute' },
  Ó: { base: 'O', accent: 'acute' },
  Ö: { base: 'O', accent: 'umlaut' },
  Ő: { base: 'O', accent: 'doubleAcute' },
  Ú: { base: 'U', accent: 'acute' },
  Ü: { base: 'U', accent: 'umlaut' },
  Ű: { base: 'U', accent: 'doubleAcute' },
};

const GLYPH_W = 5;
const GLYPH_H = 9; // 2 ékezet-sor + 7 betű-sor

/** Egy karakter 5x9-es glyphje (9 sor, 5 oszlop, boolean). */
function glyph(ch: string): boolean[][] {
  const acc = ACCENTED[ch];
  const base = acc ? acc.base : ch;
  const letter = LETTERS[base] ?? LETTERS[' '];
  const accentRows = acc ? ACCENTS[acc.accent] : ['.....', '.....'];
  const rows = [...accentRows, ...letter];
  return rows.map((row) => row.split('').map((c) => c === '#'));
}

interface Rgb {
  r: number;
  g: number;
  b: number;
}

/** Egyszerű kép puffer RGB-ben. */
class Canvas {
  readonly data: Uint8Array;
  constructor(
    readonly width: number,
    readonly height: number,
    fill: Rgb,
  ) {
    this.data = new Uint8Array(width * height * 3);
    for (let i = 0; i < width * height; i++) {
      this.data[i * 3] = fill.r;
      this.data[i * 3 + 1] = fill.g;
      this.data[i * 3 + 2] = fill.b;
    }
  }

  setPixel(x: number, y: number, c: Rgb): void {
    if (x < 0 || y < 0 || x >= this.width || y >= this.height) return;
    const i = (y * this.width + x) * 3;
    this.data[i] = c.r;
    this.data[i + 1] = c.g;
    this.data[i + 2] = c.b;
  }

  fillRect(x: number, y: number, w: number, h: number, c: Rgb): void {
    for (let yy = y; yy < y + h; yy++) for (let xx = x; xx < x + w; xx++) this.setPixel(xx, yy, c);
  }

  /** Függőleges színátmenet (felül->alul c1->c2). */
  gradient(c1: Rgb, c2: Rgb): void {
    for (let y = 0; y < this.height; y++) {
      const t = y / (this.height - 1);
      const c: Rgb = {
        r: Math.round(c1.r + (c2.r - c1.r) * t),
        g: Math.round(c1.g + (c2.g - c1.g) * t),
        b: Math.round(c1.b + (c2.b - c1.b) * t),
      };
      this.fillRect(0, y, this.width, 1, c);
    }
  }

  /** Szöveg rajzolása scale-szeres nagyításban. Visszaadja a szélességét pixelben. */
  drawText(text: string, x: number, y: number, scale: number, c: Rgb): number {
    let cx = x;
    for (const ch of text.toUpperCase()) {
      const g = glyph(ch);
      for (let gy = 0; gy < GLYPH_H; gy++) {
        for (let gx = 0; gx < GLYPH_W; gx++) {
          if (g[gy][gx]) this.fillRect(cx + gx * scale, y + gy * scale, scale, scale, c);
        }
      }
      cx += (GLYPH_W + 1) * scale; // 1 oszlop térköz
    }
    return cx - x;
  }

  textWidth(text: string, scale: number): number {
    return text.length * (GLYPH_W + 1) * scale - scale;
  }
}

/** Egyszerű "kamera" ikon: test + lencse + vaku pötty. */
function drawCameraIcon(cv: Canvas, cx: number, cy: number, s: number, body: Rgb, lens: Rgb): void {
  // test
  cv.fillRect(cx - 3 * s, cy - 2 * s, 6 * s, 4 * s, body);
  // lencse (kör közelítés négyzettel + belső)
  cv.fillRect(cx - 1 * s, cy - 1 * s, 2 * s, 2 * s, lens);
  cv.fillRect(cx - 2 * s, cy - 2 * s, 4 * s, 4 * s, body);
  cv.fillRect(cx - 1 * s, cy - 1 * s, 2 * s, 2 * s, lens);
  // vaku
  cv.fillRect(cx + 2 * s, cy - 2 * s, 1 * s, 1 * s, lens);
  // teteje (kereső)
  cv.fillRect(cx - 2 * s, cy - 3 * s, 2 * s, 1 * s, body);
}

interface PhotoSpec {
  file: string;
  title: string;
  subtitle: string;
  top: Rgb;
  bottom: Rgb;
  accent: Rgb;
  text: Rgb;
}

const PHOTOS: PhotoSpec[] = [
  {
    file: 'demo-1.jpg',
    title: 'SZEMTANÚ FOTÓ 1',
    subtitle: 'SAFEFRAME DEMO',
    top: { r: 14, g: 32, b: 24 }, // erdei zöld (a SafeFrame sötétzöldje)
    bottom: { r: 27, g: 67, b: 50 },
    accent: { r: 221, g: 160, b: 106 }, // terrakotta
    text: { r: 240, g: 234, b: 214 }, // homok
  },
  {
    file: 'demo-2.jpg',
    title: 'SZEMTANÚ FOTÓ 2',
    subtitle: 'SAFEFRAME DEMO',
    top: { r: 38, g: 32, b: 64 }, // mély lila
    bottom: { r: 74, g: 56, b: 120 },
    accent: { r: 240, g: 180, b: 120 },
    text: { r: 240, g: 234, b: 214 },
  },
  {
    file: 'demo-3.jpg',
    title: 'SZEMTANÚ FOTÓ 3',
    subtitle: 'SAFEFRAME DEMO',
    top: { r: 64, g: 32, b: 28 }, // rozsda
    bottom: { r: 120, g: 56, b: 44 },
    accent: { r: 240, g: 200, b: 140 },
    text: { r: 240, g: 234, b: 214 },
  },
  {
    file: 'demo-4.jpg',
    title: 'SZEMTANÚ FOTÓ 4',
    subtitle: 'SAFEFRAME DEMO',
    top: { r: 20, g: 44, b: 64 }, // petrolkék
    bottom: { r: 32, g: 84, b: 120 },
    accent: { r: 240, g: 200, b: 140 },
    text: { r: 240, g: 234, b: 214 },
  },
];

function renderPhoto(spec: PhotoSpec): Buffer {
  const W = 640;
  const H = 480;
  const cv = new Canvas(W, H, spec.top);
  cv.gradient(spec.top, spec.bottom);

  // Keret
  cv.fillRect(0, 0, W, 6, spec.accent);
  cv.fillRect(0, H - 6, W, 6, spec.accent);
  cv.fillRect(0, 0, 6, H, spec.accent);
  cv.fillRect(W - 6, 0, 6, H, spec.accent);

  // Kamera ikon felül középen
  drawCameraIcon(cv, W / 2, 110, 6, spec.accent, spec.text);

  // Főcím középen (2x scale)
  const titleScale = 4;
  const tw = cv.textWidth(spec.title, titleScale);
  cv.drawText(spec.title, Math.round((W - tw) / 2), 220, titleScale, spec.text);

  // Alcím (1x scale... 2x hogy olvasható legyen)
  const subScale = 2;
  const sw = cv.textWidth(spec.subtitle, subScale);
  cv.drawText(spec.subtitle, Math.round((W - sw) / 2), 300, subScale, spec.accent);

  // Alsó sáv: "DEMO - NEM VALOS FOTÓ" figyelmeztetés
  const warn = 'DEMO - NEM VALÓDI FOTÓ';
  const warnScale = 2;
  const ww = cv.textWidth(warn, warnScale);
  cv.fillRect(0, H - 70, W, 40, { r: 0, g: 0, b: 0 });
  cv.drawText(warn, Math.round((W - ww) / 2), H - 62, warnScale, spec.accent);

  return encodeJpeg({ width: W, height: H, data: cv.data }, 85);
}

function main(): void {
  mkdirSync(OUT_DIR, { recursive: true });
  for (const spec of PHOTOS) {
    const buf = renderPhoto(spec);
    const path = join(OUT_DIR, spec.file);
    writeFileSync(path, buf);
    console.log(` OK  ${path}  (${buf.length} byte)`);
  }
  console.log(`\nKész: ${PHOTOS.length} placeholder fotó a ${OUT_DIR} mappában.`);
}

main();
