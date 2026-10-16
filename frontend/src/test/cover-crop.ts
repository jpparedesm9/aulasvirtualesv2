import type { Mock } from 'vitest';

/**
 * jsdom no decodifica ni dibuja imágenes: este asistente simula el tamaño natural de la imagen del recortador
 * (hay que disparar `load` sobre el `<img>`), un `canvas` con `drawImage` espiado y un `toBlob` que entrega el tipo pedido.
 * `webp: false` hace que `toBlob('image/webp')` devuelva `null`, como un navegador sin codificador WebP.
 */
export function mockCoverCrop({ width = 3000, height = 2000, webp = true }: { width?: number; height?: number; webp?: boolean } = {}) {
  const drawImage: Mock = vi.fn();
  const requested: string[] = [];
  vi.spyOn(HTMLImageElement.prototype, 'naturalWidth', 'get').mockReturnValue(width);
  vi.spyOn(HTMLImageElement.prototype, 'naturalHeight', 'get').mockReturnValue(height);
  vi.spyOn(HTMLCanvasElement.prototype, 'getContext').mockImplementation((() => ({ drawImage, imageSmoothingQuality: 'low' })) as never);
  vi.spyOn(HTMLCanvasElement.prototype, 'toBlob').mockImplementation(function (this: HTMLCanvasElement, cb: BlobCallback, type?: string) {
    requested.push(`${type}:${this.width}x${this.height}`);
    cb(type === 'image/webp' && !webp ? null : new Blob(['cropped'], { type }));
  });
  return { drawImage, requested };
}
