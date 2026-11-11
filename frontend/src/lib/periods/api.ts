import { api } from '@/lib/api/client';
import type { CreatePeriodInput, PeriodDto, PeriodStatus, UpdatePeriodInput } from './types';

const one = (id: string) => `tenant/periods/${encodeURIComponent(id)}`;

/** Cliente de los periodos académicos (a través del BFF: `/bff/tenant/periods/…`). */
export const periodsApi = {
  list: () => api.get<PeriodDto[]>('tenant/periods'),
  create: (input: CreatePeriodInput) => api.post<PeriodDto>('tenant/periods', input),
  update: (id: string, input: UpdatePeriodInput) => api.patch<PeriodDto>(one(id), input),
  setStatus: (id: string, status: PeriodStatus) => api.put<PeriodDto>(`${one(id)}/status`, { status }),
  remove: (id: string) => api.delete<void>(one(id)),
};
