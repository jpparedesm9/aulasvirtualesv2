/** Último segundo representable en el servidor (23:59:59): coincide con el límite de `videoSecond`. */
export const MAX_VIDEO_SECOND = 86_399;

/** 0 → «0:00», 222 → «3:42», 3725 → «1:02:05». Entrada no válida → «0:00». */
export function formatSecond(s: number): string {
  const total = Number.isFinite(s) ? Math.min(Math.max(Math.floor(s), 0), MAX_VIDEO_SECOND) : 0;
  const h = Math.floor(total / 3600);
  const m = Math.floor((total % 3600) / 60);
  const sec = total % 60;
  const ss = String(sec).padStart(2, '0');
  return h > 0 ? `${h}:${String(m).padStart(2, '0')}:${ss}` : `${m}:${ss}`;
}

/** Segundo de un parámetro de URL: solo dígitos decimales (sin signo, espacios, decimales, hex ni exponente), 0..86399; si no, `null`. */
export function parseSecond(raw: string | null): number | null {
  if (raw === null || !/^[0-9]{1,6}$/.test(raw)) return null;
  const n = Number(raw);
  return n <= MAX_VIDEO_SECOND ? n : null;
}
