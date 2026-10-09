'use client';
import { createContext, useCallback, useContext, useEffect, useMemo, useState, type ReactNode } from 'react';
import { toPickerCourse, useSiteCourses, type PickerCourse } from '@/lib/site/client';
import type { SiteContent, SiteCourse } from '@/lib/site/types';

/** Datos que el editor comparte con el lienzo, los formularios y los diálogos: URLs de las imágenes y cursos ya vistos. */
export interface EditorData {
  /** assetId -> URL pública (las del servidor y las recién subidas). */
  assets: Record<string, string>;
  registerAsset: (assetId: string, url: string) => void;
  /** Cursos conocidos por id (de la lista del selector o de la consulta de la vista previa). */
  courses: Record<string, PickerCourse>;
  registerCourses: (list: readonly PickerCourse[]) => void;
}

const NOOP_DATA: EditorData = { assets: {}, registerAsset: () => {}, courses: {}, registerCourses: () => {} };
const EditorDataContext = createContext<EditorData>(NOOP_DATA);

export function useEditorData(): EditorData {
  return useContext(EditorDataContext);
}

const sameCourse = (a: PickerCourse | undefined, b: PickerCourse) => !!a && a.fullName === b.fullName && a.shortName === b.shortName && a.summary === b.summary && a.visible === b.visible;

export function EditorDataProvider({ initialAssets, children }: { initialAssets: Record<string, string>; children: ReactNode }) {
  const [assets, setAssets] = useState(initialAssets);
  const [courses, setCourses] = useState<Record<string, PickerCourse>>({});
  const registerAsset = useCallback((assetId: string, url: string) => setAssets((prev) => (prev[assetId] === url ? prev : { ...prev, [assetId]: url })), []);
  const registerCourses = useCallback((list: readonly PickerCourse[]) => setCourses((prev) => {
    if (list.every((c) => sameCourse(prev[c.id], c))) return prev;
    const next = { ...prev };
    for (const c of list) next[c.id] = c;
    return next;
  }), []);
  const value = useMemo(() => ({ assets, registerAsset, courses, registerCourses }), [assets, registerAsset, courses, registerCourses]);
  return <EditorDataContext.Provider value={value}>{children}</EditorDataContext.Provider>;
}

/**
 * Cursos que necesita la vista previa: los de los bloques de cursos destacados, tal como los resuelve la portada pública (los ids
 * desconocidos y los cursos ocultos se omiten). Solo consulta la lista cuando hay algún bloque de ese tipo.
 */
export function useCanvasCourses(content: SiteContent): SiteCourse[] {
  const { courses, registerCourses } = useEditorData();
  const ids = useMemo(() => content.blocks.flatMap((b) => (b.type === 'featuredCourses' ? b.props.courseIds : [])), [content]);
  const { data } = useSiteCourses({ enabled: ids.length > 0 });
  useEffect(() => { if (data) registerCourses(data.content.map(toPickerCourse)); }, [data, registerCourses]);
  return useMemo(() => {
    const seen = new Set<string>();
    const out: SiteCourse[] = [];
    for (const id of ids) {
      const c = courses[id];
      if (c && c.visible && !seen.has(id)) { seen.add(id); out.push({ id: c.id, fullName: c.fullName, summary: c.summary }); }
    }
    return out;
  }, [ids, courses]);
}
