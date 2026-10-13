import { fireEvent, render } from '@testing-library/react';
import { describe, expect, it, vi } from 'vitest';
import { NativeVideo } from '../native-video';

describe('NativeVideo onPlayback', () => {
  it('emite tick al avanzar y stop al pausar', () => {
    const onPlayback = vi.fn();
    const { container } = render(<NativeVideo src="https://example.com/v.mp4" title="v" unsupportedLabel="x" onExpired={() => {}} onPlayback={onPlayback} />);
    const v = container.querySelector('video')!;
    Object.defineProperty(v, 'duration', { value: 100, configurable: true });
    Object.defineProperty(v, 'currentTime', { value: 7, configurable: true, writable: true });
    Object.defineProperty(v, 'paused', { value: false, configurable: true });
    fireEvent.timeUpdate(v);
    expect(onPlayback).toHaveBeenCalledWith({ type: 'tick', time: 7, duration: 100 });
    Object.defineProperty(v, 'paused', { value: true, configurable: true });
    fireEvent.pause(v);
    expect(onPlayback).toHaveBeenCalledWith({ type: 'stop', time: 7, duration: 100 });
  });
});
