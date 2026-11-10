'use client';
import { Undo2 } from 'lucide-react';
import { useTranslations } from 'next-intl';
import { useCallback, useEffect, useMemo, useReducer, useRef, useState, type KeyboardEvent } from 'react';
import { Button, FormMessage, Sheet, SheetContent } from '@/components/ui';
import { isBrandNew } from '@/lib/site/brand-new';
import type { SiteBlockType, SiteContent, SiteHomeAdmin } from '@/lib/site/types';
import { Canvas } from './canvas';
import { EditorDataProvider, useCanvasCourses, useEditorData } from './editor-data';
import { fetchHome, saveDraft, saveDraftOnExit } from './home-api';
import { SaveToolbar } from './save-toolbar';
import { useAutosave } from './use-autosave';
import { isUndoShortcut } from './undo-shortcut';
import { editorReducer, MAX_BLOCKS, newBlock, type EditorState, type NewBlockSeed } from './editor-state';
import { Outline } from './outline';
import { Palette } from './palette';
import { PropertiesPanel, preloadBlockPanel } from './properties';
import { useEditorValidity } from './properties/validate';
import { useBlockLabels } from './use-block-labels';
import { useIsDesktop } from './use-is-desktop';

export interface SiteEditorProps {
  initial: SiteHomeAdmin;
  defaultLocale: string;
  /** Idiomas de la institución y su nombre: los usan las pestañas de idioma y la publicación (T15/T16). */
  locales: readonly string[];
  tenantName: string;
  /** Tema de la institución: estilo de portada de la vista previa y de las plantillas. */
  themeCode?: string;
  /**
   * Portada de partida de una institución nueva (borrador vacío y nada publicado), armada en el servidor para no cargar las plantillas
   * en el editor. Solo se usa si el borrador recibido sigue vacío (tras recargar por un conflicto ya no lo está).
   */
  startContent?: SiteContent;
}

/** Dónde debe quedar el foco cuando el estado ya cambió: la fila del bloque seleccionado, la de un bloque concreto o la paleta. */
type FocusRequest = { kind: 'selected' } | { kind: 'row'; id: string } | { kind: 'palette' };


/**
 * Las URLs de las imágenes y los cursos conocidos viven en `EditorDataProvider`: el lienzo, los formularios y los diálogos los comparten.
 * Tras «Recargar la versión del servidor» (conflicto) se parte de cero: el contador de recargas remonta el proveedor y el editor con el
 * borrador y las URLs nuevas, y el historial de deshacer vuelve a empezar.
 */
export function SiteEditor(props: SiteEditorProps) {
  const [loaded, setLoaded] = useState({ initial: props.initial, reloads: 0 });
  const t = useTranslations('admin.site.conflict');
  const reload = useCallback((initial: SiteHomeAdmin) => setLoaded((l) => ({ initial, reloads: l.reloads + 1 })), []);
  return (
    <>
      <EditorDataProvider key={loaded.reloads} initialAssets={loaded.initial.assets}>
        <SiteEditorView {...props} initial={loaded.initial} onReload={reload} />
      </EditorDataProvider>
      {/* Fuera del editor remontado: el anuncio de la recarga sobrevive al cambio de clave. */}
      <p key={`reloaded-${loaded.reloads}`} role="status" className="sr-only">{loaded.reloads > 0 ? t('reloaded') : ''}</p>
    </>
  );
}

function SiteEditorView({ initial, defaultLocale, locales, tenantName, themeCode, startContent, onReload }: SiteEditorProps & { onReload: (initial: SiteHomeAdmin) => void }) {
  const t = useTranslations('admin.site');
  const tc = useTranslations('common');
  // Una institución nueva arranca con la portada de ejemplo de su tema (solo hay que cambiar textos e imágenes): se autoguarda como
  // borrador, nunca se publica sola.
  const [state, dispatch] = useReducer(editorReducer, undefined, (): EditorState => ({
    content: startContent && isBrandNew(initial) ? startContent : initial.draft,
    selectedId: null, undo: [], lastEdit: null, locale: defaultLocale,
  }));
  const { title, typeName } = useBlockLabels(state.locale, defaultLocale);
  const isDesktop = useIsDesktop();
  const { assets } = useEditorData();
  const canvasCourses = useCanvasCourses(state.content);
  // Validez del documento entero: marca los bloques con errores en la lista (T16 la usa para pausar el autoguardado).
  const validity = useEditorValidity(state.content, { defaultLocale, locales });
  const invalidIds = useMemo(() => new Set(validity.invalidBlockIds), [validity.invalidBlockIds]);
  // Autoguardado (pausado mientras el documento no sea válido) y estado de publicación.
  const autosave = useAutosave({ content: state.content, savedContent: initial.draft, initialVersion: initial.draftVersion, valid: validity.valid, save: saveDraft, verify: fetchHome, saveOnExit: saveDraftOnExit });
  // Cada anuncio es un nodo nuevo (clave distinta): así un mensaje idéntico al anterior se vuelve a anunciar.
  const [live, setLive] = useState({ text: '', seq: 0 });
  const announce = (text: string) => setLive((l) => ({ text, seq: l.seq + 1 }));
  const rootRef = useRef<HTMLDivElement>(null);
  const focusRequest = useRef<FocusRequest | null>(null);

  const blocks = state.content.blocks;
  const selected = blocks.find((b) => b.id === state.selectedId) ?? null;
  const atLimit = blocks.length >= MAX_BLOCKS;

  // El panel de propiedades se descarga cuando el navegador está en reposo (o al acercarse a un bloque, ver `onPointerOver`).
  useEffect(() => {
    if (typeof window.requestIdleCallback === 'function') {
      const id = window.requestIdleCallback(preloadBlockPanel);
      return () => window.cancelIdleCallback?.(id);
    }
    const id = setTimeout(preloadBlockPanel, 2000);
    return () => clearTimeout(id);
  }, []);

  // El foco se coloca tras el render que aplica el cambio: nunca queda en un elemento que acaba de desaparecer.
  useEffect(() => {
    const request = focusRequest.current;
    focusRequest.current = null;
    const root = rootRef.current;
    if (!request || !root) return;
    const rowOf = (id: string | null) => id === null ? undefined : Array.from(root.querySelectorAll<HTMLElement>('[data-outline-select]')).find((el) => el.dataset.outlineSelect === id);
    let target: HTMLElement | undefined;
    if (request.kind === 'selected') target = rowOf(state.selectedId);
    else if (request.kind === 'row') target = rowOf(request.id);
    // Si no hay fila a la que ir (nada seleccionado tras deshacer, fila desaparecida) el foco no se queda en un botón desactivado: va a la paleta.
    if (!target) {
      target = root.querySelector<HTMLElement>('[data-focus-fallback] button:not(:disabled)') ?? undefined;
    }
    target?.focus();
  }, [state.content, state.selectedId]);

  const add = (type: SiteBlockType, seed?: NewBlockSeed) => {
    if (atLimit) return;
    const block = newBlock(type, { defaultLocale, text: (key) => t(`defaults.${key}`) }, seed);
    const selectedAt = blocks.findIndex((b) => b.id === state.selectedId);
    const at = selectedAt >= 0 ? selectedAt + 1 : blocks.length;
    focusRequest.current = { kind: 'selected' };
    dispatch({ type: 'add', block, atIndex: at });
    announce(t('live.added', { title: title(block), position: at + 1, total: blocks.length + 1 }));
  };

  const select = (id: string) => dispatch({ type: 'select', id });

  const duplicate = () => {
    if (!selected || atLimit) return;
    const at = blocks.findIndex((b) => b.id === selected.id);
    focusRequest.current = { kind: 'selected' };
    dispatch({ type: 'duplicate', id: selected.id });
    announce(t('live.duplicated', { title: title(selected), position: at + 2, total: blocks.length + 1 }));
  };

  const toggleHidden = () => {
    if (!selected) return;
    dispatch({ type: 'toggleHidden', id: selected.id });
    announce(t(selected.hidden ? 'live.shown' : 'live.hidden', { title: title(selected) }));
  };

  const remove = () => {
    if (!selected) return;
    const at = blocks.findIndex((b) => b.id === selected.id);
    const neighbour = blocks[at + 1] ?? blocks[at - 1];
    focusRequest.current = neighbour ? { kind: 'row', id: neighbour.id } : { kind: 'palette' };
    dispatch({ type: 'remove', id: selected.id });
    announce(t('live.removed', { title: title(selected) }));
  };

  const undo = () => {
    if (state.undo.length === 0) return;
    focusRequest.current = { kind: 'selected' };
    dispatch({ type: 'undo' });
    announce(t('live.undone'));
  };

  // Ctrl/Cmd+Z, solo dentro del editor y sin pisar el deshacer nativo de los campos de texto.
  const onKeyDown = (e: KeyboardEvent<HTMLDivElement>) => {
    if (isUndoShortcut(e)) {
      e.preventDefault();
      undo();
    }
  };

  // Tras descartar: el borrador del servidor pasa a ser el contenido (se puede deshacer).
  const replaceContent = (content: SiteContent) => {
    focusRequest.current = { kind: 'selected' };
    dispatch({ type: 'replace', content });
  };

  const panel = (
    <PropertiesPanel block={selected} typeName={selected ? typeName(selected.type) : ''} atLimit={atLimit}
      onDuplicate={duplicate} onToggleHidden={toggleHidden} onRemove={remove}
      dispatch={dispatch} locale={state.locale} locales={locales} defaultLocale={defaultLocale} tenantName={tenantName} />
  );

  return (
    // El div solo delega el teclado del editor (Ctrl/Cmd+Z); no es un control.
    <div ref={rootRef} onKeyDown={onKeyDown} onPointerOver={preloadBlockPanel} onFocus={preloadBlockPanel}
      data-bottom-sheet={!isDesktop && selected !== null ? 'open' : undefined}
      className="grid grid-cols-[minmax(0,1fr)] items-start gap-6 data-[bottom-sheet=open]:pb-[75dvh] lg:grid-cols-[17rem_minmax(0,1fr)_18rem]">
      <div className="grid grid-cols-1 gap-7 lg:sticky lg:top-[calc(var(--topbar-height)+var(--spacing-6))] lg:max-h-[calc(100dvh-var(--topbar-height)-3rem)] lg:-m-2 lg:scroll-p-2 lg:overflow-y-auto lg:p-2">
        {validity.documentError ? <FormMessage tone="error" role="status">{t(`documentError.${validity.documentError}`)}</FormMessage> : null}
        <Palette count={blocks.length} onAdd={add} />
        <Outline blocks={blocks} selectedId={state.selectedId} locale={state.locale} defaultLocale={defaultLocale} invalidIds={invalidIds}
          onSelect={select} onMove={(id, toIndex) => dispatch({ type: 'move', id, toIndex })} />
      </div>
      <Canvas content={state.content} selectedId={state.selectedId} locale={state.locale} defaultLocale={defaultLocale} assets={assets} courses={canvasCourses} onSelect={select} themeCode={themeCode}
        actions={
          <div role="group" aria-label={t('toolbar.label')} className="flex flex-wrap items-center gap-x-5 gap-y-3">
            <Button variant="secondary" size="sm" leading={<Undo2 aria-hidden strokeWidth={1.75} />} disabled={state.undo.length === 0} onClick={undo}>{t('toolbar.undo')}</Button>
            <SaveToolbar initial={initial} content={state.content} valid={validity.valid} autosave={autosave} onReplace={replaceContent} onReload={onReload}
              locale={state.locale} defaultLocale={defaultLocale} locales={locales} tenantName={tenantName} themeCode={themeCode}
              detail={autosave.status === 'invalid' && validity.documentError ? t(`documentError.${validity.documentError}`) : autosave.message} />
          </div>
        } />
      {isDesktop ? (
        <section aria-label={t('properties.label')} className="rounded-lg border border-border-subtle bg-bg-surface p-6 lg:sticky lg:top-[calc(var(--topbar-height)+var(--spacing-6))]">{panel}</section>
      ) : (
        // No modal: un diálogo modal oculta (aria-hidden) la región en vivo y la lista, y atrapa el foco que el editor quiere llevar a la fila.
        <Sheet modal={false} open={selected !== null} onOpenChange={(open) => { if (!open) dispatch({ type: 'select', id: null }); }}>
          <SheetContent side="bottom" title={t('properties.sheetTitle')} closeLabel={tc('close')} data-editor-panel
            onOpenAutoFocus={(e) => e.preventDefault()} onCloseAutoFocus={(e) => e.preventDefault()} onInteractOutside={(e) => e.preventDefault()}><div className="px-6 pb-6">{panel}</div></SheetContent>
        </Sheet>
      )}
      <div aria-live="polite" aria-atomic="true" className="sr-only"><p key={live.seq}>{live.text}</p></div>
    </div>
  );
}
