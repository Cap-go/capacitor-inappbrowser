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
