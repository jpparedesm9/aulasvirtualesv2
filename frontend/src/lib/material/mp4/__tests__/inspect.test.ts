import { describe, expect, it, vi } from 'vitest';
import { inspectMp4 } from '../inspect';
import { box, moov, mp4, toFile, trak } from './fixtures';

const mdat = () => box('mdat', new Uint8Array(64));
const video = (codec = 'avc1', width = 1280, height = 720, version: 0 | 1 = 0) => trak({ handler: 'vide', codec, offsets: [40], width, height, version });
const audio = (codec = 'mp4a') => trak({ handler: 'soun', codec, offsets: [60] });

describe('inspectMp4', () => {
  it('readsDurationDimensionsAndCodecs', async () => {
    const info = await inspectMp4(toFile(mp4({ moovFirst: true, moov: moov({ timescale: 1000, duration: 754_400, tracks: [video(), audio()] }), mdat: mdat() })));
    expect(info).toMatchObject({ durationSeconds: 754, width: 1280, height: 720, videoCodecs: ['avc1'], audioCodecs: ['mp4a'], moovBeforeMdat: true });
    expect(info.moov).toMatchObject({ offset: 32, compressed: false });
  });

  it('readsVersionOneMvhdAndTkhd', async () => {
    const info = await inspectMp4(toFile(mp4({ moovFirst: true, moov: moov({ version: 1, timescale: 90_000, duration: 324_090_000, tracks: [video('avc1', 1920, 1080, 1)] }), mdat: mdat() })));
    expect(info).toMatchObject({ durationSeconds: 3601, width: 1920, height: 1080 });
  });

  it('tellsWhetherMoovPrecedesMdat', async () => {
    const m = moov({ timescale: 1, duration: 1, tracks: [video()] });
    expect((await inspectMp4(toFile(mp4({ moovFirst: true, moov: m, mdat: mdat() })))).moovBeforeMdat).toBe(true);
    const last = await inspectMp4(toFile(mp4({ moovFirst: false, moov: m, mdat: mdat() })));
    expect(last.moovBeforeMdat).toBe(false);
    expect(last.moov!.offset).toBe(32 + mdat().byteLength);
  });

  it('flagsCompressedMoov', async () => {
    const info = await inspectMp4(toFile(mp4({ moovFirst: true, moov: moov({ timescale: 1, duration: 1, tracks: [video()], cmov: true }), mdat: mdat() })));
    expect(info.moov!.compressed).toBe(true);
  });

  it('listsCodecsPerTrackKind', async () => {
    const info = await inspectMp4(toFile(mp4({ moovFirst: true, moov: moov({ timescale: 1, duration: 1, tracks: [video('avc1'), video('hvc1', 0, 0), audio('Opus')] }), mdat: mdat() })));
    expect(info.videoCodecs).toEqual(['avc1', 'hvc1']);
    expect(info.audioCodecs).toEqual(['Opus']);
  });

  it('refusesAMoovLargerThanTheCapWithoutReadingIt', async () => {
    const m = moov({ timescale: 1, duration: 1, tracks: [video()] });
    const file = toFile(mp4({ moovFirst: true, moov: m, mdat: mdat() }));
    const slice = vi.spyOn(file, 'slice');
    await expect(inspectMp4(file, { maxMoovBytes: m.byteLength - 1 })).rejects.toThrow(/demasiado grande/);
    expect(slice.mock.calls.every(([start, end]) => (end as number) - (start as number) <= 16)).toBe(true);   // solo cabeceras
  });

  it('throwsWithoutMoovOrOnTruncatedFile', async () => {
    const noMoov = new Uint8Array([...box('ftyp', new Uint8Array(8)), ...mdat()]);
    await expect(inspectMp4(toFile(noMoov))).rejects.toThrow(/moov/);
    const bytes = mp4({ moovFirst: false, moov: moov({ timescale: 1, duration: 1, tracks: [video()] }), mdat: mdat() });
    await expect(inspectMp4(toFile(bytes.slice(0, bytes.byteLength - 30)))).rejects.toThrow(/mp4/);
  });
});
