/**
 * El navegador ya sabe que el tipo no está permitido: se evita pedir un ticket que el backend rechazaría. Vive aparte de `errors.ts`
 * para que `upload.ts` (que llega al marco compartido por `site/client.ts`) no arrastre los mapas de errores del material al paquete de cada ruta.
 */
export class UnsupportedFileTypeError extends Error {
  constructor() { super('unsupported file type'); this.name = 'UnsupportedFileTypeError'; }
}
