'use client';
import { useTranslations } from 'next-intl';
import { useState } from 'react';
import { Button, InlineError, ProgressBar, buttonVariants } from '@/components/ui';
import { uploadAsset } from '@/lib/storage/upload';
import { cn } from '@/lib/utils/cn';

export interface UploadedImage { assetId: string; url: string | null }
/** El servidor admite imágenes de plantilla en PNG o JPEG (nunca SVG) y de hasta 1 MB. */
export const TEMPLATE_IMAGE_TYPES = ['image/png', 'image/jpeg'];
export const TEMPLATE_IMAGE_MAX_BYTES = 1_048_576;

export interface ImageUploadProps {
  /** Nombre accesible del campo de archivo. */
  label: string;
  /** Texto visible del botón de subir. */
  uploadText: string;
  /** Imagen actual (nula = ninguna). */
  image: { url: string | null } | null;
  onChange: (image: UploadedImage | null) => void;
  /** Botón que quita la imagen y su nombre accesible. */
  removeText: string;
  removeLabel?: string;
  /** Texto cuando no hay imagen. */
  emptyText?: string;
}

/** Subida de una imagen de plantilla (logo o firma) como pública, con el patrón de `admin/theme/brand-uploader.tsx`. */
export function ImageUpload({ label, uploadText, image, onChange, removeText, removeLabel, emptyText }: ImageUploadProps) {
  const t = useTranslations('certificates.admin.editor');
  const [progress, setProgress] = useState<number | null>(null);
  const [error, setError] = useState<string | null>(null);

  const onFile = async (file: File | undefined) => {
    if (!file) return;
    setError(null);
    if (!TEMPLATE_IMAGE_TYPES.includes(file.type)) return setError(t('imageType'));
    if (file.size > TEMPLATE_IMAGE_MAX_BYTES) return setError(t('imageTooLarge'));
    setProgress(0);
    try {
      const uploaded = await uploadAsset(file, 'PUBLIC', setProgress);
      onChange({ assetId: uploaded.id, url: uploaded.url });
    } catch {
      setError(t('uploadFailed'));
    } finally {
      setProgress(null);
    }
  };

  return (
    <div className="grid gap-4">
      <div className="flex flex-wrap items-center gap-5">
        {image?.url ? <img src={image.url} alt="" className="h-11 max-w-32 shrink-0 rounded-sm bg-bg-sunken object-contain ring-1 ring-inset ring-border-subtle" /> : null}
        {!image && emptyText ? <p className="text-sm text-fg-muted">{emptyText}</p> : null}
        <label className={cn(buttonVariants({ variant: 'secondary', size: 'sm' }), 'cursor-pointer focus-within:focus-ring', progress !== null && 'pointer-events-none opacity-50')}>
          {uploadText}
          <input type="file" accept={TEMPLATE_IMAGE_TYPES.join(',')} aria-label={label} disabled={progress !== null} className="sr-only"
            onChange={(e) => { const input = e.currentTarget; void onFile(input.files?.[0]).then(() => { input.value = ''; }); }} />
        </label>
        {image ? <Button size="sm" variant="ghost" aria-label={removeLabel} disabled={progress !== null} onClick={() => onChange(null)}>{removeText}</Button> : null}
      </div>
      {progress !== null ? (
        <div className="grid gap-2">
          <ProgressBar value={progress} label={t('uploading', { percent: progress })} />
          <p className="text-xs text-fg-muted" role="status">{t('uploading', { percent: progress })}</p>
        </div>
      ) : null}
      {error ? <InlineError>{error}</InlineError> : null}
    </div>
  );
}
