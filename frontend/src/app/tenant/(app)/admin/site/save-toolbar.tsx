'use client';
import { History, LayoutTemplate } from 'lucide-react';
import { useTranslations } from 'next-intl';
import { useMemo, useRef, useState } from 'react';
import { Button, useToast } from '@/components/ui';
import { siteStyleFor } from '@/lib/site/styles';
import type { SiteContent, SiteHomeAdmin } from '@/lib/site/types';
import { useNavigate } from '@/lib/nav/use-navigate';
import { useEditorData } from './editor-data';
import { lazyPiece } from './lazy-piece';
import { PublishBar } from './publish-bar';
import { SaveStatus } from './save-status';
import { canonicalJson, type Autosave } from './use-autosave';
import { shouldGuardLeave, useLeaveGuard } from './use-leave-guard';

// Los diálogos se descargan al abrirlos. La barra (estado, botones, interruptor) NO es diferida: se monta al cargar, forma parte de la ruta usable y cuenta en el presupuesto.
const ConflictDialog = lazyPiece(() => import('./conflict-dialog').then((m) => m.ConflictDialog));
const LeaveDialog = lazyPiece(() => import('./publish-dialogs').then((m) => m.LeaveDialog));
// Plantillas e historial: los botones son eagers (diminutos); los diálogos y los textos de las plantillas llegan al abrirlos.
const TemplatesDialog = lazyPiece(() => import('./templates-dialog').then((m) => m.TemplatesDialog));
const HistoryDialog = lazyPiece(() => import('./history-dialog').then((m) => m.HistoryDialog));

export interface SaveToolbarProps {
  initial: SiteHomeAdmin;
  content: SiteContent;
  /** El documento entero pasa el esquema. */
  valid: boolean;
  autosave: Autosave;
  /** Detalle del estado de guardado (rechazo del servidor o problema del documento). */
  detail: string | null;
  /** El editor adopta este contenido (tras descartar): es undoable y no se vuelve a guardar. */
  onReplace: (content: SiteContent) => void;
  /** «Recargar la versión del servidor»: el editor se remonta con esta vista. */
  onReload: (current: SiteHomeAdmin) => void;
  /** Idioma que se edita, idioma por defecto, idiomas y nombre de la institución (plantillas y vista previa del historial). */
  locale: string;
  defaultLocale: string;
  locales: readonly string[];
  tenantName: string;
  /** Tema de la institución: las plantillas usan su estilo de portada. */
  themeCode?: string;
}

/** Lo que el servidor dice de la publicación; `baseline` es el contenido con el que coincide lo publicado (para saber si hay cambios sin publicar). */
interface HomeState { publishedAt: string | null; showToSignedIn: boolean; serverDirty: boolean; baseline: SiteContent }

/**
 * Estado del guardado + publicación + diálogos de conflicto y de salida. Cancelar el de conflicto deja seguir editando (autoguardado
 * en pausa) y el estado ofrece reabrirlo.
 */
export function SaveToolbar({ initial, content, valid, autosave, detail, onReplace, onReload, locale, defaultLocale, locales, tenantName, themeCode }: SaveToolbarProps) {
  const { registerAsset, assets, courses } = useEditorData();
  const t = useTranslations('admin.site');
  const { toast } = useToast();
  const [library, setLibrary] = useState<'templates' | 'history' | null>(null);
  const templatesRef = useRef<HTMLButtonElement>(null);
  const historyRef = useRef<HTMLButtonElement>(null);
  const navigate = useNavigate();
  const [home, setHome] = useState<HomeState>({ publishedAt: initial.publishedAt, showToSignedIn: initial.showToSignedIn, serverDirty: initial.dirty, baseline: initial.draft });
  const [dismissed, setDismissed] = useState(false);
  const conflict = autosave.status === 'conflict';
  if (!conflict && dismissed) setDismissed(false);
  const guard = useLeaveGuard(shouldGuardLeave(valid, autosave.status));
  // Estructural: escribir de vuelta el texto original deja el borrador limpio. La forma canónica de lo publicado se calcula una vez y la del
  // contenido solo si hace falta (si el servidor ya dice que hay cambios no se compara nada).
  const baselineKey = useMemo(() => canonicalJson(home.baseline), [home.baseline]);
  const changed = useMemo(() => !home.serverDirty && content !== home.baseline && canonicalJson(content) !== baselineKey, [content, home.baseline, home.serverDirty, baselineKey]);
  const dirty = home.serverDirty || changed;

  // La respuesta del servidor (publicar o descartar) fija el nuevo estado de publicación.
  // `baseline`: contenido con el que coincide lo publicado; `saved`: contenido que el servidor tiene ahora como borrador (el autoguardado parte de él).
  const adopt = (view: SiteHomeAdmin, baseline: SiteContent, force: boolean, saved: SiteContent = baseline) => {
    setHome((h) => ({ ...h, publishedAt: view.publishedAt, serverDirty: view.dirty, baseline }));
    for (const [id, url] of Object.entries(view.assets)) registerAsset(id, url);
    // Al publicar solo se adopta la versión si cambió (no se interrumpe un guardado en curso); al descartar siempre, para no devolver el resultado al servidor.
    if (force || view.draftVersion !== autosave.version) autosave.reset(saved, view.draftVersion);
  };

  // Al cerrar un diálogo el foco vuelve al botón que lo abrió (el diálogo se monta tarde y Radix ya no conoce el disparador).
  const refocus = (which: 'templates' | 'history') => (e: Event) => { e.preventDefault(); (which === 'templates' ? templatesRef : historyRef).current?.focus(); };

  const leave = () => {
    const target = guard.target;
    autosave.abandon();
    guard.stay(); // cierra el diálogo; si la navegación no llega a ocurrir, editar de nuevo anula el abandono
    if (!target) return;
    if (target.startsWith('/bff/')) window.location.assign(target); // rutas del BFF (cerrar sesión...): navegación completa
    else navigate.push(target);
  };

  return (
    <>
      <SaveStatus status={autosave.status} detail={detail} onRetry={autosave.retry} onResolve={() => setDismissed(false)} />
      <PublishBar dirty={dirty} valid={valid} status={autosave.status} publishedAt={home.publishedAt} showToSignedIn={home.showToSignedIn}
        flush={autosave.flush} settle={autosave.settle} resume={autosave.resume} getVersion={autosave.currentVersion} onConflict={autosave.markConflict}
        onPublished={(view, published) => adopt(view, published, false)}
        onDiscarded={(view) => { adopt(view, view.draft, true); onReplace(view.draft); }}
        onShowToSignedInChange={(showToSignedIn) => setHome((h) => ({ ...h, showToSignedIn }))} />
      <Button ref={templatesRef} size="sm" variant="secondary" leading={<LayoutTemplate aria-hidden strokeWidth={1.75} />} disabled={conflict}
        aria-describedby={conflict ? 'templates-reason' : undefined} onClick={() => setLibrary('templates')}>{t('templates.button')}</Button>
      {conflict ? <span id="templates-reason" className="sr-only">{t('templates.reason.conflict')}</span> : null}
      <Button ref={historyRef} size="sm" variant="secondary" leading={<History aria-hidden strokeWidth={1.75} />} onClick={() => setLibrary('history')}>{t('history.button')}</Button>
      {library === 'templates' ? (
        <TemplatesDialog blockCount={content.blocks.length} options={{ defaultLocale, locales, tenantName, style: siteStyleFor(themeCode) }} onClose={() => setLibrary(null)} onCloseFocus={refocus('templates')}
          onApply={(next, name) => { onReplace(next); toast({ title: t('templates.applied', { name }), tone: 'success' }); }} />
      ) : null}
      {library === 'history' ? (
        <HistoryDialog locale={locale} defaultLocale={defaultLocale} assets={assets} courses={courses} status={autosave.status} valid={valid}
          hasUnsaved={autosave.hasUnsaved} flush={autosave.flush} getVersion={autosave.currentVersion} onConflict={autosave.markConflict} onClose={() => setLibrary(null)} onCloseFocus={refocus('history')}
          onRestored={(view, version) => {
            // Como al descartar: el borrador del servidor cambió, el autoguardado parte de su versión y no se vuelve a guardar lo restaurado.
            // La base de «sin publicar» solo es el borrador si coincide con lo publicado; si no, sigue siendo la de antes.
            adopt(view, view.dirty ? home.baseline : view.draft, true, view.draft);
            onReplace(view.draft);
            setLibrary(null);
            toast({ title: t('history.restored', { version }), tone: 'success' });
          }} />
      ) : null}
      {conflict && !dismissed ? (
        <ConflictDialog onCancel={() => setDismissed(true)} onReload={onReload} hasLocalEdits={autosave.hasUnsaved}
          onOverwrite={(version) => { autosave.resolveConflict(version); setDismissed(false); }} />
      ) : null}
      {guard.target ? <LeaveDialog onStay={() => { autosave.abandon(false); guard.stay(); }} onLeave={leave} /> : null}
    </>
  );
}
