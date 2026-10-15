'use client';
import { useTranslations } from 'next-intl';
import { useEffect, useRef, useState } from 'react';
import { Button, Field } from '@/components/ui';
import { COVER_TYPES, checkCover } from '@/lib/calendar/cover';

/** Imagen elegida y su vista previa (`data:`: la CSP de la app admite `data:` en `img-src`, no `blob:`). */
export interface PickedCover { file: File; preview: string }

export interface CoverPickerProps {
  id: string;
  /** La elegida en este diálogo (aún sin subir); `null` = ninguna. */
  value: PickedCover | null;
  onChange: (next: PickedCover | null) => void;
  /** La portada que ya tiene el evento (al editar): se ve mientras no se elija otra. */
  currentUrl: string | null;
  /** Fallo al subirla (lo pone el diálogo al guardar). */
  error?: string;
  disabled?: boolean;
}

/**
 * Portada del evento: JPG, PNG, WebP o AVIF de hasta 5 MB, con vista previa y «Quitar». No sube nada: el diálogo la sube al guardar
 * (`uploadEventCover`), como los adjuntos de un tema nuevo, para no dejar imágenes huérfanas si se cancela.
 */
export function CoverPicker({ id, value, onChange, currentUrl, error, disabled }: CoverPickerProps) {
  const t = useTranslations('calendar.form');
  const input = useRef<HTMLInputElement>(null);
  const [problem, setProblem] = useState<string | null>(null);
  // La lectura en curso: una elección nueva, «Quitar» o desmontar la cancelan, y una lectura que ya no es la actual se ignora.
  const reading = useRef<FileReader | null>(null);
  const cancelRead = () => { reading.current?.abort(); reading.current = null; };
  useEffect(() => cancelRead, []);

  const pick = (file: File | undefined) => {
    // Se vacía para poder volver a elegir el mismo archivo tras quitarlo.
    if (input.current) input.current.value = '';
    if (!file) return;
    const invalid = checkCover(file);
    if (invalid) { setProblem(t(invalid === 'type' ? 'coverType' : 'coverSize')); return; }
    setProblem(null);
    cancelRead();
    const reader = new FileReader();
    reading.current = reader;
    reader.onload = () => {
      if (reading.current !== reader) return;
      reading.current = null;
      if (typeof reader.result === 'string') onChange({ file, preview: reader.result });
    };
    reader.readAsDataURL(file);
  };
  const remove = () => { cancelRead(); onChange(null); };

  const src = value?.preview ?? currentUrl;
  return (
    <Field htmlFor={id} label={t('cover')} help={t('coverHelp')} error={problem ?? error}>
      <input ref={input} id={id} type="file" accept={COVER_TYPES.join(',')} disabled={disabled} onChange={(e) => pick(e.target.files?.[0])}
        className="text-sm text-fg-muted file:mr-4 file:rounded-md file:border file:border-border-default file:bg-bg-surface file:px-5 file:py-3 file:text-sm file:font-medium file:text-fg-primary hover:file:bg-fill-subtle" />
      {src ? (
        <div className="flex items-end gap-4">
          <img src={src} alt={t('coverPreview')} className="aspect-[3/1] w-full max-w-sm rounded-lg border border-border-subtle object-cover" />
          {value ? <Button variant="ghost" size="sm" onClick={remove} disabled={disabled}>{t('coverRemove')}</Button> : null}
        </div>
      ) : null}
    </Field>
  );
}
