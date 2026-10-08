import { axe } from 'vitest-axe';

/** `iframes: false` para vistas con marcos: axe no puede comunicarse con marcos de jsdom (el marco se audita por su `title`). */
export async function expectNoA11yViolations(container: Element, options: { iframes?: boolean } = {}): Promise<void> {
  const results = await axe(container, options);
  expect(results).toHaveNoViolations();
}
