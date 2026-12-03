/**
 * Fallos de un PUT directo al almacenamiento, separados por lo que significan:
 * - {@link UploadNetworkError}: la conexión se cortó o la respuesta no llegó. No dice si el objeto quedó guardado
 *   (el almacenamiento puede haberlo recibido entero): quien sube debe verificarlo en el servidor antes de dar error.
 * - {@link UploadRejectedError}: el almacenamiento respondió y rechazó la subida (4xx/5xx): es un fallo real.
 */
export class UploadNetworkError extends Error {
  constructor() { super('upload failed: network'); this.name = 'UploadNetworkError'; }
}

export class UploadRejectedError extends Error {
  constructor(readonly status: number) { super(`upload failed: ${status}`); this.name = 'UploadRejectedError'; }
}
