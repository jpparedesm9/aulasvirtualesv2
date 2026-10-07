'use client';
import { Send, Sparkles } from 'lucide-react';
import { useState, type FormEvent } from 'react';
import { cn } from '@/lib/utils/cn';

export interface AIMessage { id: string; role: 'user' | 'assistant'; text: string }
export interface AIPanelProps { assistantName?: string; status?: string; messages: AIMessage[]; suggestions?: string[]; onSend: (text: string) => void; placeholder: string; sendLabel: string; disabled?: boolean; className?: string }

/** Superficie de IA del design system (presentacional; el backend de IA llega en otra fase). */
export function AIPanel({ assistantName = 'Lumen', status, messages, suggestions = [], onSend, placeholder, sendLabel, disabled, className }: AIPanelProps) {
  const [input, setInput] = useState('');
  const send = (text: string) => { const t = text.trim(); if (!t || disabled) return; onSend(t); setInput(''); };
  const submit = (e: FormEvent) => { e.preventDefault(); send(input); };
  return (
    <section className={cn('rounded-xl bg-gradient-to-b from-bg-surface to-accent-soft/40 p-6 ring-1 ring-inset ring-accent-soft', className)} aria-label={assistantName}>
      <header className="flex items-center gap-5">
        <span className="flex size-9 items-center justify-center rounded-md bg-gradient-to-br from-iris-300 to-iris-500 text-fg-on-brand"><Sparkles className="size-icon" strokeWidth={1.75} aria-hidden /></span>
        <div className="flex-1">
          <p className="text-sm font-semibold text-fg-primary">{assistantName}</p>
          {status ? <p className="flex items-center gap-1.5 text-2xs text-status-success-fg"><span aria-hidden className="size-1.5 rounded-full bg-status-success" />{status}</p> : null}
        </div>
      </header>
      <div role="log" aria-live="polite" className="mt-6 flex flex-col gap-4">
        {messages.map((m) => (
          <p key={m.id} className={cn('max-w-[90%] rounded-lg px-5 py-4 text-sm leading-snug', m.role === 'user' ? 'self-end rounded-br-xs bg-accent text-fg-on-brand' : 'self-start rounded-bl-xs bg-bg-surface text-fg-default ring-1 ring-inset ring-border-subtle')}>{m.text}</p>
        ))}
      </div>
      {suggestions.length ? (
        <div className="mt-5 flex flex-wrap gap-1.5">
          {suggestions.map((s) => <button key={s} type="button" disabled={disabled} onClick={() => send(s)} className="rounded-full border border-accent-soft bg-bg-surface px-5 py-2 text-xs font-medium text-fg-link transition-colors duration-150 hover:bg-accent-soft focus-visible:focus-ring disabled:opacity-50">{s}</button>)}
        </div>
      ) : null}
      <form onSubmit={submit} className="mt-6 flex items-center gap-4 rounded-lg border border-border-subtle bg-bg-surface px-5 py-4 focus-within:focus-ring">
        <input aria-label={placeholder} value={input} onChange={(e) => setInput(e.target.value)} placeholder={placeholder} disabled={disabled} className="flex-1 bg-transparent text-sm text-fg-default outline-none placeholder:text-fg-subtle" />
        <button type="submit" aria-label={sendLabel} disabled={disabled} className="flex size-9 items-center justify-center rounded-sm bg-accent text-fg-on-brand hover:bg-accent-hover focus-visible:focus-ring disabled:opacity-50"><Send className="size-icon-sm" strokeWidth={1.75} aria-hidden /></button>
      </form>
    </section>
  );
}
