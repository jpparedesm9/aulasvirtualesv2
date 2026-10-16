'use client';
import { useTranslations } from 'next-intl';
import { useEffect, useImperativeHandle, useRef, useState, type Ref } from 'react';
import { Button, Field } from '@/components/ui';
import { COVER_TYPES, checkCover } from '@/lib/calendar/cover';
import { CoverCropper } from './cover-cropper';

/** Imagen elegida y su vista previa (`data:`: la CSP de la app admite `data:` en `img-src`, no `blob:`). */
export interface PickedCover { file: File; preview: string }

/** Lo que el diálogo puede pedirle al selector desde fuera. */
export interface CoverPickerHandle {
  /** Cancela el recorte en curso (como «Cancelar»): el foco vuelve al selector de archivo. */
  cancelCrop: () => void;
}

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
  /** Avisa de que el recortador se abre (`true`) o se cierra (`false`: aplicado, cancelado o quitado). */
  onCroppingChange?: (cropping: boolean) => void;
  ref?: Ref<CoverPickerHandle>;
}

/**
 * Portada del evento: JPG, PNG, WebP o AVIF de hasta 5 MB. Al elegirla se encuadra a 3:1 en el navegador (`CoverCropper`, que también hace la
 * lectura `data:`); «Aplicar» pone el recorte como selección, con vista previa y «Quitar». No sube nada: el diálogo la sube al guardar
 * (`uploadEventCover`), como los adjuntos de un tema nuevo, para no dejar imágenes huérfanas si se cancela.
 */
export function CoverPicker({ id, value, onChange, currentUrl, error, disabled, onCroppingChange, ref }: CoverPickerProps) {
  const t = useTranslations('calendar.form');
  const input = useRef<HTMLInputElement>(null);
  const [problem, setProblem] = useState<string | null>(null);
  // La imagen que se está encuadrando (aún sin aplicar). `run` cambia con cada elección: volver a elegir reinicia el recortador,
  // y cancelar o quitar lo desmonta (lo que cancela su lectura).
  const [cropping, setCropping] = useState<{ file: File; run: number } | null>(null);
  const runs = useRef(0);
  const removeButton = useRef<HTMLButtonElement>(null);
  // «Aplicar» pone la selección en el padre (un render después): el foco pasa a «Quitar» cuando ya existe.
  const focusRemove = useRef(false);

  const isCropping = cropping !== null;
  // Solo avisa de los cambios (la función del padre puede ser nueva en cada render).
  const announced = useRef(false);
  useEffect(() => {
    if (announced.current === isCropping) return;
    announced.current = isCropping;
    onCroppingChange?.(isCropping);
  }, [isCropping, onCroppingChange]);
  useEffect(() => {
    if (focusRemove.current && value) { focusRemove.current = false; removeButton.current?.focus(); }
  }, [value]);

  const cancelCrop = () => { setCropping(null); input.current?.focus(); };
  useImperativeHandle(ref, () => ({ cancelCrop }));

  const pick = (file: File | undefined) => {
    // Se vacía para poder volver a elegir el mismo archivo tras quitarlo.
    if (input.current) input.current.value = '';
    if (!file) return;
    const invalid = checkCover(file);
    if (invalid) { setProblem(t(invalid === 'type' ? 'coverType' : 'coverSize')); return; }
    setProblem(null);
    setCropping({ file, run: ++runs.current });
  };
  const remove = () => { setCropping(null); onChange(null); };

  const src = value?.preview ?? currentUrl;
  return (
    <Field htmlFor={id} label={t('cover')} help={t('coverHelp')} error={problem ?? error}>
      <input ref={input} id={id} type="file" accept={COVER_TYPES.join(',')} disabled={disabled} onChange={(e) => pick(e.target.files?.[0])}
        className="text-sm text-fg-muted file:mr-4 file:rounded-md file:border file:border-border-default file:bg-bg-surface file:px-5 file:py-3 file:text-sm file:font-medium file:text-fg-primary hover:file:bg-fill-subtle" />
      {cropping ? (
        <CoverCropper key={cropping.run} file={cropping.file}
          onDone={(cropped, preview) => { focusRemove.current = true; setCropping(null); onChange({ file: cropped, preview }); }} onCancel={cancelCrop} />
      ) : null}
      {src ? (
        <div className="flex items-end gap-4">
          <img src={src} alt={t('coverPreview')} className="aspect-[3/1] w-full max-w-sm rounded-lg border border-border-subtle object-cover" />
          {value ? <Button ref={removeButton} variant="ghost" size="sm" onClick={remove} disabled={disabled}>{t('coverRemove')}</Button> : null}
        </div>
      ) : null}
    </Field>
  );
}
