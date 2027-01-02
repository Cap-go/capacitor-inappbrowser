import { afterAll, expect, mock, test } from 'bun:test';

type Listener = (event: { id: string; url?: string }) => void;
const listeners: Record<string, Set<Listener>> = {};
const emit = (name: string, event: { id: string; url?: string }) => listeners[name]?.forEach((listener) => listener(event));

mock.module('@capgo/capacitor-inappbrowser', () => ({
  ToolBarType: {},
  BackgroundColor: {},
  InAppBrowser: {
    addListener: async (name: string, listener: Listener) => {
      (listeners[name] ??= new Set()).add(listener);
      return { remove: async () => listeners[name].delete(listener) };
    },
    openWebView: async () => {
      // The open resolves once the browser is on screen, which can be after its page has loaded.
      emit('browserPageLoaded', { id: 'browser' });
      return { id: 'browser' };
    },
    executeScript: async ({ id, code }: { id: string; code: string }) => {
      if (code.includes('deeplink-link')) {
        emit('deepLinkPrevented', { id, url: 'capgo-maestro-deeplink://blocked' });
      }
    },
    close: async () => {},
  },
}));
mock.module(import.meta.resolve('./qa-tools.js'), () => ({ openQaToolsPanel: () => {} }));

const originalDocument = globalThis.document;
const originalWindow = globalThis.window;

afterAll(() => {
  globalThis.document = originalDocument;
  globalThis.window = originalWindow;
});

test('a page that loads before the open resolves still completes the run', async () => {
  const elements: Record<string, { textContent: string; disabled: boolean; addEventListener: () => void }> = {};
  const getElementById = (id: string) => (elements[id] ??= { textContent: '', disabled: false, addEventListener: () => {} });
  globalThis.document = { getElementById } as unknown as Document;
  globalThis.window = {} as Window & typeof globalThis;
  const { attachDeepLinkPreventedRegressionHarness } = await import('./deep-link-prevented-regression.js');
  attachDeepLinkPreventedRegressionHarness();

  // The harness enables its button again once the run has cleaned up.
  const finished = new Promise<void>((resolve) => {
    Object.defineProperty(getElementById('maestro-run-deep-link-prevented'), 'disabled', {
      set: (disabled: boolean) => {
        if (!disabled) {
          resolve();
        }
      },
    });
  });
  (globalThis.window as unknown as { __capgoRunMaestroDeepLinkPrevented: () => void }).__capgoRunMaestroDeepLinkPrevented();

  await finished;
  expect(elements['maestro-deep-link-prevented-status'].textContent).toBe('Event OK: capgo-maestro-deeplink://blocked');
  expect(listeners.browserPageLoaded.size).toBe(0);
});
