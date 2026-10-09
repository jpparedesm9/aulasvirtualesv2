'use client';
import { createContext, useCallback, useContext, useEffect, useMemo, useState, type ReactNode } from 'react';
import { MAX_FEATURED_COURSES, toPickerCourse, useSiteCourses, useSiteCoursesById, type PickerCourse } from '@/lib/site/client';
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

export type CourseState = 'loaded' | 'loading' | 'missing' | 'failed';

/**
 * Resuelve ids de cursos: primero por los conocidos (lista del selector o de la vista previa) y, para los que no están, uno a uno POR ID
 * (`tenant/courses/{id}`, como mucho 12, en caché). Un id es `missing` solo si esa consulta responde que no existe o no es accesible.
 */
const NO_COURSES: Record<string, PickerCourse> = {};

export function useCourseLookup(ids: readonly string[], enabled: boolean, extra: Record<string, PickerCourse> = NO_COURSES) {
  const { courses, registerCourses } = useEditorData();
  const unknown = ids.filter((id) => !(id in extra) && !(id in courses)).slice(0, MAX_FEATURED_COURSES);
  const lookup = useSiteCoursesById(unknown, enabled);
  const fetched = useMemo(() => Object.values(lookup.data ?? {}).flatMap((c) => (c ? [toPickerCourse(c)] : [])), [lookup.data]);
  useEffect(() => { if (fetched.length > 0) registerCourses(fetched); }, [fetched, registerCourses]);
  // Los recién pedidos se usan ya (sin esperar a que `registerCourses` los publique, que no existe fuera del editor).
  const byId = useMemo(() => ({ ...courses, ...Object.fromEntries(fetched.map((c) => [c.id, c])), ...extra }), [courses, extra, fetched]);
  const state = (id: string): CourseState => {
    if (id in byId) return 'loaded';
    if (lookup.data && id in lookup.data) return 'missing';
    return lookup.isError ? 'failed' : 'loading';
  };
  return { byId, state };
}

/**
 * Cursos que necesita la vista previa: los de los bloques de cursos destacados, tal como los resuelve la portada pública (existentes Y
 * visibles). La lista se pide una vez; los que no salen en ella se consultan por id.
 */
export function useCanvasCourses(content: SiteContent): SiteCourse[] {
  const { registerCourses } = useEditorData();
  const ids = useMemo(() => content.blocks.flatMap((b) => (b.type === 'featuredCourses' ? b.props.courseIds : [])), [content]);
  const { data, isPending } = useSiteCourses({ enabled: ids.length > 0 });
  useEffect(() => { if (data) registerCourses(data.content.map(toPickerCourse)); }, [data, registerCourses]);
  const { byId } = useCourseLookup(ids, ids.length > 0 && !isPending);
  return useMemo(() => {
    const seen = new Set<string>();
    const out: SiteCourse[] = [];
    for (const id of ids) {
      const c = byId[id];
      if (c && c.visible && !seen.has(id)) { seen.add(id); out.push({ id: c.id, fullName: c.fullName, summary: c.summary }); }
    }
    return out;
  }, [ids, byId]);
}
