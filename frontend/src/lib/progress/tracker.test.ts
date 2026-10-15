import { describe, expect, it, vi } from 'vitest';
import { ProgressTracker } from './tracker';

describe('ProgressTracker', () => {
  it('acumula solo avances reales de reproducción y envía al llegar al umbral', () => {
    const send = vi.fn();
    const t = new ProgressTracker(send, 15);
    for (let s = 0; s <= 16; s++) t.tick(s, 100);
    expect(send).toHaveBeenCalledTimes(1);
    expect(send).toHaveBeenCalledWith({ deltaSeconds: 15, position: 15, duration: 100 });
  });

  it('un salto (seek) no suma tiempo', () => {
    const send = vi.fn();
    const t = new ProgressTracker(send, 15);
    t.tick(1, 100);
    t.tick(60, 100);   // salto de 59 s
    t.stop(60);
    expect(send).toHaveBeenCalledWith({ deltaSeconds: 0, position: 60, duration: 100 });
  });

  it('pausa envía lo pendiente una sola vez', () => {
    const send = vi.fn();
    const t = new ProgressTracker(send, 15);
    t.tick(0); t.tick(1); t.tick(2);
    t.stop(2);
    t.stop(2);
    expect(send).toHaveBeenCalledTimes(1);
    expect(send).toHaveBeenCalledWith({ deltaSeconds: 2, position: 2, duration: undefined });
  });

  it('sin reproducción previa, stop no envía nada (no pisa la posición guardada)', () => {
    const send = vi.fn();
    new ProgressTracker(send).stop();
    new ProgressTracker(send).stop(0);
    new ProgressTracker(send).stop(30);
    expect(send).not.toHaveBeenCalled();
  });

  it('conserva el resto fraccionario entre envíos', () => {
    const send = vi.fn();
    const t = new ProgressTracker(send, 2);
    // pasos de 0.9 s: 0.9, 1.8, 2.7 -> envía 3 (round) y deja -0.3; luego 3 pasos más suman 2.4 netos
    for (let i = 0; i <= 3; i++) t.tick(i * 0.9);
    expect(send).toHaveBeenCalledTimes(1);
    expect(send.mock.calls[0]![0].deltaSeconds).toBe(3);
    t.stop();
    // pending = 2.7 - 3 = -0.3 -> no hay delta positivo ni cambio de posición distinto: solo la posición (2) ya enviada
    expect(send.mock.calls.reduce((s, c) => s + c[0].deltaSeconds, 0)).toBe(3);
  });

  it('ignora duraciones no finitas', () => {
    const send = vi.fn();
    const t = new ProgressTracker(send, 15);
    t.tick(0, Number.NaN); t.tick(1, Number.POSITIVE_INFINITY);
    t.stop(1);
    expect(send).toHaveBeenCalledWith({ deltaSeconds: 1, position: 1, duration: undefined });
  });
});

describe('ProgressTracker — cadencia por defecto', () => {
  it('flushesEveryThirtySecondsByDefault', () => {
    const send = vi.fn();
    const t = new ProgressTracker(send);
    for (let s = 0; s <= 29; s++) t.tick(s, 100);
    expect(send).not.toHaveBeenCalled();
    t.tick(30, 100);
    expect(send).toHaveBeenCalledTimes(1);
    expect(send).toHaveBeenCalledWith({ deltaSeconds: 30, position: 30, duration: 100 });
  });
});
