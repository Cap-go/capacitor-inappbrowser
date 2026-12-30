import { describe, expect, it } from 'bun:test';
import { spawnSync } from 'node:child_process';
import {
  chmodSync,
  copyFileSync,
  existsSync,
  mkdirSync,
  mkdtempSync,
  readFileSync,
  readdirSync,
  rmSync,
  statSync,
  symlinkSync,
  writeFileSync,
} from 'node:fs';
import { tmpdir } from 'node:os';
import path from 'node:path';

const rootDir = path.resolve(import.meta.dir, '..');

const copyTree = (relativePaths: string[], workspaceDir: string) => {
  for (const relativePath of relativePaths) {
    const source = path.join(rootDir, relativePath);
    const target = path.join(workspaceDir, relativePath);
    mkdirSync(path.dirname(target), { recursive: true });
    copyFileSync(source, target);
  }
};

const launcherActivity = '        * Hist  #0: ActivityRecord{1 u0 com.android.launcher3/.Launcher t1}';

const createWorkspace = () => {
  const workspaceDir = mkdtempSync(path.join(tmpdir(), 'maestro-vr-'));
  const stubLogPath = path.join(workspaceDir, 'maestro-stub.log');
  const stubBinDir = path.join(workspaceDir, 'bin');
  const emptyHome = path.join(workspaceDir, 'home');

  mkdirSync(stubBinDir, { recursive: true });
  mkdirSync(emptyHome, { recursive: true });
  mkdirSync(path.join(workspaceDir, '.maestro', 'visual-regression', 'baselines', 'android'), {
    recursive: true,
  });
  mkdirSync(path.join(workspaceDir, '.maestro', 'visual-regression', 'baselines', 'ios'), {
    recursive: true,
  });

  copyTree(
    [
      'scripts/run-maestro-visual-regression.sh',
      'scripts/collect-maestro-labeled-screenshot.sh',
      '.maestro/visual-regression-assert.yaml',
      '.maestro/visual-regression-record.yaml',
    ],
    workspaceDir,
  );

  const stubMaestro = path.join(stubBinDir, 'maestro');
  writeFileSync(
    stubMaestro,
    `#!/usr/bin/env sh
log="\${MAESTRO_STUB_LOG:-/dev/null}"
printf '%s\\n' "maestro $*" >> "$log"
printf '%s\\n' "android-env:$(env | grep -E '^ANDROID(_HOME|_SDK_ROOT|_SDK_HOME|_SDK)?=' | tr '\\n' ' ')" >> "$log"
for arg in "$@"; do
  case "$arg" in
    *visual-regression-record.yaml*) printf '%s\\n' RECORD_FLOW >> "$log" ;;
    *visual-regression-assert.yaml*) printf '%s\\n' ASSERT_FLOW >> "$log" ;;
  esac
  if [ "\${previous:-}" = "--debug-output" ]; then
    mkdir -p "$arg/.maestro/tests/run"
    printf png > "$arg/.maestro/tests/run/after-head.png"
  fi
  previous="$arg"
done
exit 0
`,
  );
  chmodSync(stubMaestro, 0o755);
  // The app is not running, and the real adb and its devices stay out of these tests.
  writeFileSync(path.join(stubBinDir, 'adb'), `#!/bin/sh\necho '${launcherActivity}'\n`, { mode: 0o755 });
  chmodSync(path.join(workspaceDir, 'scripts', 'run-maestro-visual-regression.sh'), 0o755);

  return { workspaceDir, stubLogPath, stubBinDir, emptyHome };
};

const runScript = (
  workspace: ReturnType<typeof createWorkspace>,
  platform: 'android' | 'ios',
  mode: 'assert' | 'record' = 'assert',
) => {
  const scriptPath = path.join(workspace.workspaceDir, 'scripts', 'run-maestro-visual-regression.sh');
  return spawnSync('sh', [scriptPath, platform, mode], {
    cwd: workspace.workspaceDir,
    env: {
      ...process.env,
      HOME: workspace.emptyHome,
      PATH: `${workspace.stubBinDir}:${process.env.PATH ?? ''}`,
      MAESTRO_STUB_LOG: workspace.stubLogPath,
      APP_ID: 'app.capgo.inappbrowser',
    },
    encoding: 'utf8',
  });
};

const baselinePath = (workspaceDir: string, platform: 'android' | 'ios') =>
  path.join(workspaceDir, '.maestro', 'visual-regression', 'baselines', platform, 'blank-toolbar-layout.png');

describe('visual regression CI wiring (issue #722)', () => {
  it('ships Maestro flows, script, and committed screenshot baselines', () => {
    const requiredPaths = [
      '.maestro/visual-regression-assert.yaml',
      '.maestro/visual-regression-record.yaml',
      'example-app/src/visual-regression-probe.html',
      'example-app/src/js/maestro-native-harness.js',
      '.maestro/visual-regression/baselines/android/blank-toolbar-layout.png',
      '.maestro/visual-regression/baselines/ios/blank-toolbar-layout.png',
      'example-app/src/js/visual-regression.js',
      'scripts/run-maestro-visual-regression.sh',
      '.maestro/visual-regression/open-layout-probe.yaml',
    ];

    for (const relativePath of requiredPaths) {
      expect(existsSync(path.join(rootDir, relativePath))).toBe(true);
    }

    for (const relativePath of [
      '.maestro/visual-regression/baselines/android/blank-toolbar-layout.png',
      '.maestro/visual-regression/baselines/ios/blank-toolbar-layout.png',
    ]) {
      expect(readFileSync(path.join(rootDir, relativePath)).length).toBeGreaterThan(500);
    }
  });

  it('exposes package scripts for visual regression Maestro runs', () => {
    const packageJson = JSON.parse(readFileSync(path.join(rootDir, 'package.json'), 'utf8')) as {
      scripts?: Record<string, string>;
    };

    expect(packageJson.scripts?.['maestro:test:android:visual-regression']).toContain(
      'prepare-maestro-visual-regression',
    );
    expect(packageJson.scripts?.['maestro:test:ios:visual-regression']).toContain('run-maestro-visual-regression.sh');
  });

  describe('run-maestro-visual-regression.sh (stub maestro)', () => {
    it('assert mode exits 1 when the baseline is missing', () => {
      const workspace = createWorkspace();
      try {
        const result = runScript(workspace, 'android', 'assert');
        expect(result.status).toBe(1);
        expect(result.stdout ?? result.stderr ?? '').toContain('Assert mode never records');
        expect(existsSync(workspace.stubLogPath)).toBe(false);
      } finally {
        rmSync(workspace.workspaceDir, { recursive: true, force: true });
      }
    });

    it('assert mode exits 1 when the baseline is smaller than 500 bytes', () => {
      const workspace = createWorkspace();
      const imagePath = baselinePath(workspace.workspaceDir, 'android');
      try {
        writeFileSync(imagePath, Buffer.alloc(100, 0));
        const beforeMtime = statSync(imagePath).mtimeMs;
        const result = runScript(workspace, 'android', 'assert');
        expect(result.status).toBe(1);
        expect(result.stdout ?? result.stderr ?? '').toContain('too small');
        expect(statSync(imagePath).mtimeMs).toBe(beforeMtime);
        expect(statSync(imagePath).size).toBe(100);
        const stubLog = existsSync(workspace.stubLogPath) ? readFileSync(workspace.stubLogPath, 'utf8') : '';
        expect(stubLog).not.toContain('RECORD_FLOW');
        expect(stubLog).not.toContain('ASSERT_FLOW');
      } finally {
        rmSync(workspace.workspaceDir, { recursive: true, force: true });
      }
    });

    it('assert mode never records and only runs the assert flow when the baseline is valid', () => {
      const workspace = createWorkspace();
      const imagePath = baselinePath(workspace.workspaceDir, 'ios');
      try {
        writeFileSync(imagePath, Buffer.alloc(600, 1));
        const beforeMtime = statSync(imagePath).mtimeMs;
        const result = runScript(workspace, 'ios', 'assert');
        expect(result.status).toBe(0);
        expect(statSync(imagePath).mtimeMs).toBe(beforeMtime);
        expect(statSync(imagePath).size).toBe(600);
        const stubLog = readFileSync(workspace.stubLogPath, 'utf8');
        expect(stubLog).toContain('ASSERT_FLOW');
        expect(stubLog).not.toContain('RECORD_FLOW');
        expect(stubLog).toContain('visual-regression-assert.yaml');
      } finally {
        rmSync(workspace.workspaceDir, { recursive: true, force: true });
      }
    });
  });

  describe('Android failure diagnostics (stub maestro and adb)', () => {
    const diagnosticsRoot = path.join('maestro-artifacts', 'android-diagnostics');

    // FAIL_RUNS lists the Maestro runs that fail, by their number in this workspace.
    const setupAndroidWorkspace = () => {
      const workspace = createWorkspace();
      const { workspaceDir, stubBinDir } = workspace;
      copyTree(
        [
          'scripts/run-android-maestro-with-retry.sh',
          'scripts/run-android-maestro-visual-regression.sh',
          'scripts/run-android-maestro-repro-loop.sh',
        ],
        workspaceDir,
      );
      writeFileSync(baselinePath(workspaceDir, 'android'), Buffer.alloc(600, 1));
      mkdirSync(path.join(workspaceDir, 'tmp'));
      const stubs = {
        maestro: `#!/usr/bin/env sh
echo run >> "$WORKSPACE/maestro-runs"
echo maestro >> "$WORKSPACE/events"
run="$(grep -c run "$WORKSPACE/maestro-runs")"
prev=""
for arg in "$@"; do
  if [ "$prev" = "--debug-output" ]; then
    debug_dir="$arg/.maestro/tests/run"
    mkdir -p "$arg/.maestro/tests/run"
    printf '%s\\n' '{"hierarchy":"tree '"$run"'","token":"json-secret","text":"kept"}' > "$arg/.maestro/tests/run/commands-(a:b).json"
    [ ! -e "$WORKSPACE/hierarchy.json" ] || cp "$WORKSPACE/hierarchy.json" "$arg/.maestro/tests/run/"
    printf png > "$arg/.maestro/tests/run/screenshot-failed.png"
  fi
  case "$arg" in *safe-area-814-android.yaml) printf png > "$debug_dir/after-head.png" ;; esac
  case "$arg" in *.yaml) [ -z "\${PRINT_FLOWS:-}" ] || echo " > Flow $(basename "$arg" .yaml)" ;; esac
  prev="$arg"
done
echo "maestro run $run"
case " \${FAIL_RUNS:-} " in *" $run "*) exit 7 ;; esac
exit 0
`,
        adb: `#!/usr/bin/env sh
if [ -n "\${FAIL_CAPTURE:-}" ]; then
  case "$1" in exec-out | logcat) exit 42 ;; esac
fi
case "$*" in
  'shell am force-stop app.capgo.inappbrowser')
    echo force-stop >> "$WORKSPACE/events"
    echo "\${ACTIVITY_POLLS:-0}" > "$WORKSPACE/polls-left"
    exit "\${FORCE_STOP_STATUS:-0}"
    ;;
  'shell dumpsys activity activities')
    echo dumpsys >> "$WORKSPACE/events"
    case "\${ACTIVITY_LIST:-}" in
      fails) exit 1 ;;
      fails-on-relaunch) [ ! -e "$WORKSPACE/maestro-runs" ] || exit 1 ;;
      unknown) echo 'some other output'; exit 0 ;;
    esac
    # A slow answer moves the stubbed clock forward.
    [ -z "\${LIST_SECONDS:-}" ] || seq "$LIST_SECONDS" >> "$WORKSPACE/slept"
    echo '${launcherActivity}'
    # Only a history entry means that the activity still exists.
    echo '  mLastPausedActivity: ActivityRecord{2 u0 app.capgo.inappbrowser/.MainActivity t12}'
    left="$(cat "$WORKSPACE/polls-left")"
    if [ "$left" -gt 0 ]; then
      echo '        * Hist  #0: ActivityRecord{2 u0 app.capgo.inappbrowser/.MainActivity t12}'
      echo "$((left - 1))" > "$WORKSPACE/polls-left"
    fi
    ;;
  'exec-out screencap -p') printf screen ;;
  'logcat -d')
    if [ -e "$WORKSPACE/logcat-input" ]; then cat "$WORKSPACE/logcat-input"; exit 0; fi
    echo 'I/App: ready'
    echo 'D/Http: Authorization: Bearer header-secret'
    echo 'D/Http: GET /?access_token=query-secret&page=2'
    echo 'D/Http: {"password": "quoted secret", "user": "kept"}'
    ;;
esac
`,
        // A clock that only sleep moves forward keeps the bounded wait instant.
        sleep: '#!/bin/sh\necho "$1" >> "$WORKSPACE/slept"\n',
        date: '#!/bin/sh\necho "$(($(/bin/date +%s) + $(cat "$WORKSPACE/slept" 2>/dev/null | wc -l)))"\n',
        // macOS has no timeout command.
        timeout: `#!/bin/sh
case "$1" in -k | -s) shift 2 ;; esac
echo "$1 $4" >> "$WORKSPACE/adb-limits"
shift
exec "$@"
`,
      };
      for (const [name, content] of Object.entries(stubs)) {
        writeFileSync(path.join(stubBinDir, name), content, { mode: 0o755 });
      }
      writeFileSync(path.join(workspaceDir, 'scripts', 'wait-android-system-ready.sh'), 'exit 0\n');
      return workspace;
    };

    const runAndroid = (
      { workspaceDir, stubBinDir, emptyHome }: ReturnType<typeof createWorkspace>,
      extraEnv: Record<string, string>,
      args = ['run-android-maestro-visual-regression.sh'],
    ) =>
      spawnSync('sh', [path.join('scripts', args[0]), ...args.slice(1)], {
        cwd: workspaceDir,
        env: {
          HOME: emptyHome,
          PATH: `${stubBinDir}:/usr/bin:/bin`,
          TMPDIR: path.join(workspaceDir, 'tmp'),
          WORKSPACE: workspaceDir,
          ...extraEnv,
        },
        encoding: 'utf8',
      });
    const withRetry = ['run-android-maestro-with-retry.sh', 'run-android-maestro-visual-regression.sh'];

    const withWorkspace = (check: (workspace: ReturnType<typeof createWorkspace>) => void) => {
      const workspace = setupAndroidWorkspace();
      try {
        check(workspace);
        expect(readdirSync(path.join(workspace.workspaceDir, 'tmp'))).toEqual([]);
      } finally {
        rmSync(workspace.workspaceDir, { recursive: true, force: true });
      }
    };

    it('saves redacted diagnostics of a failing attempt before cleanup', () => {
      withWorkspace((workspace) => {
        expect(runAndroid(workspace, { FAIL_RUNS: '1' }).status).toBe(7);
        const dir = path.join(workspace.workspaceDir, diagnosticsRoot, '1-visual-regression-assert');
        const read = (name: string) => readFileSync(path.join(dir, name), 'utf8');
        expect(read('screenshot.png')).toBe('screen');
        expect(read('maestro-output.log')).toBe('maestro run 1\n');
        expect(read('logcat.txt')).toBe(
          [
            'I/App: ready',
            'D/Http: Authorization: [REDACTED]',
            'D/Http: GET /?access_token=[REDACTED]&page=2',
            'D/Http: {"password": "[REDACTED]", "user": "kept"}',
            '',
          ].join('\n'),
        );
        // upload-artifact skips hidden files and rejects names with a colon.
        expect(readdirSync(path.join(dir, 'maestro-debug')).sort()).toEqual([
          'run_commands-(a_b).json',
          'run_screenshot-failed.png',
        ]);
        expect(JSON.parse(read('maestro-debug/run_commands-(a_b).json'))).toEqual({
          hierarchy: 'tree 1',
          token: '[REDACTED]',
          text: 'kept',
        });
      });
    });

    it('redacts cookies, authorization lists and quoted values with escaped quotes', () => {
      withWorkspace((workspace) => {
        const logcat = [
          ['D/Http: Cookie: a=leak1; b="leak2"; c=leak3', 'D/Http: Cookie: [REDACTED]'],
          ['D/Http: Set-Cookie: sid=leak; Path=/, x=leak', 'D/Http: Set-Cookie: [REDACTED]'],
          ['D/Http: {Cookie=[a=leak, b=le]ak], n=1}', 'D/Http: {Cookie=[REDACTED]'],
          ['D/Http: {"authorization":["Bearer leak","Basic leak"],"n":2}', 'D/Http: {"authorization":[REDACTED]'],
          ['D/Http: Authorization: Digest u="leak", r="leak"', 'D/Http: Authorization: [REDACTED]'],
          ['D/Http: "Authorization": [\n  "leak",\n  "leak"\n], next', 'D/Http: "Authorization": [REDACTED]'],
          [String.raw`D/A: {"password":"a\"leak\\","user":"kept"}`, 'D/A: {"password":"[REDACTED]\\\\","user":"kept"}'],
          [
            String.raw`D/A: "{\"password\":\"a\\\"leak\",\"user\":\"kept\"}"`,
            String.raw`D/A: "{\"password\":\"[REDACTED]\",\"user\":\"kept\"}"`,
          ],
          [String.raw`D/A: password='it\'s leak' user=kept`, "D/A: password='[REDACTED]' user=kept"],
          ['D/A: password="leak without end', 'D/A: password="[REDACTED]'],
          ['D/A: tokens=[leak, leak] user=kept', 'D/A: tokens=[REDACTED] user=kept'],
          [
            'D/H: {"name":"Authorization","value":"Basic leak"}, next',
            'D/H: {"name":"Authorization","value":[REDACTED]',
          ],
          ['D/H: [{"value":"leak","name":"Cookie"},{"name":"Accept","value":"x"}]', 'D/H: [{"value":[REDACTED]'],
          [
            String.raw`D/H: "{\"name\":\"Authorization\",\"value\":\"Basic leak\"}"`,
            String.raw`D/H: "{\"name\":\"Authorization\",\"value\":[REDACTED]`,
          ],
          [
            String.raw`D/H: "{\\\"key\\\":\\\"x-api-key\\\",\\\"value\\\":\\\"leak\\\"}"`,
            String.raw`D/H: "{\\\"key\\\":\\\"x-api-key\\\",\\\"value\\\":[REDACTED]`,
          ],
          ['D/H: [name=Authorization, value=Basic leak]', 'D/H: [name=Authorization, value=[REDACTED]'],
          ['D/H: ["Authorization","Basic leak"]', 'D/H: ["Authorization"[REDACTED]'],
          [
            'D/H: {\nD/H:   "name": "Authorization",\nD/H:   "value": "Basic leak"\nD/H: }',
            'D/H: {\nD/H:   "name": "Authorization",\nD/H:   "value": [REDACTED]\nD/H: }',
          ],
          [
            'D/H: {\nD/H:   "value": "leak",\nD/H:   "name": "Cookie"\nD/H: }',
            'D/H: {\nD/H:   "value": [REDACTED]\nD/H:   "name": "Cookie"\nD/H: }',
          ],
          ['D/H: {"name":"Accept","value":"kept"}', 'D/H: {"name":"Accept","value":"kept"}'],
          [
            'D/H: Cookie: [\nD/H:   "a=]leak",\nD/H:   "b=\\"]leak"\nD/H: ]\nD/H: kept',
            'D/H: Cookie: [REDACTED]\nD/H: kept',
          ],
          ['D/H: tokens=["a]leak", "leak"] user=kept', 'D/H: tokens=[REDACTED] user=kept'],
          [`D/H: Cookie: [\n${'D/H:   "a=leak",\n'.repeat(60)}D/H: ]\nD/H: kept`, 'D/H: Cookie: [REDACTED]\nD/H: kept'],
          [
            'D/H: {"value":[\nD/H:  "}]leak",\nD/H:  "leak"\nD/H: ],"name":"Cookie"}\nD/H: kept',
            'D/H: {"value":[REDACTED]\n[REDACTED]\n[REDACTED]\n[REDACTED]\nD/H: kept',
          ],
          ['D/H: token=[B@1f2e3d\nD/H: kept', 'D/H: token=[REDACTED]\nD/H: kept'],
          ['D/A: last line', 'D/A: last line'],
          // Nothing tells where the values of a list without an end stop.
          ['D/H: Set-Cookie: ["a=leak",\nD/H:   "b=]leak",\nD/H:   "c=leak"', 'D/H: Set-Cookie: [REDACTED]\n'],
        ];
        writeFileSync(path.join(workspace.workspaceDir, 'logcat-input'), logcat.map(([raw]) => raw).join('\n'));
        writeFileSync(
          path.join(workspace.workspaceDir, 'hierarchy.json'),
          JSON.stringify({
            headers: { Authorization: ['leak', 'leak'], 'Set-Cookie': 'a=leak', Accept: 'kept' },
            list: [{ name: 'Cookie', value: 'leak' }],
            password: 'a"leak',
            text: 'Prêt ✅\nCookie: a="leak"; b=leak\nkept',
            nested: JSON.stringify({ password: 'a"leak', user: 'kept' }),
            named: JSON.stringify([{ name: 'Authorization', value: 'Basic leak' }]),
            deeper: JSON.stringify({ body: JSON.stringify({ name: 'Authorization', value: 'Basic leak' }) }),
            pretty: JSON.stringify({ value: ['leak'], name: 'Cookie' }, null, 2),
            pair: { key: 'Authorization', value: 'leak' },
            bounds: [0, 1.5],
            enabled: true,
          }),
        );
        expect(runAndroid(workspace, { FAIL_RUNS: '1' }).status).toBe(7);
        const dir = path.join(workspace.workspaceDir, diagnosticsRoot, '1-visual-regression-assert');
        const read = (name: string) => readFileSync(path.join(dir, name), 'utf8');
        expect(read('logcat.txt').split('\n')).toEqual(logcat.flatMap(([, redacted]) => redacted.split('\n')));
        expect(read('maestro-debug/run_hierarchy.json')).not.toContain('leak');
        expect(JSON.parse(read('maestro-debug/run_hierarchy.json'))).toEqual({
          headers: { Authorization: '[REDACTED]', 'Set-Cookie': '[REDACTED]', Accept: 'kept' },
          list: [{ name: 'Cookie', value: '[REDACTED]' }],
          password: '[REDACTED]',
          text: 'Prêt ✅\nCookie: [REDACTED]\nkept',
          nested: '{"password":"[REDACTED]","user":"kept"}',
          named: '[{"name":"Authorization","value":[REDACTED]',
          deeper: String.raw`{"body":"{\"name\":\"Authorization\",\"value\":[REDACTED]`,
          pretty: '{\n  "value": [REDACTED]\n[REDACTED]\n[REDACTED]\n  "name": "Cookie"\n}',
          pair: { key: 'Authorization', value: '[REDACTED]' },
          bounds: [0, 1.5],
          enabled: true,
        });
      });
    });

    it('keeps the diagnostics of a first attempt that the retry hides', () => {
      withWorkspace((workspace) => {
        expect(runAndroid(workspace, { FAIL_RUNS: '1' }, withRetry).status).toBe(0);
        const root = path.join(workspace.workspaceDir, diagnosticsRoot);
        expect(readdirSync(root)).toEqual(['1-visual-regression-assert']);
        const log = path.join(root, '1-visual-regression-assert', 'maestro-output.log');
        expect(readFileSync(log, 'utf8')).toBe('maestro run 1\n');
      });
    });

    it('does not overwrite the first attempt when the retry fails too', () => {
      withWorkspace((workspace) => {
        expect(runAndroid(workspace, { FAIL_RUNS: '1 2' }, withRetry).status).toBe(7);
        for (const attempt of [1, 2]) {
          const dir = path.join(workspace.workspaceDir, diagnosticsRoot, `${attempt}-visual-regression-assert`);
          expect(readFileSync(path.join(dir, 'maestro-output.log'), 'utf8')).toBe(`maestro run ${attempt}\n`);
        }
      });
    });

    it('saves the diagnostics of every failing safe area attempt', () => {
      withWorkspace((workspace) => {
        // Runs 1 and 3 are the main flow, runs 2 and 4 the safe area flow.
        expect(runAndroid(workspace, { FAIL_RUNS: '2 4' }, withRetry).status).toBe(7);
        const root = path.join(workspace.workspaceDir, diagnosticsRoot);
        expect(readdirSync(root).sort()).toEqual(['1-safe-area-814-android', '2-safe-area-814-android']);
        for (const attempt of [1, 2]) {
          const dir = path.join(root, `${attempt}-safe-area-814-android`);
          expect(readFileSync(path.join(dir, 'maestro-output.log'), 'utf8')).toBe(`maestro run ${attempt * 2}\n`);
          expect(readFileSync(path.join(dir, 'screenshot.png'), 'utf8')).toBe('screen');
          expect(readFileSync(path.join(dir, 'logcat.txt'), 'utf8')).toContain('I/App: ready');
          expect(readdirSync(path.join(dir, 'maestro-debug'))).toContain('run_screenshot-failed.png');
        }
      });
    });

    it('keeps the Maestro exit status when capture commands fail', () => {
      withWorkspace((workspace) => {
        expect(runAndroid(workspace, { FAIL_RUNS: '1', FAIL_CAPTURE: '1' }).status).toBe(7);
        const log = path.join(
          workspace.workspaceDir,
          diagnosticsRoot,
          '1-visual-regression-assert',
          'maestro-output.log',
        );
        expect(readFileSync(log, 'utf8')).toBe('maestro run 1\n');
      });
      withWorkspace((workspace) => {
        // A file in the way makes the diagnostics directory impossible to create.
        writeFileSync(path.join(workspace.workspaceDir, 'maestro-artifacts'), '');
        expect(runAndroid(workspace, { FAIL_RUNS: '1' }).status).toBe(7);
      });
    });

    describe('previous app removal before the flow', () => {
      const events = (workspaceDir: string) =>
        readFileSync(path.join(workspaceDir, 'events'), 'utf8').trim().split('\n');

      it('stops the app and starts the flow once its activities are gone', () => {
        withWorkspace((workspace) => {
          const result = runAndroid(workspace, { ACTIVITY_POLLS: '2' });
          expect(result.status).toBe(0);
          expect(result.stdout).toContain('Previous app.capgo.inappbrowser activities are gone');
          expect(events(workspace.workspaceDir).slice(0, 5)).toEqual([
            'force-stop',
            'dumpsys',
            'dumpsys',
            'dumpsys',
            'maestro',
          ]);
        });
      });

      for (const [name, env, error] of [
        ['activities stay present', { ACTIVITY_POLLS: '999' }, 'within 20s before the Maestro flow: its activities'],
        ['the activity list cannot be read', { ACTIVITY_LIST: 'fails' }, 'activity list could not be read'],
        ['the activity list has no entries', { ACTIVITY_LIST: 'unknown' }, 'activity list could not be read'],
        ['its activities go after the limit', { LIST_SECONDS: '25' }, 'activities were only gone after the limit'],
        ['the app cannot be stopped', { FORCE_STOP_STATUS: '1' }, 'could not force-stop app.capgo.inappbrowser'],
      ] as const) {
        it(`fails without running Maestro when ${name}`, () => {
          withWorkspace((workspace) => {
            const result = runAndroid(workspace, env);
            expect(result.status).toBe(1);
            expect(result.stderr).toContain('ERROR: ');
            expect(result.stderr).toContain(error);
            expect(events(workspace.workspaceDir)).not.toContain('maestro');
            // One poll per second, and one at the limit.
            expect(events(workspace.workspaceDir).length).toBeLessThanOrEqual(22);
          });
        });
      }

      it('does not sleep after a poll that reaches the limit', () => {
        withWorkspace((workspace) => {
          expect(runAndroid(workspace, { ACTIVITY_POLLS: '9', LIST_SECONDS: '20' }).status).toBe(1);
          // The slow poll adds 20 lines, and every sleep adds one.
          const slept = readFileSync(path.join(workspace.workspaceDir, 'slept'), 'utf8').trim().split('\n');
          expect(slept).toHaveLength(20);
        });
      });

      it('caps every adb call by the time left', () => {
        withWorkspace((workspace) => {
          expect(runAndroid(workspace, { ACTIVITY_POLLS: '3' }).status).toBe(0);
          const limits = readFileSync(path.join(workspace.workspaceDir, 'adb-limits'), 'utf8').trim().split('\n');
          expect(limits.slice(0, 5).map((line) => line.split(' ')[1])).toEqual(['am', ...Array(4).fill('dumpsys')]);
          const seconds = limits.slice(0, 5).map((line) => Number.parseInt(line, 10));
          expect(seconds[0]).toBeLessThanOrEqual(20);
          for (const poll of [2, 3, 4]) {
            expect(seconds[poll]).toBeLessThan(seconds[poll - 1]);
          }
        });
      });

      it('does not touch adb on iOS', () => {
        withWorkspace((workspace) => {
          writeFileSync(baselinePath(workspace.workspaceDir, 'ios'), Buffer.alloc(600, 1));
          const result = runAndroid(workspace, {}, ['run-maestro-visual-regression.sh', 'ios', 'assert']);
          expect(result.status).toBe(0);
          expect(events(workspace.workspaceDir)).toEqual(['maestro']);
        });
      });
    });

    describe('repro loop (repro only, do not merge)', () => {
      const loop = ['run-android-maestro-repro-loop.sh'];
      const maestroRuns = (workspaceDir: string) =>
        readFileSync(path.join(workspaceDir, 'maestro-runs'), 'utf8').trim().split('\n').length;

      // Every repetition is two Maestro runs: the main flow, then the safe area flow.
      for (const [failedRun, flow] of [
        [3, 'visual-regression-assert'],
        [4, 'safe-area-814-android'],
      ] as const) {
        it(`stops at the first failure of ${flow} and keeps its status and diagnostics`, () => {
          withWorkspace((workspace) => {
            const earlier = path.join(workspace.workspaceDir, diagnosticsRoot, '1-earlier');
            mkdirSync(earlier, { recursive: true });
            const result = runAndroid(workspace, { FAIL_RUNS: String(failedRun) }, loop);
            expect(result.status).toBe(7);
            expect(result.stdout).toContain('repetition 2 failed with status 7');
            expect(maestroRuns(workspace.workspaceDir)).toBe(failedRun);
            const root = path.join(workspace.workspaceDir, diagnosticsRoot);
            expect(readdirSync(root).sort()).toEqual(['1-earlier', `2-${flow}`]);
            const log = path.join(root, `2-${flow}`, 'maestro-output.log');
            expect(readFileSync(log, 'utf8')).toBe(`maestro run ${failedRun}\n`);
          });
        });
      }

      it('counts the launches and failures of every repetition', () => {
        withWorkspace((workspace) => {
          const { stdout } = runAndroid(workspace, { FAIL_RUNS: '4', PRINT_FLOWS: '1' }, loop);
          const counts = stdout.split('\n').filter((line) => line.includes('main flow launches'));
          expect(counts).toEqual([
            '[repro] repetition 1: main flow launches 1, safe area relaunches 1, failures 0 (total 1, 1, 0)',
            '[repro] repetition 2: main flow launches 1, safe area relaunches 1, failures 1 (total 2, 2, 1)',
          ]);
        });
      });

      it('stops the previous app before both flows and fails when the relaunch cannot do it', () => {
        const events = (workspaceDir: string) =>
          readFileSync(path.join(workspaceDir, 'events'), 'utf8').trim().split('\n').join(' ');
        withWorkspace((workspace) => {
          expect(runAndroid(workspace, { ACTIVITY_POLLS: '1' }).status).toBe(0);
          const flow = 'force-stop dumpsys dumpsys maestro';
          expect(events(workspace.workspaceDir)).toBe(`${flow} ${flow}`);
        });
        withWorkspace((workspace) => {
          const result = runAndroid(workspace, { ACTIVITY_LIST: 'fails-on-relaunch' });
          expect(result.status).toBe(1);
          expect(result.stderr).toContain('activity list could not be read');
          expect(maestroRuns(workspace.workspaceDir)).toBe(1);
        });
      });

      it('passes without diagnostics after the maximum number of repetitions', () => {
        withWorkspace((workspace) => {
          expect(runAndroid(workspace, { REPRO_MAX_REPETITIONS: '3' }, loop).status).toBe(0);
          expect(maestroRuns(workspace.workspaceDir)).toBe(6);
          expect(existsSync(path.join(workspace.workspaceDir, diagnosticsRoot))).toBe(false);
        });
      });

      it('starts no repetition that the job timeout could cut off', () => {
        withWorkspace((workspace) => {
          const startedAt = String(Math.floor(Date.now() / 1000) - 400);
          expect(runAndroid(workspace, { REPRO_JOB_STARTED_AT: startedAt }, loop).status).toBe(0);
          expect(maestroRuns(workspace.workspaceDir)).toBe(2);
        });
      });
    });

    it('writes no diagnostics when the run passes', () => {
      withWorkspace((workspace) => {
        expect(runAndroid(workspace, {}, withRetry).status).toBe(0);
        expect(existsSync(path.join(workspace.workspaceDir, diagnosticsRoot))).toBe(false);
      });
    });
  });

  describe('iOS Maestro runs hide the Android SDK environment', () => {
    const iosUdid = 'E532DC3C-15C7-4959-93EC-4FB8FC0D4585';
    const androidEnv = {
      ANDROID_HOME: '/android/sdk',
      ANDROID_SDK_ROOT: '/android/sdk',
      ANDROID_SDK_HOME: '/android/sdk',
      ANDROID_SDK: '/android/sdk',
      ANDROID: '/android/sdk',
    };

    const provisionMaestro = (workspace: ReturnType<typeof createWorkspace>) => {
      const provisioned = path.join(workspace.emptyHome, '.maestro', 'bin', 'maestro');
      mkdirSync(path.dirname(provisioned), { recursive: true });
      copyFileSync(path.join(workspace.stubBinDir, 'maestro'), provisioned);
      chmodSync(provisioned, 0o755);
    };

    const runWithAndroidEnv = (script: string, args: string[], platform: 'android' | 'ios') => {
      const workspace = createWorkspace();
      try {
        copyTree(
          ['scripts/run-ios-maestro-deep-link-prevented.sh', 'scripts/run-ios-maestro-multi-open-active-selection.sh'],
          workspace.workspaceDir,
        );
        provisionMaestro(workspace);
        writeFileSync(baselinePath(workspace.workspaceDir, platform), Buffer.alloc(600, 1));
        const result = spawnSync('sh', [path.join('scripts', script), ...args], {
          cwd: workspace.workspaceDir,
          env: {
            ...process.env,
            ...androidEnv,
            HOME: workspace.emptyHome,
            PATH: `${workspace.stubBinDir}:${process.env.PATH ?? ''}`,
            MAESTRO_STUB_LOG: workspace.stubLogPath,
            IOS_SIMULATOR_UDID: iosUdid,
          },
          encoding: 'utf8',
        });
        expect(result.status).toBe(0);
        return readFileSync(workspace.stubLogPath, 'utf8').split('\n');
      } finally {
        rmSync(workspace.workspaceDir, { recursive: true, force: true });
      }
    };

    it('hides the Android SDK from the visual regression run', () => {
      const log = runWithAndroidEnv('run-maestro-visual-regression.sh', ['ios'], 'ios');
      expect(log[0]).toStartWith(`maestro --udid ${iosUdid} test `);
      expect(log).toContain('android-env:');
    });

    it('hides the Android SDK from the deep link run', () => {
      const log = runWithAndroidEnv('run-ios-maestro-deep-link-prevented.sh', [], 'ios');
      expect(log[0]).toStartWith(`maestro --udid ${iosUdid} test `);
      expect(log).toContain('android-env:');
    });

    it('hides the Android SDK from the multi-open run', () => {
      const log = runWithAndroidEnv('run-ios-maestro-multi-open-active-selection.sh', [], 'ios');
      expect(log[0]).toStartWith(`maestro --udid ${iosUdid} test `);
      expect(log).toContain('android-env:');
    });

    it('fails the deep link run when only another Maestro on PATH is available', () => {
      const workspace = createWorkspace();
      try {
        copyTree(['scripts/run-ios-maestro-deep-link-prevented.sh'], workspace.workspaceDir);
        const result = spawnSync('sh', [path.join('scripts', 'run-ios-maestro-deep-link-prevented.sh')], {
          cwd: workspace.workspaceDir,
          env: {
            ...process.env,
            HOME: workspace.emptyHome,
            PATH: `${workspace.stubBinDir}:${process.env.PATH ?? ''}`,
            MAESTRO_STUB_LOG: workspace.stubLogPath,
            IOS_SIMULATOR_UDID: iosUdid,
          },
          encoding: 'utf8',
        });
        expect(result.status).not.toBe(0);
        expect(existsSync(workspace.stubLogPath)).toBe(false);
      } finally {
        rmSync(workspace.workspaceDir, { recursive: true, force: true });
      }
    });

    it('keeps the Android SDK visible for Android runs', () => {
      const log = runWithAndroidEnv('run-maestro-visual-regression.sh', ['android'], 'android');
      expect(log.some((line) => line.includes('ANDROID_HOME=/android/sdk'))).toBe(true);
    });
  });

  describe('select-ios-maestro-simulator-ci.sh (stub simctl)', () => {
    const runtimeKey = (version: string) => `com.apple.CoreSimulator.SimRuntime.iOS-${version.replaceAll('.', '-')}`;

    // Entries keep their order, because simctl does not sort the runtimes in its JSON output.
    const selectFrom = (runtimes: [version: string, devices: [name: string, udid: string][]][]) => {
      const workspaceDir = mkdtempSync(path.join(tmpdir(), 'maestro-sim-'));
      try {
        const devices = Object.fromEntries(
          runtimes.map(([version, entries]) => [
            runtimeKey(version),
            entries.map(([name, udid]) => ({ name, udid, isAvailable: true })),
          ]),
        );
        writeFileSync(path.join(workspaceDir, 'devices.json'), JSON.stringify({ devices }));
        writeFileSync(path.join(workspaceDir, 'xcrun'), `#!/usr/bin/env sh\ncat "${workspaceDir}/devices.json"\n`);
        chmodSync(path.join(workspaceDir, 'xcrun'), 0o755);
        const githubEnv = path.join(workspaceDir, 'github-env');
        writeFileSync(githubEnv, '');
        const result = spawnSync('bash', [path.join(rootDir, 'scripts', 'select-ios-maestro-simulator-ci.sh')], {
          env: { ...process.env, GITHUB_ENV: githubEnv, PATH: `${workspaceDir}:${process.env.PATH ?? ''}` },
          encoding: 'utf8',
        });
        return { status: result.status, githubEnv: readFileSync(githubEnv, 'utf8'), stdout: result.stdout };
      } finally {
        rmSync(workspaceDir, { recursive: true, force: true });
      }
    };

    it('picks the oldest iOS runtime whatever order simctl lists the runtimes in', () => {
      const result = selectFrom([
        ['26.5', [['iPhone 17 Pro', 'UDID-26-5']]],
        ['26.2', [['iPhone 17 Pro', 'UDID-26-2']]],
        ['26.4', [['iPhone 17 Pro', 'UDID-26-4']]],
      ]);
      expect(result.status).toBe(0);
      expect(result.githubEnv).toBe('IOS_SIMULATOR_UDID=UDID-26-2\n');
      expect(result.stdout).toContain('iOS 26.2');
    });

    it('compares runtime versions as numbers', () => {
      const result = selectFrom([
        ['26.10', [['iPhone 17 Pro', 'UDID-26-10']]],
        ['26.9', [['iPhone 17 Pro', 'UDID-26-9']]],
      ]);
      expect(result.githubEnv).toBe('IOS_SIMULATOR_UDID=UDID-26-9\n');
    });

    it('prefers iPhone 17 Pro over an iPhone 16 Pro on an older runtime', () => {
      const result = selectFrom([
        ['18.6', [['iPhone 16 Pro', 'UDID-16-PRO']]],
        ['26.2', [['iPhone 17 Pro', 'UDID-17-PRO']]],
      ]);
      expect(result.githubEnv).toBe('IOS_SIMULATOR_UDID=UDID-17-PRO\n');
    });

    it('fails when no Pro-class simulator is available', () => {
      const result = selectFrom([['26.2', [['iPhone 17', 'UDID-17']]]]);
      expect(result.status).toBe(1);
      expect(result.githubEnv).toBe('');
    });
  });
});

describe('iOS Maestro installer', () => {
  const readScript = (name: string) => readFileSync(path.join(rootDir, 'scripts', name), 'utf8');
  const readInstallerScript = () => readScript('install-ios-maestro-example-app-ci.sh');

  const buildStrictXcrunStub = (
    hooks: { before?: string; boot?: string; bootstatus?: string; install?: string } = {},
  ) =>
    [
      '#!/bin/sh',
      hooks.before ?? '',
      'if [ "$#" -eq 3 ] && [ "$1" = simctl ] && [ "$2" = boot ] && [ "$3" = "$IOS_SIMULATOR_UDID" ]; then',
      hooks.boot ?? '',
      '  exit 0',
      'fi',
      'if [ "$#" -eq 4 ] && [ "$1" = simctl ] && [ "$2" = bootstatus ] && [ "$3" = "$IOS_SIMULATOR_UDID" ] && [ "$4" = -b ]; then',
      hooks.bootstatus ?? '',
      '  exit 0',
      'fi',
      'if [ "$#" -eq 4 ] && [ "$1" = simctl ] && [ "$2" = install ] && [ "$3" = "$IOS_SIMULATOR_UDID" ] && [ "$4" = App.app ]; then',
      hooks.install ?? '',
      '  exit 0',
      'fi',
      'echo "unexpected xcrun args: $*" >&2',
      'exit 99',
      '',
    ]
      .filter((line) => line !== '')
      .join('\n') + '\n';

  const setupInstallerWorkspace = (options: { xcrun?: string; stubs?: Record<string, string> } = {}) => {
    const workspace = createWorkspace();
    const { workspaceDir, stubBinDir, emptyHome } = workspace;
    mkdirSync(path.join(workspaceDir, 'App.app'));
    const installerTmpDir = path.join(workspaceDir, 'tmp');
    mkdirSync(installerTmpDir);
    writeFileSync(path.join(stubBinDir, 'xcodebuild'), '#!/bin/sh\nexit 0\n', { mode: 0o755 });
    writeFileSync(path.join(stubBinDir, 'xcrun'), options.xcrun ?? buildStrictXcrunStub(), { mode: 0o755 });
    for (const [name, content] of Object.entries(options.stubs ?? {})) {
      writeFileSync(path.join(stubBinDir, name), content, { mode: 0o755 });
    }
    return {
      workspaceDir,
      stubBinDir,
      emptyHome,
      installerTmpDir,
      env: {
        HOME: emptyHome,
        PATH: `${stubBinDir}:/usr/bin:/bin`,
        IOS_SIMULATOR_UDID: 'stub',
        TMPDIR: installerTmpDir,
      },
    };
  };

  // Intercept only the bootstatus log template so warmup_log and boot helper keep real mktemp.
  const mktempBootstatusStub = (targetCmd: string) => `#!/bin/sh
case "\${1:-}" in
  *bootstatus*) ${targetCmd} ;;
  *) exec /usr/bin/mktemp "$@" ;;
esac
`;

  const runIosVisualRegression = (
    workspaceDir: string,
    stubBinDir: string,
    emptyHome: string,
    extraEnv: Record<string, string>,
  ) =>
    spawnSync('sh', [path.join(workspaceDir, 'scripts', 'run-maestro-visual-regression.sh'), 'ios', 'assert'], {
      cwd: workspaceDir,
      env: {
        ...process.env,
        HOME: emptyHome,
        PATH: `${stubBinDir}:${process.env.PATH ?? ''}`,
        APP_ID: 'app.capgo.inappbrowser',
        ...extraEnv,
      },
      encoding: 'utf8',
    });

  const expectPrivateUniqueLogs = (recordPath: string, tmpDir: string) => {
    const logFiles = readFileSync(recordPath, 'utf8').trim().split('\n');
    expect(logFiles).toHaveLength(2);
    for (const logFile of logFiles) {
      expect(logFile).toStartWith('-rw-------');
    }
    // A predictable name could be planted as a symlink before the run.
    const names = logFiles.map((logFile) => logFile.split(' ').at(-1));
    expect(names[0]).not.toBe(names[1]);
    expect(readdirSync(tmpDir)).toEqual([]);
  };

  const assertLogOpenFailure = (
    result: ReturnType<typeof spawnSync>,
    workspaceDir: string,
    installerTmpDir: string,
    errorClass: string,
    forbiddenText: string,
  ) => {
    expect(result.status).toBe(1);
    expect(result.stderr).toContain('bootstatus wait helper failed to open log');
    expect(result.stderr).toContain('failed to open bootstatus log');
    expect(result.stderr).toContain(errorClass);
    expect(result.stderr).not.toContain('simctl bootstatus failed');
    expect(result.stderr).not.toContain(forbiddenText);
    expect(existsSync(path.join(workspaceDir, 'called-boot'))).toBe(true);
    expect(existsSync(path.join(workspaceDir, 'called-bootstatus'))).toBe(false);
    expect(existsSync(path.join(workspaceDir, 'called-install'))).toBe(false);
    expect(readdirSync(installerTmpDir)).toEqual([]);
  };

  // Run the installer from a file, because it finds its boot helper next to itself.
  const runInstaller = (installer: string, workspaceDir: string, env: Record<string, string>) => {
    copyTree(['scripts/boot-ios-simulator-if-needed-ci.sh'], workspaceDir);
    writeFileSync(path.join(workspaceDir, 'scripts', 'install.sh'), installer);
    return spawnSync('bash', ['scripts/install.sh', 'App.app'], { cwd: workspaceDir, env, encoding: 'utf8' });
  };

  it('does not hardcode /tmp/maestro- paths in the Maestro CI scripts', () => {
    for (const scriptName of [
      'install-ios-maestro-example-app-ci.sh',
      'start-ios-maestro-simulator-boot-ci.sh',
      'run-maestro-visual-regression.sh',
      'run-ios-maestro-deep-link-prevented.sh',
      'run-ios-maestro-multi-open-active-selection.sh',
    ]) {
      expect(readScript(scriptName)).not.toContain('/tmp/maestro-');
    }
  });

  for (const [bootstatus, expectedStatus] of [
    ['timeout', 0],
    ['23', 23],
    ['142', 142],
    ['SIGALRM', 142],
    ['0', 0],
  ] as const) {
    it(`handles simctl bootstatus ${bootstatus}`, () => {
      const { workspaceDir, installerTmpDir, env } = setupInstallerWorkspace({
        xcrun: buildStrictXcrunStub({
          bootstatus: `  for line in 1 2 3 4 5 6 7 8 9 10 11 12; do
    message="bootstatus $BOOTSTATUS line $line"
    if [ "$((line % 2))" -eq 0 ]; then
      echo "$message" >&2
    else
      echo "$message"
    fi
  done
  if [ "$BOOTSTATUS" = timeout ]; then exec sleep 2; fi
  if [ "$BOOTSTATUS" = SIGALRM ]; then kill -ALRM $$; fi
  exit "$BOOTSTATUS"`,
          install: '  touch installed',
        }),
      });
      try {
        // Shorten the real 75s deadline so it must interrupt the two-second bootstatus stub. The
        // other cases keep 75s, so that a slow runner cannot turn them into a timeout.
        const deadline = bootstatus === 'timeout' ? 1 : 75;
        const installer = readInstallerScript().replace(
          '75 xcrun simctl bootstatus',
          `${deadline} xcrun simctl bootstatus`,
        );
        const result = runInstaller(installer, workspaceDir, { ...env, BOOTSTATUS: bootstatus });
        expect(result.status).toBe(expectedStatus);
        expect(existsSync(path.join(workspaceDir, 'installed'))).toBe(expectedStatus === 0);
        expect(result.stdout.includes('capped at 1s')).toBe(bootstatus === 'timeout');
        expect(result.stdout.includes('capped at')).toBe(bootstatus === 'timeout');
        expect(readdirSync(installerTmpDir)).toEqual([]);
        if (expectedStatus === 0) {
          // The success summary prints the first and last lines of the log.
          expect(result.stdout).toContain(`bootstatus ${bootstatus} line 1\nbootstatus ${bootstatus} line 12\n`);
        }
        if (expectedStatus !== 0) {
          expect(result.stderr).toContain(`simctl bootstatus failed with status ${expectedStatus}`);
          const logTail = Array.from({ length: 10 }, (_, i) => `bootstatus ${bootstatus} line ${i + 3}\n`).join('');
          expect(result.stderr).toContain(logTail);
          expect(result.stderr).not.toContain(`bootstatus ${bootstatus} line 2\n`);
        }
      } finally {
        rmSync(workspaceDir, { recursive: true, force: true });
      }
    });
  }

  it('reports a python3 startup failure without blaming bootstatus', () => {
    const { workspaceDir, installerTmpDir, env } = setupInstallerWorkspace({
      xcrun: '#!/bin/sh\ntouch "called-$2"\n',
      stubs: { python3: '#!/bin/sh\nexit 127\n' },
    });
    try {
      const result = runInstaller(readInstallerScript(), workspaceDir, env);
      expect(result.status).toBe(127);
      expect(result.stderr).toContain('python3 failed to start with status 127');
      expect(result.stderr).not.toContain('simctl bootstatus failed');
      expect(existsSync(path.join(workspaceDir, 'called-boot'))).toBe(true);
      expect(existsSync(path.join(workspaceDir, 'called-install'))).toBe(false);
      expect(readdirSync(installerTmpDir)).toEqual([]);
    } finally {
      rmSync(workspaceDir, { recursive: true, force: true });
    }
  });

  it('reports a wait helper xcrun launch failure without blaming bootstatus', () => {
    const { workspaceDir, installerTmpDir, env } = setupInstallerWorkspace({
      xcrun: '#!/bin/sh\ntouch "called-$2"\n',
    });
    try {
      const script = readInstallerScript();
      const launched = '75 xcrun simctl bootstatus';
      expect(script).toContain(launched);
      // A path without a fallback in PATH keeps the real xcrun out of this test.
      const installer = script.replace(launched, '75 ./missing-xcrun simctl bootstatus');
      const result = runInstaller(installer, workspaceDir, env);
      expect(result.status).toBe(1);
      expect(result.stderr).not.toContain('simctl bootstatus failed');
      expect(result.stderr).toContain('bootstatus wait helper failed with status 1');
      expect(result.stderr).toContain('FileNotFoundError');
      expect(existsSync(path.join(workspaceDir, 'called-boot'))).toBe(true);
      expect(existsSync(path.join(workspaceDir, 'called-bootstatus'))).toBe(false);
      expect(existsSync(path.join(workspaceDir, 'called-install'))).toBe(false);
      expect(readdirSync(installerTmpDir)).toEqual([]);
    } finally {
      rmSync(workspaceDir, { recursive: true, force: true });
    }
  });

  it('reports a wait helper log open failure without blaming bootstatus', () => {
    const { workspaceDir, installerTmpDir, env } = setupInstallerWorkspace({
      xcrun: '#!/bin/sh\ntouch "called-$2"\n',
      stubs: { mktemp: mktempBootstatusStub('echo ./missing-dir/bootstatus.log') },
    });
    try {
      const result = runInstaller(readInstallerScript(), workspaceDir, env);
      assertLogOpenFailure(result, workspaceDir, installerTmpDir, 'FileNotFoundError', 'tail:');
    } finally {
      rmSync(workspaceDir, { recursive: true, force: true });
    }
  });

  it('reports a wait helper log open failure without tailing an existing file', () => {
    if (typeof process.getuid === 'function' && process.getuid() === 0) {
      return;
    }
    const { workspaceDir, installerTmpDir, env } = setupInstallerWorkspace({
      xcrun: '#!/bin/sh\ntouch "called-$2"\n',
      stubs: { mktemp: mktempBootstatusStub('printf \'%s\\n\' "$STALE_BOOTSTATUS_LOG"') },
    });
    const staleLog = path.join(workspaceDir, 'stale-bootstatus.log');
    try {
      writeFileSync(staleLog, 'stale bootstatus line\n');
      chmodSync(staleLog, 0o444);
      const result = runInstaller(readInstallerScript(), workspaceDir, {
        ...env,
        STALE_BOOTSTATUS_LOG: staleLog,
      });
      assertLogOpenFailure(result, workspaceDir, installerTmpDir, 'PermissionError', 'stale bootstatus line');
    } finally {
      if (existsSync(staleLog)) {
        chmodSync(staleLog, 0o644);
      }
      rmSync(workspaceDir, { recursive: true, force: true });
    }
  });

  for (const output of [
    '',
    'unexpected',
    '0\nextra',
    '23\nextra',
    'extra\nSimulator bootstatus capped at 75s; continuing for Maestro.',
    'Simulator bootstatus capped at 75s; continuing for Maestro.\nextra',
    'log-open-failed\nextra',
    '-1',
    '00',
    '256',
  ]) {
    it(`reports unexpected wait helper output ${JSON.stringify(output)} as a helper failure`, () => {
      const { workspaceDir, installerTmpDir, env } = setupInstallerWorkspace({
        xcrun: '#!/bin/sh\ntouch "called-$2"\n',
        // The startup check passes two arguments; the wait helper passes more.
        stubs: { python3: '#!/bin/sh\n[ "$#" -gt 2 ] || exit 0\nprintf "%s\\n" "$HELPER_OUTPUT"\n' },
      });
      try {
        const result = runInstaller(readInstallerScript(), workspaceDir, { ...env, HELPER_OUTPUT: output });
        expect(result.stderr).not.toContain('simctl bootstatus failed');
        expect(result.stderr).toContain(`bootstatus wait helper failed with unexpected output: ${output}\n`);
        expect(result.status).toBe(1);
        expect(existsSync(path.join(workspaceDir, 'called-install'))).toBe(false);
        expect(readdirSync(installerTmpDir)).toEqual([]);
      } finally {
        rmSync(workspaceDir, { recursive: true, force: true });
      }
    });
  }

  it('shows the log tail when the wait helper is killed', () => {
    const { workspaceDir, installerTmpDir, env } = setupInstallerWorkspace({
      xcrun: buildStrictXcrunStub({
        boot: '  touch called-boot',
        bootstatus:
          '  touch called-bootstatus\n  for line in 1 2 3 4 5 6 7 8 9 10 11 12; do echo "bootstatus line $line"; done\n  kill -KILL "$PPID"',
        install: '  touch called-install',
      }),
    });
    try {
      const result = runInstaller(readInstallerScript(), workspaceDir, env);
      expect(result.status).toBe(137);
      expect(result.stderr).toContain('bootstatus wait helper failed with status 137');
      expect(result.stderr).not.toContain('simctl bootstatus failed');
      const logTail = Array.from({ length: 10 }, (_, i) => `bootstatus line ${i + 3}\n`).join('');
      expect(result.stderr).toContain(logTail);
      expect(result.stderr).not.toContain('bootstatus line 2\n');
      expect(readdirSync(installerTmpDir)).toEqual([]);
      expect(existsSync(path.join(workspaceDir, 'called-install'))).toBe(false);
    } finally {
      rmSync(workspaceDir, { recursive: true, force: true });
    }
  });

  it('does not boot the simulator again after the early boot step', () => {
    const { workspaceDir, env } = setupInstallerWorkspace({
      xcrun: buildStrictXcrunStub({ before: 'echo "$*" >> simctl-calls' }),
    });
    try {
      const githubEnv = path.join(workspaceDir, 'github-env');
      writeFileSync(githubEnv, '');
      const baseEnv = { ...env, GITHUB_ENV: githubEnv };
      // Let the real early boot step write GITHUB_ENV, so both scripts must agree on the variable.
      copyTree(['scripts/boot-ios-simulator-if-needed-ci.sh'], workspaceDir);
      writeFileSync(
        path.join(workspaceDir, 'scripts', 'start-boot.sh'),
        readScript('start-ios-maestro-simulator-boot-ci.sh'),
      );
      const earlyBoot = spawnSync('bash', ['scripts/start-boot.sh'], {
        cwd: workspaceDir,
        env: baseEnv,
        encoding: 'utf8',
      });
      expect(earlyBoot.status).toBe(0);
      expect(readFileSync(githubEnv, 'utf8')).toBe('MAESTRO_IOS_EARLY_BOOT_UDID=stub\n');
      const exportedEnv = Object.fromEntries(
        readFileSync(githubEnv, 'utf8')
          .trim()
          .split('\n')
          .filter(Boolean)
          .map((line) => {
            const idx = line.indexOf('=');
            return [line.slice(0, idx), line.slice(idx + 1)];
          }),
      );
      const envAfterEarlyBoot = { ...baseEnv, ...exportedEnv };
      const secondEarlyBoot = spawnSync('bash', ['scripts/start-boot.sh'], {
        cwd: workspaceDir,
        env: envAfterEarlyBoot,
        encoding: 'utf8',
      });
      expect(secondEarlyBoot.status).toBe(0);
      expect(secondEarlyBoot.stdout).toContain('Simulator boot already started for stub');
      const result = runInstaller(readInstallerScript(), workspaceDir, envAfterEarlyBoot);
      expect(result.status).toBe(0);
      expect(result.stdout).toContain('simctl boot (already started)');
      expect(readFileSync(path.join(workspaceDir, 'simctl-calls'), 'utf8')).toBe(
        'simctl boot stub\nsimctl bootstatus stub -b\nsimctl install stub App.app\n',
      );
    } finally {
      rmSync(workspaceDir, { recursive: true, force: true });
    }
  });

  it('boots the selected simulator when the early boot step booted another one', () => {
    const { workspaceDir, env } = setupInstallerWorkspace({
      xcrun: buildStrictXcrunStub({ before: 'echo "$*" >> simctl-calls' }),
    });
    try {
      const mismatchedEnv = { ...env, MAESTRO_IOS_EARLY_BOOT_UDID: 'other-simulator' };
      const result = runInstaller(readInstallerScript(), workspaceDir, mismatchedEnv);
      const simctlCalls = readFileSync(path.join(workspaceDir, 'simctl-calls'), 'utf8').trim().split('\n');
      expect(simctlCalls).toEqual(['simctl boot stub', 'simctl bootstatus stub -b', 'simctl install stub App.app']);
      expect(result.stdout).not.toContain('already started');
      expect(result.status).toBe(0);
    } finally {
      rmSync(workspaceDir, { recursive: true, force: true });
    }
  });

  it('writes the bootstatus log to a new private file on every run', () => {
    const { workspaceDir, installerTmpDir, env } = setupInstallerWorkspace({
      xcrun: buildStrictXcrunStub({ bootstatus: '  ls -l "$TMPDIR" | grep bootstatus >> log-files' }),
    });
    try {
      const script = readInstallerScript();
      for (let run = 0; run < 2; run += 1) {
        const result = runInstaller(script, workspaceDir, env);
        expect(result.status).toBe(0);
      }
      expectPrivateUniqueLogs(path.join(workspaceDir, 'log-files'), installerTmpDir);
    } finally {
      rmSync(workspaceDir, { recursive: true, force: true });
    }
  });

  it('exports the private warm-up log via GITHUB_ENV and prints it in run-maestro-visual-regression.sh', async () => {
    const { workspaceDir, stubBinDir, emptyHome, installerTmpDir, env } = setupInstallerWorkspace();
    try {
      const runTmpDir = path.join(workspaceDir, 'run-tmp');
      mkdirSync(runTmpDir);
      const githubEnv = path.join(workspaceDir, 'github-env');
      writeFileSync(githubEnv, '');
      const installResult = runInstaller(readInstallerScript(), workspaceDir, { ...env, GITHUB_ENV: githubEnv });
      expect(installResult.status).toBe(0);
      const envLines = readFileSync(githubEnv, 'utf8').trim().split('\n');
      const warmupLine = envLines.find((line) => line.startsWith('MAESTRO_IOS_WARMUP_LOG='));
      expect(warmupLine).toBeDefined();
      const warmupLogPath = warmupLine!.slice('MAESTRO_IOS_WARMUP_LOG='.length);
      expect(path.dirname(warmupLogPath)).toBe(installerTmpDir);
      expect(statSync(warmupLogPath).mode & 0o777).toBe(0o600);

      // The warm-up runs in a background subshell; wait briefly for it to flush.
      let warmupContent = '';
      for (let attempt = 0; attempt < 80; attempt += 1) {
        warmupContent = readFileSync(warmupLogPath, 'utf8');
        if (warmupContent.includes('warm-up xcodebuild took')) {
          break;
        }
        await new Promise((resolve) => setTimeout(resolve, 25));
      }
      expect(warmupContent).toContain('warm-up xcodebuild took');

      writeFileSync(
        path.join(stubBinDir, 'maestro'),
        `#!/usr/bin/env sh
prev=""
for arg in "$@"; do
  if [ "$prev" = "--debug-output" ]; then
    mkdir -p "$arg/.maestro/tests/run"
    printf '%s\\n' "2026-01-01 Selected device stub" > "$arg/.maestro/tests/run/maestro.log"
  fi
  prev="$arg"
done
exit 0
`,
        { mode: 0o755 },
      );
      writeFileSync(baselinePath(workspaceDir, 'ios'), Buffer.alloc(600, 1));
      const vrResult = runIosVisualRegression(workspaceDir, stubBinDir, emptyHome, {
        MAESTRO_IOS_WARMUP_LOG: warmupLogPath,
        TMPDIR: runTmpDir,
      });
      expect(vrResult.status).toBe(0);
      expect(vrResult.stdout).toContain('warm-up xcodebuild took');
      expect(readdirSync(runTmpDir)).toEqual([]);

      // Reject a symlink passed through MAESTRO_IOS_WARMUP_LOG.
      const symlinkTarget = path.join(workspaceDir, 'secret-target');
      const symlinkPath = path.join(workspaceDir, 'warmup-symlink');
      writeFileSync(symlinkTarget, 'SECRET_SYMLINK_CONTENT\n');
      symlinkSync(symlinkTarget, symlinkPath);
      const symlinkResult = runIosVisualRegression(workspaceDir, stubBinDir, emptyHome, {
        MAESTRO_IOS_WARMUP_LOG: symlinkPath,
        TMPDIR: runTmpDir,
      });
      expect(symlinkResult.status).toBe(0);
      expect(symlinkResult.stdout).not.toContain('SECRET_SYMLINK_CONTENT');
      expect(readdirSync(runTmpDir)).toEqual([]);
    } finally {
      rmSync(workspaceDir, { recursive: true, force: true });
    }
  });

  it('uses a private temp directory for run-maestro-visual-regression.sh and cleans it up', () => {
    const { workspaceDir, stubBinDir, emptyHome } = createWorkspace();
    try {
      const recordPath = path.join(workspaceDir, 'debug-dir-record');
      writeFileSync(
        path.join(stubBinDir, 'maestro'),
        `#!/usr/bin/env sh
prev=""
for arg in "$@"; do
  if [ "$prev" = "--debug-output" ]; then
    parent="$(dirname "$arg")"
    printf '%s\\n' "$parent" > "$RECORD_PATH"
    ls -ld "$parent" >> "$RECORD_PATH"
  fi
  prev="$arg"
done
exit 0
`,
        { mode: 0o755 },
      );
      writeFileSync(baselinePath(workspaceDir, 'ios'), Buffer.alloc(600, 1));
      const runTmpDir = path.join(workspaceDir, 'run-tmp');
      mkdirSync(runTmpDir);
      const result = runIosVisualRegression(workspaceDir, stubBinDir, emptyHome, {
        TMPDIR: runTmpDir,
        RECORD_PATH: recordPath,
      });
      expect(result.status).toBe(0);
      const [parentDir, lsLine] = readFileSync(recordPath, 'utf8').trim().split('\n');
      expect(path.dirname(parentDir)).toBe(runTmpDir);
      expect(lsLine).toStartWith('drwx------');
      expect(readdirSync(runTmpDir)).toEqual([]);
    } finally {
      rmSync(workspaceDir, { recursive: true, force: true });
    }
  });

  it('uses a new private temp log file for run-ios-maestro-deep-link-prevented.sh and cleans it up', () => {
    const { workspaceDir, emptyHome } = createWorkspace();
    try {
      copyTree(['scripts/run-ios-maestro-deep-link-prevented.sh'], workspaceDir);
      const provisioned = path.join(emptyHome, '.maestro', 'bin', 'maestro');
      mkdirSync(path.dirname(provisioned), { recursive: true });
      const recordPath = path.join(workspaceDir, 'deep-link-log-files');
      writeFileSync(
        provisioned,
        '#!/usr/bin/env sh\nls -l "$TMPDIR" | grep maestro-ios-deep-link >> "$RECORD_PATH"\nexit 0\n',
        { mode: 0o755 },
      );
      const runTmpDir = path.join(workspaceDir, 'run-tmp');
      mkdirSync(runTmpDir);
      for (let run = 0; run < 2; run += 1) {
        const result = spawnSync('sh', [path.join('scripts', 'run-ios-maestro-deep-link-prevented.sh')], {
          cwd: workspaceDir,
          env: {
            ...process.env,
            HOME: emptyHome,
            PATH: '/usr/bin:/bin',
            IOS_SIMULATOR_UDID: 'stub',
            TMPDIR: runTmpDir,
            RECORD_PATH: recordPath,
          },
          encoding: 'utf8',
        });
        expect(result.status).toBe(0);
      }
      expectPrivateUniqueLogs(recordPath, runTmpDir);
    } finally {
      rmSync(workspaceDir, { recursive: true, force: true });
    }
  });

  for (const [scriptName, args] of [
    ['run-maestro-visual-regression.sh', ['ios', 'assert']],
    ['run-ios-maestro-deep-link-prevented.sh', []],
  ] as const) {
    for (const maestroStatus of [0, 7]) {
      it(`keeps Maestro exit status ${maestroStatus} in ${scriptName} even when cleanup fails`, () => {
        const { workspaceDir, emptyHome, installerTmpDir, env } = setupInstallerWorkspace({
          stubs: {
            rm: `#!/bin/sh
[ -n "\${FAIL_CLEANUP:-}" ] || exec /bin/rm "$@"
echo "rm: Directory not empty" >&2
exit 1
`,
          },
        });
        try {
          copyTree([`scripts/${scriptName}`], workspaceDir);
          writeFileSync(baselinePath(workspaceDir, 'ios'), Buffer.alloc(600, 1));
          const maestroDir = path.join(emptyHome, '.maestro', 'bin');
          mkdirSync(maestroDir, { recursive: true });
          writeFileSync(path.join(maestroDir, 'maestro'), `#!/bin/sh\nexit ${maestroStatus}\n`, { mode: 0o755 });
          const run = (extraEnv: Record<string, string>) =>
            spawnSync('sh', [`scripts/${scriptName}`, ...args], {
              cwd: workspaceDir,
              env: { ...env, ...extraEnv },
              encoding: 'utf8',
            });

          expect(run({}).status).toBe(maestroStatus);
          expect(readdirSync(installerTmpDir)).toEqual([]);

          const failedCleanup = run({ FAIL_CLEANUP: '1' });
          expect(failedCleanup.stderr).toContain('rm: Directory not empty');
          expect(readdirSync(installerTmpDir)).toHaveLength(1);
          expect(failedCleanup.status).toBe(maestroStatus);
        } finally {
          rmSync(workspaceDir, { recursive: true, force: true });
        }
      });
    }
  }
});
