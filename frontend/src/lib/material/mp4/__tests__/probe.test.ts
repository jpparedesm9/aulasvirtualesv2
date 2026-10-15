import { afterEach, describe, expect, it, vi } from 'vitest';
import { probeVideo } from '../probe';

type Listener = (e: { target: unknown }) => void;
/** `<video>` falso: registra oyentes y deja disparar `loadedmetadata` o `error` con el código que se quiera. */
function fakeVideo() {
  const listeners = new Map<string, Listener>();
  const el = {
    src: '', preload: '', muted: false, duration: NaN, error: null as { code: number } | null,
    addEventListener: (type: string, l: Listener) => { listeners.set(type, l); },
    removeEventListener: vi.fn(),
    removeAttribute: vi.fn(), load: vi.fn(),
    fire: (type: 'loadedmetadata' | 'error', patch: Partial<{ duration: number; code: number }> = {}) => {
      if (patch.duration !== undefined) el.duration = patch.duration;
      if (patch.code !== undefined) el.error = { code: patch.code };
      listeners.get(type)?.({ target: el });
    },
  };
  return el;
}
const file = new File(['x'], 'clase.mp4', { type: 'video/mp4' });

describe('probeVideo', () => {
  afterEach(() => { vi.restoreAllMocks(); });

  it('returnsUnknownWithoutObjectUrls', async () => {
    const saved = URL.createObjectURL;
    // jsdom no implementa createObjectURL; si lo hiciera, se quita para la prueba
    (URL as unknown as { createObjectURL?: unknown }).createObjectURL = undefined;
    try {
      expect(await probeVideo(file, { createElement: () => fakeVideo() as unknown as HTMLVideoElement })).toEqual({ playability: 'unknown' });
    } finally {
      (URL as unknown as { createObjectURL?: unknown }).createObjectURL = saved;
    }
  });

  function withObjectUrls() {
    const revoke = vi.fn();
    (URL as unknown as { createObjectURL: unknown }).createObjectURL = () => 'blob:test';
    (URL as unknown as { revokeObjectURL: unknown }).revokeObjectURL = revoke;
    return revoke;
  }

  it('okWithDurationOnLoadedMetadata', async () => {
    const revoke = withObjectUrls();
    const el = fakeVideo();
    const p = probeVideo(file, { createElement: () => el as unknown as HTMLVideoElement });
    el.fire('loadedmetadata', { duration: 12.6 });
    expect(await p).toEqual({ playability: 'ok', durationSeconds: 13 });
    expect(revoke).toHaveBeenCalledWith('blob:test');
  });

  it('unsupportedOnSrcNotSupported', async () => {
    withObjectUrls();
    const el = fakeVideo();
    const p = probeVideo(file, { createElement: () => el as unknown as HTMLVideoElement });
    el.fire('error', { code: 4 });
    expect(await p).toEqual({ playability: 'unsupported' });
  });

  it('unknownOnOtherErrorsAndTimeout', async () => {
    const revoke = withObjectUrls();
    const el = fakeVideo();
    const p = probeVideo(file, { createElement: () => el as unknown as HTMLVideoElement });
    el.fire('error', { code: 2 });
    expect(await p).toEqual({ playability: 'unknown' });
    const slow = await probeVideo(file, { createElement: () => fakeVideo() as unknown as HTMLVideoElement, timeoutMs: 10 });
    expect(slow).toEqual({ playability: 'unknown' });
    expect(revoke).toHaveBeenCalledTimes(2);
  });
});
