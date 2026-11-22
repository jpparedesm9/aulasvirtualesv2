import type { Beat } from './types';

/**
 * Constant: MAX_STEP_SECONDS
 *
 * Un salto mayor que esto entre dos `timeupdate` es un seek, no reproducción: no suma.
 */
const MAX_STEP_SECONDS = 2.5;

/**
 * Class: ProgressTracker
 *
 * Mide segundos realmente reproducidos a partir de `timeupdate`. Envía al acumular `flushAt` s y al parar (pausa, fin,
 * salto o pestaña oculta). Nunca lanza: `send` es responsabilidad de quien lo pasa.
 *
 * Cada envío (<Beat>) lleva los segundos acumulados (`deltaSeconds`, como máximo 120 por envío; el resto fraccionario se conserva), la
 * posición actual y, si se conoce, la duración. Sin ningún `tick` no se envía nada, para no pisar la posición guardada del estudiante con
 * un 0; y tampoco si no hay segundos nuevos y la posición no cambió desde el último envío.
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
   * 30 s por envío (antes 15): la mitad de peticiones al backend con la misma precisión; el servidor acepta hasta 30 s por latido.
   *
   * Parameters:
   *
   *    send    - Recibe cada latido; sus fallos son responsabilidad de quien lo pasa.
   *    flushAt - Segundos acumulados que disparan un envío (30 por defecto).
   */
  constructor(private readonly send: (b: Beat) => void, private readonly flushAt = 30) {}

  /**
   * Function: tick
   *
   * Registra un `timeupdate`: suma la diferencia con el anterior solo si es positiva y no mayor que <MAX_STEP_SECONDS>, y envía al llegar
   * a `flushAt`.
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
   * Pausa, fin, salto o pestaña oculta: fija la posición (si se da `time`) y envía lo pendiente.
   */
  stop(time?: number): void {
    if (time !== undefined && Number.isFinite(time)) this.position = Math.max(0, Math.floor(time));
    this.last = null;
    this.flush();
  }

  private flush(): void {
    const delta = Math.min(120, Math.round(this.pending));
    // Sin ningún `tick` no hay reproducción que informar: enviar position 0 pisaría la posición guardada del estudiante.
    if (!this.ticked) return;
    if (delta <= 0 && this.position === this.lastSentPosition) return;
    this.send({ deltaSeconds: delta, position: this.position, duration: this.duration });
    this.pending -= delta; // conserva el resto fraccionario
    this.lastSentPosition = this.position;
  }
}
