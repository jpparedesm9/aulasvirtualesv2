import type { Beat } from './types';

/**
 * Constant: MAX_STEP_SECONDS
 *
 * A jump larger than this between two `timeupdate` events is a seek, not playback: it does not add.
 */
const MAX_STEP_SECONDS = 2.5;

/**
 * Class: ProgressTracker
 *
 * Measures seconds actually played from `timeupdate`. It sends on accumulating `flushAt` s and on stopping (pause, end,
 * seek or hidden tab). It never throws: `send` is the responsibility of whoever passes it.
 *
 * Each send (<Beat>) carries the accumulated seconds (`deltaSeconds`, at most 120 per send; the fractional remainder is kept), the
 * current position and, if known, the duration. Without any `tick` nothing is sent, so as not to overwrite the student's saved position with
 * a 0; and neither if there are no new seconds and the position has not changed since the last send.
 */
export class ProgressTracker {
  private last: number | null = null;
  private pending = 0;
  private position = 0;
  private duration: number | undefined;
  private lastSentPosition = -1;
  private ticked = false;

  /**
   * Function: constructor
   *
   * 30 s per send (previously 15): half the requests to the backend with the same accuracy; the server accepts up to 30 s per heartbeat.
   *
   * Parameters:
   *
   *    send    - Receives each heartbeat; its failures are the responsibility of whoever passes it.
   *    flushAt - Accumulated seconds that trigger a send (30 by default).
   */
  constructor(private readonly send: (b: Beat) => void, private readonly flushAt = 30) {}

  /**
   * Function: tick
   *
   * Records a `timeupdate`: adds the difference from the previous one only if it is positive and not greater than <MAX_STEP_SECONDS>, and sends on reaching
   * `flushAt`.
   */
  tick(time: number, duration?: number): void {
    if (typeof duration === 'number' && Number.isFinite(duration) && duration > 0) this.duration = Math.round(duration);
    if (this.last !== null) {
      const dt = time - this.last;
      if (dt > 0 && dt <= MAX_STEP_SECONDS) this.pending += dt;
    }
    this.last = time;
    this.ticked = true;
    this.position = Math.max(0, Math.floor(time));
    if (this.pending >= this.flushAt) this.flush();
  }

  /**
   * Function: stop
   *
   * Pause, end, seek or hidden tab: sets the position (if `time` is given) and sends whatever is pending.
   */
  stop(time?: number): void {
    if (time !== undefined && Number.isFinite(time)) this.position = Math.max(0, Math.floor(time));
    this.last = null;
    this.flush();
  }

  private flush(): void {
    const delta = Math.min(120, Math.round(this.pending));
    // Without any `tick` there is no playback to report: sending position 0 would overwrite the student's saved position.
    if (!this.ticked) return;
    if (delta <= 0 && this.position === this.lastSentPosition) return;
    this.send({ deltaSeconds: delta, position: this.position, duration: this.duration });
    this.pending -= delta; // keep the fractional remainder
    this.lastSentPosition = this.position;
  }
}
