'use client';
import { useEffect, useImperativeHandle, useRef, useState, type Ref } from 'react';
import { PlaybackMeter, type PlaybackReport } from '@/lib/material/playback-meter';
import { cn } from '@/lib/utils/cn';
import { Alert } from './alert';

/** Tras un fallo se pide otra URL como mucho una vez cada 30 s y 3 veces por montaje (mismo criterio que el audio/PDF del visor). */
const NATIVE_VIDEO_RETRY_GUARD_MS = 30_000;
const NATIVE_VIDEO_MAX_RETRIES = 3;

/** Solo http(s): un `javascript:` o `data:` nunca llega a un <video> (en desarrollo, un S3 local o simulado puede servir por http). */
export function isHttpUrl(src: string): boolean {
  try { return /^https?:$/.test(new URL(src).protocol); } catch { return false; }
}

export interface NativeVideoTrack { src: string; srcLang: string; label: string; default?: boolean }

/** Segundo válido para `currentTime`: no finito → null (se ignora); negativo → 0; y sin pasar de la duración si ya se conoce (el navegador lanza TypeError con NaN/Infinity). */
function safeTime(el: HTMLVideoElement, seconds: number): number | null {
  if (!Number.isFinite(seconds)) return null;
  const t = Math.max(0, seconds);
  return Number.isFinite(el.duration) && el.duration > 0 ? Math.min(t, el.duration) : t;
}

/** Control imperativo para quien rodea al reproductor (p. ej. comentarios con minuto): leer el instante, saltar a uno y pausar. */
export interface NativeVideoControl {
  currentTime(): number;
  /** Salta al segundo indicado; con `play` también reproduce (si el navegador lo rechaza, se ignora). */
  seek(seconds: number, play?: boolean): void;
  pause(): void;
}

export type NativeVideoPlaybackEvent = { type: 'tick' | 'stop'; time: number; duration: number } | ({ type: 'report' } & PlaybackReport);

export interface NativeVideoProps {
  src: string;
  /** Nombre accesible del reproductor («Vídeo: …»). */
  title: string;
  /** Texto si el navegador no puede reproducirlo (códec no soportado): qué hacer. */
  unsupportedLabel: string;
  /** Texto si el fallo parece de red o de carga interrumpida (no del formato). Sin él se usa `unsupportedLabel`. */
  failedLabel?: string;
  /** Subtítulos (WebVTT). Solo se emiten pistas con URL http(s); sin pistas no se pinta ninguna. */
  tracks?: readonly NativeVideoTrack[];
  /** La URL firmada pudo caducar: quien lo usa pide otra y cambia `src`; el reproductor reanuda en el mismo segundo. */
  onExpired: () => void;
  /** Se expone el control del reproductor (instante actual, saltar, pausar). */
  controlRef?: Ref<NativeVideoControl>;
  /** Segundo en el que queda posicionado al cargar los metadatos, sin reproducir (enlace `?t=`). Se aplica una sola vez por montaje. */
  initialTime?: number;
  /**
   * Medición de reproducción: avance (`tick`, solo si reproduce) y parada (pausa, fin o salto) para el progreso; y `report`
   * (arranque, cortes y segundos reproducidos) una sola vez por montaje, al terminar, al ocultarse la página o al desmontar, solo si hubo `play`.
   */
  onPlayback?: (e: NativeVideoPlaybackEvent) => void;
  /** Cuánto precarga el navegador: con el ahorro de datos `none` (ni metadatos hasta pulsar reproducir). */
  preload?: 'metadata' | 'none';
  className?: string;
}

/**
 * Vídeo servido tal cual desde el almacenamiento (streaming progresivo con Range; ADR-0028). Sin autoplay; solo metadatos al cargar.
 * Un error justo después de una URL nueva no es caducidad (es el formato): se deja de reintentar y se explica qué hacer.
 */
export function NativeVideo({ src, title, unsupportedLabel, failedLabel, tracks, onExpired, controlRef, initialTime, onPlayback, preload = 'metadata', className }: NativeVideoProps) {
  const ref = useRef<HTMLVideoElement>(null);
  const resume = useRef<{ time: number; play: boolean } | null>(null);
  const lastRetry = useRef(Number.NEGATIVE_INFINITY);
  const retries = useRef(0);
  const initialApplied = useRef(false);
  const meter = useRef(new PlaybackMeter());
  const reported = useRef(false);
  // El informe sale al desmontar: se llama a la última `onPlayback` recibida, no a la del primer render (el ref se actualiza en un efecto, no en render).
  const latestOnPlayback = useRef(onPlayback);
  useEffect(() => { latestOnPlayback.current = onPlayback; });
  const [failed, setFailed] = useState<'format' | 'network' | null>(null);
  const emitReport = () => {
    if (reported.current) return;
    const r = meter.current.report();
    if (!r) return;
    reported.current = true;
    latestOnPlayback.current?.({ type: 'report', ...r });
  };
  // Al desmontar y al ocultarse la página (cerrar pestaña, bloquear el móvil): la salida más común de un vídeo no desmonta nada.
  useEffect(() => {
    const onHide = () => { if (document.visibilityState === 'hidden') emitReport(); };
    document.addEventListener('visibilitychange', onHide);
    return () => { document.removeEventListener('visibilitychange', onHide); emitReport(); };
  }, []);   // una sola suscripción por montaje (emitReport solo lee refs)
  useImperativeHandle(controlRef, () => ({
    currentTime: () => ref.current?.currentTime ?? 0,
    seek: (seconds, play) => {
      const el = ref.current;
      if (!el) return;
      const t = safeTime(el, seconds);
      if (t === null) return;
      el.currentTime = t;
      if (play) void el.play()?.catch(() => {});
    },
    pause: () => { ref.current?.pause(); },
  }), []);
  if (!isHttpUrl(src)) return null;
  const onError = () => {
    const now = Date.now();
    if (retries.current >= NATIVE_VIDEO_MAX_RETRIES || now - lastRetry.current < NATIVE_VIDEO_RETRY_GUARD_MS) {
      // MEDIA_ERR_ABORTED (1) y MEDIA_ERR_NETWORK (2) son de carga, no del formato: no se acusa al archivo.
      const code = ref.current?.error?.code;
      setFailed(code === 1 || code === 2 ? 'network' : 'format');
      return;
    }
    retries.current++;
    lastRetry.current = now;
    const el = ref.current;
    resume.current = el ? { time: el.currentTime, play: !el.paused } : null;
    onExpired();
  };
  const onLoadedMetadata = () => {
    setFailed(null);
    const el = ref.current;
    const r = resume.current;
    if (!el) return;
    // Posición inicial: solo la primera carga y nunca por encima de una reanudación tras caducar la URL (esa conserva el segundo real).
    // Una reanudación con tiempo 0 (fallo antes de cargar) no ha visto nada que conservar: no tapa la posición inicial.
    const authoritative = r !== null && r.time > 0;
    if (!initialApplied.current) {
      initialApplied.current = true;
      if (!authoritative && initialTime !== undefined) {
        const t = safeTime(el, initialTime);
        if (t !== null) el.currentTime = t;
      }
    }
    if (!r) return;
    resume.current = null;
    if (!authoritative) return;
    el.currentTime = r.time;
    if (r.play) void el.play()?.catch(() => {});
  };
  const emit = (type: 'tick' | 'stop') => {
    const el = ref.current;
    if (!el || !onPlayback) return;
    onPlayback({ type, time: el.currentTime, duration: el.duration });
  };
  return (
    <div className={cn('grid gap-4', className)}>
      <video ref={ref} src={src} controls preload={preload} playsInline aria-label={title} onError={onError} onLoadedMetadata={onLoadedMetadata}
        onTimeUpdate={() => { meter.current.onTimeUpdate(ref.current?.currentTime ?? 0); if (!ref.current?.paused) emit('tick'); }}
        onPause={() => emit('stop')} onEnded={() => { emit('stop'); emitReport(); }} onSeeking={() => emit('stop')}
        onPlay={() => meter.current.onPlay(Date.now())} onPlaying={() => meter.current.onPlaying(Date.now())} onWaiting={() => meter.current.onWaiting()}
        className="aspect-video w-full rounded-xl bg-bg-sunken animate-in fade-in-0 duration-200 ease-out motion-reduce:animate-none">
        {tracks?.filter((tr) => isHttpUrl(tr.src)).map((tr) => <track key={`${tr.srcLang}-${tr.src}`} kind="subtitles" src={tr.src} srcLang={tr.srcLang} label={tr.label} default={tr.default} />)}
      </video>
      {failed ? <Alert tone="danger">{failed === 'network' && failedLabel ? failedLabel : unsupportedLabel}</Alert> : null}
    </div>
  );
}
