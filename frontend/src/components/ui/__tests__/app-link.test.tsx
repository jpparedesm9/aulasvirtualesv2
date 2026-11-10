import { render } from '@testing-library/react';
import { createRef, type ComponentProps } from 'react';
import { DataSaverProvider } from '@/components/app/data-saver';
import { AppLink } from '../app-link';

const seen = vi.hoisted(() => ({ prefetch: undefined as unknown }));
vi.mock('next/link', async () => {
  const { forwardRef } = await import('react');
  return { default: forwardRef<HTMLAnchorElement, { prefetch?: unknown; href: string }>(function Mock({ prefetch, href, ...rest }, ref) { seen.prefetch = prefetch; return <a ref={ref} href={href} {...rest} />; }) };
});
vi.mock('next/navigation', () => ({ useRouter: () => ({ refresh: () => undefined }) }));

const withMode = (active: boolean, props: Partial<ComponentProps<typeof AppLink>> = {}) => render(
  <DataSaverProvider initial={{ pref: active ? 'on' : 'off', active }}><AppLink href="/x" {...props}>ir</AppLink></DataSaverProvider>,
);

describe('AppLink', () => {
  beforeEach(() => { seen.prefetch = 'sin-llamar'; });

  it('desactiva la precarga con ahorro de datos', () => {
    withMode(true);
    expect(seen.prefetch).toBe(false);
    withMode(true, { prefetch: true });
    expect(seen.prefetch).toBe(false);
  });

  it('respeta prefetch sin ahorro de datos', () => {
    withMode(false);
    expect(seen.prefetch).toBeUndefined();
    withMode(false, { prefetch: false });
    expect(seen.prefetch).toBe(false);
    withMode(false, { prefetch: true });
    expect(seen.prefetch).toBe(true);
  });

  it('reenvía la referencia al ancla', () => {
    const ref = createRef<HTMLAnchorElement>();
    render(<AppLink ref={ref} href="/x">ir</AppLink>);
    expect(ref.current?.tagName).toBe('A');
  });
});
