import type { CourseDto } from '@/lib/api/types';
import type { Grade, GridCell, GridColumn, GridRow, GridView } from '@/lib/gradebook/types';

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
