import { useSyncExternalStore } from 'react';

export interface FerryState {
  id: number;
  phase: 'sending' | 'done' | 'error';
  from?: string;
  to: string;
  title?: string;
  stage: string;
}

let seq = 0;
let current: FerryState | null = null;
let timer: ReturnType<typeof setTimeout> | undefined;
const listeners = new Set<() => void>();

function emit() {
  for (const fn of listeners) fn();
}

function subscribe(fn: () => void) {
  listeners.add(fn);
  return () => listeners.delete(fn);
}

function getSnapshot() {
  return current;
}

export function dismissFerry() {
  clearTimeout(timer);
  if (!current) return;
  current = null;
  emit();
}

export function startFerry(meta: { from?: string; to: string; title?: string; stage?: string }) {
  clearTimeout(timer);
  const id = ++seq;
  current = {
    id,
    phase: 'sending',
    from: meta.from,
    to: meta.to,
    title: meta.title,
    stage: meta.stage || `正在渡往 ${meta.to}`,
  };
  emit();

  return {
    id,
    stage(text: string) {
      if (current?.id !== id) return;
      current = { ...current, stage: text };
      emit();
    },
    done(text?: string) {
      if (current?.id !== id) return;
      current = { ...current, phase: 'done', stage: text || `已送往 ${meta.to}` };
      emit();
      clearTimeout(timer);
      timer = setTimeout(() => {
        if (current?.id === id) {
          current = null;
          emit();
        }
      }, 2200);
    },
    fail(text?: string) {
      if (current?.id !== id) return;
      if (!text) {
        current = null;
        emit();
        return;
      }
      current = { ...current, phase: 'error', stage: text };
      emit();
      clearTimeout(timer);
      timer = setTimeout(() => {
        if (current?.id === id) {
          current = null;
          emit();
        }
      }, 4200);
    },
  };
}

export function useFerry() {
  return useSyncExternalStore(subscribe, getSnapshot, getSnapshot);
}
