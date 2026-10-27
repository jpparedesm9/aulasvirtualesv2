import { describe, expect, it, vi } from 'vitest';
import { createIframeVideoControl } from './iframe-video-control';

const ORIGIN = 'https://video.test';

function setup() {
  const iframe = document.createElement('iframe');
  document.body.appendChild(iframe);
  const post = vi.spyOn(iframe.contentWindow!, 'postMessage').mockImplementation(() => {});
  const control = createIframeVideoControl({ current: iframe }, ORIGIN);
  return { iframe, post, control };
}

describe('createIframeVideoControl', () => {
  it('seek posts {source:vp-host,name:seek,time} and play, always to the player origin', () => {
    const { post, control } = setup();
    control.seek(120);
    expect(post).toHaveBeenCalledTimes(1);
    expect(post).toHaveBeenLastCalledWith({ source: 'vp-host', name: 'seek', time: 120 }, ORIGIN);
    control.seek(30, true);
    expect(post.mock.calls.slice(1)).toEqual([[{ source: 'vp-host', name: 'seek', time: 30 }, ORIGIN], [{ source: 'vp-host', name: 'play' }, ORIGIN]]);
    expect(post.mock.calls.every((c) => (c[1] as unknown) === ORIGIN)).toBe(true);
  });

  it('seek clamps negative times to 0', () => {
    const { post, control } = setup();
    control.seek(-4);
    expect(post).toHaveBeenLastCalledWith({ source: 'vp-host', name: 'seek', time: 0 }, ORIGIN);
  });

  it('pause posts pause', () => {
    const { post, control } = setup();
    control.pause();
    expect(post).toHaveBeenCalledWith({ source: 'vp-host', name: 'pause' }, ORIGIN);
  });

  it('setSource posts the new base and startAt', () => {
    const { post, control } = setup();
    control.setSource('https://video.test/p/p/2/s/vid_1', 61.5);
    expect(post).toHaveBeenCalledWith({ source: 'vp-host', name: 'setSource', base: 'https://video.test/p/p/2/s/vid_1', startAt: 61.5 }, ORIGIN);
  });

  it('currentTime reflects last timeupdate', () => {
    const { control } = setup();
    expect(control.currentTime()).toBe(0);
    control.onTimeupdate(42.3);
    expect(control.currentTime()).toBe(42.3);
    control.onTimeupdate(47.3);
    expect(control.currentTime()).toBe(47.3);
  });

  it('without an iframe nothing is posted', () => {
    const control = createIframeVideoControl({ current: null }, ORIGIN);
    expect(() => { control.seek(1, true); control.pause(); }).not.toThrow();
  });
});
