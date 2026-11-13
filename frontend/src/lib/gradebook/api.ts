import { api, apiFetch } from '@/lib/api/client';
import { parseProblem } from '@/lib/api/problem';
import { redirectToLogin, refreshOnce } from '@/lib/auth/client';
import type {
  CategoryInput, CategoryMove, CategoryUpdate, CellValue, ClosePreview, CloseResult, CourseSettings, CourseSettingsInput, ExemptInput, ExportView, GradeInput, GradingScheme,
  GradingSchemeInput, GradingTemplate, GridFilter, GridView, HistoryEntry, ImportResult, ItemInput, ItemMove, ItemUpdate, Leave, MyCourseGrade, MyGrades, PeriodCloseResult,
  StructureView, WeightInput,
} from './types';

const enc = encodeURIComponent;
const base = (courseId: string) => `tenant/courses/${enc(courseId)}/gradebook`;
/** Un bloque (`categoryId`) o, con `null`, las notas de todo el curso. */
const scope = (courseId: string, categoryId: string | null) => (categoryId ? `${base(courseId)}/blocks/${enc(categoryId)}` : base(courseId));

function query(params: Record<string, string | number | null | undefined>): string {
  const q = new URLSearchParams();
  for (const [k, v] of Object.entries(params)) if (v !== null && v !== undefined && v !== '' && v !== 0) q.set(k, String(v));
  const s = q.toString();
  return s ? `?${s}` : '';
}

/**
 * El CSV va tal cual como `text/csv` (Ruling 36: es lo que se manda aunque el navegador lo etiquete de otra forma). `apiFetch` serializa
 * el cuerpo como JSON, así que va aparte, con el mismo reintento único tras renovar la sesión.
 */
async function postCsv<T>(path: string, file: Blob): Promise<T> {
  const send = () => fetch(`/bff/${path}`, { method: 'POST', body: file, credentials: 'same-origin', headers: { 'content-type': 'text/csv', accept: 'application/json, application/problem+json' } });
  let res = await send();
  if (res.status === 401) {
    if (await refreshOnce()) res = await send();
    else redirectToLogin();
  }
  if (!res.ok) throw await parseProblem(res);
  return res.json() as Promise<T>;
}

/** Cliente del libro de calificaciones de un curso (a través del BFF: `/bff/tenant/courses/{courseId}/gradebook/…`). */
export const gradebookApi = {
  /** Páginas de 50 desde 0; `group`: un paralelo, `none` o null (todos). */
  grid: (courseId: string, { group, q, page }: GridFilter) => api.get<GridView>(`${base(courseId)}${query({ group, q: q.trim(), page })}`),
  /** Manual (`points`) o cualitativo (`label`), siempre con la versión que se vio. */
  grade: (courseId: string, input: GradeInput) => api.put<CellValue>(`${base(courseId)}/cells`, input),
  exempt: (courseId: string, input: ExemptInput) => api.put<CellValue>(`${base(courseId)}/cells/exempt`, input),
  history: (courseId: string, ref: string, userId: string) => api.get<HistoryEntry[]>(`${base(courseId)}/cells/history${query({ ref, userId })}`),
  publish: (courseId: string, itemId: string, published: boolean) => api.put<unknown>(`${base(courseId)}/structure/items/${enc(itemId)}/publication`, { published }),
  structure: (courseId: string) => api.get<StructureView>(`${base(courseId)}/structure`),
  closePreview: (courseId: string, categoryId: string | null) => api.get<ClosePreview>(`${scope(courseId, categoryId)}/close-preview`),
  close: (courseId: string, categoryId: string | null, version?: number) => api.post<CloseResult>(`${scope(courseId, categoryId)}/close`, { version }),
  reopen: (courseId: string, categoryId: string | null, reason: string, version?: number) => api.post<CloseResult>(`${scope(courseId, categoryId)}/reopen`, { reason, version }),
  /** Lo que pasaría con cada fila y cada celda; no escribe nada. */
  importPreview: (courseId: string, file: Blob) => postCsv<ImportResult>(`${base(courseId)}/import/preview`, file),
  /** Aplica las filas sin problemas. */
  importApply: (courseId: string, file: Blob) => postCsv<ImportResult>(`${base(courseId)}/import`, file),
};

const tree = (courseId: string) => `${base(courseId)}/structure`;

/** Escrituras de la estructura: cada una devuelve la estructura completa ya actualizada. */
export const structureApi = {
  createCategory: (courseId: string, input: CategoryInput) => api.post<StructureView>(`${tree(courseId)}/categories`, input),
  updateCategory: (courseId: string, id: string, input: CategoryUpdate) => api.put<StructureView>(`${tree(courseId)}/categories/${enc(id)}`, input),
  moveCategory: (courseId: string, id: string, input: CategoryMove) => api.put<StructureView>(`${tree(courseId)}/categories/${enc(id)}/move`, input),
  deleteCategory: (courseId: string, id: string, leave: Leave) => apiFetch<StructureView>(`${tree(courseId)}/categories/${enc(id)}`, { method: 'DELETE', body: leave }),
  createItem: (courseId: string, input: ItemInput) => api.post<StructureView>(`${tree(courseId)}/items`, input),
  updateItem: (courseId: string, id: string, input: ItemUpdate) => api.put<StructureView>(`${tree(courseId)}/items/${enc(id)}`, input),
  /** `id`: la fila del ítem o, para una tarea sin fila, la tarea. */
  moveItem: (courseId: string, id: string, input: ItemMove) => api.put<StructureView>(`${tree(courseId)}/items/${enc(id)}/move`, input),
  deleteItem: (courseId: string, id: string, leave: Leave) => apiFetch<StructureView>(`${tree(courseId)}/items/${enc(id)}`, { method: 'DELETE', body: leave }),
  publish: (courseId: string, id: string, published: boolean) => api.put<StructureView>(`${tree(courseId)}/items/${enc(id)}/publication`, { published }),
  weights: (courseId: string, parentId: string, weights: WeightInput[]) => api.put<StructureView>(`${tree(courseId)}/weights`, { parentId, weights }),
  applyTemplate: (courseId: string) => api.post<StructureView>(`${tree(courseId)}/template/apply`),
  settings: (courseId: string) => api.get<CourseSettings>(`${base(courseId)}/settings`),
  /** Reemplaza las dos: `null` = hereda de la institución (por eso se mandan siempre ambas). */
  saveSettings: (courseId: string, input: CourseSettingsInput) => api.put<CourseSettings>(`${base(courseId)}/settings`, input),
};

/** Enlace de descarga del CSV (por el BFF, con la sesión por cookie): el navegador lo baja sin pasar por memoria de la página. */
export const exportCsvUrl = (courseId: string, view: ExportView, group: string | null) => `/bff/${base(courseId)}/export.csv${query({ view, group })}`;

/** «Mis notas» del estudiante: un curso o todos en los que es estudiante. */
export const myGradesApi = {
  course: (courseId: string) => api.get<MyGrades>(`${base(courseId)}/me`),
  all: () => api.get<MyCourseGrade[]>('tenant/me/grades'),
};

/** Esquema y plantilla de la institución (`tenant:settings:manage`; leer la plantilla también con `period:manage`) y el cierre por periodo. */
export const gradingApi = {
  /** Reemplazo completo: lo que no se manda vuelve a su valor por defecto. */
  saveScheme: (input: GradingSchemeInput) => api.put<GradingScheme>('tenant/grading/scheme', input),
  template: () => api.get<GradingTemplate>('tenant/grading/template'),
  saveTemplate: (input: GradingTemplate) => api.put<GradingTemplate>('tenant/grading/template', input),
  /** Cierra en cada curso del periodo el bloque salido de `templateBlockId` (`period:manage`). */
  closeBlockInPeriod: (periodId: string, templateBlockId: string) => api.post<PeriodCloseResult>(`tenant/grading/periods/${enc(periodId)}/close-block`, { templateBlockId }),
};
