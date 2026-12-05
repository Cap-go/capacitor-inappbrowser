/** Android emulator alias to the host machine loopback (developer docs networking). Example-app Maestro only. */
export function resolveMaestroTestServerHost(platform) {
  if (platform === "android") {
    return [10, 0, 2, 2].join(".");
  }
  return "127.0.0.1";
}