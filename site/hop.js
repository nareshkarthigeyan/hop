// Finds the latest release's APK for this device (GitHub's API, no keys), so
// "Get Hop" downloads the app straight away instead of showing a release page.
const REPO = "nareshkarthigeyan/hop";
const RELEASES = `https://github.com/${REPO}/releases/latest`;

async function latestApk() {
  try {
    const r = await fetch(`https://api.github.com/repos/${REPO}/releases/latest`, { headers: { Accept: "application/vnd.github+json" } });
    if (!r.ok) return null;
    const release = await r.json();
    const apks = (release.assets || []).filter(a => a.name.endsWith(".apk"));
    // hop-X.apk is for phones (arm64); x86_64-hop-X.apk is for emulators and Chromebooks.
    const x86 = /x86_64|x86-64|amd64/i.test(navigator.userAgent);
    const pick = (x86 && apks.find(a => a.name.startsWith("x86_64-"))) || apks.find(a => a.name.startsWith("hop-"));
    return pick ? { url: pick.browser_download_url, version: release.tag_name.replace(/^v/, "") } : null;
  } catch (_) { return null; }
}

async function wireDownload(button, label) {
  button.href = RELEASES;
  const apk = await latestApk();
  if (apk) { button.href = apk.url; if (label) label.textContent = `Hop ${apk.version} for Android`; }
}
