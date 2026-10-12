'use client';
import { useInfiniteQuery, useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { useRef } from 'react';
import { forumApi } from './api';
import type { CreateTopicInput, ForumCategory, PostView, ReactionKind, ReplyInput, SpaceInfo, TopicPage, TopicView } from './types';

export const topicsKey = (courseId: string, category: ForumCategory | null) => ['forum', courseId, 'topics', category ?? 'ALL'] as const;
export const topicKey = (courseId: string, topicId: string) => ['forum', courseId, 'topic', topicId] as const;

export const spaceKey = (courseId: string) => ['forum', courseId, 'space'] as const;

/** Estado del espacio (solo lectura) y permisos del llamante. */
export function useSpace(courseId: string, initialData?: SpaceInfo) {
  return useQuery<SpaceInfo>({ queryKey: spaceKey(courseId), queryFn: () => forumApi.space(courseId), initialData });
}

/** Reabrir (`true`) o devolver a solo lectura (`false`) el espacio; refresca el espacio y el muro. */
export function useReopen(courseId: string) {
  const qc = useQueryClient();
  return useMutation<void, Error, boolean>({
    mutationFn: (reopened) => forumApi.setReopened(courseId, reopened),
    onSuccess: () => Promise.all([
      qc.invalidateQueries({ queryKey: spaceKey(courseId) }),
      qc.invalidateQueries({ queryKey: ['forum', courseId, 'topics'] }),
    ]),
  });
}

/** Muro: temas de una categoría (`null` = todas), una página por cursor. */
export function useTopics(courseId: string, category: ForumCategory | null) {
  return useInfiniteQuery<TopicPage, Error, { pages: TopicPage[]; pageParams: (string | null)[] }, ReturnType<typeof topicsKey>, string | null>({
    queryKey: topicsKey(courseId, category),
    queryFn: ({ pageParam }) => forumApi.topics(courseId, category, pageParam),
    initialPageParam: null,
    getNextPageParam: (last) => last.nextCursor,
  });
}

/** Un tema con la primera página de mensajes. */
export function useTopic(courseId: string, topicId: string) {
  return useQuery<TopicView>({ queryKey: topicKey(courseId, topicId), queryFn: () => forumApi.topic(courseId, topicId) });
}

export function useCreateTopic(courseId: string) {
  const qc = useQueryClient();
  return useMutation<TopicView, Error, CreateTopicInput>({
    mutationFn: (input) => forumApi.createTopic(courseId, input),
    onSuccess: () => qc.invalidateQueries({ queryKey: ['forum', courseId, 'topics'] }),
  });
}

export function useReply(courseId: string) {
  const qc = useQueryClient();
  return useMutation<PostView, Error, ReplyInput>({
    mutationFn: (input) => forumApi.reply(courseId, input),
    onSuccess: (_post, { topicId }) => Promise.all([
      qc.invalidateQueries({ queryKey: topicKey(courseId, topicId) }),
      qc.invalidateQueries({ queryKey: ['forum', courseId, 'topics'] }),
    ]),
  });
}

/** Reacciones tras tocar `kind` sobre un mensaje: misma reacción = quitarla; otra = cambiarla. */
function withReaction(post: PostView, kind: ReactionKind): PostView {
  const { counts, mine } = post.reactions;
  const next = { ...counts };
  if (mine) next[mine] = Math.max(0, (next[mine] ?? 0) - 1);
  if (mine !== kind) next[kind] = (next[kind] ?? 0) + 1;
  return { ...post, reactions: { counts: next, mine: mine === kind ? null : kind } };
}

/** Reaccionar es optimista sobre el tema abierto y se revierte si el servidor falla. */
export function useReact(courseId: string, topicId: string) {
  const qc = useQueryClient();
  const key = topicKey(courseId, topicId);
  // La reacción vigente en el servidor se anota antes de aplicar la vista optimista, que ya la habría cambiado.
  const removing = useRef(new Set<string>());
  return useMutation<unknown, Error, { postId: string; kind: ReactionKind }, { previous: TopicView | undefined }>({
    mutationFn: ({ postId, kind }) => (removing.current.delete(`${postId}:${kind}`) ? forumApi.unreact(courseId, postId) : forumApi.react(courseId, postId, kind)),
    onMutate: async ({ postId, kind }) => {
      await qc.cancelQueries({ queryKey: key });
      const previous = qc.getQueryData<TopicView>(key);
      if (previous?.posts.find((p) => p.id === postId)?.reactions.mine === kind) removing.current.add(`${postId}:${kind}`);
      if (previous) qc.setQueryData<TopicView>(key, { ...previous, posts: previous.posts.map((p) => (p.id === postId ? withReaction(p, kind) : p)) });
      return { previous };
    },
    onError: (_e, _v, ctx) => { if (ctx?.previous) qc.setQueryData(key, ctx.previous); },
    onSettled: () => qc.invalidateQueries({ queryKey: key }),
  });
}

export function useReport(courseId: string) {
  return useMutation<void, Error, { postId: string; reason: string }>({
    mutationFn: ({ postId, reason }) => forumApi.report(courseId, postId, reason.trim()),
  });
}
