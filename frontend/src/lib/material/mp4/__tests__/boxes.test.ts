import { describe, expect, it } from 'vitest';
import { readBox, readBoxes, walk } from '../boxes';
import { box, moov, mp4, toFile, trak, u32 } from './fixtures';

const sample = () => mp4({ moovFirst: false, moov: moov({ timescale: 1000, duration: 5000, tracks: [trak({ handler: 'vide', codec: 'avc1', offsets: [40] })] }), mdat: box('mdat', new Uint8Array(100)) });

describe('readBoxes', () => {
  it('listsTopLevelBoxesWithOffsets', async () => {
    const boxes = await readBoxes(toFile(sample()));
    expect(boxes.map((b) => b.type)).toEqual(['ftyp', 'mdat', 'moov']);
    expect(boxes[0]).toMatchObject({ offset: 0, headerSize: 8 });
    expect(boxes[1]!.offset).toBe(boxes[0]!.size);
  });

  it('reads64BitSizesAndSizeZeroToEnd', async () => {
    const bytes = mp4({ moovFirst: true, moov: moov({ timescale: 1, duration: 1, tracks: [] }), mdat: box('mdat', new Uint8Array(10)), largeMdat: true });
    const boxes = await readBoxes(toFile(bytes));
    expect(boxes.at(-1)).toMatchObject({ type: 'mdat', headerSize: 16, size: 16 + 10 });
    const zero = new Uint8Array(bytes);
    zero.set(u32(0), boxes.at(-1)!.offset);   // size 0: hasta el final
    expect((await readBoxes(toFile(zero))).at(-1)!.size).toBe(bytes.byteLength - boxes.at(-1)!.offset);
  });

  it('throwsOnTruncatedOrOversizedHeader', async () => {
    const bytes = sample();
    await expect(readBoxes(toFile(bytes.slice(0, bytes.byteLength - 20)))).rejects.toThrow(/mp4/);
    const bad = new Uint8Array(bytes);
    bad.set(u32(99_999), 0);
    await expect(readBoxes(toFile(bad))).rejects.toThrow(/mp4/);
  });

  it('readBoxReturnsExactlyTheBoxBytes', async () => {
    const bytes = sample();
    const boxes = await readBoxes(toFile(bytes));
    const m = boxes.find((b) => b.type === 'moov')!;
    expect(await readBox(toFile(bytes), m)).toEqual(bytes.slice(m.offset, m.offset + m.size));
  });
});

describe('walk', () => {
  it('visitsNestedBoxesInsideContainersOnly', () => {
    const m = moov({ timescale: 1, duration: 1, tracks: [trak({ handler: 'soun', codec: 'mp4a', offsets: [1] })] });
    const seen: string[] = [];
    walk(m, 0, m.byteLength, (b) => { seen.push(b.type); });
    expect(seen).toEqual(['moov', 'mvhd', 'trak', 'tkhd', 'mdia', 'hdlr', 'minf', 'stbl', 'stsd', 'stco']);
  });
});
