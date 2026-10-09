'use client';
import { Copy, Eye, EyeOff, Trash2 } from 'lucide-react';
import { useTranslations } from 'next-intl';
import { Button } from '@/components/ui';
import type { SiteBlock } from '@/lib/site/types';

export interface PropertiesPanelProps {
  /** Bloque seleccionado, o null. */
  block: SiteBlock | null;
  typeName: string;
  /** Se alcanzó el máximo: no se puede duplicar. */
  atLimit: boolean;
  onDuplicate: () => void;
  onToggleHidden: () => void;
  onRemove: () => void;
}

/**
 * Contenido del panel de propiedades. Hoy solo trae las acciones del bloque (duplicar, ocultar/mostrar, eliminar; subir y bajar están en la
 * lista); T15 añade aquí los formularios de propiedades de cada tipo, encima de las acciones.
 */
export function PropertiesPanel({ block, typeName, atLimit, onDuplicate, onToggleHidden, onRemove }: PropertiesPanelProps) {
  const t = useTranslations('admin.site.properties');
  if (!block) return <p className="text-sm text-fg-muted">{t('hint')}</p>;
  return (
    <div className="grid gap-5">
      <h2 className="text-sm font-semibold text-fg-primary">{t('title', { type: typeName })}</h2>
      <div role="group" aria-label={t('actions')} className="flex flex-wrap gap-3">
        <Button variant="secondary" size="sm" leading={<Copy aria-hidden strokeWidth={1.75} />} disabled={atLimit} onClick={onDuplicate}>{t('duplicate')}</Button>
        <Button variant="secondary" size="sm" leading={block.hidden ? <Eye aria-hidden strokeWidth={1.75} /> : <EyeOff aria-hidden strokeWidth={1.75} />} onClick={onToggleHidden}>
          {block.hidden ? t('show') : t('hide')}
        </Button>
        <Button variant="danger" size="sm" leading={<Trash2 aria-hidden strokeWidth={1.75} />} onClick={onRemove}>{t('delete')}</Button>
      </div>
      {atLimit ? <p className="text-xs text-fg-muted">{t('limitReached')}</p> : null}
    </div>
  );
}
