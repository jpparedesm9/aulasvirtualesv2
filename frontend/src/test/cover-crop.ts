import type { Mock } from 'vitest';

/**
 * jsdom no decodifica ni dibuja imágenes: este asistente simula el tamaño natural de la imagen del recortador
 * (hay que disparar `load` sobre el `<img>`), un `canvas` con `drawImage` espiado y un `toBlob` que entrega el tipo pedido.
 * `order` y `filled` registran el relleno del fondo (respaldo JPEG). `webp: false` hace que `toBlob('image/webp')` devuelva `null`, como un navegador sin codificador WebP.
 */
export function mockCoverCrop({ width = 3000, height = 2000, webp = true }: { width?: number; height?: number; webp?: boolean } = {}) {
  const drawImage: Mock = vi.fn();
  const requested: string[] = [];
  // Orden de lo que ocurre sobre el canvas ('fillRect' y cada `toBlob:tipo`) y el estado del contexto al rellenar.
  const order: string[] = [];
  const filled: { fillStyle: unknown; operation: unknown; rect: number[] }[] = [];
  const ctx: Record<string, unknown> = { drawImage, imageSmoothingQuality: 'low', fillStyle: '#000000', globalCompositeOperation: 'source-over' };
  ctx.fillRect = vi.fn((...rect: number[]) => { order.push('fillRect'); filled.push({ fillStyle: ctx.fillStyle, operation: ctx.globalCompositeOperation, rect }); });
  vi.spyOn(HTMLImageElement.prototype, 'naturalWidth', 'get').mockReturnValue(width);
  vi.spyOn(HTMLImageElement.prototype, 'naturalHeight', 'get').mockReturnValue(height);
  vi.spyOn(HTMLCanvasElement.prototype, 'getContext').mockImplementation((() => ctx) as never);
  vi.spyOn(HTMLCanvasElement.prototype, 'toBlob').mockImplementation(function (this: HTMLCanvasElement, cb: BlobCallback, type?: string) {
    requested.push(`${type}:${this.width}x${this.height}`);
    order.push(`toBlob:${type}`);
    cb(type === 'image/webp' && !webp ? null : new Blob(['cropped'], { type }));
  });
  return { drawImage, requested, order, filled };
}
