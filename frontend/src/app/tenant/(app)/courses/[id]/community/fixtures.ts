import type { ActivityDto, PostView, SpaceInfo, TopicSummary, TopicView } from '@/lib/community/types';

export const space = (over: Partial<SpaceInfo> = {}): SpaceInfo => ({ courseId: 'c1', spaceId: 'w1', kind: 'WALL', writable: true, reopened: false, canPost: true, canAnnounce: false, canModerate: false, canReopen: false, courseReadOnly: false, ...over });

export const topic = (over: Partial<TopicSummary> = {}): TopicSummary => ({
  id: 't1', category: 'GENERAL', title: 'Bienvenida', author: { id: 'u1', name: 'Ana Pérez' }, pinned: false, closed: false, unread: false, replyCount: 2,
  lastActivityAt: new Date(Date.now() - 3_600_000).toISOString(), createdAt: '2026-10-12T10:00:00Z', excerpt: 'Hola a todos', hidden: false, resolved: false,
  reactions: { LIKE: 1, HELPED: 0, CELEBRATE: 0, mine: null }, participants: [], thumbnail: null, ...over,
});

export const post = (over: Partial<PostView> = {}): PostView => ({
  id: 'p0', parentId: null, depth: 0, author: { id: 'u1', name: 'Ana Pérez' }, body: 'Mensaje raíz', hidden: false, deleted: false, editedAt: null,
  createdAt: '2026-10-12T10:00:00Z', attachments: [], reactions: { counts: {}, mine: null }, canEdit: false, canDelete: false, late: false, accepted: false, ...over,
});

export const topicView = (posts: PostView[] = [post()], over: Partial<TopicView> = {}): TopicView => ({ topic: topic(), posts, nextCursor: null, ...over });

export const activity = (over: Partial<ActivityDto> = {}, spaceOver: Partial<SpaceInfo> = {}): ActivityDto => ({
  spaceId: 's9', itemId: 'i1', courseId: 'c1', title: 'Debate del tema 1', prompt: 'Comenten **el caso** de estudio', policy: 'OPEN', acceptAnswers: false,
  dueAt: null, closeAt: null, state: 'OPEN', myTopics: 0, myReplies: 0,
  space: space({ spaceId: 's9', kind: 'ACTIVITY', ...spaceOver }), ...over,
});
