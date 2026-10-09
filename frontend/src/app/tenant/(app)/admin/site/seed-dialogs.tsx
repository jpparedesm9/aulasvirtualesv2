'use client';
import { useTranslations } from 'next-intl';
import { useId, useRef, useState, type ComponentType, type FormEvent } from 'react';
import { Button, Dialog, DialogContent, DialogFooter, Field, Input } from '@/components/ui';
import type { SiteBlockType } from '@/lib/site/types';
import { parseYoutubeId, type NewBlockSeed } from './editor-state';

export interface SeedDialogProps {
  /** El diálogo entrega aquí el dato que `newBlock` necesita; el editor crea el bloque y lo selecciona. */
  onSeed: (seed: NewBlockSeed) => void;
  /** Cierra sin crear nada (Escape, «Cerrar» o «Cancelar»). */
  onClose: () => void;
}

/**
 * Registro de diálogos de dato previo: los tipos que `newBlock` no puede crear sin entrada (imagen → `assetId`, cursos destacados →
 * `courseIds`, vídeo → `youtubeId`). La paleta ofrece un tipo con dato previo SOLO si tiene entrada aquí, así que no hay botones a medias:
 * añadir un tipo nuevo es registrar su diálogo (T15: imagen y cursos destacados).
 */
export const SEED_DIALOGS: Partial<Record<SiteBlockType, ComponentType<SeedDialogProps>>> = {
  video: VideoSeedDialog,
};

function VideoSeedDialog({ onSeed, onClose }: SeedDialogProps) {
  const t = useTranslations('admin.site.seed.video');
  const tc = useTranslations('common');
  const inputId = useId();
  const [value, setValue] = useState('');
  const [error, setError] = useState(false);
  const seeded = useRef(false);

  const submit = (e: FormEvent) => {
    e.preventDefault();
    const youtubeId = parseYoutubeId(value);
    if (youtubeId === null) { setError(true); return; }
    seeded.current = true;
    onSeed({ youtubeId });
  };

  return (
    <Dialog open onOpenChange={(open) => { if (!open) onClose(); }}>
      <DialogContent title={t('title')} description={t('description')} closeLabel={tc('close')}
        // Tras crear el bloque el foco ya está en su fila de la lista: Radix no debe devolverlo al botón de la paleta.
        onCloseAutoFocus={(e) => { if (seeded.current) e.preventDefault(); }}>
        <form onSubmit={submit} noValidate className="grid gap-7">
          <Field htmlFor={inputId} label={t('label')} error={error ? t('invalid') : undefined} required requiredLabel={tc('required')}>
            <Input id={inputId} inputMode="url" autoComplete="off" placeholder={t('placeholder')} value={value}
              onChange={(e) => { setValue(e.target.value); setError(false); }} invalid={error} />
          </Field>
          <DialogFooter className="mt-0">
            <Button variant="secondary" onClick={onClose}>{tc('cancel')}</Button>
            <Button type="submit">{t('submit')}</Button>
          </DialogFooter>
        </form>
      </DialogContent>
    </Dialog>
  );
}
