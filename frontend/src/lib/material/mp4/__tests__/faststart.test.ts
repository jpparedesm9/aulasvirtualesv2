import { describe, expect, it } from 'vitest';
import { readBoxes } from '../boxes';
import { MAX_MOOV_BYTES, faststart, needsFaststart } from '../faststart';
import { inspectMp4 } from '../inspect';
import { box, ftyp, moov, mp4, toFile, trak } from './fixtures';

const payload = () => Uint8Array.from({ length: 120 }, (_, i) => i % 251);
const mdat = () => box('mdat', payload());

describe('faststart', () => {
  it('movesMoovRightAfterFtypAndShiftsChunkOffsets', async () => {
    const m = moov({ timescale: 1000, duration: 5000, tracks: [trak({ handler: 'vide', codec: 'avc1', offsets: [40, 90], width: 640, height: 360 })] });
    const original = toFile(mp4({ moovFirst: false, moov: m, mdat: mdat(), free: box('free', new Uint8Array(8)) }), 'clase.mp4');
    const info = await inspectMp4(original);
    expect(needsFaststart(info)).toBe(true);

    const out = await faststart(original, info);
    expect(out.name).toBe('clase.mp4');
    expect(out.type).toBe('video/mp4');
    expect(out.size).toBe(original.size);
    const boxes = await readBoxes(out);
    expect(boxes.map((b) => b.type)).toEqual(['ftyp', 'moov', 'free', 'mdat']);
    const again = await inspectMp4(out);
    expect(again).toMatchObject({ moovBeforeMdat: true, durationSeconds: 5, videoCodecs: ['avc1'], width: 640 });
    expect(needsFaststart(again)).toBe(false);
    const bytes = new Uint8Array(await out.arrayBuffer());
    const md = boxes.find((b) => b.type === 'mdat')!;
    expect(bytes.slice(md.offset + 8, md.offset + md.size)).toEqual(payload());
    expect(chunkOffsets(bytes, boxes.find((b) => b.type === 'moov')!.offset, 'stco')).toEqual([40 + m.byteLength, 90 + m.byteLength]);
  });

  it('patchesCo64Too', async () => {
    const m = moov({ timescale: 1, duration: 1, tracks: [trak({ handler: 'soun', codec: 'mp4a', offsets: [40], co64: true })] });
    const original = toFile(mp4({ moovFirst: false, moov: m, mdat: mdat() }));
    const out = await faststart(original, await inspectMp4(original));
    const bytes = new Uint8Array(await out.arrayBuffer());
    expect(chunkOffsets(bytes, 32, 'co64')).toEqual([40 + m.byteLength]);
  });

  it('keepsFastFilesAndSkipsCompressedOrHugeMoov', async () => {
    const m = moov({ timescale: 1, duration: 1, tracks: [trak({ handler: 'vide', codec: 'avc1', offsets: [40] })] });
    expect(needsFaststart(await inspectMp4(toFile(mp4({ moovFirst: true, moov: m, mdat: mdat() }))))).toBe(false);
    const compressed = moov({ timescale: 1, duration: 1, tracks: [trak({ handler: 'vide', codec: 'avc1', offsets: [40] })], cmov: true });
    expect(needsFaststart(await inspectMp4(toFile(mp4({ moovFirst: false, moov: compressed, mdat: mdat() }))))).toBe(false);
    const info = await inspectMp4(toFile(mp4({ moovFirst: false, moov: m, mdat: mdat() })));
    expect(needsFaststart({ ...info, moov: { ...info.moov!, size: MAX_MOOV_BYTES + 1 } })).toBe(false);
  });

  it('skipsWhenAnMdatFollowsTheMoov', async () => {
    // ftyp mdat moov mdat: mover el moov solo desplaza el primer mdat; sumar el delta a todos los stco apuntaría fuera del segundo.
    const m = moov({ timescale: 1, duration: 1, tracks: [trak({ handler: 'vide', codec: 'avc1', offsets: [40, 400] })] });
    const bytes = new Uint8Array([...ftyp(), ...mdat(), ...m, ...box('mdat', new Uint8Array(50))]);
    const info = await inspectMp4(toFile(bytes));
    expect(info.moovBeforeMdat).toBe(false);
    expect(needsFaststart(info)).toBe(false);
  });

  it('throwsWhenAnOffsetWouldOverflow', async () => {
    const m = moov({ timescale: 1, duration: 1, tracks: [trak({ handler: 'vide', codec: 'avc1', offsets: [0xffff_fff0] })] });
    const original = toFile(mp4({ moovFirst: false, moov: m, mdat: mdat() }));
    await expect(faststart(original, await inspectMp4(original))).rejects.toThrow(/desbordado/);
  });
});

/** Desplazamientos del primer `stco`/`co64` dentro del `moov` que empieza en `moovOffset`. */
function chunkOffsets(bytes: Uint8Array, moovOffset: number, type: 'stco' | 'co64'): number[] {
  const text = Array.from(bytes.subarray(moovOffset), (b) => String.fromCharCode(b)).join('');
  const at = moovOffset + text.indexOf(type);
  const view = new DataView(bytes.buffer, bytes.byteOffset);
  const count = view.getUint32(at + 8);
  const out: number[] = [];
  for (let i = 0; i < count; i++) out.push(type === 'stco' ? view.getUint32(at + 12 + i * 4) : Number(view.getBigUint64(at + 12 + i * 8)));
  return out;
}
