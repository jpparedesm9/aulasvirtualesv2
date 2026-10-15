import { MAX_MOOV_BYTES, readBox, readBoxes, walk, type Box } from './boxes';

export interface Mp4Info {
  durationSeconds?: number;
  width?: number;
  height?: number;
  videoCodecs: string[];
  audioCodecs: string[];
  /** `true` si el `moov` va antes del primer `mdat` (arranque inmediato con `Range`). */
  moovBeforeMdat: boolean;
  moov?: { offset: number; size: number; compressed: boolean };
  boxes: Box[];
}

const decoder = new TextDecoder('latin1');
const fourcc = (bytes: Uint8Array, at: number) => decoder.decode(bytes.subarray(at, at + 4));

/**
 * Lee el `moov` (solo él) y saca duración (`mvhd`), dimensiones (`tkhd` de la primera pista con anchura), códecs (`stsd` por
 * pista, según su `hdlr`) y si el índice precede al `mdat`. Lanza si no hay `moov`, si una caja es inválida o si el archivo está truncado.
 */
export async function inspectMp4(file: Blob, opts: { maxMoovBytes?: number } = {}): Promise<Mp4Info> {
  const boxes = await readBoxes(file);
  const moovBox = boxes.find((b) => b.type === 'moov');
  if (!moovBox) throw new Error('mp4: sin moov');
  // El tope se comprueba ANTES de materializar el moov: una cabecera corrupta o un `size = 0` podrían abarcar el archivo entero.
  if (moovBox.size > (opts.maxMoovBytes ?? MAX_MOOV_BYTES)) throw new Error('mp4: moov demasiado grande');
  const mdat = boxes.find((b) => b.type === 'mdat');
  const bytes = await readBox(file, moovBox);
  const view = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength);

  const info: Mp4Info = { videoCodecs: [], audioCodecs: [], moovBeforeMdat: !mdat || moovBox.offset < mdat.offset, boxes,
    moov: { offset: moovBox.offset, size: moovBox.size, compressed: false } };
  let handler = '';
  let codecs: string[] = [];
  const flushTrack = () => {
    if (handler === 'vide') info.videoCodecs.push(...codecs);
    else if (handler === 'soun') info.audioCodecs.push(...codecs);
    handler = '';
    codecs = [];
  };
  walk(bytes, 0, bytes.byteLength, (b) => {
    const body = b.bodyStart;
    switch (b.type) {
      case 'cmov': info.moov!.compressed = true; break;
      case 'mvhd': {
        const version = bytes[body];
        const timescale = view.getUint32(body + (version === 1 ? 20 : 12));
        const duration = version === 1 ? Number(view.getBigUint64(body + 24)) : view.getUint32(body + 16);
        if (timescale > 0) info.durationSeconds = Math.round(duration / timescale);
        break;
      }
      case 'trak': flushTrack(); break;
      case 'tkhd': {
        const version = bytes[body];
        const at = body + (version === 1 ? 88 : 76);
        const width = view.getUint32(at) >>> 16;
        const height = view.getUint32(at + 4) >>> 16;
        if (width > 0 && info.width === undefined) { info.width = width; info.height = height; }
        break;
      }
      case 'hdlr': handler = fourcc(bytes, body + 8); break;
      case 'stsd': {
        const count = view.getUint32(body + 4);
        let at = body + 8;
        for (let i = 0; i < count && at + 8 <= b.end; i++) {
          const size = view.getUint32(at);
          codecs.push(fourcc(bytes, at + 4));
          if (size < 8) break;
          at += size;
        }
        break;
      }
      default: break;
    }
  });
  flushTrack();
  return info;
}
