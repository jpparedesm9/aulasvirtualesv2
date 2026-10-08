const MB = 1024 * 1024;
const MAX_MB = 2 ** 30;

export const bytesToMb = (bytes: number) => Math.round(bytes / MB);
export const mbToBytes = (mb: number) => mb * MB;

/** Entero positivo de MiB (lo que escribe el superadministrador) o null si no es válido. Tope 2^30 MiB (= 2^50 bytes), igual que el backend. */
export function parseMb(raw: string): number | null {
  const s = raw.trim();
  if (!/^\d+$/.test(s)) return null;
  const n = Number(s);
  return n > 0 && n <= MAX_MB ? n : null;
}
