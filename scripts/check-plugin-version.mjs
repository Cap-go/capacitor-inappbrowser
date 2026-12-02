#!/usr/bin/env node
/**
 * Check that native getPluginVersion constants match package.json.
 *
 * capacitor-plugin-standard-version bumps:
 * - iOS: private let pluginVersion: String = "..."
 * - Android: private final String pluginVersion = "..."
 *   in android/.../${iosSwiftBasename}.java (InAppBrowserPlugin.java here)
 *
 * Usage:
 *   node scripts/check-plugin-version.mjs
 *   node scripts/check-plugin-version.mjs --dir path
 */

import fs from 'node:fs';
import path from 'node:path';

const ANDROID_VERSION_RE = /private\sfinal\sString\spluginVersion\s=\s"([^"]+)";/;
const IOS_VERSION_RE = /private\slet\spluginVersion:\sString\s=\s"([^"]+)"/;
const ANDROID_PLUGIN_USES_HOLDER_RE =
  /private\sfinal\sString\spluginVersion\s=\sInAppBrowserPlugin\.currentVersion\(\);/;
const WEB_SENTINEL_RE = /getPluginVersion\([\s\S]*?version:\s*'web'/;

export function pluginVersionPaths(rootDir) {
  return {
    packageJson: path.join(rootDir, 'package.json'),
    androidHolder: path.join(rootDir, 'android/src/main/java/ee/forgr/capacitor_inappbrowser/InAppBrowserPlugin.java'),
    androidPlugin: path.join(
      rootDir,
      'android/src/main/java/ee/forgr/capacitor_inappbrowser/CapgoInAppBrowserPlugin.java',
    ),
    iosPlugin: path.join(rootDir, 'ios/Sources/InAppBrowserPlugin/InAppBrowserPlugin.swift'),
    webPlugin: path.join(rootDir, 'src/web.ts'),
  };
}

export function readPackageVersion(rootDir) {
  const pkg = JSON.parse(fs.readFileSync(pluginVersionPaths(rootDir).packageJson, 'utf8'));
  if (typeof pkg.version !== 'string' || !pkg.version) {
    throw new Error('package.json is missing a version string');
  }
  return pkg.version;
}

function read(p) {
  return fs.readFileSync(p, 'utf8');
}

export function readNativePluginVersions(rootDir) {
  const paths = pluginVersionPaths(rootDir);
  const androidHolderSource = read(paths.androidHolder);
  const androidPluginSource = read(paths.androidPlugin);
  const iosPluginSource = read(paths.iosPlugin);
  const webPluginSource = read(paths.webPlugin);

  const androidHolder = androidHolderSource.match(ANDROID_VERSION_RE);
  const ios = iosPluginSource.match(IOS_VERSION_RE);

  return {
    androidHolderVersion: androidHolder ? androidHolder[1] : null,
    androidPluginUsesHolder: ANDROID_PLUGIN_USES_HOLDER_RE.test(androidPluginSource),
    iosVersion: ios ? ios[1] : null,
    webUsesSentinel: WEB_SENTINEL_RE.test(webPluginSource),
  };
}

export function collectPluginVersionMismatches(rootDir) {
  const expected = readPackageVersion(rootDir);
  const actual = readNativePluginVersions(rootDir);
  const errors = [];

  if (actual.androidHolderVersion !== expected) {
    errors.push(
      `Android InAppBrowserPlugin.java pluginVersion is ${JSON.stringify(actual.androidHolderVersion)}, expected ${JSON.stringify(expected)}`,
    );
  }
  if (!actual.androidPluginUsesHolder) {
    errors.push('CapgoInAppBrowserPlugin.java must set pluginVersion from InAppBrowserPlugin.currentVersion()');
  }
  if (actual.iosVersion !== expected) {
    errors.push(
      `iOS InAppBrowserPlugin.swift pluginVersion is ${JSON.stringify(actual.iosVersion)}, expected ${JSON.stringify(expected)}`,
    );
  }
  if (!actual.webUsesSentinel) {
    errors.push("src/web.ts getPluginVersion() must keep returning { version: 'web' }");
  }

  return { expected, actual, errors };
}

function parseDirArg(argv) {
  const dirIdx = argv.indexOf('--dir');
  if (dirIdx === -1) {
    return process.cwd();
  }
  const dir = argv[dirIdx + 1];
  if (!dir) {
    throw new Error('--dir requires a path');
  }
  return path.resolve(dir);
}

const isDirectRun =
  import.meta.url === `file://${process.argv[1]}` || process.argv[1]?.endsWith('check-plugin-version.mjs');

if (isDirectRun) {
  const rootDir = parseDirArg(process.argv.slice(2));
  const { errors } = collectPluginVersionMismatches(rootDir);
  if (errors.length) {
    console.error('Plugin version check failed:');
    for (const error of errors) {
      console.error(`- ${error}`);
    }
    process.exit(1);
  }
  console.log('Plugin version check passed.');
}
