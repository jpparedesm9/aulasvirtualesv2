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
