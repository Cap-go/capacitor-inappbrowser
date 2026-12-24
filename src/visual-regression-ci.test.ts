import { describe, expect, it } from 'bun:test';
import { spawnSync } from 'node:child_process';
import {
  chmodSync,
  copyFileSync,
  existsSync,
  mkdirSync,
  mkdtempSync,
  readFileSync,
  rmSync,
  statSync,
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
for arg in "$@"; do
  case "$arg" in
    *visual-regression-record.yaml*) printf '%s\\n' RECORD_FLOW >> "$log" ;;
    *visual-regression-assert.yaml*) printf '%s\\n' ASSERT_FLOW >> "$log" ;;
  esac
done
exit 0
`,
  );
  chmodSync(stubMaestro, 0o755);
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
});

describe('iOS Maestro installer', () => {
  for (const [bootstatus, expectedStatus, stallWaiter = false] of [
    ['timeout', 0],
    ['timeout', 0, true],
    ['closed-channel', 1],
    ['23', 23, true],
    ['137', 137, true],
    ['SIGKILL', 137, true],
    ['23', 23],
    ['142', 142],
    ['SIGALRM', 142],
    ['0', 0],
  ] as const) {
    it(`handles simctl bootstatus ${bootstatus}${stallWaiter ? ' with a stalled waiter' : ''}`, () => {
      const { workspaceDir, stubBinDir, emptyHome } = createWorkspace();
      try {
        mkdirSync(path.join(workspaceDir, 'App.app'));
        writeFileSync(path.join(stubBinDir, 'xcodebuild'), '#!/bin/sh\nexit 0\n', { mode: 0o755 });
        writeFileSync(
          path.join(stubBinDir, 'xcrun'),
          `#!/bin/bash
case "$2" in
  bootstatus)
    for line in 1 2 3 4 5 6 7 8 9 10 11 12; do
      message="bootstatus $BOOTSTATUS line $line"
      if [ "$((line % 2))" -eq 0 ]; then
        echo "$message" >&2
      else
        echo "$message"
      fi
    done
    if [ "$BOOTSTATUS" = closed-channel ]; then
      # Terminate the reporter after it has published the command PID.
      sleep 0.1
      kill -KILL "$PPID"
      exit 0
    fi
    if [ "$STALL_WAITER" = 1 ]; then
      # Deschedule the immediate waiter until bootstatus exits. Closing fd 3
      # resumes it even if the deadline kills the stub.
      waiter=$PPID
      exec 3> >(
        cat >/dev/null
        if [ "$BOOTSTATUS" != timeout ]; then sleep 0.6; fi
        kill -CONT "$waiter"
      )
      kill -STOP "$waiter"
      # Exit before the deadline, but hold the status until after it.
      if [ "$BOOTSTATUS" != timeout ]; then sleep 0.8; fi
    fi
    if [ "$BOOTSTATUS" = timeout ]; then
      echo $$ > bootstatus.pid
      sleep 5 3>&- &
      echo $! > descendant.pid
      exec sleep 2
    fi
    if [ "$BOOTSTATUS" = SIGALRM ]; then kill -ALRM $$; fi
    if [ "$BOOTSTATUS" = SIGKILL ]; then kill -KILL $$; fi
    exit "$BOOTSTATUS" ;;
  install) touch installed ;;
esac
`,
          { mode: 0o755 },
        );
        // Keep the installer's CI logs inside this test's workspace.
        const script = readFileSync(path.join(rootDir, 'scripts/install-ios-maestro-example-app-ci.sh'), 'utf8');
        // Shorten the real 75s deadline so it must interrupt the two-second bootstatus stub.
        const installer = script
          .replace('75 xcrun simctl bootstatus', '1 xcrun simctl bootstatus')
          .replaceAll('/tmp/maestro-ios-', './maestro-ios-');
        const result = spawnSync('bash', ['-c', installer, 'install', 'App.app'], {
          cwd: workspaceDir,
          env: {
            HOME: emptyHome,
            PATH: `${stubBinDir}:/usr/bin:/bin`,
            IOS_SIMULATOR_UDID: 'stub',
            BOOTSTATUS: bootstatus,
            STALL_WAITER: stallWaiter ? '1' : '0',
          },
          encoding: 'utf8',
        });
        expect(result.status).toBe(expectedStatus);
        expect(existsSync(path.join(workspaceDir, 'installed'))).toBe(expectedStatus === 0);
        expect(result.stdout.includes('capped at 1s')).toBe(bootstatus === 'timeout');
        expect(result.stderr).not.toContain('Broken pipe');
        if (bootstatus === 'timeout') {
          const started = statSync(path.join(workspaceDir, 'bootstatus.pid')).mtimeMs;
          const elapsed = statSync(path.join(workspaceDir, 'installed')).mtimeMs - started;
          expect(elapsed).toBeGreaterThanOrEqual(900);
          expect(elapsed).toBeLessThan(2000);
          for (const file of ['bootstatus.pid', 'descendant.pid']) {
            const pid = readFileSync(path.join(workspaceDir, file), 'utf8').trim();
            const state = spawnSync('ps', ['-o', 'stat=', '-p', pid], { encoding: 'utf8' });
            // An orphaned descendant may still be awaiting reaping by init.
            expect(state.stdout.trim()).toMatch(/^(Z.*)?$/);
          }
        }
        if (expectedStatus !== 0) {
          expect(result.stderr).toContain(`simctl bootstatus failed with status ${expectedStatus}`);
          const logTail = Array.from({ length: 10 }, (_, i) => `bootstatus ${bootstatus} line ${i + 3}\n`).join('');
          expect(result.stderr).toContain(logTail);
          expect(result.stderr).toContain(`bootstatus ${bootstatus} line 3\n`);
          expect(result.stderr).toContain(`bootstatus ${bootstatus} line 12\n`);
          expect(result.stderr).not.toContain(`bootstatus ${bootstatus} line 2\n`);
        }
      } finally {
        rmSync(workspaceDir, { recursive: true, force: true });
      }
    });
  }
});
