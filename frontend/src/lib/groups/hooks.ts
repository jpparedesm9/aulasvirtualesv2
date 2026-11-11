'use client';
import { useMutation, useQuery, useQueryClient, type QueryClient } from '@tanstack/react-query';
import { groupsApi } from './api';
import type { CreateGroupInput, GroupAccess, GroupDto, GroupMemberDto, GroupMode, GroupRef, MemberResult, UpdateGroupInput } from './types';

/** De aquí cuelga todo lo de los paralelos de un curso (invalidarla refresca lista, miembros, propios y acceso). */
export const groupsKey = (courseId: string) => ['groups', courseId] as const;
export const groupMembersKey = (courseId: string, groupId: string) => [...groupsKey(courseId), 'members', groupId] as const;
export const myGroupsKey = (courseId: string) => [...groupsKey(courseId), 'mine'] as const;
export const groupAccessKey = (courseId: string) => [...groupsKey(courseId), 'access'] as const;

/** Cambió la pertenencia o la lista: refresca los paralelos y la lista de participantes (que muestra el paralelo de cada uno). */
const refresh = (qc: QueryClient, courseId: string) => Promise.all([
  qc.invalidateQueries({ queryKey: groupsKey(courseId) }),
  qc.invalidateQueries({ queryKey: ['participants', courseId] }),
]);

export function useGroups(courseId: string, { enabled = true }: { enabled?: boolean } = {}) {
  return useQuery<GroupDto[]>({ queryKey: groupsKey(courseId), queryFn: () => groupsApi.list(courseId), enabled });
}

export function useGroupMembers(courseId: string, groupId: string) {
  return useQuery<GroupMemberDto[]>({ queryKey: groupMembersKey(courseId, groupId), queryFn: () => groupsApi.members(courseId, groupId) });
}

export function useMyGroups(courseId: string, { enabled = true }: { enabled?: boolean } = {}) {
  return useQuery<GroupRef[]>({ queryKey: myGroupsKey(courseId), queryFn: () => groupsApi.mine(courseId), enabled });
}

export function useGroupAccess(courseId: string, { enabled = true }: { enabled?: boolean } = {}) {
  return useQuery<GroupAccess>({ queryKey: groupAccessKey(courseId), queryFn: () => groupsApi.access(courseId), enabled });
}

export function useCreateGroup(courseId: string) {
  const qc = useQueryClient();
  return useMutation<GroupDto, Error, CreateGroupInput>({ mutationFn: (input) => groupsApi.create(courseId, input), onSuccess: () => refresh(qc, courseId) });
}

export function useUpdateGroup(courseId: string) {
  const qc = useQueryClient();
  return useMutation<GroupDto, Error, { groupId: string; input: UpdateGroupInput }>({
    mutationFn: ({ groupId, input }) => groupsApi.update(courseId, groupId, input), onSuccess: () => refresh(qc, courseId),
  });
}

/** `onDeleted` se avisa antes de refrescar: quien muestre los miembros del paralelo borrado debe soltarlos para que no se vuelvan a pedir. */
export function useDeleteGroup(courseId: string, onDeleted?: (groupId: string) => void) {
  const qc = useQueryClient();
  return useMutation<void, Error, string>({
    mutationFn: (groupId) => groupsApi.remove(courseId, groupId),
    onSuccess: (_, groupId) => {
      onDeleted?.(groupId);
      qc.removeQueries({ queryKey: groupMembersKey(courseId, groupId) });
      return refresh(qc, courseId);
    },
  });
}

export function useAddGroupMembers(courseId: string) {
  const qc = useQueryClient();
  return useMutation<MemberResult[], Error, { groupId: string; userIds: string[] }>({
    mutationFn: ({ groupId, userIds }) => groupsApi.addMembers(courseId, groupId, userIds), onSuccess: () => refresh(qc, courseId),
  });
}

export function useRemoveGroupMember(courseId: string) {
  const qc = useQueryClient();
  return useMutation<void, Error, { groupId: string; userId: string }>({
    mutationFn: ({ groupId, userId }) => groupsApi.removeMember(courseId, groupId, userId), onSuccess: () => refresh(qc, courseId),
  });
}

/** Cambia el modo: además de los paralelos, el curso (`groupMode`) y el acceso del que pregunta dependen de él. */
export function useSetGroupMode(courseId: string) {
  const qc = useQueryClient();
  return useMutation<{ mode: GroupMode }, Error, GroupMode>({
    mutationFn: (mode) => groupsApi.setMode(courseId, mode),
    onSuccess: () => Promise.all([refresh(qc, courseId), qc.invalidateQueries({ queryKey: ['course', courseId] }), qc.invalidateQueries({ queryKey: groupAccessKey(courseId) })]),
  });
}
