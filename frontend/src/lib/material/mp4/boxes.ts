/**
 * Lectura mínima de cajas ISO BMFF (MP4) sin cargar el archivo: cada cabecera son 16 bytes leídos con `Blob.slice`, y solo se
 * trae entera la caja que se pide (`readBox`, en la práctica el `moov`). Nunca el `mdat`.
 */
export interface Box { type: string; offset: number; size: number; headerSize: number }

/** Un `moov` mayor no se lee ni se reordena en el navegador (memoria): se sube tal cual con aviso. */
export const MAX_MOOV_BYTES = 32 * 1024 * 1024;

/** Contenedores cuyo interior se recorre al buscar `mvhd`, `tkhd`, `hdlr`, `stsd`, `stco`/`co64` y `cmov`. */
export const CONTAINERS: ReadonlySet<string> = new Set(['moov', 'trak', 'mdia', 'minf', 'stbl']);

const decoder = new TextDecoder('latin1');

export async function readBytes(blob: Blob): Promise<Uint8Array> {
  if (typeof blob.arrayBuffer === 'function') return new Uint8Array(await blob.arrayBuffer());
  return new Promise((resolve, reject) => {
    const r = new FileReader();
    r.onload = () => resolve(new Uint8Array(r.result as ArrayBuffer));
    r.onerror = () => reject(r.error ?? new Error('mp4: no se pudo leer el archivo'));
    r.readAsArrayBuffer(blob);
  });
}

/**
 * Cabecera en `at` dentro de `view`: `available` son los bytes de cabecera legibles y `limit` lo que queda hasta el final del
 * contenedor o del archivo (una caja no puede sobrepasarlo). `offset` solo da nombre al error.
 */
function header(view: DataView, at: number, available: number, limit: number, offset: number): { type: string; size: number; headerSize: number } {
  if (available < 8) throw new Error(`mp4: caja inválida en ${offset}`);
  let size = view.getUint32(at);
  const type = decoder.decode(new Uint8Array(view.buffer, view.byteOffset + at + 4, 4));
  let headerSize = 8;
  if (size === 1) {
    if (available < 16) throw new Error(`mp4: caja inválida en ${offset}`);
    size = Number(view.getBigUint64(at + 8));
    headerSize = 16;
  } else if (size === 0) {
    size = limit;   // hasta el final del contenedor o del archivo
  }
  if (size < headerSize || size > limit) throw new Error(`mp4: caja inválida en ${offset}`);
  return { type, size, headerSize };
}

/** Cajas de nivel superior entre `start` y `end` (por omisión, el archivo entero). */
export async function readBoxes(blob: Blob, start = 0, end = blob.size): Promise<Box[]> {
  const boxes: Box[] = [];
  let offset = start;
  while (offset < end) {
    const head = await readBytes(blob.slice(offset, Math.min(offset + 16, end)));
    const view = new DataView(head.buffer, head.byteOffset, head.byteLength);
    const h = header(view, 0, head.byteLength, end - offset, offset);
    boxes.push({ type: h.type, offset, size: h.size, headerSize: h.headerSize });
    offset += h.size;
  }
  return boxes;
}

export async function readBox(blob: Blob, box: Box): Promise<Uint8Array> {
  return readBytes(blob.slice(box.offset, box.offset + box.size));
}

export interface WalkedBox { type: string; start: number; bodyStart: number; end: number }

/** Recorre en memoria las cajas entre `start` y `end`, bajando solo en {@link CONTAINERS}. Una cabecera inválida lanza. */
export function walk(bytes: Uint8Array, start: number, end: number, visit: (box: WalkedBox) => void): void {
  const view = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength);
  let at = start;
  while (at < end) {
    const h = header(view, at, end - at, end - at, at);
    const b = { type: h.type, start: at, bodyStart: at + h.headerSize, end: at + h.size };
    visit(b);
    if (CONTAINERS.has(h.type)) walk(bytes, b.bodyStart, b.end, visit);
    at = b.end;
  }
}
