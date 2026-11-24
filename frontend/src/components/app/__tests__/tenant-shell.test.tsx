import { useRouter } from 'next/navigation';
import { TenantShell } from '@/components/app/tenant-shell';
import type { MeResponse } from '@/lib/tenant/types';
import { __resetRefreshForTests } from '@/lib/auth/client';
import { hasActiveUploads, startVideoUpload } from '@/lib/material/video-uploads';
import { __resetNavOpenForTests } from '@/lib/nav/nav-open';
import { renderWithProviders as render, screen, userEvent, waitFor, within } from '@/test/render';

const nav = vi.hoisted(() => ({ pathname: '/', router: { push: vi.fn(), replace: vi.fn(), refresh: vi.fn(), back: vi.fn() } }));
vi.mock('next/navigation', () => ({
  useRouter: () => nav.router,
  usePathname: () => nav.pathname,
  useSearchParams: () => new URLSearchParams(),
  redirect: vi.fn(),
  notFound: vi.fn(),
}));

const { fakeTask } = vi.hoisted(() => ({
  fakeTask: () => {
    const listeners = new Set<(x: unknown) => void>();
    const t: Record<string, any> = { id: `t-${Math.random()}`, itemId: 'i1', state: 'uploading', progress: 0.5,
      cancel: vi.fn(() => { t.state = 'canceled'; listeners.forEach((l) => l(t)); }),
      subscribe(l: (x: unknown) => void) { listeners.add(l); return () => listeners.delete(l); } };
    return t;
  },
}));
vi.mock('@/lib/material/upload-task', () => ({ createVideoUploadTask: vi.fn(() => fakeTask()) }));

const me = (capabilities: string[], over: Partial<MeResponse> = {}): MeResponse => ({ id: 'u1', kind: 'USER', email: 'ana@x.test', displayName: 'Ana Pérez', locale: 'es', timezone: 'UTC', roles: [], capabilities, entitlement: null, nationalId: null, ...over });
const brand = { name: 'Aurora' };
const exp = () => Math.floor(Date.now() / 1000) + 900;
const shell = (m: MeResponse, extra: { initialLocale?: string } = {}) => (
  <TenantShell me={m} brand={brand} navStyle="sidebar" supportedLocales={['es', 'en']} {...extra}><p>Contenido</p></TenantShell>
);
// Incluye los enlaces de los agrupadores plegados (`hidden`): aquí se prueba qué ofrece el menú, no qué está desplegado.
const linkNames = () => screen.getAllByRole('link', { hidden: true }).map((a) => a.textContent);

let calls: { url: string; init?: RequestInit }[];
beforeEach(() => {
  nav.pathname = '/';
  Object.values(nav.router).forEach((fn) => fn.mockClear());
  __resetRefreshForTests();
  vi.restoreAllMocks();
  sessionStorage.clear();
  localStorage.clear();
  __resetNavOpenForTests();
  calls = [];
  vi.spyOn(globalThis, 'fetch').mockImplementation(async (input, init) => {
    const url = String(input); calls.push({ url, init });
    if (url === '/bff/auth/session') return Response.json({ authenticated: true, kind: 'USER', exp: exp() });
    return new Response(null, { status: 204 });
  });
});

describe('TenantShell navigation', () => {
  it('shows only Home to a user without capabilities', () => {
    render(shell(me([])));
    expect(linkNames()).toContain('Inicio');
    for (const hidden of ['Ajustes', 'Dominios', 'Usuarios', 'Roles', 'Tema', 'Componentes']) expect(linkNames()).not.toContain(hidden);
    expect(screen.queryByText('Administración')).toBeNull();
  });

  it('shows Calendario in the workspace menu linking to /calendar, right after Cursos, for every user', () => {
    const { unmount } = render(shell(me([])));
    expect(screen.getByRole('link', { name: 'Calendario', hidden: true })).toHaveAttribute('href', '/calendar');
    unmount();
    render(shell(me(['course:browse'])));
    const names = linkNames();
    expect(names.indexOf('Calendario')).toBe(names.indexOf('Cursos') + 1);
  });

  it('labels the workspace entry «Mis cursos» for course managers (they manage in Gestión de cursos) and «Cursos» otherwise', () => {
    const { unmount } = render(shell(me(['course:browse'])));
    expect(screen.getByRole('link', { name: 'Cursos', hidden: true })).toHaveAttribute('href', '/courses');
    unmount();
    render(shell(me(['course:browse', 'course:update'])));
    expect(screen.getByRole('link', { name: 'Mis cursos', hidden: true })).toHaveAttribute('href', '/courses');
    expect(screen.queryByRole('link', { name: 'Cursos', hidden: true })).toBeNull();
  });

  it('builds the admin section from capabilities', () => {
    render(shell(me(['users:view', 'tenant:domains:manage'])));
    const names = linkNames();
    expect(names).toEqual(expect.arrayContaining(['Inicio', 'Dominios', 'Usuarios', 'Roles']));
    for (const hidden of ['Ajustes', 'Tema', 'Componentes']) expect(names).not.toContain(hidden);
  });

  it('theme managers get Theme and Components', () => {
    render(shell(me(['tenant:theme:manage', 'tenant:settings:manage'])));
    expect(linkNames()).toEqual(expect.arrayContaining(['Tema', 'Componentes', 'Ajustes']));
    expect(linkNames()).not.toContain('Usuarios');
  });

  it('shows Mantenimiento only with tenant:maintenance:manage and links to /admin/maintenance', () => {
    const { unmount } = render(shell(me(['tenant:site:manage'])));
    expect(linkNames()).not.toContain('Mantenimiento');
    unmount();
    render(shell(me(['tenant:maintenance:manage'])));
    expect(screen.getByRole('link', { name: 'Mantenimiento', hidden: true })).toHaveAttribute('href', '/admin/maintenance');
  });
});

describe('TenantShell billing entry', () => {
  it('shows «Plan y pagos» only with billing:manage and links to /admin/billing', () => {
    const { unmount } = render(shell(me(['tenant:settings:manage'])));
    expect(linkNames()).not.toContain('Plan y pagos');
    unmount();
    render(shell(me(['billing:manage'])));
    expect(screen.getByRole('link', { name: 'Plan y pagos', hidden: true })).toHaveAttribute('href', '/admin/billing');
  });
});

describe('TenantShell withdrawals entry', () => {
  it('shows «Retiros» only with withdrawal:manage and links to /admin/withdrawals', () => {
    const { unmount } = render(shell(me(['billing:manage'])));
    expect(linkNames()).not.toContain('Retiros');
    unmount();
    render(shell(me(['withdrawal:manage'])));
    expect(screen.getByRole('link', { name: 'Retiros', hidden: true })).toHaveAttribute('href', '/admin/withdrawals');
  });
});

describe('TenantShell grading entry', () => {
  it('shows «Calificación» only with tenant:settings:manage and links to /admin/grading', () => {
    const { unmount } = render(shell(me(['period:manage', 'certificate:manage', 'grades:viewall'])));
    expect(linkNames()).not.toContain('Calificación');
    unmount();
    render(shell(me(['tenant:settings:manage'])));
    expect(screen.getByRole('link', { name: 'Calificación', hidden: true })).toHaveAttribute('href', '/admin/grading');
  });
});

describe('TenantShell certificates entry', () => {
  it('shows «Certificados» only with certificate:manage and links to /admin/certificates', () => {
    const { unmount } = render(shell(me(['period:manage', 'certificate:issue'])));
    expect(linkNames()).not.toContain('Certificados');
    unmount();
    render(shell(me(['certificate:manage'])));
    expect(screen.getByRole('link', { name: 'Certificados', hidden: true })).toHaveAttribute('href', '/admin/certificates');
  });
});

describe('TenantShell collapsible admin menu', () => {
  const adminCaps = ['tenant:settings:manage', 'tenant:domains:manage', 'users:view', 'cohort:view', 'tenant:theme:manage', 'category:manage'];
  const sidebar = () => within(screen.getAllByTestId('sidebar')[0]!);

  it('starts collapsed away from admin pages; the section and its groups expand on click and the choice is remembered', async () => {
    const { unmount } = render(shell(me(adminCaps)));
    const toggle = sidebar().getByRole('button', { name: 'Administración' });
    expect(toggle).toHaveAttribute('aria-expanded', 'false');
    expect(sidebar().queryByRole('link', { name: 'Usuarios' })).toBeNull();
    await userEvent.click(toggle);
    expect(toggle).toHaveAttribute('aria-expanded', 'true');
    const people = sidebar().getByRole('button', { name: 'Personas' });
    expect(people).toHaveAttribute('aria-expanded', 'false');
    await userEvent.click(people);
    expect(sidebar().getByRole('link', { name: 'Usuarios' })).toHaveAttribute('href', '/admin/users');
    expect(sidebar().getByRole('link', { name: 'Cohortes' })).toBeInTheDocument();
    expect(sidebar().queryByRole('link', { name: 'Ajustes' })).toBeNull();
    unmount();
    render(shell(me(adminCaps)));
    expect(sidebar().getByRole('button', { name: 'Administración' })).toHaveAttribute('aria-expanded', 'true');
    expect(sidebar().getByRole('button', { name: 'Personas' })).toHaveAttribute('aria-expanded', 'true');
  });

  it('opens the section and group of the current page', () => {
    nav.pathname = '/admin/domains';
    render(shell(me(adminCaps)));
    expect(sidebar().getByRole('button', { name: 'Administración' })).toHaveAttribute('aria-expanded', 'true');
    expect(sidebar().getByRole('button', { name: 'Institución' })).toHaveAttribute('aria-expanded', 'true');
    expect(sidebar().getByRole('button', { name: 'Personas' })).toHaveAttribute('aria-expanded', 'false');
    expect(sidebar().getByRole('link', { name: 'Dominios' })).toHaveAttribute('aria-current', 'page');
  });

  it('a group the user folded reopens when they land on one of its pages', () => {
    localStorage.setItem('aulas:nav:open', JSON.stringify({ admin: false, 'admin.people': false }));
    nav.pathname = '/admin/users/u9';
    render(shell(me(adminCaps)));
    expect(sidebar().getByRole('link', { name: 'Usuarios' })).toHaveAttribute('aria-current', 'page');
  });

  it('a group with a single entry is shown as that entry', async () => {
    render(shell(me(['category:manage'])));
    await userEvent.click(sidebar().getByRole('button', { name: 'Administración' }));
    expect(sidebar().getByRole('link', { name: 'Categorías' })).toHaveAttribute('href', '/admin/categories');
    expect(sidebar().queryByRole('button', { name: 'Cursos' })).toBeNull();
  });
});

describe('TenantShell periods entry', () => {
  it('shows Periodos only with period:manage, inside the courses group', async () => {
    const { unmount } = render(shell(me(['category:manage'])));
    expect(linkNames()).not.toContain('Periodos');
    unmount();
    render(shell(me(['period:manage', 'category:manage'])));
    expect(screen.getByRole('link', { name: 'Periodos', hidden: true })).toHaveAttribute('href', '/admin/periods');
  });

  it('a user with only period:manage reaches Periodos', async () => {
    render(shell(me(['period:manage'])));
    await userEvent.click(within(screen.getAllByTestId('sidebar')[0]!).getByRole('button', { name: 'Administración' }));
    expect(within(screen.getAllByTestId('sidebar')[0]!).getByRole('link', { name: 'Periodos' })).toHaveAttribute('href', '/admin/periods');
  });
});

describe('TenantShell session', () => {
  it('logout posts to the BFF and goes to /login', async () => {
    render(shell(me([])));
    await userEvent.click(screen.getByRole('button', { name: /Ana Pérez/ }));
    await userEvent.click(await screen.findByRole('menuitem', { name: 'Cerrar sesión' }));
    await waitFor(() => expect(useRouter().replace).toHaveBeenCalledWith('/login'));
    expect(calls.some((c) => c.url === '/bff/auth/logout' && c.init?.method === 'POST')).toBe(true);
  });

  it('logout with unsent quiz answers asks first; confirming deletes them (shared machines), and nothing else', async () => {
    localStorage.setItem('quiz:at1:1', JSON.stringify({ response: null, seq: 1, at: Date.now() }));
    localStorage.setItem('quiz:at2:3', JSON.stringify({ response: null, at: Date.now() }));
    localStorage.setItem('nav-open', '{}');
    render(shell(me([])));
    await userEvent.click(screen.getByRole('button', { name: /Ana Pérez/ }));
    await userEvent.click(await screen.findByRole('menuitem', { name: 'Cerrar sesión' }));
    const dialog = await screen.findByRole('alertdialog', { name: 'Tienes respuestas de examen sin enviar' });
    expect(useRouter().replace).not.toHaveBeenCalled();
    await userEvent.click(within(dialog).getByRole('button', { name: 'Cerrar sesión y borrarlas' }));
    await waitFor(() => expect(useRouter().replace).toHaveBeenCalledWith('/login'));
    expect(localStorage.getItem('quiz:at1:1')).toBeNull();
    expect(localStorage.getItem('quiz:at2:3')).toBeNull();
    expect(localStorage.getItem('nav-open')).toBe('{}');
    localStorage.clear();
  });

  it('«Volver» in the unsent-answers warning keeps the session and the answers', async () => {
    localStorage.setItem('quiz:at1:1', JSON.stringify({ response: null, seq: 1, at: Date.now() }));
    render(shell(me([])));
    await userEvent.click(screen.getByRole('button', { name: /Ana Pérez/ }));
    await userEvent.click(await screen.findByRole('menuitem', { name: 'Cerrar sesión' }));
    const dialog = await screen.findByRole('alertdialog', { name: 'Tienes respuestas de examen sin enviar' });
    await userEvent.click(within(dialog).getByRole('button', { name: 'Volver' }));
    await waitFor(() => expect(screen.queryByRole('alertdialog')).toBeNull());
    expect(useRouter().replace).not.toHaveBeenCalled();
    expect(calls.some((c) => c.url === '/bff/auth/logout')).toBe(false);
    expect(localStorage.getItem('quiz:at1:1')).not.toBeNull();
    localStorage.clear();
  });

  it('answers older than 24 h do not trigger the warning (they are already discarded)', async () => {
    localStorage.setItem('quiz:at1:1', JSON.stringify({ response: null, seq: 1, at: Date.now() - 25 * 60 * 60 * 1000 }));
    render(shell(me([])));
    await userEvent.click(screen.getByRole('button', { name: /Ana Pérez/ }));
    await userEvent.click(await screen.findByRole('menuitem', { name: 'Cerrar sesión' }));
    await waitFor(() => expect(useRouter().replace).toHaveBeenCalledWith('/login'));
    expect(screen.queryByRole('alertdialog')).toBeNull();
    localStorage.clear();
  });

  it('logout deletes the unconfirmed SCORM progress kept in the browser (scorm:*)', async () => {
    const copy = JSON.stringify({ courseId: 'c1', itemId: 'i1', seq: 2, changes: { 'cmi.suspend_data': 'x' }, terminate: false, at: Date.now() });
    localStorage.setItem('scorm:a1:s1', copy);
    localStorage.setItem('scorm:a2:s9', copy);
    localStorage.setItem('nav-open', '{}');
    render(shell(me([])));
    await userEvent.click(screen.getByRole('button', { name: /Ana Pérez/ }));
    await userEvent.click(await screen.findByRole('menuitem', { name: 'Cerrar sesión' }));
    await waitFor(() => expect(useRouter().replace).toHaveBeenCalledWith('/login'));
    expect(localStorage.getItem('scorm:a1:s1')).toBeNull();
    expect(localStorage.getItem('scorm:a2:s9')).toBeNull();
    expect(localStorage.getItem('nav-open')).toBe('{}');
    localStorage.clear();
  });

  it('logout cancels running video uploads and clears the registry', async () => {
    const task = startVideoUpload({ courseId: 'c', sectionId: 's', file: new File(['x'], 'a.mp4') }) as unknown as { cancel: ReturnType<typeof vi.fn> };
    expect(hasActiveUploads()).toBe(true);
    render(shell(me([])));
    await userEvent.click(screen.getByRole('button', { name: /Ana Pérez/ }));
    await userEvent.click(await screen.findByRole('menuitem', { name: 'Cerrar sesión' }));
    await waitFor(() => expect(useRouter().replace).toHaveBeenCalledWith('/login'));
    expect(task.cancel).toHaveBeenCalled();
    expect(hasActiveUploads()).toBe(false);
  });

  it('logout also cancels uploads in processing (stops their polling)', async () => {
    const task = startVideoUpload({ courseId: 'c', sectionId: 's', file: new File(['x'], 'a.mp4') }) as unknown as { cancel: ReturnType<typeof vi.fn>; state: string };
    task.state = 'processing';
    render(shell(me([])));
    await userEvent.click(screen.getByRole('button', { name: /Ana Pérez/ }));
    await userEvent.click(await screen.findByRole('menuitem', { name: 'Cerrar sesión' }));
    await waitFor(() => expect(useRouter().replace).toHaveBeenCalledWith('/login'));
    expect(task.cancel).toHaveBeenCalled();
  });

  it('reads the session on mount for the proactive refresh', async () => {
    render(shell(me([])));
    await waitFor(() => expect(calls.some((c) => c.url === '/bff/auth/session')).toBe(true));
  });
});

describe('TenantShell locale', () => {
  it('seeds the locale cookie once from the user preference, then refreshes', async () => {
    const { unmount } = render(shell(me([], { locale: 'en' }), { initialLocale: 'en' }));
    await waitFor(() => expect(useRouter().refresh).toHaveBeenCalled());
    const post = calls.find((c) => c.url === '/bff/locale')!;
    expect(post.init?.method).toBe('POST');
    expect(JSON.parse(String(post.init?.body))).toEqual({ locale: 'en' });
    expect(sessionStorage.getItem('av_locale_synced')).toBe('u1');
    unmount();
    calls.length = 0;
    render(shell(me([], { locale: 'en' }), { initialLocale: 'en' }));
    await waitFor(() => expect(calls.some((c) => c.url === '/bff/auth/session')).toBe(true));
    expect(calls.some((c) => c.url === '/bff/locale')).toBe(false);
  });

  it('does nothing without initialLocale', async () => {
    render(shell(me([])));
    await waitFor(() => expect(calls.some((c) => c.url === '/bff/auth/session')).toBe(true));
    expect(calls.some((c) => c.url === '/bff/locale')).toBe(false);
  });

  it('persists the language preference only for users who can manage users', async () => {
    const pick = async () => {
      await userEvent.click(screen.getByRole('button', { name: 'Idioma' }));
      await userEvent.click(await screen.findByRole('menuitem', { name: 'English' }));
    };
    const { unmount } = render(shell(me(['users:manage'])));
    await pick();
    await waitFor(() => expect(calls.some((c) => c.url === '/bff/tenant/users/u1' && c.init?.method === 'PATCH')).toBe(true));
    const patch = calls.find((c) => c.url === '/bff/tenant/users/u1')!;
    expect(JSON.parse(String(patch.init?.body))).toEqual({ locale: 'en' });
    unmount();
    calls.length = 0;
    render(shell(me([])));
    await pick();
    await waitFor(() => expect(calls.some((c) => c.url === '/bff/locale')).toBe(true));
    expect(calls.some((c) => c.url.startsWith('/bff/tenant/users'))).toBe(false);
  });
  it.each(['/courses/x/learn', '/courses/x/learn/', '/courses/x/scorm/y', '/courses/x/scorm/y/'])('renders children without the AppShell on %s', (path) => {
    nav.pathname = path;
    render(shell(me(['users:view'])));
    expect(screen.getByText('Contenido')).toBeInTheDocument();
    expect(screen.queryByRole('main')).toBeNull();
    expect(screen.queryByRole('navigation')).toBeNull();
    expect(screen.queryByRole('link', { name: 'Inicio' })).toBeNull();
  });

  it.each(['/courses/x/learnings', '/courses/x/scorm', '/courses/x/scorm/y/z'])('keeps the AppShell on a lookalike path (%s)', (path) => {
    nav.pathname = path;
    render(shell(me([])));
    expect(screen.getByRole('main')).toHaveTextContent('Contenido');
    expect(linkNames()).toContain('Inicio');
  });

  it('forwards the banner slot to the shell and keeps rendering the page', () => {
    render(<TenantShell me={me([])} brand={brand} navStyle="sidebar" supportedLocales={['es', 'en']} banner={<div data-testid="banner">Aviso</div>}><p>Contenido</p></TenantShell>);
    expect(screen.getByTestId('banner')).toBeInTheDocument();
    expect(screen.getByRole('main')).toHaveTextContent('Contenido');
  });
});

describe('TenantShell sign-in entry', () => {
  it('shows «Inicio de sesión» only with tenant:settings:manage, linking to /admin/sign-in', () => {
    const { unmount } = render(shell(me(['tenant:domains:manage'])));
    expect(linkNames()).not.toContain('Inicio de sesión');
    unmount();
    render(shell(me(['tenant:settings:manage'])));
    expect(screen.getByRole('link', { name: 'Inicio de sesión', hidden: true })).toHaveAttribute('href', '/admin/sign-in');
  });
});

describe('TenantShell course management entry', () => {
  it('shows «Gestión de cursos» only with course:update, linking to /admin/courses', () => {
    const { unmount } = render(shell(me(['course:browse', 'category:manage'])));
    expect(linkNames()).not.toContain('Gestión de cursos');
    unmount();
    render(shell(me(['course:update'])));
    expect(screen.getByRole('link', { name: 'Gestión de cursos', hidden: true })).toHaveAttribute('href', '/admin/courses');
  });

  it('lists it first inside the Administration courses group, before Categorías', async () => {
    render(shell(me(['course:update', 'category:manage', 'period:manage'])));
    const sidebar = within(screen.getAllByTestId('sidebar')[0]!);
    await userEvent.click(sidebar.getByRole('button', { name: 'Administración' }));
    await userEvent.click(sidebar.getByRole('button', { name: 'Cursos' }));
    const names = linkNames();
    expect(names.indexOf('Gestión de cursos')).toBeGreaterThan(-1);
    expect(names.indexOf('Gestión de cursos')).toBe(names.indexOf('Categorías') - 1);
  });

  it('keeps the workspace entry (renamed «Mis cursos» for managers) pointing to /courses', () => {
    render(shell(me(['course:browse', 'course:update'])));
    expect(screen.getByRole('link', { name: 'Mis cursos', hidden: true })).toHaveAttribute('href', '/courses');
    expect(screen.getByRole('link', { name: 'Gestión de cursos', hidden: true })).toHaveAttribute('href', '/admin/courses');
  });
});
