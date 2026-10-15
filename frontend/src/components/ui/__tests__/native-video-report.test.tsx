import { fireEvent, render } from '@testing-library/react';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { NativeVideo, type NativeVideoPlaybackEvent } from '../native-video';

type Handler = (e: NativeVideoPlaybackEvent) => void;

const reports = (fn: ReturnType<typeof vi.fn<Handler>>) => fn.mock.calls.map((c) => c[0]).filter((e) => e.type === 'report');

describe('NativeVideo report', () => {
  beforeEach(() => { vi.useFakeTimers(); vi.setSystemTime(new Date('2026-10-15T00:00:00Z')); });
  afterEach(() => { vi.useRealTimers(); });

  function mount(onPlayback: ReturnType<typeof vi.fn<Handler>>) {
    const utils = render(<NativeVideo src="https://example.com/v.mp4" title="v" unsupportedLabel="x" onExpired={() => {}} onPlayback={onPlayback} />);
    return { ...utils, video: utils.container.querySelector('video')! };
  }

  it('emitsOneReportOnEnded', () => {
    const onPlayback = vi.fn<Handler>();
    const { video } = mount(onPlayback);
    fireEvent.play(video);
    vi.advanceTimersByTime(500);
    fireEvent.playing(video);
    fireEvent.waiting(video);
    fireEvent.ended(video);
    expect(reports(onPlayback)).toEqual([{ type: 'report', startupMs: 500, stalls: 1, playedSeconds: 0 }]);
    fireEvent.ended(video);
    expect(reports(onPlayback)).toHaveLength(1);
  });

  it('emitsOnUnmountWhenPlayed', () => {
    const onPlayback = vi.fn<Handler>();
    const { video, unmount } = mount(onPlayback);
    fireEvent.play(video);
    fireEvent.playing(video);
    unmount();
    expect(reports(onPlayback)).toHaveLength(1);
  });

  it('emitsOnceWhenThePageIsHiddenAfterPlay', () => {
    const onPlayback = vi.fn<Handler>();
    const { video } = mount(onPlayback);
    fireEvent.play(video);
    fireEvent.playing(video);
    Object.defineProperty(document, 'visibilityState', { value: 'hidden', configurable: true });
    document.dispatchEvent(new Event('visibilitychange'));
    expect(reports(onPlayback)).toHaveLength(1);
    fireEvent.ended(video);
    expect(reports(onPlayback)).toHaveLength(1);
    Object.defineProperty(document, 'visibilityState', { value: 'visible', configurable: true });
  });

  it('noReportWithoutPlay', () => {
    const onPlayback = vi.fn<Handler>();
    const { unmount } = mount(onPlayback);
    unmount();
    expect(reports(onPlayback)).toHaveLength(0);
  });
});
