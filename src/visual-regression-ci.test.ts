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
printf '%s\\n' "android-env:$(env | grep -E '^ANDROID(_HOME|_SDK_ROOT|_SDK_HOME|_SDK)?=' | tr '\\n' ' ')" >> "$log"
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
        copyTree(['scripts/run-ios-maestro-deep-link-prevented.sh'], workspace.workspaceDir);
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
    ]) {
      const content = readFileSync(path.join(rootDir, 'scripts', scriptName), 'utf8');
      expect(content).not.toContain('/tmp/maestro-');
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
      const { workspaceDir, stubBinDir, emptyHome } = createWorkspace();
      try {
        mkdirSync(path.join(workspaceDir, 'App.app'));
        writeFileSync(path.join(stubBinDir, 'xcodebuild'), '#!/bin/sh\nexit 0\n', { mode: 0o755 });
        writeFileSync(
          path.join(stubBinDir, 'xcrun'),
          `#!/bin/sh
if [ "$#" -eq 3 ] && [ "$1" = simctl ] && [ "$2" = boot ] && [ "$3" = "$IOS_SIMULATOR_UDID" ]; then
  exit 0
fi
if [ "$#" -eq 4 ] && [ "$1" = simctl ] && [ "$2" = bootstatus ] && [ "$3" = "$IOS_SIMULATOR_UDID" ] && [ "$4" = -b ]; then
  for line in 1 2 3 4 5 6 7 8 9 10 11 12; do
    message="bootstatus $BOOTSTATUS line $line"
    if [ "$((line % 2))" -eq 0 ]; then
      echo "$message" >&2
    else
      echo "$message"
    fi
  done
  if [ "$BOOTSTATUS" = timeout ]; then exec sleep 2; fi
  if [ "$BOOTSTATUS" = SIGALRM ]; then kill -ALRM $$; fi
  exit "$BOOTSTATUS"
fi
if [ "$#" -eq 4 ] && [ "$1" = simctl ] && [ "$2" = install ] && [ "$3" = "$IOS_SIMULATOR_UDID" ] && [ "$4" = App.app ]; then
  touch installed
  exit 0
fi
echo "unexpected xcrun args: $*" >&2
exit 99
`,
          { mode: 0o755 },
        );
        const installerTmpDir = path.join(workspaceDir, 'tmp');
        mkdirSync(installerTmpDir);
        const script = readFileSync(path.join(rootDir, 'scripts/install-ios-maestro-example-app-ci.sh'), 'utf8');
        // Shorten the real 75s deadline so it must interrupt the two-second bootstatus stub. The
        // other cases keep 75s, so that a slow runner cannot turn them into a timeout.
        const deadline = bootstatus === 'timeout' ? 1 : 75;
        const installer = script.replace('75 xcrun simctl bootstatus', `${deadline} xcrun simctl bootstatus`);
        const result = runInstaller(installer, workspaceDir, {
          HOME: emptyHome,
          PATH: `${stubBinDir}:/usr/bin:/bin`,
          IOS_SIMULATOR_UDID: 'stub',
          BOOTSTATUS: bootstatus,
          TMPDIR: installerTmpDir,
        });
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
    const { workspaceDir, stubBinDir, emptyHome } = createWorkspace();
    try {
      mkdirSync(path.join(workspaceDir, 'App.app'));
      writeFileSync(path.join(stubBinDir, 'xcodebuild'), '#!/bin/sh\nexit 0\n', { mode: 0o755 });
      writeFileSync(path.join(stubBinDir, 'xcrun'), '#!/bin/sh\ntouch "called-$2"\n', { mode: 0o755 });
      writeFileSync(path.join(stubBinDir, 'python3'), '#!/bin/sh\nexit 127\n', { mode: 0o755 });
      const script = readFileSync(path.join(rootDir, 'scripts/install-ios-maestro-example-app-ci.sh'), 'utf8');
      const installerTmpDir = path.join(workspaceDir, 'tmp');
      mkdirSync(installerTmpDir);
      const result = runInstaller(script, workspaceDir, {
        HOME: emptyHome,
        PATH: `${stubBinDir}:/usr/bin:/bin`,
        IOS_SIMULATOR_UDID: 'stub',
        TMPDIR: installerTmpDir,
      });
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
    const { workspaceDir, stubBinDir, emptyHome } = createWorkspace();
    try {
      mkdirSync(path.join(workspaceDir, 'App.app'));
      writeFileSync(path.join(stubBinDir, 'xcodebuild'), '#!/bin/sh\nexit 0\n', { mode: 0o755 });
      writeFileSync(path.join(stubBinDir, 'xcrun'), '#!/bin/sh\ntouch "called-$2"\n', { mode: 0o755 });
      const script = readFileSync(path.join(rootDir, 'scripts/install-ios-maestro-example-app-ci.sh'), 'utf8');
      const launched = '75 xcrun simctl bootstatus';
      expect(script).toContain(launched);
      // A path without a fallback in PATH keeps the real xcrun out of this test.
      const installer = script.replace(launched, '75 ./missing-xcrun simctl bootstatus');
      const installerTmpDir = path.join(workspaceDir, 'tmp');
      mkdirSync(installerTmpDir);
      const result = runInstaller(installer, workspaceDir, {
        HOME: emptyHome,
        PATH: `${stubBinDir}:/usr/bin:/bin`,
        IOS_SIMULATOR_UDID: 'stub',
        TMPDIR: installerTmpDir,
      });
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
    const { workspaceDir, stubBinDir, emptyHome } = createWorkspace();
    try {
      mkdirSync(path.join(workspaceDir, 'App.app'));
      writeFileSync(path.join(stubBinDir, 'xcodebuild'), '#!/bin/sh\nexit 0\n', { mode: 0o755 });
      writeFileSync(path.join(stubBinDir, 'xcrun'), '#!/bin/sh\ntouch "called-$2"\n', { mode: 0o755 });
      // Intercept only the bootstatus log template so warmup_log and boot helper keep real mktemp.
      writeFileSync(
        path.join(stubBinDir, 'mktemp'),
        `#!/bin/sh
case "\${1:-}" in
  *bootstatus*) echo ./missing-dir/bootstatus.log ;;
  *) exec /usr/bin/mktemp "$@" ;;
esac
`,
        { mode: 0o755 },
      );
      const script = readFileSync(path.join(rootDir, 'scripts/install-ios-maestro-example-app-ci.sh'), 'utf8');
      const installerTmpDir = path.join(workspaceDir, 'tmp');
      mkdirSync(installerTmpDir);
      const result = runInstaller(script, workspaceDir, {
        HOME: emptyHome,
        PATH: `${stubBinDir}:/usr/bin:/bin`,
        IOS_SIMULATOR_UDID: 'stub',
        TMPDIR: installerTmpDir,
      });
      expect(result.status).toBe(1);
      expect(result.stderr).toContain('bootstatus wait helper failed to open log');
      expect(result.stderr).toContain('failed to open bootstatus log');
      expect(result.stderr).toContain('FileNotFoundError');
      expect(result.stderr).not.toContain('simctl bootstatus failed');
      expect(result.stderr).not.toContain('tail:');
      expect(existsSync(path.join(workspaceDir, 'called-boot'))).toBe(true);
      expect(existsSync(path.join(workspaceDir, 'called-bootstatus'))).toBe(false);
      expect(existsSync(path.join(workspaceDir, 'called-install'))).toBe(false);
      expect(readdirSync(installerTmpDir)).toEqual([]);
    } finally {
      rmSync(workspaceDir, { recursive: true, force: true });
    }
  });

  it('reports a wait helper log open failure without tailing an existing file', () => {
    if (typeof process.getuid === 'function' && process.getuid() === 0) {
      return;
    }
    const { workspaceDir, stubBinDir, emptyHome } = createWorkspace();
    const staleLog = path.join(workspaceDir, 'stale-bootstatus.log');
    try {
      mkdirSync(path.join(workspaceDir, 'App.app'));
      writeFileSync(staleLog, 'stale bootstatus line\n');
      chmodSync(staleLog, 0o444);
      writeFileSync(path.join(stubBinDir, 'xcodebuild'), '#!/bin/sh\nexit 0\n', { mode: 0o755 });
      writeFileSync(path.join(stubBinDir, 'xcrun'), '#!/bin/sh\ntouch "called-$2"\n', { mode: 0o755 });
      writeFileSync(
        path.join(stubBinDir, 'mktemp'),
        `#!/bin/sh
case "\${1:-}" in
  *bootstatus*) printf '%s\\n' "$STALE_BOOTSTATUS_LOG" ;;
  *) exec /usr/bin/mktemp "$@" ;;
esac
`,
        { mode: 0o755 },
      );
      const script = readFileSync(path.join(rootDir, 'scripts/install-ios-maestro-example-app-ci.sh'), 'utf8');
      const installerTmpDir = path.join(workspaceDir, 'tmp');
      mkdirSync(installerTmpDir);
      const result = runInstaller(script, workspaceDir, {
        HOME: emptyHome,
        PATH: `${stubBinDir}:/usr/bin:/bin`,
        IOS_SIMULATOR_UDID: 'stub',
        TMPDIR: installerTmpDir,
        STALE_BOOTSTATUS_LOG: staleLog,
      });
      expect(result.status).toBe(1);
      expect(result.stderr).toContain('bootstatus wait helper failed to open log');
      expect(result.stderr).toContain('failed to open bootstatus log');
      expect(result.stderr).toContain('PermissionError');
      expect(result.stderr).not.toContain('simctl bootstatus failed');
      expect(result.stderr).not.toContain('stale bootstatus line');
      expect(existsSync(path.join(workspaceDir, 'called-boot'))).toBe(true);
      expect(existsSync(path.join(workspaceDir, 'called-bootstatus'))).toBe(false);
      expect(existsSync(path.join(workspaceDir, 'called-install'))).toBe(false);
      expect(readdirSync(installerTmpDir)).toEqual([]);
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
      const { workspaceDir, stubBinDir, emptyHome } = createWorkspace();
      try {
        mkdirSync(path.join(workspaceDir, 'App.app'));
        writeFileSync(path.join(stubBinDir, 'xcodebuild'), '#!/bin/sh\nexit 0\n', { mode: 0o755 });
        writeFileSync(path.join(stubBinDir, 'xcrun'), '#!/bin/sh\ntouch "called-$2"\n', { mode: 0o755 });
        // The startup check passes two arguments; the wait helper passes more.
        writeFileSync(
          path.join(stubBinDir, 'python3'),
          '#!/bin/sh\n[ "$#" -gt 2 ] || exit 0\nprintf "%s\\n" "$HELPER_OUTPUT"\n',
          { mode: 0o755 },
        );
        const script = readFileSync(path.join(rootDir, 'scripts/install-ios-maestro-example-app-ci.sh'), 'utf8');
        const installerTmpDir = path.join(workspaceDir, 'tmp');
        mkdirSync(installerTmpDir);
        const result = runInstaller(script, workspaceDir, {
          HOME: emptyHome,
          PATH: `${stubBinDir}:/usr/bin:/bin`,
          IOS_SIMULATOR_UDID: 'stub',
          TMPDIR: installerTmpDir,
          HELPER_OUTPUT: output,
        });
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
    const { workspaceDir, stubBinDir, emptyHome } = createWorkspace();
    try {
      mkdirSync(path.join(workspaceDir, 'App.app'));
      writeFileSync(path.join(stubBinDir, 'xcodebuild'), '#!/bin/sh\nexit 0\n', { mode: 0o755 });
      writeFileSync(
        path.join(stubBinDir, 'xcrun'),
        `#!/bin/sh
if [ "$#" -eq 3 ] && [ "$1" = simctl ] && [ "$2" = boot ] && [ "$3" = "$IOS_SIMULATOR_UDID" ]; then
  touch called-boot
  exit 0
fi
if [ "$#" -eq 4 ] && [ "$1" = simctl ] && [ "$2" = bootstatus ] && [ "$3" = "$IOS_SIMULATOR_UDID" ] && [ "$4" = -b ]; then
  touch called-bootstatus
  for line in 1 2 3 4 5 6 7 8 9 10 11 12; do echo "bootstatus line $line"; done
  kill -KILL "$PPID"
  exit 0
fi
if [ "$#" -eq 4 ] && [ "$1" = simctl ] && [ "$2" = install ] && [ "$3" = "$IOS_SIMULATOR_UDID" ] && [ "$4" = App.app ]; then
  touch called-install
  exit 0
fi
echo "unexpected xcrun args: $*" >&2
exit 99
`,
        { mode: 0o755 },
      );
      const script = readFileSync(path.join(rootDir, 'scripts/install-ios-maestro-example-app-ci.sh'), 'utf8');
      const installerTmpDir = path.join(workspaceDir, 'tmp');
      mkdirSync(installerTmpDir);
      const result = runInstaller(script, workspaceDir, {
        HOME: emptyHome,
        PATH: `${stubBinDir}:/usr/bin:/bin`,
        IOS_SIMULATOR_UDID: 'stub',
        TMPDIR: installerTmpDir,
      });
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
    const { workspaceDir, stubBinDir, emptyHome } = createWorkspace();
    try {
      mkdirSync(path.join(workspaceDir, 'App.app'));
      writeFileSync(path.join(stubBinDir, 'xcodebuild'), '#!/bin/sh\nexit 0\n', { mode: 0o755 });
      writeFileSync(
        path.join(stubBinDir, 'xcrun'),
        `#!/bin/sh
echo "$*" >> simctl-calls
if [ "$#" -eq 3 ] && [ "$1" = simctl ] && [ "$2" = boot ] && [ "$3" = "$IOS_SIMULATOR_UDID" ]; then
  exit 0
fi
if [ "$#" -eq 4 ] && [ "$1" = simctl ] && [ "$2" = bootstatus ] && [ "$3" = "$IOS_SIMULATOR_UDID" ] && [ "$4" = -b ]; then
  exit 0
fi
if [ "$#" -eq 4 ] && [ "$1" = simctl ] && [ "$2" = install ] && [ "$3" = "$IOS_SIMULATOR_UDID" ] && [ "$4" = App.app ]; then
  exit 0
fi
echo "unexpected xcrun args: $*" >&2
exit 99
`,
        { mode: 0o755 },
      );
      const githubEnv = path.join(workspaceDir, 'github-env');
      writeFileSync(githubEnv, '');
      const installerTmpDir = path.join(workspaceDir, 'tmp');
      mkdirSync(installerTmpDir);
      const baseEnv = {
        HOME: emptyHome,
        PATH: `${stubBinDir}:/usr/bin:/bin`,
        IOS_SIMULATOR_UDID: 'stub',
        TMPDIR: installerTmpDir,
        GITHUB_ENV: githubEnv,
      };
      const readScript = (name: string) => readFileSync(path.join(rootDir, 'scripts', name), 'utf8');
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
      const result = runInstaller(readScript('install-ios-maestro-example-app-ci.sh'), workspaceDir, envAfterEarlyBoot);
      expect(result.status).toBe(0);
      expect(result.stdout).toContain('simctl boot (already started)');
      expect(readFileSync(path.join(workspaceDir, 'simctl-calls'), 'utf8')).toBe(
        'simctl boot stub\nsimctl bootstatus stub -b\nsimctl install stub App.app\n',
      );
    } finally {
      rmSync(workspaceDir, { recursive: true, force: true });
    }
  });

  it('writes the bootstatus log to a new private file on every run', () => {
    const { workspaceDir, stubBinDir, emptyHome } = createWorkspace();
    try {
      mkdirSync(path.join(workspaceDir, 'App.app'));
      writeFileSync(path.join(stubBinDir, 'xcodebuild'), '#!/bin/sh\nexit 0\n', { mode: 0o755 });
      // Record the log's mode and name while the installer is using it.
      writeFileSync(
        path.join(stubBinDir, 'xcrun'),
        `#!/bin/sh
if [ "$#" -eq 3 ] && [ "$1" = simctl ] && [ "$2" = boot ] && [ "$3" = "$IOS_SIMULATOR_UDID" ]; then
  exit 0
fi
if [ "$#" -eq 4 ] && [ "$1" = simctl ] && [ "$2" = bootstatus ] && [ "$3" = "$IOS_SIMULATOR_UDID" ] && [ "$4" = -b ]; then
  ls -l "$TMPDIR" | grep bootstatus >> log-files
  exit 0
fi
if [ "$#" -eq 4 ] && [ "$1" = simctl ] && [ "$2" = install ] && [ "$3" = "$IOS_SIMULATOR_UDID" ] && [ "$4" = App.app ]; then
  exit 0
fi
echo "unexpected xcrun args: $*" >&2
exit 99
`,
        { mode: 0o755 },
      );
      const installerTmpDir = path.join(workspaceDir, 'tmp');
      mkdirSync(installerTmpDir);
      const script = readFileSync(path.join(rootDir, 'scripts/install-ios-maestro-example-app-ci.sh'), 'utf8');
      for (let run = 0; run < 2; run += 1) {
        const result = runInstaller(script, workspaceDir, {
          HOME: emptyHome,
          PATH: `${stubBinDir}:/usr/bin:/bin`,
          IOS_SIMULATOR_UDID: 'stub',
          TMPDIR: installerTmpDir,
        });
        expect(result.status).toBe(0);
      }
      const logFiles = readFileSync(path.join(workspaceDir, 'log-files'), 'utf8').trim().split('\n');
      expect(logFiles).toHaveLength(2);
      for (const logFile of logFiles) {
        expect(logFile).toStartWith('-rw-------');
      }
      // A predictable name could be planted as a symlink before the run.
      const names = logFiles.map((logFile) => logFile.split(' ').at(-1));
      expect(names[0]).not.toBe(names[1]);
      expect(readdirSync(installerTmpDir)).toEqual([]);
    } finally {
      rmSync(workspaceDir, { recursive: true, force: true });
    }
  });

  it('exports the private warm-up log via GITHUB_ENV and prints it in run-maestro-visual-regression.sh', async () => {
    const workspace = createWorkspace();
    const { workspaceDir, stubBinDir, emptyHome } = workspace;
    try {
      mkdirSync(path.join(workspaceDir, 'App.app'));
      writeFileSync(path.join(stubBinDir, 'xcodebuild'), '#!/bin/sh\nexit 0\n', { mode: 0o755 });
      writeFileSync(
        path.join(stubBinDir, 'xcrun'),
        `#!/bin/sh
if [ "$#" -eq 3 ] && [ "$1" = simctl ] && [ "$2" = boot ] && [ "$3" = "$IOS_SIMULATOR_UDID" ]; then
  exit 0
fi
if [ "$#" -eq 4 ] && [ "$1" = simctl ] && [ "$2" = bootstatus ] && [ "$3" = "$IOS_SIMULATOR_UDID" ] && [ "$4" = -b ]; then
  exit 0
fi
if [ "$#" -eq 4 ] && [ "$1" = simctl ] && [ "$2" = install ] && [ "$3" = "$IOS_SIMULATOR_UDID" ] && [ "$4" = App.app ]; then
  exit 0
fi
echo "unexpected xcrun args: $*" >&2
exit 99
`,
        { mode: 0o755 },
      );
      const installerTmpDir = path.join(workspaceDir, 'installer-tmp');
      const runTmpDir = path.join(workspaceDir, 'run-tmp');
      mkdirSync(installerTmpDir);
      mkdirSync(runTmpDir);
      const githubEnv = path.join(workspaceDir, 'github-env');
      writeFileSync(githubEnv, '');
      const script = readFileSync(path.join(rootDir, 'scripts/install-ios-maestro-example-app-ci.sh'), 'utf8');
      const installResult = runInstaller(script, workspaceDir, {
        HOME: emptyHome,
        PATH: `${stubBinDir}:/usr/bin:/bin`,
        IOS_SIMULATOR_UDID: 'stub',
        TMPDIR: installerTmpDir,
        GITHUB_ENV: githubEnv,
      });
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

      const stubMaestro = path.join(stubBinDir, 'maestro');
      writeFileSync(
        stubMaestro,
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
      );
      chmodSync(stubMaestro, 0o755);
      writeFileSync(baselinePath(workspaceDir, 'ios'), Buffer.alloc(600, 1));
      const vrScript = path.join(workspaceDir, 'scripts', 'run-maestro-visual-regression.sh');
      const vrResult = spawnSync('sh', [vrScript, 'ios', 'assert'], {
        cwd: workspaceDir,
        env: {
          ...process.env,
          HOME: emptyHome,
          PATH: `${stubBinDir}:${process.env.PATH ?? ''}`,
          APP_ID: 'app.capgo.inappbrowser',
          MAESTRO_IOS_WARMUP_LOG: warmupLogPath,
          TMPDIR: runTmpDir,
        },
        encoding: 'utf8',
      });
      expect(vrResult.status).toBe(0);
      expect(vrResult.stdout).toContain('warm-up xcodebuild took');
      expect(readdirSync(runTmpDir)).toEqual([]);

      // Reject a symlink passed through MAESTRO_IOS_WARMUP_LOG.
      const symlinkTarget = path.join(workspaceDir, 'secret-target');
      const symlinkPath = path.join(workspaceDir, 'warmup-symlink');
      writeFileSync(symlinkTarget, 'SECRET_SYMLINK_CONTENT\n');
      symlinkSync(symlinkTarget, symlinkPath);
      const symlinkResult = spawnSync('sh', [vrScript, 'ios', 'assert'], {
        cwd: workspaceDir,
        env: {
          ...process.env,
          HOME: emptyHome,
          PATH: `${stubBinDir}:${process.env.PATH ?? ''}`,
          APP_ID: 'app.capgo.inappbrowser',
          MAESTRO_IOS_WARMUP_LOG: symlinkPath,
          TMPDIR: runTmpDir,
        },
        encoding: 'utf8',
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
      const stubMaestro = path.join(stubBinDir, 'maestro');
      writeFileSync(
        stubMaestro,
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
      );
      chmodSync(stubMaestro, 0o755);
      writeFileSync(baselinePath(workspaceDir, 'ios'), Buffer.alloc(600, 1));
      const runTmpDir = path.join(workspaceDir, 'run-tmp');
      mkdirSync(runTmpDir);
      const vrScript = path.join(workspaceDir, 'scripts', 'run-maestro-visual-regression.sh');
      const result = spawnSync('sh', [vrScript, 'ios', 'assert'], {
        cwd: workspaceDir,
        env: {
          ...process.env,
          HOME: emptyHome,
          PATH: `${stubBinDir}:${process.env.PATH ?? ''}`,
          APP_ID: 'app.capgo.inappbrowser',
          TMPDIR: runTmpDir,
          RECORD_PATH: recordPath,
        },
        encoding: 'utf8',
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
        `#!/usr/bin/env sh
ls -l "$TMPDIR" | grep maestro-ios-deep-link >> "$RECORD_PATH"
exit 0
`,
      );
      chmodSync(provisioned, 0o755);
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
      const logFiles = readFileSync(recordPath, 'utf8').trim().split('\n');
      expect(logFiles).toHaveLength(2);
      for (const logFile of logFiles) {
        expect(logFile).toStartWith('-rw-------');
      }
      const names = logFiles.map((logFile) => logFile.split(' ').at(-1));
      expect(names[0]).not.toBe(names[1]);
      expect(readdirSync(runTmpDir)).toEqual([]);
    } finally {
      rmSync(workspaceDir, { recursive: true, force: true });
    }
  });
});
