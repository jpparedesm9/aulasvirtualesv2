'use client';
import { CirclePlay, ClipboardList, FolderInput, LayoutList, ListChecks, MessagesSquare, Package, Timer, TimerOff, Trash2 } from 'lucide-react';
import { useTranslations } from 'next-intl';
import { useRef, useState, type ReactNode } from 'react';
import {
  AlertDialog, AlertDialogContent, Badge, Button, DropdownMenuCheckboxItem, DropdownMenuItem, DropdownMenuSub, DropdownMenuSubContent, DropdownMenuSubTrigger, InlineEditableText, Link, useToast,
} from '@/components/ui';
import type { ItemBlock, MaterialItemDto, MaterialSectionDto } from '@/lib/api/types';
import { BLOCK_META, BLOCKS, toSectionPosition } from '@/lib/material/blocks';
import type { MaterialActions } from '@/lib/material/hooks';
import { useItemUpload } from '@/lib/material/video-uploads';
import { assignmentHref, forumHref, itemMeta, TranscribedBadge, TranscribeButton, VideoSubtitles } from './item-meta';
import { ItemThumb } from './item-thumb';
import { LazyQuizEditorDialog, LazyScormEditorDialog } from './lazy';
import { PublicationMenu } from './publication-menu';
import { Reveal } from './reveal';
import { useRevealSection } from './section-fold-context';
import { StatusBadge } from './status-badge';
import { VideoPreviewDialog } from './video-preview-dialog';
import { ItemUpload, VideoStatusBadge } from './video-status';

const ICON = { 'aria-hidden': true, strokeWidth: 1.75 } as const;

export interface ItemRowProps {
  courseId: string;
  item: MaterialItemDto;
  /** Unidad del ítem (para traducir «final del apartado» a su posición en la unidad). */
  section: MaterialSectionDto;
  sections: MaterialSectionDto[];
  /** Asa de arrastre y botones Subir/Bajar de `SortableList` (`null` si no se puede reordenar). */
  handle: ReactNode;
  moveButtons?: ReactNode;
  actions: MaterialActions;
  onError: (e: unknown) => void;
  /** Sin permiso de edición: solo icono, título (texto) y datos, sin ningún control. */
  readOnly?: boolean;
}

export function ItemRow({ courseId, item, section, sections, handle, moveButtons, actions, onError, readOnly }: ItemRowProps) {
  const t = useTranslations('material');
  const tc = useTranslations('common');
  const tu = useTranslations('units');
  const { toast } = useToast();
  const [confirm, setConfirm] = useState(false);
  const [preview, setPreview] = useState(false);
  // La configuración del cuestionario se descarga al pulsar «Configurar» por primera vez (un borrador aún no se ve en el aula).
  const [quizOpen, setQuizOpen] = useState<boolean | null>(null);
  const [scormOpen, setScormOpen] = useState<boolean | null>(null);
  const row = useRef<HTMLDivElement>(null);
  // Si la fila desaparece al eliminarla, el foco pasa al ítem vecino o, sin vecinos, al botón «Agregar» de la sección.
  const fallback = useRef<HTMLElement | null>(null);
  const deleted = useRef(false);
  // Al elegir «Eliminar» el foco lo devuelve el diálogo; el cierre del menú (que puede llegar tarde) no debe robarlo.
  const dialogOwnsFocus = useRef(false);
  const reveal = useRevealSection();
  const upload = useItemUpload(item.id);
  const hiddenBySection = item.status === 'PUBLISHED' && !item.visibleToStudents;
  // Vídeos alojados por la plataforma (Bunny o S3): estado, «Ver vídeo» y «Publicar cuando esté listo». YouTube no.
  const hosted = item.video && item.video.provider !== 'YOUTUBE' ? item.video : null;
  // Vídeo S3 o del servicio de vídeo que sigue CREATED sin ninguna subida en este navegador (se recargó o se cerró la pestaña a mitad
  // del PUT): no va a terminar solo.
  const interrupted = (hosted?.provider === 'S3' || hosted?.provider === 'VIDEO_SERVICE') && hosted.status === 'CREATED' && !upload;
  // El backend solo acepta la marca en borradores (409 si no): vídeo aún en camino y ítem en DRAFT.
  const canAutoPublish = hosted !== null && !interrupted && hosted.status !== 'READY' && hosted.status !== 'FAILED' && item.status === 'DRAFT';
  // Quitar la marca se acepta siempre (p. ej. si el vídeo falló): con la marca puesta el menú ofrece desactivarla.
  const showAutoPublishToggle = item.publishWhenReady || canAutoPublish;
  const togglePublishWhenReady = () => {
    const next = !item.publishWhenReady;
    actions.setPublishWhenReady(item.id, next)
      .then(() => toast({ title: t(next ? 'toastPublishWhenReady' : 'toastPublishWhenReadyOff'), tone: 'success' }))
      .catch(onError);
  };
  // Las páginas no cuentan para el certificado; el resto es obligatorio salvo que se marque lo contrario.
  const countsForCertificate = item.kind !== 'PAGE';
  const required = item.requiredForCertificate !== false;
  const toggleRequired = () => {
    const next = !required;
    actions.setRequiredForCertificate(item.id, next)
      .then(() => toast({ title: t(next ? 'toastRequiredForCertificate' : 'toastRequiredForCertificateOff'), tone: 'success' }))
      .catch(onError);
  };
  const menuButton = (el: ParentNode | null) => el?.querySelector<HTMLElement>('button[aria-haspopup="menu"]') ?? null;
  /** El menú de esta fila puede haberse recreado (p. ej. al moverla a otra sección): se busca por identificador. */
  const focusRow = () => {
    const mine = Array.from(document.querySelectorAll<HTMLElement>('[data-item-id]')).find((el) => el.dataset.itemId === item.id);
    menuButton(mine ?? null)?.focus();
  };
  // Sin vecinos en el apartado, el foco va a su «Agregar» (y, si no lo hubiera, al primero de la unidad).
  const rememberNeighbour = () => {
    const li = row.current?.closest('li');
    const block = li?.closest<HTMLElement>('[data-block]');
    const sectionLi = li?.parentElement?.closest('li');
    fallback.current = menuButton(li?.nextElementSibling ?? null) ?? menuButton(li?.previousElementSibling ?? null) ?? menuButton(block ?? null) ?? menuButton(sectionLi ?? null);
    deleted.current = false;
    dialogOwnsFocus.current = true;
  };
  /** Al final del apartado `block` de la unidad `target` (el mismo apartado al cambiar de unidad; la misma unidad al cambiar de apartado). */
  const moveTo = (target: MaterialSectionDto, block: ItemBlock) =>
    actions.moveItem(item.id, target.id, toSectionPosition(target, item.id, block, Number.MAX_SAFE_INTEGER), block).catch(onError);
  const afterDialog = (e: Event) => {
    e.preventDefault();
    dialogOwnsFocus.current = false;
    if (deleted.current && fallback.current?.isConnected) fallback.current.focus();
    else focusRow();
  };
  return (
    <div ref={row} data-item-id={item.id} className="group/row grid gap-2 rounded-lg px-2 py-2 transition-colors duration-150 hover:bg-fill-subtle">
      <div className="flex flex-wrap items-center gap-3">
        {readOnly ? null : handle}
        <ItemThumb item={item} className="w-16" />
        <div className="grid min-w-0 flex-1 gap-1">
          {readOnly ? (item.kind === 'FORUM'
            ? <Link href={forumHref(courseId, item.id)} className="truncate text-sm">{item.title}</Link>
            : <span className="truncate text-sm font-medium">{item.title}</span>) : (
            <InlineEditableText value={item.title} editLabel={t('rename', { title: item.title })} inputLabel={t('titleLabel')} savingLabel={t('saving')} errorLabel={t('renameFailed')} textClassName="text-sm font-medium"
              onSave={async (title) => { try { await actions.renameItem(item.id, title); } catch (e) { onError(e); throw e; } }} />
          )}
          <span className="flex min-w-0 flex-wrap items-center gap-x-2 gap-y-1 text-xs text-fg-muted">
            <span className="sr-only">{t(`kind${item.kind}`)}</span>
            {/* La duración de un vídeo alojado ya se ve en la miniatura (aria-hidden): aquí solo queda para lectores de pantalla. */}
            <span className={hosted ? 'sr-only' : 'truncate'}>{itemMeta(item)}</span>
            {!readOnly && interrupted ? <Badge tone="warning" size="sm">{t('videoInterrupted')}</Badge> : !readOnly && hosted && !upload ? <VideoStatusBadge status={hosted.status} /> : null}
            <TranscribedBadge item={item} />
            {readOnly ? null : <TranscribeButton courseId={courseId} item={item} />}
            {readOnly ? null : <VideoSubtitles item={item} />}
            {!readOnly && item.publishWhenReady && hosted?.status !== 'FAILED' ? <Badge tone="accent" size="sm">{t('publishWhenReadyBadge')}</Badge> : null}
            {!readOnly && countsForCertificate && !required ? <Badge size="sm">{t('notRequiredBadge')}</Badge> : null}
            {!readOnly && hiddenBySection ? <Badge tone="warning" size="sm">{t('hiddenBySection')}</Badge> : null}
          </span>
        </div>
        {readOnly ? null : (
          <>
            {item.kind === 'FORUM' ? (
              <Link href={forumHref(courseId, item.id)} aria-label={t('openForum', { title: item.title })} variant="button" buttonVariant="ghost" size="sm"><MessagesSquare {...ICON} />{t('goToForum')}</Link>
            ) : null}
            {item.kind === 'ASSIGNMENT' ? (
              <Link href={assignmentHref(courseId, item.id)} aria-label={t('viewSubmissionsOf', { title: item.title })} variant="button" buttonVariant="ghost" size="sm"><ClipboardList {...ICON} />{t('viewSubmissions')}</Link>
            ) : null}
            {item.kind === 'QUIZ' ? (
              <Button variant="ghost" size="sm" aria-label={t('configureQuizOf', { title: item.title })} leading={<ListChecks {...ICON} />} onClick={() => setQuizOpen(true)}>{t('configureQuiz')}</Button>
            ) : null}
            {item.kind === 'SCORM' ? (
              <Button variant="ghost" size="sm" aria-label={t('configureScormOf', { title: item.title })} leading={<Package {...ICON} />} onClick={() => setScormOpen(true)}>{t('configureScorm')}</Button>
            ) : null}
            <StatusBadge status={item.status} publishAt={item.publishAt} />
            {moveButtons ? <Reveal scope="row">{moveButtons}</Reveal> : null}
            <PublicationMenu label={t('itemActions', { title: item.title })} status={item.status} publishAt={item.publishAt}
              onChange={(status, at) => actions.setItemPublication(item.id, status, at)} onError={onError}
              onCloseAutoFocus={(e) => {
                e.preventDefault();
                if (dialogOwnsFocus.current) { dialogOwnsFocus.current = false; return; }
                requestAnimationFrame(focusRow);
              }}>
              {hosted?.status === 'READY' ? (
                <DropdownMenuItem onSelect={() => { dialogOwnsFocus.current = true; setPreview(true); }}><CirclePlay {...ICON} />{t('previewVideo')}</DropdownMenuItem>
              ) : null}
              {showAutoPublishToggle ? (
                <DropdownMenuItem onSelect={togglePublishWhenReady}>
                  {item.publishWhenReady ? <TimerOff {...ICON} /> : <Timer {...ICON} />}{t(item.publishWhenReady ? 'publishWhenReadyOff' : 'publishWhenReady')}
                </DropdownMenuItem>
              ) : null}
              {countsForCertificate ? (
                <DropdownMenuCheckboxItem checked={required} onSelect={toggleRequired}>{t('requiredForCertificate')}</DropdownMenuCheckboxItem>
              ) : null}
              <DropdownMenuSub>
                <DropdownMenuSubTrigger><LayoutList {...ICON} />{tu('blockMenu')}</DropdownMenuSubTrigger>
                <DropdownMenuSubContent>
                  {BLOCKS.map((b) => (
                    <DropdownMenuCheckboxItem key={b} checked={b === item.block} onSelect={() => { if (b !== item.block) moveTo(section, b); }}>
                      {tu(BLOCK_META[b].labelKey)}
                    </DropdownMenuCheckboxItem>
                  ))}
                </DropdownMenuSubContent>
              </DropdownMenuSub>
              {sections.filter((s) => s.id !== item.sectionId).map((s) => (
                <DropdownMenuItem key={s.id} onSelect={() => { reveal(s.id); moveTo(s, item.block); }}>
                  <FolderInput {...ICON} />{t('moveTo', { section: s.title })}
                </DropdownMenuItem>
              ))}
              <DropdownMenuItem tone="danger" onSelect={() => { rememberNeighbour(); setConfirm(true); }}><Trash2 {...ICON} />{tc('delete')}</DropdownMenuItem>
            </PublicationMenu>
            <AlertDialog open={confirm} onOpenChange={setConfirm}>
              <AlertDialogContent tone="danger" title={t('deleteItemConfirm', { title: item.title })} description={t('deleteItemBody')}
                confirmLabel={tc('delete')} cancelLabel={tc('cancel')} onError={onError} onCloseAutoFocus={afterDialog}
                onConfirm={async () => {
                  await actions.deleteItem(item.id);
                  upload?.cancel();                 // se detiene la subida del ítem ya borrado (su DELETE repetido se ignora)
                  deleted.current = true;
                  setConfirm(false);
                  toast({ title: t('deleted'), tone: 'success' });
                }} />
            </AlertDialog>
            {scormOpen !== null ? <LazyScormEditorDialog open={scormOpen} onOpenChange={setScormOpen} courseId={courseId} itemId={item.id} title={item.title} /> : null}
            {quizOpen !== null ? <LazyQuizEditorDialog open={quizOpen} onOpenChange={setQuizOpen} courseId={courseId} itemId={item.id} title={item.title} /> : null}
            {hosted?.status === 'READY' ? <VideoPreviewDialog itemId={item.id} title={item.title} open={preview} onOpenChange={setPreview} onCloseAutoFocus={afterDialog} /> : null}
          </>
        )}
      </div>
      {upload && !readOnly ? <ItemUpload task={upload} title={item.title} onDismissed={focusRow} /> : null}
    </div>
  );
}
