import { afterAll, expect, mock, test } from 'bun:test';

let finishOpen: (value: { id: string }) => void = () => {};
const openResults = [
  () => Promise.resolve({ id: 'first' }),
  () =>
    new Promise<{ id: string }>((resolve) => {
      finishOpen = resolve;
    }),
];

mock.module('@capgo/capacitor-inappbrowser', () => ({
  InAppBrowser: {
    openWebView: () => openResults.shift()?.(),
    sendToBack: () => Promise.resolve(),
    bringToFront: () => Promise.resolve(),
    reload: () => Promise.resolve(),
    close: () => Promise.resolve(),
  },
}));
mock.module(import.meta.resolve('./qa-tools.js'), () => ({ openQaToolsPanel: () => {} }));

const originalDocument = globalThis.document;
const originalWindow = globalThis.window;

afterAll(() => {
  globalThis.document = originalDocument;
  globalThis.window = originalWindow;
});

test('a new run clears the completion banner of the previous run', async () => {
  let run: () => Promise<void> = async () => {};
  const element = () => ({
    textContent: '',
    disabled: false,
    addEventListener: (_event: string, handler: () => Promise<void>) => {
      run = handler;
    },
  });
  const elements: Record<string, ReturnType<typeof element>> = {
    'maestro-ready-banner': element(),
    'maestro-run-multi-open-active-selection': element(),
    'maestro-multi-open-active-selection-status': element(),
    'maestro-multi-open-active-selection-details': element(),
  };
  globalThis.document = { getElementById: (id: string) => elements[id] } as unknown as Document;
  globalThis.window = {} as Window & typeof globalThis;
  const { attachMultiOpenActiveSelectionHarness } = await import('./multi-open-active-selection-regression.js');
  const banner = elements['maestro-ready-banner'];

  attachMultiOpenActiveSelectionHarness();
  expect(banner.textContent).toBe('Maestro Ready');
  await run();
  expect(banner.textContent).toBe('Multi-open harness done');

  const secondRun = run();
  expect(banner.textContent).toBe('Multi-open harness running');
  finishOpen({ id: 'second' });
  await secondRun;
  expect(banner.textContent).toBe('Multi-open harness done');
});
