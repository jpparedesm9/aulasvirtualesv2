import type { SpaceInfo, TopicSummary } from '@/lib/community/types';

export const space = (over: Partial<SpaceInfo> = {}): SpaceInfo => ({ courseId: 'c1', writable: true, reopened: false, canPost: true, canAnnounce: false, canModerate: false, canReopen: false, ...over });

export const topic = (over: Partial<TopicSummary> = {}): TopicSummary => ({
  id: 't1', category: 'GENERAL', title: 'Bienvenida', author: { id: 'u1', name: 'Ana Pérez' }, pinned: false, closed: false, unread: false, replyCount: 2,
  lastActivityAt: new Date(Date.now() - 3_600_000).toISOString(), createdAt: '2026-10-12T10:00:00Z', excerpt: 'Hola a todos', hidden: false,
  reactions: { LIKE: 1, HELPED: 0, CELEBRATE: 0, mine: null }, ...over,
});
