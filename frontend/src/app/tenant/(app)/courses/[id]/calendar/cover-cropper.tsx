'use client';
import { useTranslations } from 'next-intl';
import { useEffect, useId, useRef, useState, type KeyboardEvent, type PointerEvent } from 'react';
import { Button } from '@/components/ui';
import { COVER_MAX_ZOOM, COVER_MIN_ZOOM, cropAt, outputSize, type Rect } from '@/lib/calendar/crop';

export interface CoverCropperProps {
  /** La imagen elegida (ya validada). */
  file: File;
  /** El recorte ya codificado y su vista previa (`data:`: la CSP de la app admite `data:` en `img-src`, no `blob:`). */
  onDone: (cropped: File, preview: string) => void;
  onCancel: () => void;
}

/** Píxeles de la imagen original que mueve cada pulsación de una flecha. */
const KEY_STEP = 10;
const QUALITY = 0.9;

interface View { zoom: number; cx: number; cy: number }
type Size = { w: number; h: number };
type Problem = 'open' | 'encode';

/** El rectángulo de la vista y su centro real (la vista queda encajada dentro de la imagen, el centro pedido no siempre cabe). */
function frame(size: Size, v: View): { rect: Rect; view: View } {
  const rect = cropAt(size.w, size.h, v.zoom, v.cx, v.cy);
  return { rect, view: { zoom: v.zoom, cx: rect.x + rect.width / 2, cy: rect.y + rect.height / 2 } };
}

const encode = (canvas: HTMLCanvasElement, type: string) => new Promise<Blob | null>((resolve) => canvas.toBlob(resolve, type, QUALITY));
const EXTENSION: Record<string, string> = { 'image/webp': 'webp', 'image/jpeg': 'jpg' };
const renamed = (name: string, type: string) => `${name.replace(/\.[^./\\]+$/, '') || 'portada'}.${EXTENSION[type] ?? 'jpg'}`;

/**
 * Recorte 3:1 de la portada en el navegador, sin librerías: la imagen se mueve dentro de un marco 3:1 (puntero o flechas), un zoom de 1 a 4
 * y «Aplicar» dibuja el rectángulo en un `canvas` (a lo sumo 1600 px de ancho, sin agrandar) y lo codifica en WebP (JPEG sobre fondo blanco si el navegador no puede).
 */
export function CoverCropper({ file, onDone, onCancel }: CoverCropperProps) {
  const t = useTranslations('calendar.form');
  const uid = useId();
  const imgRef = useRef<HTMLImageElement>(null);
  const drag = useRef<{ pointerId: number; x: number; y: number } | null>(null);
  const reading = useRef<FileReader | null>(null);
  const mounted = useRef(true);
  const [src, setSrc] = useState<string | null>(null);
  const [size, setSize] = useState<Size | null>(null);
  const [view, setView] = useState<View>({ zoom: COVER_MIN_ZOOM, cx: 0, cy: 0 });
  const [busy, setBusy] = useState(false);
  const [problem, setProblem] = useState<Problem | null>(null);

  // `data:` para mostrarla (la CSP no admite `blob:`); desmontar o cambiar de archivo cancela la lectura.
  useEffect(() => {
    mounted.current = true;
    const reader = new FileReader();
    reading.current = reader;
    reader.onload = () => { if (reading.current === reader && typeof reader.result === 'string') setSrc(reader.result); };
    reader.onerror = () => { if (reading.current === reader) setProblem('open'); };
    reader.readAsDataURL(file);
    return () => { mounted.current = false; reading.current = null; reader.abort(); };
  }, [file]);

  const current = size ? frame(size, view) : null;
  const move = (dx: number, dy: number) => {
    if (!size) return;
    setView((v) => frame(size, { ...v, cx: v.cx + dx, cy: v.cy + dy }).view);
  };

  const onLoad = () => {
    const img = imgRef.current;
    if (!img || !img.naturalWidth || !img.naturalHeight) { setProblem('open'); return; }
    const next = { w: img.naturalWidth, h: img.naturalHeight };
    setSize(next);
    setView({ zoom: COVER_MIN_ZOOM, cx: next.w / 2, cy: next.h / 2 });
  };

  const onPointerDown = (e: PointerEvent<HTMLDivElement>) => {
    if (!size) return;
    drag.current = { pointerId: e.pointerId, x: e.clientX, y: e.clientY };
    e.currentTarget.setPointerCapture?.(e.pointerId);
  };
  const onPointerMove = (e: PointerEvent<HTMLDivElement>) => {
    const d = drag.current;
    if (!d || d.pointerId !== e.pointerId || !current) return;
    const shown = e.currentTarget.getBoundingClientRect().width;
    if (shown <= 0) return;
    // La imagen sigue al puntero: el centro del recorte va al revés, escalado de los píxeles del marco a los de la imagen.
    const k = current.rect.width / shown;
    move(-(e.clientX - d.x) * k, -(e.clientY - d.y) * k);
    drag.current = { pointerId: d.pointerId, x: e.clientX, y: e.clientY };
  };
  const endDrag = (e: PointerEvent<HTMLDivElement>) => {
    if (drag.current?.pointerId !== e.pointerId) return;
    drag.current = null;
    e.currentTarget.releasePointerCapture?.(e.pointerId);
  };
  const onKeyDown = (e: KeyboardEvent<HTMLDivElement>) => {
    const step: Record<string, [number, number]> = { ArrowLeft: [-KEY_STEP, 0], ArrowRight: [KEY_STEP, 0], ArrowUp: [0, -KEY_STEP], ArrowDown: [0, KEY_STEP] };
    const delta = step[e.key];
    if (!delta) return;
    e.preventDefault();
    move(delta[0], delta[1]);
  };

  const apply = async () => {
    const img = imgRef.current;
    if (!img || !current || busy) return;
    setBusy(true);
    setProblem(null);
    try {
      const { rect } = current;
      const out = outputSize(rect);
      const canvas = document.createElement('canvas');
      canvas.width = out.width;
      canvas.height = out.height;
      const ctx = canvas.getContext('2d');
      if (!ctx) throw new Error('no canvas');
      ctx.imageSmoothingQuality = 'high';
      ctx.drawImage(img, rect.x, rect.y, rect.width, rect.height, 0, 0, out.width, out.height);
      let blob = await encode(canvas, 'image/webp');
      if (!blob || blob.type !== 'image/webp') {
        // JPEG no tiene transparencia: sin un fondo, los píxeles transparentes de un PNG saldrían negros. Se pinta blanco detrás de la imagen.
        ctx.globalCompositeOperation = 'destination-over';
        ctx.fillStyle = '#fff';
        ctx.fillRect(0, 0, out.width, out.height);
        blob = await encode(canvas, 'image/jpeg');
      }
      if (!blob) throw new Error('no blob');
      const cropped = new File([blob], renamed(file.name, blob.type), { type: blob.type });
      const preview = await new Promise<string>((resolve, reject) => {
        const reader = new FileReader();
        reading.current = reader;
        reader.onload = () => (typeof reader.result === 'string' ? resolve(reader.result) : reject(new Error('no data url')));
        reader.onerror = () => reject(new Error('read failed'));
        reader.readAsDataURL(cropped);
      });
      if (!mounted.current) return;
      onDone(cropped, preview);
    } catch {
      if (mounted.current) setProblem('encode');
    } finally {
      if (mounted.current) setBusy(false);
    }
  };

  const imgStyle = current && size
    ? { width: `${(size.w / current.rect.width) * 100}%`, left: `${(-current.rect.x / current.rect.width) * 100}%`, top: `${(-current.rect.y / current.rect.height) * 100}%` }
    : undefined;

  return (
    <div className="grid max-w-lg gap-4">
      <div
        role="group"
        tabIndex={0}
        aria-label={t('cropTitle')}
        aria-describedby={`${uid}-help`}
        onKeyDown={onKeyDown}
        onPointerDown={onPointerDown}
        onPointerMove={onPointerMove}
        onPointerUp={endDrag}
        onPointerCancel={endDrag}
        className="relative aspect-[3/1] w-full cursor-grab touch-none select-none overflow-hidden rounded-lg border border-border-subtle bg-fill-subtle active:cursor-grabbing focus-visible:focus-ring"
      >
        {src ? (
          <img ref={imgRef} src={src} alt={t('cropImage')} draggable={false} onLoad={onLoad} onError={() => setProblem('open')}
            className="pointer-events-none absolute max-w-none" style={imgStyle} />
        ) : null}
      </div>
      <p id={`${uid}-help`} className="text-xs leading-snug text-fg-muted">{t('cropHelp')}</p>
      <div className="grid gap-2">
        <label htmlFor={`${uid}-zoom`} className="text-sm font-medium text-fg-default">{t('cropZoom')}</label>
        <input id={`${uid}-zoom`} type="range" min={COVER_MIN_ZOOM} max={COVER_MAX_ZOOM} step={0.05} value={view.zoom} disabled={!size || busy}
          aria-valuetext={`${view.zoom.toFixed(1)}×`}
          onChange={(e) => { if (size) setView((v) => frame(size, { ...v, zoom: Number(e.target.value) }).view); }}
          className="w-full accent-accent" />
      </div>
      {problem ? <p role="alert" className="text-sm text-status-danger-fg">{t(problem === 'open' ? 'cropFailed' : 'cropEncodeFailed')}</p> : null}
      <div className="flex gap-4">
        <Button size="sm" onClick={() => void apply()} disabled={!size || problem === 'open'} loading={busy}>{t('cropApply')}</Button>
        <Button size="sm" variant="ghost" onClick={onCancel} disabled={busy}>{t('cropCancel')}</Button>
      </div>
    </div>
  );
}
