import { api } from '@/lib/api/client';
import type { ActivityDto, ParticipationPage, AttachmentTicket, CreateActivityInput, UpdateActivityInput, CompletedAttachment, CreateTopicInput, ForumCategory, PostView, ReactionKind, ReplyInput, ReportPage, ReportResolution, SearchPage, SemanticPage, SpaceInfo, TopicPage, TopicSummary, TopicView } from './types';

const enc = encodeURIComponent;
const course = (courseId: string) => `tenant/courses/${enc(courseId)}/forum`;
/** Sin `spaceId` las rutas del muro; con él, las del espacio de una actividad (`/forum/spaces/{spaceId}/…`). */
const base = (courseId: string, spaceId?: string) => `${course(courseId)}${spaceId ? `/spaces/${enc(spaceId)}` : ''}`;

function query(params: Record<string, string | number | null | undefined>): string {
  const q = Object.entries(params).filter(([, v]) => v !== null && v !== undefined && v !== '').map(([k, v]) => `${k}=${enc(String(v))}`).join('&');
  return q ? `?${q}` : '';
}

export const forumApi = {
  space: (courseId: string, spaceId?: string) => api.get<SpaceInfo>(`${base(courseId, spaceId)}/space`),
  requestAttachment: (courseId: string, body: { filename: string; contentType: string; sizeBytes: number }, spaceId?: string) =>
    api.post<AttachmentTicket>(`${base(courseId, spaceId)}/attachments`, body),
  completeAttachment: (courseId: string, assetId: string, spaceId?: string) => api.post<CompletedAttachment>(`${base(courseId, spaceId)}/attachments/${enc(assetId)}/complete`),
  topics: (courseId: string, category: ForumCategory | null, cursor?: string | null, spaceId?: string) =>
    api.get<TopicPage>(`${base(courseId, spaceId)}/topics${query({ category, cursor })}`),
  topic: (courseId: string, topicId: string, cursor?: string | null, spaceId?: string) =>
    api.get<TopicView>(`${base(courseId, spaceId)}/topics/${enc(topicId)}${query({ cursor })}`),
  createTopic: (courseId: string, input: CreateTopicInput, spaceId?: string) => api.post<TopicView>(`${base(courseId, spaceId)}/topics`, input),
  reply: (courseId: string, { topicId, parentId, body, attachmentIds }: ReplyInput, spaceId?: string) =>
    api.post<PostView>(`${base(courseId, spaceId)}/topics/${enc(topicId)}/posts`, { parentId, body, attachmentIds }),
  editPost: (courseId: string, postId: string, body: string, spaceId?: string) => api.put<PostView>(`${base(courseId, spaceId)}/posts/${enc(postId)}`, { body }),
  deletePost: (courseId: string, postId: string, spaceId?: string) => api.delete<void>(`${base(courseId, spaceId)}/posts/${enc(postId)}`),
  react: (courseId: string, postId: string, kind: ReactionKind, spaceId?: string) => api.put<PostView>(`${base(courseId, spaceId)}/posts/${enc(postId)}/reaction`, { kind }),
  unreact: (courseId: string, postId: string, spaceId?: string) => api.delete<void>(`${base(courseId, spaceId)}/posts/${enc(postId)}/reaction`),
  report: (courseId: string, postId: string, reason: string, spaceId?: string) => api.post<void>(`${base(courseId, spaceId)}/posts/${enc(postId)}/report`, { reason }),
  hide: (courseId: string, postId: string, spaceId?: string) => api.post<PostView>(`${base(courseId, spaceId)}/posts/${enc(postId)}/hide`),
  unhide: (courseId: string, postId: string, spaceId?: string) => api.post<PostView>(`${base(courseId, spaceId)}/posts/${enc(postId)}/unhide`),
  setPinned: (courseId: string, topicId: string, pinned: boolean, spaceId?: string) =>
    pinned ? api.put<TopicSummary>(`${base(courseId, spaceId)}/topics/${enc(topicId)}/pin`) : api.delete<TopicSummary>(`${base(courseId, spaceId)}/topics/${enc(topicId)}/pin`),
  setClosed: (courseId: string, topicId: string, closed: boolean, spaceId?: string) =>
    closed ? api.put<TopicSummary>(`${base(courseId, spaceId)}/topics/${enc(topicId)}/close`) : api.delete<TopicSummary>(`${base(courseId, spaceId)}/topics/${enc(topicId)}/close`),
  search: (courseId: string, q: string, cursor?: string | null, spaceId?: string) => api.get<SearchPage>(`${base(courseId, spaceId)}/search${query({ q, cursor })}`),
  semanticSearch: (courseId: string, q: string, spaceId?: string) => api.get<SemanticPage>(`${base(courseId, spaceId)}/search/semantic${query({ q })}`),
  reports: (courseId: string, cursor?: string | null, spaceId?: string) => api.get<ReportPage>(`${base(courseId, spaceId)}/reports${query({ cursor })}`),
  resolveReport: (courseId: string, reportId: string, resolution: ReportResolution, spaceId?: string) =>
    api.post<void>(`${base(courseId, spaceId)}/reports/${enc(reportId)}/resolve`, { resolution }),
  /** Reabrir solo existe para el muro (un espacio de actividad se cierra por fecha). */
  setReopened: (courseId: string, reopened: boolean) =>
    reopened ? api.put<void>(`${base(courseId)}/reopen`) : api.delete<void>(`${base(courseId)}/reopen`),

  /** Aceptar (cuerpo `{postId}`; devuelve el mensaje aceptado y reemplaza al anterior) o quitar la respuesta aceptada de un tema. Solo existe en actividades. */
  acceptAnswer: (courseId: string, spaceId: string, topicId: string, postId: string) => api.put<PostView>(`${base(courseId, spaceId)}/topics/${enc(topicId)}/accepted`, { postId }),
  removeAcceptedAnswer: (courseId: string, spaceId: string, topicId: string) => api.delete<void>(`${base(courseId, spaceId)}/topics/${enc(topicId)}/accepted`),

  activityByItem: (courseId: string, itemId: string) => api.get<ActivityDto>(`${course(courseId)}/activities/by-item/${enc(itemId)}`),
  createActivity: (courseId: string, input: CreateActivityInput) => api.post<ActivityDto>(`${course(courseId)}/activities`, input),
  /** `dueAt` y `closeAt` viajan SIEMPRE: en el PUT del backend una fecha ausente equivale a null (sin fecha). */
  updateActivity: (courseId: string, spaceId: string, { dueAt, closeAt, ...rest }: UpdateActivityInput) =>
    api.put<ActivityDto>(`${course(courseId)}/activities/${enc(spaceId)}`, { ...rest, dueAt: dueAt ?? null, closeAt: closeAt ?? null }),
  /** Informe de participación (solo docentes): una página por cursor; el orden lo fija el servidor (nombre, id). */
  participation: (courseId: string, spaceId: string, cursor?: string | null, group?: string | null) =>
    api.get<ParticipationPage>(`${course(courseId)}/activities/${enc(spaceId)}/participation${query({ cursor, group })}`),
};

/** Enlace de descarga del CSV de participación (a través del BFF, con la sesión por cookie): el navegador lo baja sin pasar por memoria de la página. */
export const participationCsvUrl = (courseId: string, spaceId: string, group?: string | null) =>
  `/bff/${course(courseId)}/activities/${enc(spaceId)}/participation.csv${query({ group })}`;
