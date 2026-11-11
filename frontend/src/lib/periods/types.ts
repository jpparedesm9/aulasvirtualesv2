export type PeriodStatus = 'PLANNED' | 'ACTIVE' | 'CLOSED';

/** Fechas ISO `YYYY-MM-DD`. `courseCount` es null para quien no tiene `period:manage`. */
export interface PeriodDto {
  id: string; name: string; code: string | null; startsOn: string | null; endsOn: string | null;
  status: PeriodStatus; courseCount: number | null;
}
export interface CreatePeriodInput { name: string; code?: string | null; startsOn?: string | null; endsOn?: string | null }
/** `null` o ausente = sin cambio; `clearDates: true` borra las dos fechas. */
export interface UpdatePeriodInput { name?: string; code?: string | null; startsOn?: string | null; endsOn?: string | null; clearDates?: boolean }
