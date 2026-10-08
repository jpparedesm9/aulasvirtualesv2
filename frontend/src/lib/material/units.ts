const MB = 1024 * 1024;

export const bytesToMb = (bytes: number) => Math.round(bytes / MB);
export const mbToBytes = (mb: number) => mb * MB;

/** Entero positivo de MiB (lo que escribe el superadministrador) o null si no es válido. */
export function parseMb(raw: string): number | null {
  const s = raw.trim();
  if (!/^\d+$/.test(s)) return null;
  const n = Number(s);
  return n > 0 && Number.isSafeInteger(n * MB) ? n : null;
}
