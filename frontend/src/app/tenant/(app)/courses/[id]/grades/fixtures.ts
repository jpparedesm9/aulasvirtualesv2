import type { CourseDto } from '@/lib/api/types';
import type { CourseSettings, Grade, GridCell, GridColumn, GridRow, GridView, StructureCategory, StructureItem, StructureView } from '@/lib/gradebook/types';

/** Datos de prueba de la cuadrícula: «Trimestre 1» abierto (tarea, manual oculto, cualitativo) y «Trimestre 2» cerrado. */
export const course = (over: Partial<CourseDto> = {}): CourseDto => ({ id: 'c1', categoryId: null, shortName: 'MAT', fullName: 'Matemática', idNumber: null, summary: '', visible: true, startAt: null, endAt: null, groupMode: 'NONE', periodId: null, readOnly: false, ...over });

export const grade = (value: number | null, over: Partial<Grade> = {}): Grade => ({ ratio: value === null ? null : value / 10, value, label: null, passed: value === null ? null : value >= 7, definitive: false, pending: 0, ...over });

export const cell = (over: Partial<GridCell> = {}): GridCell => ({ state: 'GRADED', points: null, label: null, exemptReason: null, closed: false, maxAtClose: null, changedAfterClose: false, version: null, ...over });

const column = (over: Partial<GridColumn> & Pick<GridColumn, 'ref' | 'name' | 'categoryId' | 'source'>): GridColumn => ({
  itemId: over.source === 'ACTIVITY' ? null : over.ref, activityItemId: over.source === 'ACTIVITY' ? over.ref : null, maxPoints: 10, labels: null, weight: null,
  published: true, live: over.source === 'ACTIVITY' ? true : null, virtual: over.source === 'ACTIVITY', addedAfterClose: false, ...over,
});

export const columns: GridColumn[] = [
  column({ ref: 'a1', name: 'Ensayo', categoryId: 'b1', source: 'ACTIVITY' }),
  column({ ref: 'm1', name: 'Examen', categoryId: 'b1', source: 'MANUAL', published: false }),
  column({ ref: 'q1', name: 'Actitud', categoryId: 'b1', source: 'QUALITATIVE', maxPoints: null, labels: ['A', 'B', 'C'] }),
  column({ ref: 'm2', name: 'Lección', categoryId: 'b2', source: 'MANUAL' }),
  column({ ref: 'a2', name: 'Proyecto', categoryId: 'b2', source: 'ACTIVITY', addedAfterClose: true }),
];

const row = (userId: string, name: string, cells: Record<string, GridCell>, over: Partial<GridRow> = {}): GridRow => ({
  userId, name, enrolment: 'ACTIVE', cells, categories: { b1: { official: grade(9), preview: grade(8.5) }, b2: { official: grade(7), preview: grade(7) } },
  official: grade(8), preview: grade(7.75, { label: 'Bueno' }), ungradedSubmissions: 0, ...over,
});

export const rows: GridRow[] = [
  row('u1', 'Ana Pérez', {
    a1: cell({ points: 9 }), m1: cell({ points: 8, version: 3 }), q1: cell({ label: 'B', version: 1 }),
    m2: cell({ points: 7, version: 2, closed: true, changedAfterClose: true }), a2: cell({ state: 'PENDING' }),
  }),
  row('u2', 'Beto Ríos', { a1: cell({ state: 'SUBMITTED' }), m1: cell({ state: 'PENDING' }), q1: cell({ state: 'PENDING' }), m2: cell({ state: 'MISSED', closed: true }), a2: cell({ state: 'EXEMPT', exemptReason: 'Viaje' }) },
    { enrolment: 'SUSPENDED', official: grade(null), preview: grade(null), categories: {} }),
];

export const grid = (over: Partial<GridView> = {}): GridView => ({
  scale: 10, passing: 7,
  categories: [
    { id: 'root', parentId: null, depth: 0, kind: 'ROOT', name: 'Matemática', method: 'PERCENT', weight: null, weightsSum: 100, status: 'OPEN' },
    { id: 'b1', parentId: 'root', depth: 1, kind: 'BLOCK', name: 'Trimestre 1', method: 'SUM', weight: 50, weightsSum: null, status: 'OPEN' },
    { id: 'b2', parentId: 'root', depth: 1, kind: 'BLOCK', name: 'Trimestre 2', method: 'SUM', weight: 50, weightsSum: null, status: 'CLOSED' },
  ],
  columns, warnings: [], rows, page: 0, size: 50, totalRows: 2, ...over,
});

/** Orden de las columnas en pantalla: Ensayo, Examen, Actitud, Total T1, Lección, Proyecto, Total T2, Total, Oficial. */
export const COL = { essay: 0, exam: 1, attitude: 2, totalB1: 3, lesson: 4, project: 5, totalB2: 6, total: 7, official: 8 } as const;

export const structure = { root: { id: 'root', kind: 'ROOT', version: 7, categories: [{ id: 'b1', kind: 'BLOCK', version: 4, categories: [] }, { id: 'b2', kind: 'BLOCK', version: 5, categories: [] }] } };

export const problem = (status: number, body: Record<string, unknown>) => new Response(JSON.stringify({ status, ...body }), { status, headers: { 'content-type': 'application/problem+json' } });

const cat = (over: Partial<StructureCategory> & Pick<StructureCategory, 'id' | 'kind' | 'name'>): StructureCategory => ({
  method: 'SUM', weight: null, unweighted: false, weightsSum: null, position: 0, startsOn: null, endsOn: null, templateBlockId: null, locked: false,
  status: 'OPEN', version: 1, categories: [], items: [], ...over,
});
const sitem = (over: Partial<StructureItem> & Pick<StructureItem, 'source' | 'name'>): StructureItem => ({
  id: null, activityItemId: null, maxPoints: 10, labels: null, weight: null, unweighted: false, published: over.source === 'ACTIVITY', virtual: false, live: null, position: 0, ...over,
});

/**
 * Estructura de prueba: raíz «Porcentajes» con «Trimestre 1» (Porcentajes, 60 %: «Formativa» 70 % y «Sumativa» 30 %, ambas «Suma de
 * puntos», y «Actitud» cualitativa), «Trimestre 2» (Suma de puntos, 40 %, cerrado) y una tarea sin fila al 0 % en la raíz.
 * `locked`: «Trimestre 1» viene de una plantilla fija.
 */
export const tree = ({ locked = false }: { locked?: boolean } = {}): StructureView => ({
  root: cat({
    id: 'root', kind: 'ROOT', name: 'Matemática', method: 'PERCENT', weightsSum: 100, version: 7,
    categories: [
      cat({
        id: 'b1', kind: 'BLOCK', name: 'Trimestre 1', method: 'PERCENT', weight: 60, weightsSum: 100, startsOn: '2026-01-01', endsOn: '2026-03-31', version: 4,
        locked, templateBlockId: locked ? 't1' : null,
        categories: [
          cat({ id: 'k1', kind: 'CATEGORY', name: 'Formativa', weight: 70, version: 2, items: [
            sitem({ id: 'm1', source: 'MANUAL', name: 'Examen' }),
            sitem({ activityItemId: 'a1', source: 'ACTIVITY', name: 'Ensayo', virtual: true, live: true }),
          ] }),
          cat({ id: 'k2', kind: 'CATEGORY', name: 'Sumativa', weight: 30, version: 3, position: 1 }),
        ],
        items: [sitem({ id: 'q1', source: 'QUALITATIVE', name: 'Actitud', maxPoints: null, labels: ['A', 'B', 'C'] })],
      }),
      cat({
        id: 'b2', kind: 'BLOCK', name: 'Trimestre 2', weight: 40, startsOn: '2026-04-01', endsOn: '2026-06-30', status: 'CLOSED', version: 5, position: 1,
        items: [sitem({ id: 'm2', source: 'MANUAL', name: 'Lección', published: true })],
      }),
    ],
    items: [sitem({ activityItemId: 'a3', source: 'ACTIVITY', name: 'Proyecto final', weight: 0, unweighted: true, virtual: true, live: false })],
  }),
});

export const settings = (over: Partial<CourseSettings> = {}): CourseSettings => ({
  scale: null, passing: null, effectiveScale: 10, effectivePassing: 7, institutionScale: 10, institutionPassing: 7, courseMayOverride: true, version: 7, ...over,
});
