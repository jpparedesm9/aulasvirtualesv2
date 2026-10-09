'use client';
import { useState } from 'react';
import type { SiteContent, SiteHomeAdmin } from '@/lib/site/types';
import { useEditorData } from './editor-data';
import { lazyPiece } from './lazy-piece';
import { PublishBar } from './publish-bar';
import { SaveStatus } from './save-status';
import type { Autosave } from './use-autosave';

// Solo se descarga si hay conflicto.
const ConflictDialog = lazyPiece(() => import('./conflict-dialog').then((m) => m.ConflictDialog));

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
}

/** Lo que el servidor dice de la publicación; `baseline` es el contenido con el que coincide lo publicado (para saber si hay cambios sin publicar). */
interface HomeState { publishedAt: string | null; showToSignedIn: boolean; serverDirty: boolean; baseline: SiteContent }

/**
 * Estado del guardado + publicación + diálogo de conflicto. Se carga como pieza diferida (`lazyPiece`): el chunk del editor está en el
 * límite del presupuesto, así que el estado de publicación vive aquí. Cancelar el diálogo deja seguir editando (autoguardado en pausa) y
 * el estado ofrece reabrirlo.
 */
export function SaveToolbar({ initial, content, valid, autosave, detail, onReplace, onReload }: SaveToolbarProps) {
  const { registerAsset } = useEditorData();
  const [home, setHome] = useState<HomeState>({ publishedAt: initial.publishedAt, showToSignedIn: initial.showToSignedIn, serverDirty: initial.dirty, baseline: initial.draft });
  const [dismissed, setDismissed] = useState(false);
  const dirty = home.serverDirty || content !== home.baseline;

  // La respuesta del servidor (publicar o descartar) fija el nuevo estado de publicación.
  const adopt = (view: SiteHomeAdmin, baseline: SiteContent, force: boolean) => {
    setHome((h) => ({ ...h, publishedAt: view.publishedAt, serverDirty: view.dirty, baseline }));
    for (const [id, url] of Object.entries(view.assets)) registerAsset(id, url);
    // Al publicar solo se adopta la versión si cambió (no se interrumpe un guardado en curso); al descartar siempre, para no devolver el resultado al servidor.
    if (force || view.draftVersion !== autosave.version) autosave.reset(baseline, view.draftVersion);
  };

  return (
    <>
      <SaveStatus status={autosave.status} detail={detail} onRetry={autosave.retry} onResolve={() => setDismissed(false)} />
      <PublishBar dirty={dirty} valid={valid} status={autosave.status} publishedAt={home.publishedAt} showToSignedIn={home.showToSignedIn}
        flush={autosave.flush} settle={autosave.settle}
        onPublished={(view, published) => adopt(view, published, false)}
        onDiscarded={(view) => { adopt(view, view.draft, true); onReplace(view.draft); }}
        onShowToSignedInChange={(showToSignedIn) => setHome((h) => ({ ...h, showToSignedIn }))} />
      {autosave.status === 'conflict' && !dismissed ? (
        <ConflictDialog onCancel={() => setDismissed(true)} onReload={onReload} onOverwrite={(version) => { autosave.resolveConflict(version); setDismissed(false); }} />
      ) : null}
    </>
  );
}
