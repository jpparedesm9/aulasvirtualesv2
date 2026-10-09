'use client';
import dynamic from 'next/dynamic';
import { useTranslations } from 'next-intl';
import { useMemo, type Dispatch } from 'react';
import type { EditorAction, DeepPatch } from '../editor-state';
import type { SiteBlock } from '@/lib/site/types';
import { BlockActions } from './actions';
import { PanelLocaleContext } from './context';
import { AnnouncementForm } from './announcement';
import { CtaForm } from './cta';
import { ErrorSummary } from './error-summary';
import { FaqForm } from './faq';
import { FeaturesForm } from './features';
import { FooterForm } from './footer';
import { HeroForm } from './hero';
import { LocaleTabs } from './locale-tabs';
import { LoginCardForm } from './login-card';
import { RichTextForm } from './rich-text';
import { SpacerForm } from './spacer';
import { validateBlock } from './validate';
import { VideoForm } from './video';

// Los formularios con subida de imágenes y selector de cursos se descargan al seleccionar un bloque de ese tipo.
const ImageForm = dynamic(() => import('./image-form').then((m) => m.ImageForm), { ssr: false });
const FeaturedCoursesForm = dynamic(() => import('./featured-courses-form').then((m) => m.FeaturedCoursesForm), { ssr: false });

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

/** Formulario del tipo del bloque. */
function BlockForm({ block, change }: { block: SiteBlock; change: (patch: DeepPatch, coalesce?: string) => void }) {
  switch (block.type) {
    case 'hero': return <HeroForm block={block} change={change} />;
    case 'richText': return <RichTextForm block={block} change={change} />;
    case 'announcement': return <AnnouncementForm block={block} change={change} />;
    case 'cta': return <CtaForm block={block} change={change} />;
    case 'features': return <FeaturesForm block={block} change={change} />;
    case 'faq': return <FaqForm block={block} change={change} />;
    case 'video': return <VideoForm block={block} change={change} />;
    case 'loginCard': return <LoginCardForm block={block} change={change} />;
    case 'footer': return <FooterForm block={block} change={change} />;
    case 'spacer': return <SpacerForm block={block} change={change} />;
    case 'image': return <ImageForm block={block} change={change} />;
    case 'featuredCourses': return <FeaturedCoursesForm block={block} change={change} />;
  }
}

const HAS_FORM: ReadonlySet<SiteBlock['type']> = new Set(['hero', 'richText', 'announcement', 'cta', 'features', 'faq', 'video', 'loginCard', 'footer', 'spacer', 'image', 'featuredCourses']);

/** Contenido del panel de propiedades: errores del bloque, pestañas de idioma, formulario del tipo y acciones del bloque. */
export function PropertiesPanel({ block, ...rest }: PropertiesPanelProps) {
  const t = useTranslations('admin.site.properties');
  if (!block) return <p className="text-sm text-fg-muted">{t('hint')}</p>;
  // `key`: al cambiar de bloque se descarta el estado local de los formularios (borrador del vídeo, aviso de errores).
  return <BlockPanel key={block.id} block={block} {...rest} />;
}

function BlockPanel({ block, typeName, atLimit, onDuplicate, onToggleHidden, onRemove, dispatch, locale, locales, defaultLocale, tenantName }: PropertiesPanelProps & { block: SiteBlock }) {
  const t = useTranslations('admin.site.properties');
  const id = block.id;
  // `Date.now()` se lee aquí, en el manejador de la edición: el reductor sigue siendo puro.
  const change = useMemo(() => (patch: DeepPatch, coalesce?: string) => dispatch({ type: 'update', id, patch, coalesce, at: Date.now() }), [dispatch, id]);
  const localesKey = locales.join(',');
  // eslint-disable-next-line react-hooks/exhaustive-deps -- `localesKey` representa el contenido de `locales`
  const issues = useMemo(() => validateBlock(block, { defaultLocale, locales }), [block, defaultLocale, localesKey]);
  const context = useMemo(() => ({ locale, defaultLocale, locales, tenantName, blockId: id }), [locale, defaultLocale, locales, tenantName, id]);
  const hasForm = HAS_FORM.has(block.type);
  const form = hasForm ? <BlockForm block={block} change={change} /> : null;
  return (
    <PanelLocaleContext.Provider value={context}>
      <div className="grid gap-5">
        <h2 className="text-sm font-semibold text-fg-primary">{t('title', { type: typeName })}</h2>
        <ErrorSummary issues={issues} locales={locales} />
        {form && block.type !== 'spacer'
          ? <LocaleTabs block={block} locales={locales} defaultLocale={defaultLocale} locale={locale} onLocaleChange={(l) => dispatch({ type: 'setLocale', locale: l })}>{form}</LocaleTabs>
          : form}
        <BlockActions block={block} atLimit={atLimit} onDuplicate={onDuplicate} onToggleHidden={onToggleHidden} onRemove={onRemove} />
      </div>
    </PanelLocaleContext.Provider>
  );
}
