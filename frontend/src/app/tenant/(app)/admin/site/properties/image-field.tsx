'use client';
import { Trash2 } from 'lucide-react';
import { useTranslations } from 'next-intl';
import { useId, useState } from 'react';
import { Button } from '@/components/ui';
import type { UploadedSiteImage } from '@/lib/site/client';
import { safeAssetUrl } from '@/lib/site/safe-url';
import type { SiteImage } from '@/lib/site/types';
import { useEditorData } from '../editor-data';
import type { DeepPatch } from '../editor-state';
import { LocalizedTextField, ToggleField, useLocalizedEdit } from './fields';
import { ImageUploader } from './image-uploader';

export interface ImageFieldProps {
  /** Nombre del campo («Imagen», «Imagen de fondo»). */
  label: string;
  image: SiteImage | undefined;
  onUploaded: (image: UploadedSiteImage) => void;
  /** Presente solo si la imagen es opcional: muestra «Quitar imagen». */
  onRemove?: () => void;
}

/** Vista previa de la imagen actual (por assetId, con altura máxima), subida/cambio y, si es opcional, quitar. */
export function ImageField({ label, image, onUploaded, onRemove }: ImageFieldProps) {
  const t = useTranslations('admin.site.properties.image');
  const { assets } = useEditorData();
  const url = image ? safeAssetUrl(assets[image.assetId]) : null;
  const [busy, setBusy] = useState(false);
  return (
    <div className="grid gap-4">
      {image ? (
        <figure className="grid gap-2">
          {url
            // La vista previa es presentacional: el texto alternativo de la imagen se edita justo debajo.
            ? <img src={url} alt="" className="max-h-48 w-full rounded-md bg-bg-sunken object-contain ring-1 ring-inset ring-border-subtle" />
            : <p className="rounded-md bg-bg-sunken p-5 text-center text-xs text-fg-muted">{t('noPreview')}</p>}
          <figcaption className="text-xs text-fg-muted">{t('current')}</figcaption>
        </figure>
      ) : <p className="text-sm text-fg-muted">{t('empty')}</p>}
      <ImageUploader label={label} hasImage={image !== undefined} onUploaded={onUploaded} onBusyChange={setBusy} />
      {image && onRemove ? (
        <div><Button variant="secondary" size="sm" disabled={busy} leading={<Trash2 aria-hidden strokeWidth={1.75} />} onClick={onRemove}>{t('remove')}</Button></div>
      ) : null}
    </div>
  );
}

export interface ImageEditorProps {
  /** Clave de la imagen en las propiedades del bloque. */
  propKey: 'image' | 'backgroundImage';
  label: string;
  image: SiteImage | undefined;
  change: (patch: DeepPatch, coalesce?: string) => void;
  /** Imagen opcional (fondo del héroe): se puede quitar y nace decorativa. */
  optional?: boolean;
  /** Ayuda bajo el campo (p. ej. qué se muestra sin imagen). */
  hint?: string;
}

/** Imagen + texto alternativo por idioma + «Imagen decorativa» (decorativa quita el alt; si no, el alt del idioma por defecto es obligatorio). */
export function ImageEditor({ propKey, label, image, change, optional, hint }: ImageEditorProps) {
  const ed = useLocalizedEdit();
  return (
    <ImageControls label={label} image={image} path={propKey} background={propKey === 'backgroundImage'} hint={hint}
      onUpload={(assetId) => change({ [propKey]: image ? { assetId } : { assetId, decorative: true } })}
      onRemove={optional ? () => change({ [propKey]: undefined }) : undefined}
      onDecorative={(on) => change({ [propKey]: on ? { decorative: true, alt: undefined } : { decorative: undefined } })}
      onAlt={(l, v, c) => change({ [propKey]: { alt: ed.patch(image?.alt, l, v) } }, c)} />
  );
}

export interface ImageValueEditorProps {
  label: string;
  image: SiteImage | undefined;
  /** Ruta de la imagen en las propiedades (`items.2.image`): forma la clave del deshacer. */
  path: string;
  /** Recibe la imagen completa (o `undefined` al quitarla): para imágenes dentro de una lista, donde no hay parche profundo. Siempre opcional. */
  onChange: (image: SiteImage | undefined, coalesce?: string) => void;
  hint?: string;
}

/** Como `ImageEditor`, pero con valor completo: la imagen opcional de un elemento de lista (programas). */
export function ImageValueEditor({ label, image, path, onChange, hint }: ImageValueEditorProps) {
  const ed = useLocalizedEdit();
  return (
    <ImageControls label={label} image={image} path={path} hint={hint}
      onUpload={(assetId) => onChange(image ? { ...image, assetId } : { assetId, decorative: true })}
      onRemove={() => onChange(undefined)}
      onDecorative={(on) => { if (!image) return; const { alt: _alt, decorative: _d, ...rest } = image; onChange(on ? { ...rest, decorative: true } : rest); }}
      onAlt={(l, v, c) => { if (image) onChange({ ...image, alt: ed.merge(image.alt, l, v) }, c); }} />
  );
}

interface ImageControlsProps {
  label: string;
  image: SiteImage | undefined;
  path: string;
  background?: boolean;
  hint?: string;
  onUpload: (assetId: string) => void;
  onRemove?: () => void;
  onDecorative: (on: boolean) => void;
  onAlt: (locale: string, text: string, coalesce: string) => void;
}

function ImageControls({ label, image, path, background, hint, onUpload, onRemove, onDecorative, onAlt }: ImageControlsProps) {
  const t = useTranslations('admin.site.properties.image');
  const switchId = useId();
  const decorative = image?.decorative === true;
  return (
    <fieldset className="grid gap-5">
      <legend className="mb-3 text-sm font-medium text-fg-default">{label}</legend>
      {hint ? <p className="text-xs text-fg-muted">{hint}</p> : null}
      <ImageField label={label} image={image} onUploaded={({ assetId }) => onUpload(assetId)} onRemove={onRemove} />
      {image ? (
        <>
          <div className="grid gap-2">
            <ToggleField label={t('decorative')} checked={decorative} describedBy={`${switchId}-hint`} onChange={onDecorative} />
            <p id={`${switchId}-hint`} className="text-xs text-fg-muted">{background ? t('decorativeBackgroundHint') : t('decorativeHint')}</p>
          </div>
          {decorative ? null : (
            <LocalizedTextField label={t('alt')} value={image.alt} path={`${path}.alt`} required hint={t('altHint')} onChange={onAlt} />
          )}
        </>
      ) : null}
    </fieldset>
  );
}
