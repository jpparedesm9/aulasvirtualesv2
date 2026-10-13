'use client';
import { useCallback, useEffect, useLayoutEffect, useState } from 'react';

// En cliente se lee antes de pintar (sin parpadeo de «abierto → plegado»); en servidor `useEffect` evita el aviso de `useLayoutEffect`.
const useIsomorphicLayoutEffect = typeof window === 'undefined' ? useEffect : useLayoutEffect;

const storageKey = (courseId: string) => `aulas:editor:collapsed:${courseId}`;

function read(courseId: string): string[] {
  try {
    const raw = window.localStorage.getItem(storageKey(courseId));
    const parsed: unknown = raw ? JSON.parse(raw) : [];
    return Array.isArray(parsed) ? parsed.filter((v): v is string => typeof v === 'string') : [];
  } catch {
    return [];
  }
}

function write(courseId: string, ids: string[]) {
  try {
    if (ids.length === 0) window.localStorage.removeItem(storageKey(courseId));
    else window.localStorage.setItem(storageKey(courseId), JSON.stringify(ids));
  } catch {
    /* sin almacenamiento: el pliegue vive solo en memoria */
  }
}

/** Secciones plegadas del editor, recordadas por curso y navegador. Todo abierto si no hay (o no se puede leer) almacenamiento. */
export function useCollapsedSections(courseId: string, knownIds: readonly string[]) {
  const [collapsed, setCollapsed] = useState<ReadonlySet<string>>(() => new Set());
  // Se lee tras montar: el servidor no conoce el almacenamiento y la hidratación no debe diferir.
  useIsomorphicLayoutEffect(() => { setCollapsed(new Set(read(courseId))); }, [courseId]);

  const commit = useCallback((next: Set<string>) => {
    const kept = [...next].filter((id) => knownIds.includes(id));
    setCollapsed(new Set(kept));
    write(courseId, kept);
  }, [courseId, knownIds]);

  const isOpen = useCallback((id: string) => !collapsed.has(id), [collapsed]);
  const toggle = useCallback((id: string) => {
    const next = new Set(collapsed);
    if (next.has(id)) next.delete(id); else next.add(id);
    commit(next);
  }, [collapsed, commit]);
  /** Despliega una sección (p. ej. al mover o agregar un ítem a ella); no hace nada si ya está abierta. */
  const open = useCallback((id: string) => {
    if (!collapsed.has(id)) return;
    const next = new Set(collapsed);
    next.delete(id);
    commit(next);
  }, [collapsed, commit]);
  const setAll = useCallback((open: boolean) => commit(open ? new Set() : new Set(knownIds)), [commit, knownIds]);
  const allOpen = knownIds.every((id) => !collapsed.has(id));
  return { isOpen, toggle, open, setAll, allOpen };
}
