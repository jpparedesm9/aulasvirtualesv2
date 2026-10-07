'use client';
import { useTranslations } from 'next-intl';
import { useState } from 'react';
import { Button, InlineError, ProgressBar, buttonVariants } from '@/components/ui';
import { uploadAsset } from '@/lib/storage/upload';
import { cn } from '@/lib/utils/cn';

export interface BrandAsset { assetId: string; url: string | null }
export interface BrandUploaderProps {
  logo: BrandAsset | null;
  favicon: BrandAsset | null;
  onLogoChange: (asset: BrandAsset | null) => void;
  onFaviconChange: (asset: BrandAsset | null) => void;
}

export const MAX_IMAGE_BYTES = 1_048_576;
// `image/vnd.microsoft.icon` es el tipo IANA del .ico (Firefox); Chrome informa `image/x-icon`. El backend admite ambos.
export const IMAGE_TYPES = ['image/png', 'image/svg+xml', 'image/jpeg', 'image/webp', 'image/x-icon', 'image/vnd.microsoft.icon'];

function Block({ id, title, asset, previewClassName, onChange }: { id: string; title: string; asset: BrandAsset | null; previewClassName: string; onChange: (a: BrandAsset | null) => void }) {
  const t = useTranslations('admin.theme');
  const [progress, setProgress] = useState<number | null>(null);
  const [error, setError] = useState<string | null>(null);

  const onFile = async (file: File | undefined) => {
    if (!file) return;
    setError(null);
    if (file.size > MAX_IMAGE_BYTES) return setError(t('fileTooLarge'));
    if (!IMAGE_TYPES.includes(file.type)) return setError(t('fileType'));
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
    <section aria-labelledby={`${id}-title`} className="grid gap-5">
      <h3 id={`${id}-title`} className="text-sm font-medium text-fg-default">{title}</h3>
      <div className="flex items-center gap-6">
        <img src={asset?.url ?? '/brand/logo-mark.svg'} alt="" className={previewClassName} />
        <div className="flex flex-wrap items-center gap-4">
          <label className={cn(buttonVariants({ variant: 'secondary' }), 'cursor-pointer focus-within:focus-ring', progress !== null && 'pointer-events-none opacity-50')}>
            {t('upload')}
            <input type="file" accept={IMAGE_TYPES.join(',')} aria-label={`${t('upload')} · ${title}`} disabled={progress !== null} className="sr-only"
              onChange={(e) => { const input = e.currentTarget; void onFile(input.files?.[0]).then(() => { input.value = ''; }); }} />
          </label>
          {asset ? <Button variant="ghost" disabled={progress !== null} onClick={() => onChange(null)}>{t('remove')}</Button> : null}
        </div>
      </div>
      {progress !== null ? (
        <div className="grid gap-2">
          <ProgressBar value={progress} label={t('uploading', { percent: progress })} />
          <p className="text-xs text-fg-muted" role="status">{t('uploading', { percent: progress })}</p>
        </div>
      ) : null}
      {error ? <InlineError>{error}</InlineError> : null}
    </section>
  );
}

export function BrandUploader({ logo, favicon, onLogoChange, onFaviconChange }: BrandUploaderProps) {
  const t = useTranslations('admin.theme');
  return (
    <div className="grid gap-9">
      <Block id="brand-logo" title={t('logo')} asset={logo} previewClassName="size-11 shrink-0 rounded-md bg-bg-sunken object-contain ring-1 ring-inset ring-border-subtle" onChange={onLogoChange} />
      <Block id="brand-favicon" title={t('favicon')} asset={favicon} previewClassName="size-9 shrink-0 rounded-sm bg-bg-sunken object-contain ring-1 ring-inset ring-border-subtle" onChange={onFaviconChange} />
    </div>
  );
}
