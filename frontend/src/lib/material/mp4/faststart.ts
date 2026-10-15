import { MAX_MOOV_BYTES, walk } from './boxes';
import type { Mp4Info } from './inspect';

export { MAX_MOOV_BYTES };
const MAX_U32 = 0xffff_ffff;

/**
 * Hay `moov`, va después del `mdat`, no está comprimido (`cmov`), cabe en memoria y ningún `mdat` lo sigue: mover el `moov` solo
 * desplaza lo que estaba antes de él, así que con datos detrás (archivos concatenados) sumar el delta a todos los `stco` corrompería.
 * Como `qt-faststart`, en ese caso no se toca.
 */
export function needsFaststart(info: Mp4Info): boolean {
  const moov = info.moov;
  if (!moov || info.moovBeforeMdat || moov.compressed || moov.size > MAX_MOOV_BYTES) return false;
  return !info.boxes.some((b) => b.type === 'mdat' && b.offset > moov.offset);
}

/**
 * Lógica de `qt-faststart`: el `moov` pasa a ir justo después de `ftyp` y cada desplazamiento de `stco`/`co64` suma el tamaño
 * del `moov` (todo el `mdat` se desplaza esa cantidad). Solo el `moov` se copia en memoria; el resto son `slice` del original.
 * Con el tope de 1 GiB por vídeo ningún `stco` puede desbordar; si ocurriera, lanza (`mp4: stco desbordado`) y se sube sin reordenar.
 */
export async function faststart(file: File, info: Mp4Info): Promise<File> {
  const moovBox = info.boxes.find((b) => b.type === 'moov');
  if (!moovBox) throw new Error('mp4: sin moov');
  const moov = new Uint8Array(await file.slice(moovBox.offset, moovBox.offset + moovBox.size).arrayBuffer());
  const view = new DataView(moov.buffer, moov.byteOffset, moov.byteLength);
  const delta = moovBox.size;
  walk(moov, 0, moov.byteLength, (b) => {
    if (b.type !== 'stco' && b.type !== 'co64') return;
    const count = view.getUint32(b.bodyStart + 4);
    let at = b.bodyStart + 8;
    for (let i = 0; i < count; i++) {
      if (b.type === 'stco') {
        const v = view.getUint32(at) + delta;
        if (v > MAX_U32) throw new Error('mp4: stco desbordado');
        view.setUint32(at, v);
        at += 4;
      } else {
        view.setBigUint64(at, view.getBigUint64(at) + BigInt(delta));
        at += 8;
      }
    }
  });
  const parts: BlobPart[] = [];
  const ftyp = info.boxes.find((b) => b.type === 'ftyp');
  if (!ftyp) parts.push(moov);
  for (const b of info.boxes) {
    if (b.type === 'moov') continue;
    parts.push(file.slice(b.offset, b.offset + b.size));
    if (b === ftyp) parts.push(moov);
  }
  return new File(parts, file.name, { type: file.type, lastModified: file.lastModified });
}
