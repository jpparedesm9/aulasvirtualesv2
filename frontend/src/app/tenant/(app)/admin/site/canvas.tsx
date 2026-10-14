'use client';
import { useTranslations } from 'next-intl';
import type { KeyboardEvent, ReactNode } from 'react';
import { SiteRenderer } from '@/components/site/site-renderer';
import { Badge } from '@/components/ui';
import { siteStyleFor } from '@/lib/site/styles';
import type { SiteBlock, SiteContent, SiteCourse } from '@/lib/site/types';
import { cn } from '@/lib/utils/cn';
import { DeviceFrame } from './device-frame';
import { useBlockLabels } from './use-block-labels';

export interface CanvasProps {
  content: SiteContent;
  selectedId: string | null;
  locale: string;
  defaultLocale: string;
  assets: Record<string, string>;
  /** Cursos ya resueltos como en la portada pública (existentes y visibles). La vista previa no consulta la sesión. */
  courses: SiteCourse[];
  onSelect: (id: string) => void;
  /** Se pinta junto al selector de ancho (p. ej. «Deshacer»). */
  actions?: ReactNode;
  /** Tema de la institución: decide el estilo de portada de la vista previa. */
  themeCode?: string;
}

/** Vista previa real (`SiteRenderer`) dentro de un marco de dispositivo; cada bloque es un objetivo seleccionable con ratón y teclado. */
export function Canvas({ content, selectedId, locale, defaultLocale, assets, courses, onSelect, actions, themeCode }: CanvasProps) {
  const t = useTranslations('admin.site.canvas');
  const { title } = useBlockLabels(locale, defaultLocale);

  const wrap = (block: SiteBlock, node: ReactNode) => {
    const selected = block.id === selectedId;
    const select = () => onSelect(block.id);
    const onKeyDown = (e: KeyboardEvent<HTMLDivElement>) => {
      if (e.target !== e.currentTarget) return;
      if (e.key === 'Enter' || e.key === ' ') { e.preventDefault(); select(); }
    };
    return (
      // El envoltorio es el único objetivo interactivo: el contenido real del bloque (enlaces, botones, formularios, vídeo) queda `inert`
      // —sin foco, sin clics, fuera del árbol de accesibilidad— para que editar no navegue ni envíe nada. Por eso el envoltorio lleva el
      // nombre accesible completo del bloque. `pointer-events-none` cubre además el arrastre de texto en navegadores sin `inert`.
      <div role="button" tabIndex={0} data-canvas-block={block.id} data-type={block.type} data-hidden={block.hidden ? 'true' : undefined}
        aria-current={selected ? 'true' : undefined} aria-label={t(block.hidden ? 'selectHidden' : 'select', { title: title(block) })} onClick={select} onKeyDown={onKeyDown}
        className={cn('relative block cursor-pointer rounded-lg outline-none transition-shadow duration-150 motion-reduce:transition-none',
          // Anillos interiores: el marco y los bloques recortan (`overflow-hidden`), un anillo exterior se perdería en los bordes.
          // El marco se reduce con `scale()` y arrastra el grosor: `--canvas-scale` lo compensa para que el anillo mida ~2 px en pantalla.
          'hover:ring-[length:calc(0.125rem/var(--canvas-scale,1))] hover:ring-inset hover:ring-border-strong focus-visible:ring-[length:calc(0.125rem/var(--canvas-scale,1))] focus-visible:ring-inset focus-visible:ring-accent',
          selected && 'ring-[length:calc(0.125rem/var(--canvas-scale,1))] ring-inset ring-accent hover:ring-accent', block.hidden && 'opacity-50')}>
        {block.hidden ? <Badge size="sm" className="absolute left-3 top-3 z-10 bg-bg-inverse text-fg-on-strong">{t('hidden')}</Badge> : null}
        <div inert className="pointer-events-none select-none">
          {node ?? <p className="rounded-lg border border-dashed border-border-default p-6 text-center text-xs text-fg-muted">{t('noPreview')}</p>}
        </div>
      </div>
    );
  };

  return (
    <section aria-label={t('label')} className="min-w-0">
      <DeviceFrame actions={actions}>
        {content.blocks.length === 0 ? (
          <p className="p-9 text-center text-sm text-fg-muted">{t('empty')}</p>
        ) : (
          <SiteRenderer style={siteStyleFor(themeCode)} content={content} locale={locale} defaultLocale={defaultLocale} assets={assets} courses={courses}
            signedIn={false} registrationOpen={false} demoteHeadings showHidden wrapBlock={wrap} />
        )}
      </DeviceFrame>
    </section>
  );
}
