'use client';
import { useMemo, useState } from 'react';
import type { SiteContent, SiteHomeAdmin } from '@/lib/site/types';
import { useNavigate } from '@/lib/nav/use-navigate';
import { useEditorData } from './editor-data';
import { lazyPiece } from './lazy-piece';
import { PublishBar } from './publish-bar';
import { SaveStatus } from './save-status';
import { canonicalJson, type Autosave } from './use-autosave';
import { useLeaveGuard } from './use-leave-guard';

// Los diálogos se descargan al abrirlos. La barra (estado, botones, interruptor) NO es diferida: se monta al cargar, forma parte de la ruta usable y cuenta en el presupuesto.
const ConflictDialog = lazyPiece(() => import('./conflict-dialog').then((m) => m.ConflictDialog));
const LeaveDialog = lazyPiece(() => import('./publish-dialogs').then((m) => m.LeaveDialog));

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

/** Estados con cambios que ni el autoguardado ni el envío al desmontar pueden asegurar: salir de la página pide confirmación (también si el documento es inválido aunque haya un guardado en vuelo). */
const UNSAVEABLE = ['error', 'offline', 'conflict'];

/**
 * Estado del guardado + publicación + diálogos de conflicto y de salida. Cancelar el de conflicto deja seguir editando (autoguardado
 * en pausa) y el estado ofrece reabrirlo.
 */
export function SaveToolbar({ initial, content, valid, autosave, detail, onReplace, onReload }: SaveToolbarProps) {
  const { registerAsset } = useEditorData();
  const navigate = useNavigate();
  const [home, setHome] = useState<HomeState>({ publishedAt: initial.publishedAt, showToSignedIn: initial.showToSignedIn, serverDirty: initial.dirty, baseline: initial.draft });
  const [dismissed, setDismissed] = useState(false);
  const conflict = autosave.status === 'conflict';
  if (!conflict && dismissed) setDismissed(false);
  const guard = useLeaveGuard(!valid || UNSAVEABLE.includes(autosave.status));
  // Estructural: escribir de vuelta el texto original deja el borrador limpio. La forma canónica de lo publicado se calcula una vez y la del
  // contenido solo si hace falta (si el servidor ya dice que hay cambios no se compara nada).
  const baselineKey = useMemo(() => canonicalJson(home.baseline), [home.baseline]);
  const changed = useMemo(() => !home.serverDirty && content !== home.baseline && canonicalJson(content) !== baselineKey, [content, home.baseline, home.serverDirty, baselineKey]);
  const dirty = home.serverDirty || changed;

  // La respuesta del servidor (publicar o descartar) fija el nuevo estado de publicación.
  const adopt = (view: SiteHomeAdmin, baseline: SiteContent, force: boolean) => {
    setHome((h) => ({ ...h, publishedAt: view.publishedAt, serverDirty: view.dirty, baseline }));
    for (const [id, url] of Object.entries(view.assets)) registerAsset(id, url);
    // Al publicar solo se adopta la versión si cambió (no se interrumpe un guardado en curso); al descartar siempre, para no devolver el resultado al servidor.
    if (force || view.draftVersion !== autosave.version) autosave.reset(baseline, view.draftVersion);
  };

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
        flush={autosave.flush} settle={autosave.settle} resume={autosave.resume}
        onPublished={(view, published) => adopt(view, published, false)}
        onDiscarded={(view) => { adopt(view, view.draft, true); onReplace(view.draft); }}
        onShowToSignedInChange={(showToSignedIn) => setHome((h) => ({ ...h, showToSignedIn }))} />
      {conflict && !dismissed ? (
        <ConflictDialog onCancel={() => setDismissed(true)} onReload={onReload} hasLocalEdits={autosave.hasUnsaved}
          onOverwrite={(version) => { autosave.resolveConflict(version); setDismissed(false); }} />
      ) : null}
      {guard.target ? <LeaveDialog onStay={() => { autosave.abandon(false); guard.stay(); }} onLeave={leave} /> : null}
    </>
  );
}
