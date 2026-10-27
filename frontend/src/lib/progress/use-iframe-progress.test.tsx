import { fireEvent, render } from '@testing-library/react';
import { describe, expect, it, vi } from 'vitest';
import { useIframeProgress } from './use-iframe-progress';

const SRC = 'https://iframe.mediadelivery.net/embed/1/abc?token=t';
const beacon = { onTick: vi.fn(), onStop: vi.fn() };

function Harness({ active }: { active: boolean }) {
  const { iframeRef, onLoad } = useIframeProgress('bunny', SRC, beacon, active);
  return <iframe ref={iframeRef} onLoad={onLoad} src={SRC} title="v" />;
}

describe('useIframeProgress — suscripción Bunny', () => {
  it('se suscribe cuando tracked llega después de la carga, una sola vez y al origen del iframe', () => {
    const { container, rerender } = render(<Harness active={false} />);
    const frame = container.querySelector('iframe')!;
    const post = vi.spyOn(frame.contentWindow!, 'postMessage');
    fireEvent.load(frame);
    expect(post).not.toHaveBeenCalled();

    rerender(<Harness active />);
    expect(post).toHaveBeenCalledTimes(3);
    expect(post.mock.calls.every((c) => (c[1] as unknown) ==='https://iframe.mediadelivery.net')).toBe(true);
    expect(post.mock.calls.map((c) => JSON.parse(c[0] as string).value)).toEqual(['timeupdate', 'pause', 'ended']);

    rerender(<Harness active />);
    expect(post).toHaveBeenCalledTimes(3);
  });

  it('si ya está activo al cargar, se suscribe en esa carga', () => {
    const { container } = render(<Harness active />);
    const frame = container.querySelector('iframe')!;
    const post = vi.spyOn(frame.contentWindow!, 'postMessage');
    fireEvent.load(frame);
    expect(post).toHaveBeenCalledTimes(3);
  });
});

describe('useIframeProgress — servicio de vídeo', () => {
  const VS = 'https://video.test/embed/vid_1?t=p.1.s&progress=5';
  const onTick = vi.fn(); const onStop = vi.fn();
  const vsBeacon = { onTick, onStop };
  function VsHarness({ onTokenExpired, onError }: { onTokenExpired?: (t: number) => void; onError?: (c: string) => void }) {
    const { iframeRef, onLoad } = useIframeProgress('video-service', VS, vsBeacon, true, { playerOrigin: 'https://video.test', onTokenExpired, onError });
    return <iframe ref={iframeRef} onLoad={onLoad} src={VS} title="v" />;
  }
  const send = (frame: HTMLIFrameElement, data: unknown, origin = 'https://video.test') =>
    window.dispatchEvent(new MessageEvent('message', { data, origin, source: frame.contentWindow }));

  it('noEnviaSuscripcionYConvierteTimeupdate', () => {
    onTick.mockClear();
    const { container } = render(<VsHarness />);
    const frame = container.querySelector('iframe')!;
    const post = vi.spyOn(frame.contentWindow!, 'postMessage');
    fireEvent.load(frame);
    expect(post).not.toHaveBeenCalled();
    send(frame, { source: 'vp-player', name: 'timeupdate', detail: { currentTime: 12, duration: 600 } });
    expect(onTick).toHaveBeenCalledWith(12, 600);
    send(frame, { source: 'vp-player', name: 'timeupdate', detail: { currentTime: 13, duration: 600 } }, 'https://evil.test');
    expect(onTick).toHaveBeenCalledTimes(1);
  });

  it('tokenExpiredCallsHandler', () => {
    const onTokenExpired = vi.fn(); const onError = vi.fn();
    const { container } = render(<VsHarness onTokenExpired={onTokenExpired} onError={onError} />);
    const frame = container.querySelector('iframe')!;
    send(frame, { source: 'vp-player', name: 'tokenexpired', detail: { currentTime: 61.5 } });
    expect(onTokenExpired).toHaveBeenCalledWith(61.5);
    send(frame, { source: 'vp-player', name: 'error', detail: { code: 'media' } });
    expect(onError).toHaveBeenCalledWith('media');
    send(frame, { source: 'other', name: 'tokenexpired', detail: { currentTime: 1 } });
    expect(onTokenExpired).toHaveBeenCalledTimes(1);
  });
});
