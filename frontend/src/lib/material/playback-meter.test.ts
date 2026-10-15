import { describe, expect, it } from 'vitest';
import { PlaybackMeter } from './playback-meter';

describe('PlaybackMeter', () => {
  it('reportsNullWithoutPlay', () => {
    const m = new PlaybackMeter();
    m.onTimeUpdate(1);
    expect(m.report()).toBeNull();
  });

  it('measuresStartupFromPlayToFirstPlaying', () => {
    const m = new PlaybackMeter();
    m.onPlay(1000);
    m.onPlaying(1850);
    m.onPlaying(5000);   // una segunda `playing` (tras un corte) no cambia el arranque
    expect(m.report()).toEqual({ startupMs: 850, stalls: 0, playedSeconds: 0 });
  });

  it('countsStallsOnlyAfterFirstPlaying', () => {
    const m = new PlaybackMeter();
    m.onPlay(0);
    m.onWaiting();           // antes del primer fotograma es arranque, no corte
    m.onPlaying(100);
    m.onWaiting();
    m.onWaiting();
    expect(m.report()?.stalls).toBe(2);
  });

  it('sumsPlayedSecondsIgnoringSeeks', () => {
    const m = new PlaybackMeter();
    m.onPlay(0);
    m.onPlaying(10);
    for (const t of [0, 1, 2, 30, 31]) m.onTimeUpdate(t);
    expect(m.report()?.playedSeconds).toBe(3);
  });

  it('startupIsZeroWithoutPlaying', () => {
    const m = new PlaybackMeter();
    m.onPlay(500);
    expect(m.report()).toEqual({ startupMs: 0, stalls: 0, playedSeconds: 0 });
  });

  it('capsPlayedSeconds', () => {
    const m = new PlaybackMeter();
    m.onPlay(0);
    m.onPlaying(1);
    for (let t = 0; t <= 90_000; t += 2) m.onTimeUpdate(t);
    expect(m.report()?.playedSeconds).toBe(86_400);
  });
});
