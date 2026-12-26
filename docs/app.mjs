import { abiNames, classifyDevice, minimumAndroid, recommendedPackage, releasePackages } from './device.mjs?v=4';

const releaseApi = 'https://api.github.com/repos/chitnadu-web/Vinodham/releases?per_page=1';
const callToAction = document.querySelector('#download');
const downloadInfo = document.querySelector('#download-info');
const fallback = { href: callToAction.href, info: downloadInfo.textContent };
callToAction.removeAttribute('href');
callToAction.setAttribute('aria-disabled', 'true');
callToAction.textContent = 'Preparing download…';
downloadInfo.textContent = 'Checking for a compatible build.';
const size = new Intl.NumberFormat('en', { maximumFractionDigits: 1 });
const fileSize = asset => size.format(asset.size / 1048576) + ' MiB';

async function identifyDevice() {
  const data = navigator.userAgentData;
  let hints = { platform: data?.platform };
  if (data?.getHighEntropyValues) {
    let timeout;
    try {
      const detailed = await Promise.race([
        data.getHighEntropyValues(['architecture', 'bitness', 'model', 'platformVersion']),
        new Promise(resolve => { timeout = setTimeout(resolve, 2000); }),
      ]);
      hints = { ...hints, ...detailed };
    } catch {
      // Manual APK choices still work in browsers that withhold these hints.
    } finally {
      clearTimeout(timeout);
    }
  }
  return classifyDevice(navigator.userAgent, hints);
}

async function latestRelease() {
  const controller = new AbortController();
  const timeout = setTimeout(() => controller.abort(), 6500);
  try {
    const response = await fetch(releaseApi, { signal: controller.signal });
    if (response.status === 404) return { message: 'No releases published yet.' };
    if (!response.ok) throw new Error('Release feed unavailable');
    const list = await response.json();
    const release = Array.isArray(list) ? list[0] : list;
    const packages = releasePackages(release);
    return { packages, message: packages.size ? release.tag_name : 'No signed APKs are listed yet.' };
  } catch {
    return { message: 'Release information is unavailable. Check GitHub for updates.' };
  } finally {
    clearTimeout(timeout);
  }
}

function showDevice(device) {
  const output = document.querySelector('#device');
  if (!device.android) {
    output.textContent = 'Download for an Android phone, tablet, or TV.';
    return;
  }
  const platform = device.tv ? 'Android TV / Fire TV' : 'Android';
  const version = device.version ? ' ' + device.version : '';
  if (device.unsupported) {
    output.textContent = platform + version + ' · Requires Android ' + minimumAndroid + '.0 or newer.';
  } else {
    output.textContent = device.abi ? platform + version + ' · ' + abiNames[device.abi] : platform + version;
  }
}

const devicePromise = identifyDevice().then(device => { showDevice(device); return device; });
const [device, listing] = await Promise.all([devicePromise, latestRelease()]);
document.querySelector('#release').textContent = listing.message;
const packages = listing.packages ?? new Map();
const recommendation = recommendedPackage(device, packages);
for (const row of document.querySelectorAll('[data-abi]')) {
  const abi = row.dataset.abi;
  const asset = packages.get(abi);
  const placeholder = row.querySelector('[data-action]');
  if (!asset) {
    placeholder.textContent = packages.size ? 'Unavailable in this release' : 'See GitHub Releases';
    continue;
  }
  const link = document.createElement('a');
  link.className = 'button';
  link.href = asset.browser_download_url;
  link.textContent = 'Download · ' + fileSize(asset);
  link.setAttribute('aria-label', 'Download ' + abiNames[abi] + ' APK');
  placeholder.replaceWith(link);
  row.classList.toggle('recommended', abi === recommendation);
}

const recommendedAsset = packages.get(recommendation);
if (device.unsupported) {
  callToAction.textContent = 'Requires Android ' + minimumAndroid + '.0+';
  downloadInfo.textContent = 'Open the download page on a supported device.';
} else if (recommendedAsset) {
  callToAction.href = recommendedAsset.browser_download_url;
  downloadInfo.textContent = abiNames[recommendation] + ' APK · ' + fileSize(recommendedAsset);
} else if (packages.size === 0) {
  callToAction.href = fallback.href;
  downloadInfo.textContent = fallback.info;
} else {
  callToAction.href = '#packages';
  downloadInfo.textContent = 'See the builds available in this release.';
}

if (!device.unsupported) {
  callToAction.removeAttribute('aria-disabled');
  callToAction.textContent = recommendedAsset || packages.size === 0 ? 'Download for Android' : 'View downloads';
}
