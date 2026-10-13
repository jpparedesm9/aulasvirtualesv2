/** Espacio de comentarios de un vídeo del material. `durationSeconds` es nulo si aún no se conoce; `writable`: se puede comentar ahora. */
export interface VideoSpace { spaceId: string; durationSeconds: number | null; writable: boolean }
