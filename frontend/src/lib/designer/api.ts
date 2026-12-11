import { api } from '@/lib/api/client';
import type { DesignBrief, DesignDraft } from './types';

/**
 * File: designer/api.ts
 *
 * Client of the unit design draft (BFF: `/bff/tenant/sections/{sectionId}/design/…`). Every call answers the full draft.
 */

const enc = encodeURIComponent;
const base = (sectionId: string) => `tenant/sections/${enc(sectionId)}/design`;

/**
 * Constant: designerApi
 *
 * Reads and writes the draft of a unit. 404 when the designer is off for the institution, 403 without `course:update`,
 * 409 `COURSE_READ_ONLY` when writing to a read-only course and 422 `VALIDATION` for out-of-range data or a sixth source.
 */
export const designerApi = {
  /** The draft; without a stored one, the inherited or default values with `saved: false`. */
  get: (sectionId: string) => api.get<DesignDraft>(base(sectionId)),
  /** Replaces the six fields and marks the draft as saved. */
  save: (sectionId: string, brief: DesignBrief) => api.put<DesignDraft>(base(sectionId), brief),
  /** Adds a pasted-text source right away (it does not wait for the brief to be saved). */
  addSource: (sectionId: string, source: { title: string; body: string }) => api.post<DesignDraft>(`${base(sectionId)}/sources`, source),
  /** Removes a source. */
  removeSource: (sectionId: string, sourceId: string) => api.delete<DesignDraft>(`${base(sectionId)}/sources/${enc(sourceId)}`),
};
