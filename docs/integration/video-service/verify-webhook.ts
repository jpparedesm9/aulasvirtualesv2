// Verificador de webhooks de VideoProcessor para Node.js (Next.js, Express, NestJS...).
// Sin dependencias: solo `node:crypto`. Copia este archivo a tu proyecto.
//
// Interopera EXACTAMENTE con `signWebhook` del gateway (gateway/src/crypto.ts):
//   X-Video-Signature = "sha256=" + hex(HMAC-SHA256(secreto, X-Video-Timestamp + "." + cuerpo))
// El cuerpo es el CRUDO, byte a byte, tal como llegó: nunca un JSON parseado y vuelto a serializar.
import { createHmac, timingSafeEqual } from "node:crypto";

const SIGNATURE = /^sha256=([0-9a-f]{64})$/;
// Entero decimal canónico (sin signo, espacios, ceros a la izquierda ni fracción): el gateway envía String(segundos).
const TIMESTAMP = /^(?:0|[1-9][0-9]{0,14})$/;

/**
 * @param secret          secreto de webhook del proyecto (se muestra una sola vez al crearlo o rotarlo)
 * @param timestampHeader valor del header `X-Video-Timestamp` (segundos Unix, como texto)
 * @param rawBody         cuerpo crudo de la petición (texto UTF-8 o sus bytes)
 * @param signatureHeader valor del header `X-Video-Signature` (`sha256=<64 hex en minúsculas>`)
 * @param nowSec          hora actual del receptor en segundos Unix (`Math.floor(Date.now() / 1000)`)
 * @param toleranceSec    ventana anti-replay, en ambos sentidos (por defecto 300 s)
 * @returns `true` solo si la firma es válida y el timestamp está dentro de la ventana. No lanza por entradas mal formadas.
 */
export function verifyWebhook(
  secret: string,
  timestampHeader: string,
  rawBody: string | Uint8Array,
  signatureHeader: string,
  nowSec: number,
  toleranceSec = 300,
): boolean {
  if (typeof secret !== "string" || secret === "") return false; // sin secreto configurado no se acepta nada
  if (typeof timestampHeader !== "string" || !TIMESTAMP.test(timestampHeader)) return false;
  if (typeof signatureHeader !== "string") return false;
  const match = SIGNATURE.exec(signatureHeader);
  if (match === null) return false;
  // Con NaN la comparación de la ventana pasaría en silencio: se rechaza.
  if (!Number.isFinite(nowSec) || !Number.isFinite(toleranceSec) || toleranceSec < 0) return false;
  if (Math.abs(nowSec - Number(timestampHeader)) > toleranceSec) return false;

  const expected = createHmac("sha256", secret).update(`${timestampHeader}.`).update(rawBody).digest();
  // Ambos miden 32 bytes: la comparación es en tiempo constante.
  return timingSafeEqual(expected, Buffer.from(match[1]!, "hex"));
}
