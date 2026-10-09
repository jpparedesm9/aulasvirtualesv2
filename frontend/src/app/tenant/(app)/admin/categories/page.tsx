import type { CategoryDto } from '@/lib/api/types';
import { requireCapability, serverApi } from '@/lib/auth/server';
import { CategoriesView } from './categories-view';

export default async function CategoriesPage() {
  const { data: categories } = await requireCapability('/admin/categories', 'category:manage', (access) => serverApi<CategoryDto[]>('/api/tenant/categories', access));
  return <CategoriesView initial={categories} />;
}
