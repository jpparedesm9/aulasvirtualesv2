'use client';
import { useTranslations } from 'next-intl';
import type { Dispatch } from 'react';
import type { EditorAction } from '../editor-state';
import type { SiteBlock } from '@/lib/site/types';
import { lazyPiece } from '../lazy-piece';

// El panel de un bloque (todos los formularios, listas, selector de idiomas...) se descarga al seleccionar el primero: no se monta al cargar.
const BlockPanel = lazyPiece(() => import('./block-panel').then((m) => m.BlockPanel));

export interface PropertiesPanelProps {
  /** Bloque seleccionado, o null. */
  block: SiteBlock | null;
  typeName: string;
  /** Se alcanzó el máximo: no se puede duplicar. */
  atLimit: boolean;
  onDuplicate: () => void;
  onToggleHidden: () => void;
  onRemove: () => void;
  dispatch: Dispatch<EditorAction>;
  /** Idioma que se edita (`state.locale`). */
  locale: string;
  locales: readonly string[];
  defaultLocale: string;
  tenantName: string;
}

/** Contenido del panel de propiedades. */
export function PropertiesPanel({ block, ...rest }: PropertiesPanelProps) {
  const t = useTranslations('admin.site.properties');
  if (!block) return <p className="text-sm text-fg-muted">{t('hint')}</p>;
  // `key`: al cambiar de bloque se descarta el estado local de los formularios (borrador del vídeo, aviso de errores).
  return <BlockPanel key={block.id} block={block} {...rest} />;
}
