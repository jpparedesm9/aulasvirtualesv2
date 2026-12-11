'use client';
import { useCallback, useSyncExternalStore } from 'react';
import type { ItemBlock } from '@/lib/api/types';
import { createVideoUploadTask, type UploadState, type UploadTask } from './upload-task';

/**
 * File: video-uploads.ts
 *
 * Video uploads in progress in this tab (phase 2: one bar per item; the floating tray of phase 3 reuses this registry).
 * Finished or canceled ones leave the registry; failed ones stay to offer «Reintentar» (except those that failed before having an
 * item: no row can show them, so they are discarded at once).
 */
const tasks = new Map<string, UploadTask>();
const listeners = new Set<() => void>();
let version = 0;
const RUNNING: ReadonlySet<UploadState> = new Set(['queued', 'uploading']);

const TERMINAL: ReadonlySet<UploadState> = new Set(['done', 'canceled', 'failed']);

function guardUnload(e: BeforeUnloadEvent) {
  e.preventDefault();
  e.returnValue = '';                                  // browsers show their own warning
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
 * Empties the registry (sign out): cancels everything not terminal (queued|uploading and processing: there cancel() only stops
 * polling, videos already uploaded are NOT deleted), forgets the rest and removes the leave warning.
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

/** The active upload of an item (or undefined); it re-renders when any upload changes. */
export function useItemUpload(itemId: string): UploadTask | undefined {
  useSyncExternalStore(subscribe, () => version, () => 0);
  return uploadForItem(itemId);
}

/** Reactive snapshot of an upload (state, progress 0..1 and error code). */
export function useUploadTaskState(task: UploadTask | undefined): { state: UploadState; progress: number; error: string | undefined } | null {
  const sub = useCallback((cb: () => void) => (task ? task.subscribe(() => cb()) : () => undefined), [task]);
  useSyncExternalStore(
    sub,
    () => (task ? `${task.state}|${task.progress}|${task.error ?? ''}` : ''),
    () => '',
  );
  return task ? { state: task.state, progress: task.progress, error: task.error } : null;
}
