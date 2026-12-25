import { afterEach, beforeEach, describe, expect, test } from 'bun:test';
import { spawnSync } from 'node:child_process';
import {
  chmodSync,
  cpSync,
  existsSync,
  mkdirSync,
  mkdtempSync,
  readFileSync,
  readdirSync,
  rmSync,
  writeFileSync,
} from 'node:fs';
import { tmpdir } from 'node:os';
import path from 'node:path';

const rootDir = path.resolve(import.meta.dir, '..');
const SE_UDID = '11111111-2222-3333-4444-555555555555';
const FULLSCREEN_SCRIPT = 'scripts/run-unregister-active-selection-fullscreen-test.sh';

let workspace = '';
const inWorkspace = (relative: string) => path.join(workspace, relative);

const write = (relative: string, content: string, mode?: number) => {
  const target = inWorkspace(relative);
  mkdirSync(path.dirname(target), { recursive: true });
  writeFileSync(target, content);
  if (mode) {
    chmodSync(target, mode);
  }
};

const run = (script: string, args: string[] = [], env: Record<string, string> = {}) =>
  spawnSync('bash', [inWorkspace(script), ...args], {
    cwd: workspace,
    encoding: 'utf8',
    env: {
      PATH: `${inWorkspace('bin')}:${process.env.PATH}`,
      HOME: inWorkspace('home'),
      STUB_LOG: inWorkspace('stub.log'),
      ...env,
    },
  });

const stubLog = () => readFileSync(inWorkspace('stub.log'), 'utf8');

beforeEach(() => {
  workspace = mkdtempSync(path.join(tmpdir(), 'ios-scripts-'));
  cpSync(path.join(rootDir, 'scripts'), inWorkspace('scripts'), { recursive: true });
  write('stub.log', '');
  write(
    'bin/xcrun',
    `#!/usr/bin/env bash
echo "xcrun $*" >> "$STUB_LOG"
case "$*" in
  *"list devicetypes"*) echo "iPhone Duo (com.apple.CoreSimulator.SimDeviceType.iPhone-Duo)" ;;
  *"list devices"*)
    echo "-- iOS 26.2 --"
    if [ -z "\${NO_SIMULATORS:-}" ]; then
      echo "    iPhone SE (3rd generation) (${SE_UDID}) (Shutdown) "
      echo "    iPhone 17 Pro (99999999-2222-3333-4444-555555555555) (Shutdown) "
    fi ;;
  *"simctl create"*) echo "${SE_UDID}" ;;
esac
`,
    0o755,
  );
  write(
    'bin/xcodebuild',
    '#!/usr/bin/env bash\necho "xcodebuild $*" >> "$STUB_LOG"\neval "${XCODEBUILD_STUB:-}"\n',
    0o755,
  );
});

afterEach(() => {
  rmSync(workspace, { recursive: true, force: true });
});

describe('select-ios-simulator.sh', () => {
  test('reads the UDID of a device whose name contains parentheses', () => {
    const result = run('scripts/select-ios-simulator.sh');
    expect(result.status).toBe(0);
    expect(result.stdout.trim()).toBe(SE_UDID);
  });

  test('fails without an available iPhone', () => {
    const result = run('scripts/select-ios-simulator.sh', [], { NO_SIMULATORS: '1' });
    expect(result.status).toBe(1);
    expect(result.stdout).toBe('');
  });

  test('replaces every selector that split device names on parentheses', () => {
    const read = (file: string) => readFileSync(path.join(rootDir, file), 'utf8');
    for (const file of ['scripts/run-ios-presentation-confirmation-tests-ci.sh', FULLSCREEN_SCRIPT]) {
      expect(read(file)).toContain('select-ios-simulator.sh');
    }
    for (const file of [
      '.github/workflows/test.yml',
      'scripts/run-ios-presentation-confirmation-tests-ci.sh',
      FULLSCREEN_SCRIPT,
    ]) {
      expect(read(file)).not.toContain("-F '[()]'");
    }
  });
});

describe('run-unregister-active-selection-fullscreen-test.sh', () => {
  const pluginFile = 'ios/Sources/InAppBrowserPlugin/Plugin.swift';
  const testFile = 'ios/Tests/InAppBrowserPluginTests/PresentationConfirmationSupportTests.swift';

  beforeEach(() => {
    write(pluginFile, 'pr sources');
    write(testFile, 'pr tests');
    write(
      'bin/git',
      `#!/usr/bin/env bash
case "$*" in
  *archive*) cd "$(mktemp -d)" && mkdir -p ios/Sources/InAppBrowserPlugin && printf main > ios/Sources/InAppBrowserPlugin/Plugin.swift && tar -c ios ;;
esac
`,
      0o755,
    );
  });

  test('passes the UDID of a parenthesised default device to xcodebuild', () => {
    expect(run(FULLSCREEN_SCRIPT).status).toBe(0);
    expect(stubLog()).toContain(`-destination platform=iOS Simulator,id=${SE_UDID} `);
  });

  test('lets simctl pick a runtime that is compatible with the requested device type', () => {
    expect(run(FULLSCREEN_SCRIPT, ['pr', 'iPhone Duo']).status).toBe(0);
    expect(stubLog()).toMatch(/simctl create \S+ com\.apple\.CoreSimulator\.SimDeviceType\.iPhone-Duo\n/);
    expect(stubLog()).toContain(`simctl delete ${SE_UDID}`);
  });

  test('stops a hung xcodebuild and still deletes the simulator it created', () => {
    const result = run(FULLSCREEN_SCRIPT, ['pr', 'iPhone Duo'], {
      COMMAND_TIMEOUT_SECONDS: '1',
      XCODEBUILD_STUB: 'exec tail -f /dev/null',
    });
    expect(result.status).not.toBe(0);
    expect(stubLog()).toContain(`simctl delete ${SE_UDID}`);
  });

  test('restores the PR files after a main-plugin run without copying them', () => {
    // A failing cp stands in for a full disk.
    write('bin/cp', '#!/usr/bin/env bash\nexit 1\n', 0o755);
    const result = run(FULLSCREEN_SCRIPT, ['main-plugin'], {
      XCODEBUILD_STUB: `cat ${inWorkspace(pluginFile)} >> "$STUB_LOG"; exit 65`,
    });
    expect(result.status).toBe(65);
    expect(stubLog()).toContain('CAPGO_MAIN_PLUGIN_COMPARE\nmain');
    expect(readFileSync(inWorkspace(pluginFile), 'utf8')).toBe('pr sources');
    expect(readFileSync(inWorkspace(testFile), 'utf8')).toBe('pr tests');
  });

  test('keeps the backup of a test file it cannot move back', () => {
    write('bin/mv', '#!/usr/bin/env bash\n[[ "$1" == *tests-backup* ]] && exit 1\nexec /bin/mv "$@"\n', 0o755);
    const result = run(FULLSCREEN_SCRIPT, ['main-plugin'], { XCODEBUILD_STUB: 'exit 65' });
    expect(result.status).toBe(65);
    const backup = readdirSync(inWorkspace('build')).find((name) => name.startsWith('tests-backup'));
    expect(backup).toBeDefined();
    expect(readFileSync(inWorkspace(`build/${backup}/${path.basename(testFile)}`), 'utf8')).toBe('pr tests');
    expect(result.stderr).toContain(`build/${backup}`);
  });
});

describe('Maestro output lookup', () => {
  test('an explicit capture directory wins over MAESTRO_TEST_OUTPUT_DIR', () => {
    write('stale/after-head.png', 'stale');
    write('current/after-head.png', 'current');
    const result = run(
      'scripts/collect-maestro-labeled-screenshot.sh',
      ['after-head', inWorkspace('out.png'), inWorkspace('current')],
      { MAESTRO_TEST_OUTPUT_DIR: inWorkspace('stale') },
    );
    expect(result.status).toBe(0);
    expect(readFileSync(inWorkspace('out.png'), 'utf8')).toBe('current');
  });

  test('a failed multi-open run copies the debug output from XDG_STATE_HOME', () => {
    write('home/.maestro/bin/maestro', '#!/usr/bin/env bash\nexit 1\n', 0o755);
    write('state/maestro/tests/run-1/failure.png', 'png');
    const result = run('scripts/run-ios-maestro-multi-open-active-selection.sh', [], {
      XDG_STATE_HOME: inWorkspace('state'),
    });
    expect(result.status).toBe(1);
    expect(existsSync(inWorkspace('maestro-artifacts/maestro-debug/run-1/failure.png'))).toBe(true);
  });
});
