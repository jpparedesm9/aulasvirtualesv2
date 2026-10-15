/** MP4 sintéticos mínimos (ISO BMFF) para las pruebas del módulo: solo las cajas que el analizador lee. */

export const u16 = (n: number): number[] => [(n >>> 8) & 0xff, n & 0xff];
export const u32 = (n: number): number[] => [(n >>> 24) & 0xff, (n >>> 16) & 0xff, (n >>> 8) & 0xff, n & 0xff];
export const u64 = (n: number): number[] => { const b = BigInt(n); return [...u32(Number(b >> 32n)), ...u32(Number(b & 0xffffffffn))]; };
export const fourcc = (s: string): number[] => [...s].map((c) => c.charCodeAt(0));
const zeros = (n: number): number[] => new Array<number>(n).fill(0);

function concat(parts: (Uint8Array | number[])[]): Uint8Array {
  const arrays = parts.map((p) => (p instanceof Uint8Array ? p : Uint8Array.from(p)));
  const out = new Uint8Array(arrays.reduce((n, a) => n + a.byteLength, 0));
  let o = 0;
  for (const a of arrays) { out.set(a, o); o += a.byteLength; }
  return out;
}

export function box(type: string, ...parts: (Uint8Array | number[])[]): Uint8Array {
  const body = concat(parts);
  return concat([u32(8 + body.byteLength), fourcc(type), body]);
}

export function fullBox(type: string, version: number, flags: number, ...parts: (Uint8Array | number[])[]): Uint8Array {
  return box(type, [version, (flags >>> 16) & 0xff, (flags >>> 8) & 0xff, flags & 0xff], ...parts);
}

export function mvhd({ version = 0, timescale, duration }: { version?: 0 | 1; timescale: number; duration: number }): Uint8Array {
  const times = version === 1 ? [...u64(0), ...u64(0), ...u32(timescale), ...u64(duration)] : [...u32(0), ...u32(0), ...u32(timescale), ...u32(duration)];
  return fullBox('mvhd', version, 0, times, u32(0x00010000), u16(0x0100), zeros(10), zeros(36), zeros(24), u32(2));
}

export function tkhd({ version = 0, width = 0, height = 0 }: { version?: 0 | 1; width?: number; height?: number }): Uint8Array {
  const head = version === 1 ? [...u64(0), ...u64(0), ...u32(1), ...u32(0), ...u64(0)] : [...u32(0), ...u32(0), ...u32(1), ...u32(0), ...u32(0)];
  return fullBox('tkhd', version, 0, head, zeros(8), u16(0), u16(0), u16(0), u16(0), zeros(36), u32(width << 16), u32(height << 16));
}

export function hdlr(handler: 'vide' | 'soun'): Uint8Array {
  return fullBox('hdlr', 0, 0, u32(0), fourcc(handler), zeros(12), [0]);
}

export function stsd(codec: string): Uint8Array {
  return fullBox('stsd', 0, 0, u32(1), box(codec, zeros(16)));
}

export const stco = (offsets: number[]): Uint8Array => fullBox('stco', 0, 0, u32(offsets.length), offsets.flatMap(u32));
export const co64 = (offsets: number[]): Uint8Array => fullBox('co64', 0, 0, u32(offsets.length), offsets.flatMap(u64));

export function trak({ handler, codec, offsets, width, height, co64: large = false, version = 0 }:
  { handler: 'vide' | 'soun'; codec: string; offsets: number[]; width?: number; height?: number; co64?: boolean; version?: 0 | 1 }): Uint8Array {
  return box('trak', tkhd({ version, width, height }), box('mdia', hdlr(handler), box('minf', box('stbl', stsd(codec), large ? co64(offsets) : stco(offsets)))));
}

export function moov({ timescale, duration, version = 0, tracks, cmov = false }:
  { timescale: number; duration: number; version?: 0 | 1; tracks: Uint8Array[]; cmov?: boolean }): Uint8Array {
  return box('moov', mvhd({ version, timescale, duration }), ...tracks, ...(cmov ? [box('cmov', zeros(8))] : []));
}

export const ftyp = (): Uint8Array => box('ftyp', fourcc('isom'), u32(512), fourcc('isom'), fourcc('iso2'), fourcc('avc1'), fourcc('mp41'));

/** `moovFirst` decide si el `moov` va antes o después del `mdat`; `free` (opcional) va entre `ftyp` y lo siguiente. */
export function mp4({ moovFirst, moov: m, mdat, free, largeMdat = false }:
  { moovFirst: boolean; moov: Uint8Array; mdat: Uint8Array; free?: Uint8Array; largeMdat?: boolean }): Uint8Array {
  const data = largeMdat ? concat([u32(1), fourcc('mdat'), u64(16 + (mdat.byteLength - 8)), mdat.subarray(8)]) : mdat;
  const parts: Uint8Array[] = [ftyp()];
  if (free) parts.push(free);
  parts.push(...(moovFirst ? [m, data] : [data, m]));
  return concat(parts);
}

export const toFile = (bytes: Uint8Array, name = 'clase.mp4', type = 'video/mp4'): File => new File([bytes as BlobPart], name, { type });
