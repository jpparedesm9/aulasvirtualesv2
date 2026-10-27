import { describe, expect, it, vi } from 'vitest';
import type { Mp4Info } from '../inspect';
import { ALLOWED_AUDIO_CODECS, ALLOWED_VIDEO_CODECS, MAX_BITRATE_BPS, prepareVideoUpload, readDuration } from '../prepare';

const info = (patch: Partial<Mp4Info> = {}): Mp4Info => ({ durationSeconds: 60, videoCodecs: ['avc1'], audioCodecs: ['mp4a'], moovBeforeMdat: true, moov: { offset: 32, size: 500, compressed: false }, boxes: [], ...patch });
const mb = (n: number) => new File([new Uint8Array(n * 1_000_000)], 'clase.mp4', { type: 'video/mp4' });
const deps = (i: Partial<Mp4Info> | Error = {}, probe: { playability: 'ok' | 'unsupported' | 'unknown'; durationSeconds?: number } = { playability: 'unknown' }) => ({
  inspect: vi.fn(async () => { if (i instanceof Error) throw i; return info(i); }),
  probe: vi.fn(async () => probe),
  faststart: vi.fn(async (f: File) => new File([f], 'reordenado.mp4', { type: f.type })),
});

describe('prepareVideoUpload', () => {
  it('blocksHevc', async () => {
    const d = deps({ videoCodecs: ['hvc1'] });
    const r = await prepareVideoUpload(mb(1), d);
    expect(r.blocker).toBe('codec');
    expect(d.faststart).not.toHaveBeenCalled();
    expect(d.probe).not.toHaveBeenCalled();
  });

  it('passesAv1AndVp9AndOpus', async () => {
    expect([...ALLOWED_VIDEO_CODECS]).toEqual(['avc1', 'avc3', 'av01', 'vp09']);
    expect([...ALLOWED_AUDIO_CODECS]).toEqual(['mp4a', 'Opus', 'fLaC']);
    const r = await prepareVideoUpload(mb(1), deps({ videoCodecs: ['av01'], audioCodecs: ['Opus'] }));
    expect(r.blocker).toBeUndefined();
    expect(r.warnings).toEqual([]);
  });

  it('remuxesWhenMoovIsLast', async () => {
    const d = deps({ moovBeforeMdat: false });
    const r = await prepareVideoUpload(mb(1), d);
    expect(d.faststart).toHaveBeenCalledTimes(1);
    expect(r.file.name).toBe('reordenado.mp4');
    expect(r).toMatchObject({ remuxed: true, warnings: [] });
  });

  it('warnsSlowStartWhenRemuxIsNotPossible', async () => {
    const compressed = await prepareVideoUpload(mb(1), deps({ moovBeforeMdat: false, moov: { offset: 1, size: 10, compressed: true } }));
    expect(compressed).toMatchObject({ remuxed: false, warnings: ['slowStart'] });
    const d = deps({ moovBeforeMdat: false });
    d.faststart.mockRejectedValueOnce(new Error('mp4: stco desbordado'));
    const failed = await prepareVideoUpload(mb(1), d);
    expect(failed).toMatchObject({ remuxed: false, warnings: ['slowStart'] });
    expect(failed.file.name).toBe('clase.mp4');
  });

  it('warnsHighBitrate', async () => {
    expect(MAX_BITRATE_BPS).toBe(5_000_000);
    expect((await prepareVideoUpload(mb(100), deps({ durationSeconds: 60 }))).warnings).toEqual(['highBitrate']);
    expect((await prepareVideoUpload(mb(30), deps({ durationSeconds: 60 }))).warnings).toEqual([]);
  });

  it('mvhdDurationWinsOverProbe', async () => {
    expect((await prepareVideoUpload(mb(1), deps({ durationSeconds: 754 }, { playability: 'ok', durationSeconds: 700 }))).durationSeconds).toBe(754);
    expect((await prepareVideoUpload(mb(1), deps({ durationSeconds: undefined }, { playability: 'ok', durationSeconds: 700 }))).durationSeconds).toBe(700);
  });

  it('probeUnsupportedBlocksButUnknownDoesNot', async () => {
    expect((await prepareVideoUpload(mb(1), deps({}, { playability: 'unsupported' }))).blocker).toBe('codec');
    expect((await prepareVideoUpload(mb(1), deps({}, { playability: 'unknown' }))).blocker).toBeUndefined();
  });

  it('analyzerErrorFallsBackToTheOriginal', async () => {
    const f = mb(1);
    const r = await prepareVideoUpload(f, deps(new Error('mp4: caja inválida en 0'), { playability: 'ok', durationSeconds: 42 }));
    expect(r.file).toBe(f);
    expect(r).toMatchObject({ warnings: [], remuxed: false, durationSeconds: 42 });
    expect(r.blocker).toBeUndefined();
  });

  it('probeErrorIsTreatedAsUnknown', async () => {
    const d = deps({ durationSeconds: undefined });
    d.probe.mockRejectedValueOnce(new Error('createObjectURL'));
    const r = await prepareVideoUpload(mb(1), d);
    expect(r.blocker).toBeUndefined();
    expect(r.durationSeconds).toBeUndefined();
    expect(r.warnings).toEqual([]);
  });

  it('webmOnlyProbes', async () => {
    const d = deps({}, { playability: 'ok', durationSeconds: 9 });
    const r = await prepareVideoUpload(new File(['x'], 'clase.webm', { type: 'video/webm' }), d);
    expect(d.inspect).not.toHaveBeenCalled();
    expect(r).toMatchObject({ durationSeconds: 9, warnings: [], remuxed: false });
  });
});

describe('readDuration', () => {
  const f = new File(['x'], 'clase.mkv', { type: 'video/x-matroska' });
  it('returns the rounded duration the browser reads', async () => {
    expect(await readDuration(f, async () => ({ playability: 'ok', durationSeconds: 753.6 }))).toBe(754);
  });
  it('is undefined when the browser cannot tell or the value is out of range', async () => {
    expect(await readDuration(f, async () => ({ playability: 'unknown' }))).toBeUndefined();
    expect(await readDuration(f, async () => ({ playability: 'ok', durationSeconds: 0.4 }))).toBeUndefined();
    expect(await readDuration(f, async () => ({ playability: 'ok', durationSeconds: 90_000 }))).toBeUndefined();
    expect(await readDuration(f, async () => { throw new Error('sin <video>'); })).toBeUndefined();
  });
});
