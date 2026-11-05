'use client';
import { useCallback, useSyncExternalStore } from 'react';
import type { ItemBlock } from '@/lib/api/types';
import { createVideoUploadTask, type UploadState, type UploadTask } from './upload-task';

/**
 * Subidas de vídeo en curso de esta pestaña (fase 2: una barra por ítem; la bandeja flotante de la fase 3 reutiliza este registro).
 * Las terminadas o canceladas salen del registro; las fallidas se quedan para ofrecer «Reintentar» (salvo las que fallaron antes
 * de tener ítem: ninguna fila puede mostrarlas, así que se descartan al instante).
 */
const tasks = new Map<string, UploadTask>();
const listeners = new Set<() => void>();
let version = 0;
const RUNNING: ReadonlySet<UploadState> = new Set(['queued', 'uploading', 'paused']);

const TERMINAL: ReadonlySet<UploadState> = new Set(['done', 'canceled', 'failed']);

function guardUnload(e: BeforeUnloadEvent) {
  e.preventDefault();
  e.returnValue = '';                                  // los navegadores muestran su propio aviso
}

function emit() {
  version++;
  if (typeof window !== 'undefined') {
    if (hasActiveUploads()) window.addEventListener('beforeunload', guardUnload);
    else window.removeEventListener('beforeunload', guardUnload);
  }
  for (const l of [...listeners]) l();
}

export function startVideoUpload(args: { courseId: string; sectionId: string; file: File; title?: string; durationSeconds?: number; block?: ItemBlock }): UploadTask {
  const task = createVideoUploadTask(args);
  tasks.set(task.id, task);
  task.subscribe((t) => {
    if (t.state === 'done' || t.state === 'canceled' || (t.state === 'failed' && t.itemId === null)) tasks.delete(t.id);
    emit();
  });
  emit();
  return task;
}

/**
 * Vacía el registro (cierre de sesión): cancela todo lo no terminal (queued|uploading|paused y processing: allí cancel() solo deja de
 * sondear, los vídeos ya subidos NO se borran), olvida el resto y quita el aviso de salida.
 */
export function clearUploads(): void {
  for (const t of [...tasks.values()]) if (!TERMINAL.has(t.state)) t.cancel();
  tasks.clear();
  emit();
}

export function uploadForItem(itemId: string): UploadTask | undefined {
  for (const t of tasks.values()) if (t.itemId === itemId) return t;
  return undefined;
}

export function hasActiveUploads(): boolean {
  for (const t of tasks.values()) if (RUNNING.has(t.state)) return true;
  return false;
}

const subscribe = (l: () => void) => { listeners.add(l); return () => { listeners.delete(l); }; };

/** La subida activa de un ítem (o undefined); se vuelve a renderizar cuando cambia cualquier subida. */
export function useItemUpload(itemId: string): UploadTask | undefined {
  useSyncExternalStore(subscribe, () => version, () => 0);
  return uploadForItem(itemId);
}

/** Instantánea reactiva de una subida (estado, progreso 0..1 y código de error). */
export function useUploadTaskState(task: UploadTask | undefined): { state: UploadState; progress: number; error: string | undefined } | null {
  const sub = useCallback((cb: () => void) => (task ? task.subscribe(() => cb()) : () => undefined), [task]);
  useSyncExternalStore(
    sub,
    () => (task ? `${task.state}|${task.progress}|${task.error ?? ''}` : ''),
    () => '',
  );
  return task ? { state: task.state, progress: task.progress, error: task.error } : null;
}
