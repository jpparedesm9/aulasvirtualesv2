'use client';
import { Copy, Eye, EyeOff, Trash2 } from 'lucide-react';
import { useTranslations } from 'next-intl';
import { Button } from '@/components/ui';
import type { SiteBlock } from '@/lib/site/types';

export interface BlockActionsProps {
  block: SiteBlock;
  /** Se alcanzó el máximo: no se puede duplicar. */
  atLimit: boolean;
  onDuplicate: () => void;
  onToggleHidden: () => void;
  onRemove: () => void;
}

/** Duplicar, ocultar/mostrar y eliminar el bloque (subir y bajar están en la lista). */
export function BlockActions({ block, atLimit, onDuplicate, onToggleHidden, onRemove }: BlockActionsProps) {
  const t = useTranslations('admin.site.properties');
  return (
    <>
      <div role="group" aria-label={t('actions')} className="flex flex-wrap gap-3">
        <Button variant="secondary" size="sm" leading={<Copy aria-hidden strokeWidth={1.75} />} disabled={atLimit} onClick={onDuplicate}>{t('duplicate')}</Button>
        <Button variant="secondary" size="sm" leading={block.hidden ? <Eye aria-hidden strokeWidth={1.75} /> : <EyeOff aria-hidden strokeWidth={1.75} />} onClick={onToggleHidden}>
          {block.hidden ? t('show') : t('hide')}
        </Button>
        <Button variant="danger" size="sm" leading={<Trash2 aria-hidden strokeWidth={1.75} />} onClick={onRemove}>{t('delete')}</Button>
      </div>
      {atLimit ? <p className="text-xs text-fg-muted">{t('limitReached')}</p> : null}
    </>
  );
}
