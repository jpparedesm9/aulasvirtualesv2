import { api } from '@/lib/api/client';
import type { AttachmentTicket, CompletedAttachment, CreateTopicInput, ForumCategory, PostView, ReactionKind, ReplyInput, ReportPage, ReportResolution, SearchPage, SpaceInfo, TopicPage, TopicSummary, TopicView } from './types';

const enc = encodeURIComponent;
const base = (courseId: string) => `tenant/courses/${enc(courseId)}/forum`;

function query(params: Record<string, string | number | null | undefined>): string {
  const q = Object.entries(params).filter(([, v]) => v !== null && v !== undefined && v !== '').map(([k, v]) => `${k}=${enc(String(v))}`).join('&');
  return q ? `?${q}` : '';
}

export const forumApi = {
  space: (courseId: string) => api.get<SpaceInfo>(`${base(courseId)}/space`),
  requestAttachment: (courseId: string, body: { filename: string; contentType: string; sizeBytes: number }) =>
    api.post<AttachmentTicket>(`${base(courseId)}/attachments`, body),
  completeAttachment: (courseId: string, assetId: string) => api.post<CompletedAttachment>(`${base(courseId)}/attachments/${enc(assetId)}/complete`),
  topics: (courseId: string, category: ForumCategory | null, cursor?: string | null) =>
    api.get<TopicPage>(`${base(courseId)}/topics${query({ category, cursor })}`),
  topic: (courseId: string, topicId: string, cursor?: string | null) =>
    api.get<TopicView>(`${base(courseId)}/topics/${enc(topicId)}${query({ cursor })}`),
  createTopic: (courseId: string, input: CreateTopicInput) => api.post<TopicView>(`${base(courseId)}/topics`, input),
  reply: (courseId: string, { topicId, parentId, body, attachmentIds }: ReplyInput) =>
    api.post<PostView>(`${base(courseId)}/topics/${enc(topicId)}/posts`, { parentId, body, attachmentIds }),
  editPost: (courseId: string, postId: string, body: string) => api.put<PostView>(`${base(courseId)}/posts/${enc(postId)}`, { body }),
  deletePost: (courseId: string, postId: string) => api.delete<void>(`${base(courseId)}/posts/${enc(postId)}`),
  react: (courseId: string, postId: string, kind: ReactionKind) => api.put<PostView>(`${base(courseId)}/posts/${enc(postId)}/reaction`, { kind }),
  unreact: (courseId: string, postId: string) => api.delete<void>(`${base(courseId)}/posts/${enc(postId)}/reaction`),
  report: (courseId: string, postId: string, reason: string) => api.post<void>(`${base(courseId)}/posts/${enc(postId)}/report`, { reason }),
  hide: (courseId: string, postId: string) => api.post<PostView>(`${base(courseId)}/posts/${enc(postId)}/hide`),
  unhide: (courseId: string, postId: string) => api.post<PostView>(`${base(courseId)}/posts/${enc(postId)}/unhide`),
  setPinned: (courseId: string, topicId: string, pinned: boolean) =>
    pinned ? api.put<TopicSummary>(`${base(courseId)}/topics/${enc(topicId)}/pin`) : api.delete<TopicSummary>(`${base(courseId)}/topics/${enc(topicId)}/pin`),
  setClosed: (courseId: string, topicId: string, closed: boolean) =>
    closed ? api.put<TopicSummary>(`${base(courseId)}/topics/${enc(topicId)}/close`) : api.delete<TopicSummary>(`${base(courseId)}/topics/${enc(topicId)}/close`),
  search: (courseId: string, q: string, cursor?: string | null) => api.get<SearchPage>(`${base(courseId)}/search${query({ q, cursor })}`),
  reports: (courseId: string, cursor?: string | null) => api.get<ReportPage>(`${base(courseId)}/reports${query({ cursor })}`),
  resolveReport: (courseId: string, reportId: string, resolution: ReportResolution) =>
    api.post<void>(`${base(courseId)}/reports/${enc(reportId)}/resolve`, { resolution }),
  setReopened: (courseId: string, reopened: boolean) =>
    reopened ? api.put<void>(`${base(courseId)}/reopen`) : api.delete<void>(`${base(courseId)}/reopen`),
};
