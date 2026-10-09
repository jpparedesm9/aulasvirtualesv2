'use client';
import { useTranslations } from 'next-intl';
import { useEffect, useRef, useState, type DragEvent } from 'react';
import { Button, FormMessage, ProgressBar, buttonVariants } from '@/components/ui';
import { SITE_IMAGE_TYPES, SiteImageError, uploadSiteImage, type UploadedSiteImage } from '@/lib/site/client';
import { cn } from '@/lib/utils/cn';
import { useEditorData } from '../editor-data';

export interface ImageUploaderProps {
  /** Nombre del campo, para el nombre accesible del selector de archivo. */
  label: string;
  /** Hay ya una imagen: el botón dice «Cambiar imagen». */
  hasImage: boolean;
  /** La imagen ya está subida y su URL registrada en el editor. */
  onUploaded: (image: UploadedSiteImage) => void;
  /** Avisa de que hay una subida en curso (el campo desactiva «Quitar imagen»). */
  onBusyChange?: (busy: boolean) => void;
  className?: string;
}

interface Pending { name: string; percent: number }

/**
 * Selector de archivo (botón + entrada oculta + arrastrar y soltar) que sube la imagen a la portada con progreso y errores traducidos.
 * Comprueba formato y tamaño antes de pedir nada al servidor; al desmontarse cancela la subida en curso.
 */
export function ImageUploader({ label, hasImage, onUploaded, onBusyChange, className }: ImageUploaderProps) {
  const t = useTranslations('admin.site.properties.image');
  const { registerAsset } = useEditorData();
  const [pending, setPending] = useState<Pending | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [over, setOver] = useState(false);
  const [done, setDone] = useState(false);
  // El resultado se aplica con el último `onUploaded` (las propiedades pueden haber cambiado durante la subida).
  const latest = useRef(onUploaded);
  const busyCb = useRef(onBusyChange);
  useEffect(() => { latest.current = onUploaded; busyCb.current = onBusyChange; });
  const controller = useRef<AbortController | null>(null);
  const mounted = useRef(true);
  useEffect(() => {
    mounted.current = true;
    return () => { mounted.current = false; controller.current?.abort(); };
  }, []);

  const busy = pending !== null;
  useEffect(() => { busyCb.current?.(busy); }, [busy]);
  const start = async (file: File | undefined) => {
    if (!file || busy) return;
    setError(null);
    setDone(false);
    const abort = new AbortController();
    controller.current = abort;
    setPending({ name: file.name, percent: 0 });
    try {
      const uploaded = await uploadSiteImage(file, (percent) => { if (mounted.current) setPending({ name: file.name, percent }); }, abort.signal);
      // Cancelada mientras se completaba: la imagen no se registra ni se aplica.
      if (!mounted.current || abort.signal.aborted) { if (mounted.current) setPending(null); return; }
      registerAsset(uploaded.assetId, uploaded.url);
      setPending(null);
      setDone(true);
      latest.current(uploaded);
    } catch (e) {
      if (!mounted.current) return;
      setPending(null);
      const reason = e instanceof SiteImageError ? e.reason : 'network';
      if (reason === 'aborted') return;
      setError(reason === 'server' && e instanceof SiteImageError && e.detail ? e.detail : t(`errors.${reason}`));
    } finally {
      if (controller.current === abort) controller.current = null;
    }
  };

  const onDrop = (e: DragEvent<HTMLDivElement>) => {
    e.preventDefault();
    setOver(false);
    void start(e.dataTransfer.files[0]);
  };

  return (
    <div data-image-drop className={cn('grid gap-3 rounded-lg border border-dashed p-4 transition-colors duration-150 motion-reduce:transition-none', over ? 'border-accent bg-accent-soft' : 'border-border-default', className)}
      onDragOver={(e) => { e.preventDefault(); if (!busy) setOver(true); }} onDragLeave={() => setOver(false)} onDrop={onDrop}>
      <div className="flex flex-wrap items-center gap-4">
        <label className={cn(buttonVariants({ variant: 'secondary', size: 'sm' }), 'cursor-pointer focus-within:focus-ring', busy && 'pointer-events-none opacity-50')}>
          {hasImage ? t('replace') : t('upload')}
          <input type="file" accept={SITE_IMAGE_TYPES.join(',')} aria-label={`${hasImage ? t('replace') : t('upload')} · ${label}`} disabled={busy} className="sr-only"
            onChange={(e) => { const input = e.currentTarget; const file = input.files?.[0]; input.value = ''; void start(file); }} />
        </label>
        <span className="text-xs text-fg-muted">{t('formats')}</span>
      </div>
      <p className="text-xs text-fg-muted">{t('dropHint')}</p>
      {pending ? (
        <div className="grid gap-2">
          <ProgressBar value={pending.percent} label={t('progress')} showValue />
          <div className="flex justify-end"><Button variant="ghost" size="sm" onClick={() => controller.current?.abort()}>{t('cancel')}</Button></div>
        </div>
      ) : null}
      {/* Anuncia solo el inicio y el final; el porcentaje lo lleva la barra de progreso. */}
      <p role="status" className="min-w-0 truncate text-xs text-fg-muted">{pending ? t('uploading', { name: pending.name }) : done ? t('uploaded') : ''}</p>
      {error ? <FormMessage tone="error">{error}</FormMessage> : null}
    </div>
  );
}
