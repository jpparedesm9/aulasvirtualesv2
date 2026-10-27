import type { Page } from '@playwright/test';

/**
 * Un WebM real de ~1,5 s grabado en el propio navegador (MediaRecorder sobre un canvas). Chromium de Playwright no trae H.264, así que
 * un MP4 no se podría reproducir aquí; el camino MP4 lo cubren las pruebas de backend y de componentes (conflicto 5 del plan).
 */
export async function recordWebm(page: Page): Promise<Buffer | null> {
  const b64 = await page.evaluate(async () => {
    if (typeof MediaRecorder === 'undefined' || !MediaRecorder.isTypeSupported('video/webm')) return null;
    const canvas = document.createElement('canvas');
    canvas.width = 160;
    canvas.height = 90;
    const ctx = canvas.getContext('2d')!;
    const rec = new MediaRecorder(canvas.captureStream(15), { mimeType: 'video/webm' });
    const chunks: Blob[] = [];
    rec.ondataavailable = (e) => { if (e.data.size) chunks.push(e.data); };
    const stopped = new Promise<void>((resolve) => { rec.onstop = () => resolve(); });
    let frame = 0;
    const timer = setInterval(() => { ctx.fillStyle = frame++ % 2 ? 'blue' : 'orange'; ctx.fillRect(0, 0, 160, 90); }, 66);
    rec.start(100);
    await new Promise((resolve) => setTimeout(resolve, 1500));
    clearInterval(timer);
    rec.stop();
    await stopped;
    const bytes = new Uint8Array(await new Blob(chunks, { type: 'video/webm' }).arrayBuffer());
    let s = '';
    for (const b of bytes) s += String.fromCharCode(b);
    return btoa(s);
  });
  return b64 ? Buffer.from(b64, 'base64') : null;
}
