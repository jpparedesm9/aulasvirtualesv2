import { api } from '@/lib/api/client';
import type { CreateGroupInput, GroupAccess, GroupDto, GroupMemberDto, GroupMode, GroupRef, MemberResult, UpdateGroupInput } from './types';

const enc = encodeURIComponent;
const base = (courseId: string) => `tenant/courses/${enc(courseId)}/groups`;
const one = (courseId: string, groupId: string) => `${base(courseId)}/${enc(groupId)}`;

/** Cliente de los paralelos (a través del BFF: `/bff/tenant/courses/{courseId}/groups/…`). */
export const groupsApi = {
  list: (courseId: string) => api.get<GroupDto[]>(base(courseId)),
  /** Los paralelos del que pregunta. */
  mine: (courseId: string) => api.get<GroupRef[]>(`${base(courseId)}/mine`),
  access: (courseId: string) => api.get<GroupAccess>(`${base(courseId)}/access`),
  create: (courseId: string, input: CreateGroupInput) => api.post<GroupDto>(base(courseId), input),
  update: (courseId: string, groupId: string, input: UpdateGroupInput) => api.patch<GroupDto>(one(courseId, groupId), input),
  remove: (courseId: string, groupId: string) => api.delete<void>(one(courseId, groupId)),
  members: (courseId: string, groupId: string) => api.get<GroupMemberDto[]>(`${one(courseId, groupId)}/members`),
  addMembers: (courseId: string, groupId: string, userIds: string[]) => api.post<MemberResult[]>(`${one(courseId, groupId)}/members`, { userIds }),
  removeMember: (courseId: string, groupId: string, userId: string) => api.delete<void>(`${one(courseId, groupId)}/members/${enc(userId)}`),
  /** El modo no se cambia con el PATCH del curso: tiene su propia ruta. */
  setMode: (courseId: string, mode: GroupMode) => api.put<{ mode: GroupMode }>(`${base(courseId)}/mode`, { mode }),
};
