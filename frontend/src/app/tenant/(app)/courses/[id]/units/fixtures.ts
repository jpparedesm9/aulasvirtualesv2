import type { CourseMaterialDto, ItemBlock, MaterialItemDto, MaterialSectionDto } from '@/lib/api/types';
import type { CalendarPage } from '@/lib/calendar/types';
import type { CourseProgress } from '@/lib/progress/types';

/** Datos de prueba de la rejilla de unidades. */
export const item = (id: string, sectionId: string, block: ItemBlock, over: Partial<MaterialItemDto> = {}): MaterialItemDto => ({
  id, sectionId, block, kind: 'LINK', title: 'Ítem ' + id, position: 0, status: 'PUBLISHED', publishAt: null, visibleToStudents: true,
  file: null, link: { url: 'https://example.org/' + id }, video: null, ...over,
});

export const section = (id: string, title: string, position: number, items: MaterialItemDto[], over: Partial<MaterialSectionDto> = {}): MaterialSectionDto => ({
  id, title, summary: '', position, status: 'PUBLISHED', publishAt: null, visibleToStudents: true, items, ...over,
});

/** Unidad programada tal como la ve el estudiante: marcador sin ítems. */
export const lockedSection = (id: string, title: string, position: number, publishAt: string) =>
  section(id, title, position, [], { status: 'SCHEDULED', visibleToStudents: false, publishAt });

export const material = (sections: MaterialSectionDto[], canEdit = false): CourseMaterialDto => ({ courseId: 'c1', canEdit, sections });

export const progress = (percents: Record<string, number>, tracked = true): CourseProgress => ({
  tracked, course: { done: 0, total: 0, percent: 38 }, items: [],
  sections: Object.entries(percents).map(([sectionId, percent]) => ({ sectionId, counts: { done: 0, total: 0, percent } })),
});

export const page = (over: Partial<CalendarPage> = {}): CalendarPage => ({ events: [], deadlines: [], meetingsEnabled: false, ...over });
