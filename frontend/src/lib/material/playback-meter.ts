/** Un salto mayor que esto entre dos `timeupdate` es un seek, no reproducción: no suma (mismo criterio que el progreso). */
const MAX_STEP_SECONDS = 2.5;
const MAX_PLAYED_SECONDS = 86_400;

export interface PlaybackReport { startupMs: number; stalls: number; playedSeconds: number }

/**
 * Mide una reproducción del `<video>` nativo para el informe de arranque y cortes (spec 2026-10-14 §3.3): `startupMs` del primer
 * `play` al primer `playing`; `stalls` = `waiting` después del primer `playing` (antes es arranque); `playedSeconds` como el progreso.
 * Sin `play` no hay nada que informar (`report()` → null). Puro: sin DOM ni relojes propios.
 */
export class PlaybackMeter {
  private playAt: number | null = null;
  private playingAt: number | null = null;
  private stalls = 0;
  private last: number | null = null;
  private played = 0;

  onPlay(nowMs: number): void { if (this.playAt === null) this.playAt = nowMs; }

  onPlaying(nowMs: number): void { if (this.playingAt === null) this.playingAt = nowMs; }

  onWaiting(): void { if (this.playingAt !== null) this.stalls++; }

  onTimeUpdate(timeSeconds: number): void {
    if (this.last !== null) {
      const dt = timeSeconds - this.last;
      if (dt > 0 && dt <= MAX_STEP_SECONDS) this.played = Math.min(MAX_PLAYED_SECONDS, this.played + dt);
    }
    this.last = timeSeconds;
  }

  report(): PlaybackReport | null {
    if (this.playAt === null) return null;
    const startupMs = this.playingAt === null ? 0 : Math.max(0, Math.round(this.playingAt - this.playAt));
    return { startupMs, stalls: Math.min(1000, this.stalls), playedSeconds: Math.min(MAX_PLAYED_SECONDS, Math.round(this.played)) };
  }
}
