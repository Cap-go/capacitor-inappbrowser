import { describe, expect, it } from 'bun:test';
import path from 'node:path';

import { collectPluginVersionMismatches, readPackageVersion } from '../scripts/check-plugin-version.mjs';

const repoRoot = path.resolve(import.meta.dir, '..');

describe('getPluginVersion constants', () => {
  it('keeps native plugin versions in sync with package.json', () => {
    const result = collectPluginVersionMismatches(repoRoot);

    expect(result.errors).toEqual([]);
    expect(result.actual.androidHolderVersion).toBe(result.expected);
    expect(result.actual.iosVersion).toBe(result.expected);
    expect(result.actual.androidPluginUsesHolder).toBe(true);
  });

  it('reads the package version from package.json', () => {
    expect(readPackageVersion(repoRoot)).toMatch(/^\d+\.\d+\.\d+/);
  });
});
