import { render, screen } from '@testing-library/react';
import { NextIntlClientProvider, useLocale, useTimeZone, useTranslations } from 'next-intl';
import type { ReactElement } from 'react';
import es from '../../../messages/es.json';
import { ZONES } from '@/i18n/zones';
import { ZoneMessages } from './zone-messages';
import { ZoneMessagesClient } from './zone-messages-client';

vi.mock('next-intl/server', () => ({ getMessages: async () => es }));

function Probe({ namespaces }: { namespaces: string[] }) {
  return <ul>{namespaces.map((ns) => <Line key={ns} ns={ns} />)}</ul>;
}
function Line({ ns }: { ns: string }) {
  const t = useTranslations(ns);
  return <li>{t('title')}</li>;
}
function Settings() {
  return <p>{useLocale()} {useTimeZone()}</p>;
}

const root = (ui: ReactElement) => render(
  <NextIntlClientProvider locale="es" timeZone="America/Guayaquil" messages={{ common: { title: 'Común' } }}>{ui}</NextIntlClientProvider>,
);

describe('ZoneMessagesClient', () => {
  it('adds its namespaces to the ones the parent provider already sends', () => {
    root(<ZoneMessagesClient messages={{ auth: { title: 'Entrar' } }}><Probe namespaces={['common', 'auth']} /></ZoneMessagesClient>);
    expect(screen.getAllByRole('listitem').map((li) => li.textContent)).toEqual(['Común', 'Entrar']);
  });

  it('nests: a zone inside a zone sees the three levels', () => {
    root(
      <ZoneMessagesClient messages={{ nav: { title: 'Menú' } }}>
        <ZoneMessagesClient messages={{ quiz: { title: 'Cuestionario' } }}><Probe namespaces={['common', 'nav', 'quiz']} /></ZoneMessagesClient>
      </ZoneMessagesClient>,
    );
    expect(screen.getAllByRole('listitem').map((li) => li.textContent)).toEqual(['Común', 'Menú', 'Cuestionario']);
  });

  it('keeps the locale and the time zone of the parent provider', () => {
    root(<ZoneMessagesClient messages={{ auth: { title: 'Entrar' } }}><Settings /></ZoneMessagesClient>);
    expect(screen.getByText('es America/Guayaquil')).toBeInTheDocument();
  });
});

describe('ZoneMessages', () => {
  it('hands the client only the namespaces of its zone', async () => {
    const element = await ZoneMessages({ zone: 'platform', children: null });
    expect(element.type).toBe(ZoneMessagesClient);
    expect(Object.keys(element.props.messages).sort()).toEqual([...ZONES.platform.namespaces].sort());
    expect(Object.keys(element.props.messages).length).toBeGreaterThan(0);
  });
});
