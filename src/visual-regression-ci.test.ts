import { which } from 'bun';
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
  *) exec env PATH=/usr/bin:/bin mktemp "$@" ;;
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
    openError: string,
    forbiddenText: string,
  ) => {
    expect(result.status).toBe(1);
    expect(result.stderr).toContain('bootstatus wait setup failed: could not open log file');
    expect(result.stderr).toContain(openError);
    expect(result.stderr).not.toContain('simctl bootstatus failed');
    expect(result.stderr).not.toContain(forbiddenText);
    expect(existsSync(path.join(workspaceDir, 'called-boot'))).toBe(true);
    expect(existsSync(path.join(workspaceDir, 'called-bootstatus'))).toBe(false);
    expect(existsSync(path.join(workspaceDir, 'called-install'))).toBe(false);
    expect(readdirSync(installerTmpDir)).toEqual([]);
  };

  // Resolve before the installer workspace restricts PATH to stubs and system tools.
  const defaultBash = which('bash');
  if (!defaultBash) throw new Error('bash is required for installer tests');

  // Run the installer from a file, because it finds its boot helper next to itself.
  const runInstaller = (
    installer: string,
    workspaceDir: string,
    env: Record<string, string>,
    bashBin: string = defaultBash,
  ) => {
    copyTree(['scripts/boot-ios-simulator-if-needed-ci.sh'], workspaceDir);
    writeFileSync(path.join(workspaceDir, 'scripts', 'install.sh'), installer);
    return spawnSync(bashBin, ['scripts/install.sh', 'App.app'], { cwd: workspaceDir, env, encoding: 'utf8' });
  };

  const isPidTerminated = (pid: number) => {
    try {
      process.kill(pid, 0);
    } catch (error) {
      return (error as NodeJS.ErrnoException).code === 'ESRCH';
    }
    // On Linux containers whose PID 1 does not promptly reap orphans, killed descendants can stay in state Z.
    const procStatPath = `/proc/${pid}/stat`;
    if (existsSync(procStatPath)) {
      try {
        const stat = readFileSync(procStatPath, 'utf8');
        const stateStart = stat.lastIndexOf(')') + 2;
        const state = stat[stateStart];
        return state === 'Z' || state === 'X';
      } catch (error) {
        return (error as NodeJS.ErrnoException).code === 'ENOENT';
      }
    }
    const ps = spawnSync('ps', ['-o', 'stat=', '-p', String(pid)], { encoding: 'utf8' });
    if (ps.status === 0) {
      return /^(Z.*)?$/.test(ps.stdout.trim());
    }
    return false;
  };

  const waitForPidExit = (pid: number, timeoutMs = 1000) => {
    const deadline = Date.now() + timeoutMs;
    while (Date.now() < deadline) {
      if (isPidTerminated(pid)) {
        return true;
      }
      Atomics.wait(new Int32Array(new SharedArrayBuffer(4)), 0, 0, 20);
    }
    return isPidTerminated(pid);
  };

  const withInstallerCase = (
    options: {
      deadline?: number;
      launchedCmd?: string;
      scriptTransform?: (script: string) => string;
      bashBin?: string;
      env?: Record<string, string>;
      setup?: (ctx: { workspaceDir: string; stubBinDir: string }) => void;
    },
    verify: (ctx: {
      result: ReturnType<typeof spawnSync<string>>;
      workspaceDir: string;
      installerTmpDir: string;
      elapsedMs: number;
    }) => void,
  ) => {
    const { workspaceDir, stubBinDir, installerTmpDir, env } = setupInstallerWorkspace();
    try {
      options.setup?.({ workspaceDir, stubBinDir });
      let installer = readInstallerScript();
      if (options.scriptTransform) {
        installer = options.scriptTransform(installer);
      } else {
        const launched = '75 xcrun simctl bootstatus';
        expect(installer).toContain(launched);
        const deadline = options.deadline ?? 75;
        const replacement = `${deadline} ${options.launchedCmd ?? 'xcrun simctl bootstatus'}`;
        installer = installer.replace(launched, replacement);
      }
      const startedAt = Date.now();
      const result = runInstaller(installer, workspaceDir, { ...env, ...options.env }, options.bashBin);
      const elapsedMs = Date.now() - startedAt;
      verify({ result, workspaceDir, installerTmpDir, elapsedMs });
    } finally {
      rmSync(workspaceDir, { recursive: true, force: true });
    }
  };

  const writeBootstatusStub = (
    stubBinDir: string,
    options: { stallInstaller?: boolean; termInstaller?: boolean } = {},
  ) => {
    const stallSnippet = options.stallInstaller
      ? `
    # Stop the installer past the 1s deadline while bootstatus exits before the deadline.
    sh -c 'sleep 0.05; kill -STOP "$1" 2>/dev/null || true; sleep 1.3; kill -CONT "$1" 2>/dev/null || true' _ "$PPID" </dev/null >/dev/null 2>&1 &
    sleep 0.2`
      : '';
    const termSnippet = options.termInstaller
      ? `
      sh -c 'sleep 0.2; kill -TERM "$1" 2>/dev/null || true' _ "$PPID" </dev/null >/dev/null 2>&1 &`
      : '';
    writeFileSync(
      path.join(stubBinDir, 'xcrun'),
      buildStrictXcrunStub({
        bootstatus: `    for line in 1 2 3 4 5 6 7 8 9 10 11 12; do
      message="bootstatus $BOOTSTATUS line $line"
      if [ "$((line % 2))" -eq 0 ]; then
        echo "$message" >&2
      else
        echo "$message"
      fi
    done${stallSnippet}
    if [ "$BOOTSTATUS" = timeout ] || [ "$BOOTSTATUS" = 137 ] || [ "$BOOTSTATUS" = SIGKILL ]; then
      echo $$ > bootstatus.pid
      sleep 5 3>&- 4>&- >/dev/null 2>&1 &
      echo $! > descendant.pid${termSnippet}
      if [ "$BOOTSTATUS" = timeout ]; then exec sleep 5; fi
    fi
    if [ "$BOOTSTATUS" = SIGALRM ]; then kill -ALRM $$; fi
    if [ "$BOOTSTATUS" = SIGKILL ]; then kill -KILL $$; fi
    exit "$BOOTSTATUS"`,
        install: '    touch installed',
      }),
      { mode: 0o755 },
    );
  };

  const expectProcessesExited = (workspaceDir: string) => {
    for (const file of ['bootstatus.pid', 'descendant.pid']) {
      const pid = Number(readFileSync(path.join(workspaceDir, file), 'utf8').trim());
      expect(waitForPidExit(pid)).toBe(true);
    }
  };

  const expectTimeoutEvidence = (workspaceDir: string, elapsedMs: number) => {
    expect(elapsedMs).toBeGreaterThanOrEqual(900);
    expect(elapsedMs).toBeLessThan(3500);
    expectProcessesExited(workspaceDir);
  };

  const expectBootstatusOutcome = (
    result: ReturnType<typeof spawnSync<string>>,
    workspaceDir: string,
    installerTmpDir: string,
    bootstatus: string,
    expectedStatus: number,
    elapsedMs: number,
  ) => {
    expect(result.status).toBe(expectedStatus);
    expect(existsSync(path.join(workspaceDir, 'installed'))).toBe(expectedStatus === 0);
    expect(result.stdout.includes('capped at 1s')).toBe(bootstatus === 'timeout');
    expect(result.stdout.includes('capped at')).toBe(bootstatus === 'timeout');
    expect(result.stderr).not.toContain('Broken pipe');
    expect(result.stderr).not.toContain('Killed');
    expect(readdirSync(installerTmpDir)).toEqual([]);
    if (bootstatus === 'timeout') {
      expectTimeoutEvidence(workspaceDir, elapsedMs);
    }
    if (expectedStatus === 137) {
      expectProcessesExited(workspaceDir);
    }
    if (expectedStatus === 0) {
      // The success summary prints the first and last lines of the log.
      expect(result.stdout).toContain(`bootstatus ${bootstatus} line 1\nbootstatus ${bootstatus} line 12\n`);
    } else {
      expect(result.stderr).toContain(`simctl bootstatus failed with status ${expectedStatus}`);
      const logTail = Array.from({ length: 10 }, (_, i) => `bootstatus ${bootstatus} line ${i + 3}\n`).join('');
      expect(result.stderr).toContain(logTail);
      expect(result.stderr).not.toContain(`bootstatus ${bootstatus} line 2\n`);
    }
  };

  it('does not hardcode /tmp/maestro- paths in the Maestro CI scripts', () => {
    for (const scriptName of [
      'install-ios-maestro-example-app-ci.sh',
      'start-ios-maestro-simulator-boot-ci.sh',
      'run-maestro-visual-regression.sh',
      'run-ios-maestro-deep-link-prevented.sh',
    ]) {
      expect(readScript(scriptName)).not.toContain('/tmp/maestro-');
    }
  });

  for (const [bootstatus, expectedStatus] of [
    ['timeout', 0],
    ['23', 23],
    ['142', 142],
    ['SIGALRM', 142],
    ['137', 137],
    ['SIGKILL', 137],
    ['0', 0],
  ] as const) {
    it(`handles simctl bootstatus ${bootstatus}`, () => {
      withInstallerCase(
        {
          // Shorten the real 75s deadline only for the timeout case so it must interrupt the
          // five-second bootstatus stub without risking false timeouts in the other cases.
          deadline: bootstatus === 'timeout' ? 1 : 75,
          env: { BOOTSTATUS: bootstatus },
          setup: ({ stubBinDir }) => {
            writeBootstatusStub(stubBinDir);
          },
        },
        ({ result, workspaceDir, installerTmpDir, elapsedMs }) => {
          expectBootstatusOutcome(result, workspaceDir, installerTmpDir, bootstatus, expectedStatus, elapsedMs);
        },
      );
    });
  }

  for (const mode of ['0', 'timeout'] as const) {
    it(`does not invoke python3, perl, or ps for bootstatus ${mode}`, () => {
      withInstallerCase(
        {
          deadline: mode === 'timeout' ? 1 : 75,
          env: { BOOTSTATUS: mode },
          setup: ({ stubBinDir }) => {
            writeFileSync(path.join(stubBinDir, 'python3'), '#!/bin/sh\ntouch called-external\nexit 99\n', {
              mode: 0o755,
            });
            writeFileSync(path.join(stubBinDir, 'perl'), '#!/bin/sh\ntouch called-external\nexit 99\n', {
              mode: 0o755,
            });
            writeFileSync(path.join(stubBinDir, 'ps'), '#!/bin/sh\ntouch called-external\nsleep 5\nexit 99\n', {
              mode: 0o755,
            });
            writeBootstatusStub(stubBinDir);
          },
        },
        ({ result, workspaceDir, installerTmpDir, elapsedMs }) => {
          expectBootstatusOutcome(result, workspaceDir, installerTmpDir, mode, 0, elapsedMs);
          expect(existsSync(path.join(workspaceDir, 'called-external'))).toBe(false);
        },
      );
    });
  }

  for (const [bootstatus, expectedStatus] of [
    ['23', 23],
    ['137', 137],
    ['SIGKILL', 137],
  ] as const) {
    it(`does not swallow bootstatus ${bootstatus} when the installer stalls past the deadline`, () => {
      withInstallerCase(
        {
          deadline: 1,
          env: { BOOTSTATUS: bootstatus },
          setup: ({ stubBinDir }) => {
            writeBootstatusStub(stubBinDir, { stallInstaller: true });
          },
        },
        ({ result, workspaceDir, installerTmpDir, elapsedMs }) => {
          expectBootstatusOutcome(result, workspaceDir, installerTmpDir, bootstatus, expectedStatus, elapsedMs);
        },
      );
    });
  }

  const findCommaEpochBash = () => {
    for (const candidate of [
      process.env.BASH,
      '/opt/homebrew/bin/bash',
      '/usr/local/bin/bash',
      '/usr/bin/bash',
      '/bin/bash',
    ]) {
      if (!candidate || !existsSync(candidate)) {
        continue;
      }
      const probe = spawnSync(candidate, ['-c', 'printf "%s" "${EPOCHREALTIME:-}"'], {
        env: { ...process.env, LC_ALL: 'fr_FR.UTF-8' },
        encoding: 'utf8',
      });
      if (probe.status === 0 && probe.stdout.includes(',')) {
        return candidate;
      }
    }
    return null;
  };
  const commaEpochBash = findCommaEpochBash();

  it.skipIf(!commaEpochBash)('handles simctl bootstatus timeout under a comma decimal locale', () => {
    withInstallerCase(
      {
        deadline: 1,
        bashBin: commaEpochBash ?? undefined,
        env: { BOOTSTATUS: 'timeout', LC_ALL: 'fr_FR.UTF-8' },
        setup: ({ stubBinDir }) => {
          writeBootstatusStub(stubBinDir);
        },
      },
      ({ result, workspaceDir, installerTmpDir, elapsedMs }) => {
        expectBootstatusOutcome(result, workspaceDir, installerTmpDir, 'timeout', 0, elapsedMs);
      },
    );
  });

  for (const [failure, expectedStatus] of [
    ['xcrun launch', 127],
    ['poll fifo', 1],
    ['poll dir', 1],
    ['invalid timeout', 1],
    ['zero timeout', 1],
    ['missing command', 1],
  ] as const) {
    it(`reports a wait setup ${failure} failure without blaming bootstatus`, () => {
      const scriptTransform =
        failure === 'invalid timeout'
          ? (script: string) => script.replace('75 xcrun simctl bootstatus', '10s xcrun simctl bootstatus')
          : failure === 'zero timeout'
            ? (script: string) => script.replace('75 xcrun simctl bootstatus', '0 xcrun simctl bootstatus')
            : failure === 'missing command'
              ? (script: string) =>
                  script.replace(
                    'run_bootstatus_with_deadline 75 xcrun simctl bootstatus "$IOS_SIMULATOR_UDID" -b',
                    'run_bootstatus_with_deadline 75',
                  )
              : undefined;
      withInstallerCase(
        {
          // A path without a fallback in PATH keeps the real xcrun out of this test.
          launchedCmd: failure === 'xcrun launch' ? './missing-xcrun simctl bootstatus' : 'xcrun simctl bootstatus',
          scriptTransform,
          setup: ({ stubBinDir }) => {
            writeFileSync(path.join(stubBinDir, 'xcrun'), '#!/bin/sh\ntouch "called-$2"\n', { mode: 0o755 });
            if (failure === 'poll dir') {
              writeFileSync(
                path.join(stubBinDir, 'mktemp'),
                '#!/bin/sh\nif [ "${1:-}" = -d ]; then exit 1; fi\nexec env PATH=/usr/bin:/bin mktemp "$@"\n',
                { mode: 0o755 },
              );
            }
            if (failure === 'poll fifo') {
              writeFileSync(path.join(stubBinDir, 'mkfifo'), '#!/bin/sh\nexit 1\n', { mode: 0o755 });
            }
          },
        },
        ({ result, workspaceDir, installerTmpDir }) => {
          expect(result.status).toBe(expectedStatus);
          expect(result.stderr).not.toContain('simctl bootstatus failed');
          expect(result.stderr).toContain('bootstatus wait setup failed');
          expect(readdirSync(installerTmpDir)).toEqual([]);
          expect(existsSync(path.join(workspaceDir, 'called-boot'))).toBe(true);
          expect(existsSync(path.join(workspaceDir, 'called-bootstatus'))).toBe(false);
          expect(existsSync(path.join(workspaceDir, 'called-install'))).toBe(false);
        },
      );
    });
  }

  it('reports a wait setup log open failure without blaming bootstatus', () => {
    const { workspaceDir, installerTmpDir, env } = setupInstallerWorkspace({
      xcrun: '#!/bin/sh\ntouch "called-$2"\n',
      stubs: { mktemp: mktempBootstatusStub('echo ./missing-dir/bootstatus.log') },
    });
    try {
      const result = runInstaller(readInstallerScript(), workspaceDir, env);
      assertLogOpenFailure(result, workspaceDir, installerTmpDir, 'No such file or directory', 'tail:');
    } finally {
      rmSync(workspaceDir, { recursive: true, force: true });
    }
  });

  it('reports a wait setup log open failure without tailing an existing file', () => {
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
      assertLogOpenFailure(result, workspaceDir, installerTmpDir, 'Permission denied', 'stale bootstatus line');
    } finally {
      if (existsSync(staleLog)) {
        chmodSync(staleLog, 0o644);
      }
      rmSync(workspaceDir, { recursive: true, force: true });
    }
  });

  it('waits for the simulator when python3 cannot start', () => {
    const { workspaceDir, installerTmpDir, env } = setupInstallerWorkspace({
      xcrun: '#!/bin/sh\ntouch "called-$2"\n',
      stubs: { python3: '#!/bin/sh\nexit 127\n' },
    });
    try {
      const result = runInstaller(readInstallerScript(), workspaceDir, env);
      expect(result.status).toBe(0);
      expect(result.stderr).not.toContain('python3');
      for (const command of ['boot', 'bootstatus', 'install']) {
        expect(existsSync(path.join(workspaceDir, `called-${command}`))).toBe(true);
      }
      expect(readdirSync(installerTmpDir)).toEqual([]);
    } finally {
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
    it(`treats bootstatus output ${JSON.stringify(output)} as log text, not as a status`, () => {
      const { workspaceDir, installerTmpDir, env } = setupInstallerWorkspace({
        xcrun: buildStrictXcrunStub({
          bootstatus: '  printf "%s\\n" "$BOOTSTATUS_OUTPUT"\n  exit 23',
          install: '  touch called-install',
        }),
      });
      try {
        const result = runInstaller(readInstallerScript(), workspaceDir, { ...env, BOOTSTATUS_OUTPUT: output });
        expect(result.stderr).toContain(`simctl bootstatus failed with status 23\n${output}\n`);
        expect(result.stdout).not.toContain('capped at');
        expect(result.status).toBe(23);
        expect(existsSync(path.join(workspaceDir, 'called-install'))).toBe(false);
        expect(readdirSync(installerTmpDir)).toEqual([]);
      } finally {
        rmSync(workspaceDir, { recursive: true, force: true });
      }
    });
  }

  it('shows the log tail when bootstatus is killed', () => {
    const { workspaceDir, installerTmpDir, env } = setupInstallerWorkspace({
      xcrun: buildStrictXcrunStub({
        boot: '  touch called-boot',
        bootstatus:
          '  touch called-bootstatus\n  for line in 1 2 3 4 5 6 7 8 9 10 11 12; do echo "bootstatus line $line"; done\n  kill -KILL "$$"',
        install: '  touch called-install',
      }),
    });
    try {
      const result = runInstaller(readInstallerScript(), workspaceDir, env);
      expect(result.status).toBe(137);
      expect(result.stderr).toContain('simctl bootstatus failed with status 137');
      expect(result.stdout).not.toContain('capped at');
      const logTail = Array.from({ length: 10 }, (_, i) => `bootstatus line ${i + 3}\n`).join('');
      expect(result.stderr).toContain(logTail);
      expect(result.stderr).not.toContain('bootstatus line 2\n');
      expect(readdirSync(installerTmpDir)).toEqual([]);
      expect(existsSync(path.join(workspaceDir, 'called-boot'))).toBe(true);
      expect(existsSync(path.join(workspaceDir, 'called-bootstatus'))).toBe(true);
      expect(existsSync(path.join(workspaceDir, 'called-install'))).toBe(false);
    } finally {
      rmSync(workspaceDir, { recursive: true, force: true });
    }
  });

  for (const bashBin of existsSync('/bin/bash') ? [defaultBash, '/bin/bash'] : [defaultBash]) {
    it(`preserves the failure status and removes temp files on SIGTERM during cleanup with ${bashBin}`, () => {
      withInstallerCase(
        {
          bashBin,
          env: { BOOTSTATUS: '23' },
          setup: ({ stubBinDir }) => {
            writeBootstatusStub(stubBinDir);
            writeFileSync(
              path.join(stubBinDir, 'rm'),
              `#!/bin/sh
case "$2" in
  */maestro-ios-bootstatus.*) kill -TERM "$PPID" && touch sent-term ;;
esac
exec /bin/rm "$@"
`,
              { mode: 0o755 },
            );
          },
        },
        ({ result, workspaceDir, installerTmpDir, elapsedMs }) => {
          expect(existsSync(path.join(workspaceDir, 'sent-term'))).toBe(true);
          expectBootstatusOutcome(result, workspaceDir, installerTmpDir, '23', 23, elapsedMs);
        },
      );
    });

    it(`stops bootstatus when SIGTERM arrives before its PID is recorded with ${bashBin}`, () => {
      withInstallerCase(
        {
          bashBin,
          env: { BOOTSTATUS: 'timeout' },
          setup: ({ stubBinDir }) => {
            writeBootstatusStub(stubBinDir);
          },
          // Cancel deterministically between the launch and the PID assignment.
          scriptTransform: (script) =>
            script.replace('  bootstatus_pid=$!', (line) => `  echo "$!" >launched.pid\n  kill -TERM "$$"\n${line}`),
        },
        ({ result, workspaceDir, installerTmpDir }) => {
          const launchedPid = Number(readFileSync(path.join(workspaceDir, 'launched.pid'), 'utf8').trim());
          expect(launchedPid).toBeGreaterThan(1);
          expect(waitForPidExit(launchedPid)).toBe(true);
          expect(result.status === 143 || result.signal === 'SIGTERM').toBe(true);
          expect(existsSync(path.join(workspaceDir, 'installed'))).toBe(false);
          expect(readdirSync(installerTmpDir)).toEqual([]);
        },
      );
    });

    for (const bootstatus of ['timeout', '137']) {
      it(`cleans up temp files and descendants on SIGTERM with ${bashBin} (bootstatus ${bootstatus})`, () => {
        withInstallerCase(
          {
            bashBin,
            env: { BOOTSTATUS: bootstatus },
            setup: ({ stubBinDir }) => {
              writeBootstatusStub(stubBinDir, { termInstaller: bootstatus === 'timeout' });
            },
            // Cancel deterministically after polling detects leader exit, before normal failure cleanup.
            scriptTransform:
              bootstatus === '137'
                ? (script) => script.replace('  local bootstatus_status=0', (line) => `  kill -TERM "$$"\n${line}`)
                : undefined,
          },
          ({ result, workspaceDir, installerTmpDir }) => {
            expect(result.status === 143 || result.signal === 'SIGTERM').toBe(true);
            expect(existsSync(path.join(workspaceDir, 'installed'))).toBe(false);
            expect(readdirSync(installerTmpDir)).toEqual([]);
            expectProcessesExited(workspaceDir);
          },
        );
      });
    }
  }

  if (existsSync('/bin/bash')) {
    for (const [bootstatus, expectedStatus, stallInstaller] of [
      ['timeout', 0, false],
      ['23', 23, false],
      ['23', 23, true],
      ['137', 137, false],
      ['137', 137, true],
      ['SIGKILL', 137, false],
      ['SIGKILL', 137, true],
    ] as const) {
      it(`handles simctl bootstatus ${bootstatus}${stallInstaller ? ' with stalled installer' : ''} with /bin/bash`, () => {
        withInstallerCase(
          {
            deadline: bootstatus === 'timeout' || stallInstaller ? 1 : 75,
            bashBin: '/bin/bash',
            env: { BOOTSTATUS: bootstatus },
            setup: ({ stubBinDir }) => {
              writeBootstatusStub(stubBinDir, { stallInstaller });
            },
          },
          ({ result, workspaceDir, installerTmpDir, elapsedMs }) => {
            expectBootstatusOutcome(result, workspaceDir, installerTmpDir, bootstatus, expectedStatus, elapsedMs);
          },
        );
      });
    }
  }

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
