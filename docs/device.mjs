export const minimumAndroid = 8;
export const abiNames = {
  'arm64-v8a': 'ARM64', 'armeabi-v7a': 'ARM 32-bit',
  x86_64: 'x86_64', x86: 'x86', universal: 'Universal',
};

// Stock Pixel 7 and newer Google models use a 64-bit app runtime.
// Amazon documents the app ABI separately from the CPU for these Fire TV models.
const pixelArm64 = /^(?:pixel (?:7(?:a| pro)?|8(?:a| pro)?|9(?:a| pro(?: xl| fold)?)?|10(?:a| pro(?: xl| fold)?)?|fold|tablet))$/i;
const fireArm32 = /^(?:aftka|aftkm|aftkrt|aftss|aftsss|aftmm|aftr|aftgazl)$/i;

export function classifyDevice(agent, hints = {}) {
  const androidAgent = agent.match(/\([^)]*\bAndroid\b[^)]*\)/i)?.[0]
    ?? (/\bAndroid\s+\d/i.test(agent) ? agent : '');
  const fireModel = (hints.model || agent.match(/\bAFT[A-Z0-9]+\b/i)?.[0] || '').trim();
  const android = hints.platform?.toLowerCase() === 'android' || /\bAndroid\b/i.test(agent) || fireArm32.test(fireModel);
  if (!android) return { android: false };
  const tv = /^AFT[A-Z0-9]+$/i.test(fireModel) || /\bAFT[A-Z0-9]+\b|\bAndroid TV\b|\bGoogle TV\b|\bBRAVIA\b|\bSHIELD Android TV\b/i.test(agent);
  const reported = agent.match(/\bAndroid\s+(\d+(?:\.\d+){0,2})/i)?.[1];
  const detailed = /^(?!0(?:\.|$))\d+(?:\.\d+){0,2}$/.test(hints.platformVersion ?? '') ? hints.platformVersion : undefined;
  // Chromium's reduced UA uses the placeholder Android 10 across newer phones.
  const version = detailed ?? (/Android 10; K\)/i.test(agent) ? undefined : reported);
  const major = version ? Number(version.split('.')[0]) : undefined;
  const model = (hints.model || androidAgent.match(/;\s*([^;)]+?)(?:\s+Build\/[^;)]*)?\)/i)?.[1] || '').trim();
  const modelAbi = fireArm32.test(fireModel) ? 'armeabi-v7a'
    : pixelArm64.test(model) ? 'arm64-v8a' : undefined;
  const arch = hints.architecture?.trim().toLowerCase();
  const bits = String(hints.bitness ?? '');
  const hintAbi = arch === 'arm' && bits === '64' ? 'arm64-v8a'
    : arch === 'arm' && bits === '32' ? 'armeabi-v7a'
      : arch === 'x86' && bits === '64' ? 'x86_64'
        : arch === 'x86' && bits === '32' ? 'x86' : undefined;
  const userAgentAbi = /\b(?:aarch64|arm64-v8a|arm64)\b/i.test(androidAgent) ? 'arm64-v8a'
    : /\b(?:armv7l|armeabi-v7a)\b/i.test(androidAgent) ? 'armeabi-v7a'
      : /\b(?:x86_64|amd64)\b/i.test(androidAgent) ? 'x86_64'
        : /\b(?:i[3-6]86|x86)\b/i.test(androidAgent) ? 'x86' : undefined;
  // On some TVs the CPU is 64-bit while Android only installs 32-bit apps.
  const abi = modelAbi ?? hintAbi ?? userAgentAbi;
  return { android, tv, version, abi, unsupported: major !== undefined && major < minimumAndroid };
}

export function releasePackages(release) {
  const packages = new Map();
  if (!release || release.draft) return packages;
  const prefix = 'https://github.com/chitnadu-web/Vinodham/releases/download/';
  for (const asset of Array.isArray(release.assets) ? release.assets : []) {
    if (asset.state !== 'uploaded' || !/\.apk$/i.test(asset.name ?? '')) continue;
    if (asset.browser_download_url !== prefix + encodeURIComponent(release.tag_name) + '/' + encodeURIComponent(asset.name)) continue;
    const name = asset.name.toLowerCase();
    const abi = name.includes('64bit') || name.includes('arm64') ? 'arm64-v8a'
      : name.includes('32bit') || name.includes('armeabi') ? 'armeabi-v7a'
        : null;
    if (abi && !packages.has(abi)) packages.set(abi, asset);
  }
  return packages;
}

export function recommendedPackage(device, packages) {
  if (device.unsupported) return undefined;
  if (device.abi && packages.has(device.abi)) return device.abi;
  return packages.has('universal') ? 'universal' : undefined;
}
