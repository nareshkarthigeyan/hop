// Hop's web pages: which system the visitor is on, and the matching file in the latest release
// (GitHub's API, no keys). If the API can't be reached, every button falls back to the release page.
const REPO = "nareshkarthigeyan/hop";
const RELEASES = `https://github.com/${REPO}/releases/latest`;
// The site's root, wherever the page that loaded this sits (/, /i/, /download/).
const ROOT = new URL(".", document.currentScript.src).href;

// The systems Hop ships for, and how each one's file is named in a release.
const SYSTEMS = {
  android: { name: "Android", file: v => `hop-${v}.apk`, alt: v => ({ label: "Chromebook or emulator (x86_64)", file: `x86_64-hop-${v}.apk` }) },
  mac: { name: "Mac", file: v => `hop-${v}-macos-arm64.dmg`, alt: v => ({ label: "Intel Mac", file: `hop-${v}-macos-x64.dmg` }) },
  windows: { name: "Windows", file: v => `hop-${v}-windows-x64.msi` },
  linux: { name: "Linux", file: v => `hop-${v}-linux-x64.deb` },
  ios: { name: "iPhone" },
};

function detectSystem() {
  const ua = navigator.userAgent;
  // iPadOS asks for the desktop site and says "Macintosh"; touch gives it away.
  if (/iPhone|iPad|iPod/i.test(ua) || (/Macintosh/i.test(ua) && navigator.maxTouchPoints > 1)) return "ios";
  if (/Android|CrOS/i.test(ua)) return "android";
  if (/Macintosh|Mac OS X/i.test(ua)) return "mac";
  if (/Windows/i.test(ua)) return "windows";
  if (/Linux|X11/i.test(ua)) return "linux";
  return "android";
}

// The other build is the right one here: an x86_64 Chromebook or emulator, or an Intel Mac.
// Browsers don't say which chip a Mac has, but its graphics chip usually does.
function wantsAlt(system) {
  if (system === "android") return /x86_64|x86-64|amd64/i.test(navigator.userAgent);
  if (system !== "mac") return false;
  try {
    const gl = document.createElement("canvas").getContext("webgl");
    const info = gl && gl.getExtension("WEBGL_debug_renderer_info");
    const gpu = info ? gl.getParameter(info.UNMASKED_RENDERER_WEBGL) : "";
    return /Intel|AMD|Radeon/i.test(gpu) && !/Apple/i.test(gpu);
  } catch (_) { return false; }
}

let releasePromise = null;
function latestRelease() {
  releasePromise ??= fetch(`https://api.github.com/repos/${REPO}/releases/latest`, { headers: { Accept: "application/vnd.github+json" } })
    .then(r => (r.ok ? r.json() : null))
    .then(rel => rel && {
      version: rel.tag_name.replace(/^v/, ""),
      assets: Object.fromEntries((rel.assets || []).map(a => [a.name, { url: a.browser_download_url, size: a.size }])),
    })
    .catch(() => null);
  return releasePromise;
}

// { url, size, name, version } for a system's file, or null when the release doesn't have it.
async function fileFor(system, alt = false) {
  const rel = await latestRelease();
  const s = SYSTEMS[system];
  if (!rel || !s.file) return null;
  const name = alt && s.alt ? s.alt(rel.version).file : s.file(rel.version);
  const a = rel.assets[name];
  return a ? { ...a, name, version: rel.version } : null;
}

function megabytes(bytes) { return `${Math.round(bytes / 1e6)} MB`; }

// A "Get Hop" button: the right file for this device, or the download page when there isn't one.
async function wireDownload(button, label) {
  const system = detectSystem();
  button.href = `${ROOT}download/#${system}`;
  button.textContent = system === "ios" ? "Get Hop" : `Get Hop for ${SYSTEMS[system].name}`;
  if (system === "ios") return;
  const f = (await fileFor(system, wantsAlt(system))) || (await fileFor(system));
  if (f) {
    button.href = `${ROOT}download/?start=${system}${f.name.startsWith("x86_64-") || f.name.includes("macos-x64") ? "&alt=1" : ""}#${system}`;
    if (label) label.textContent = `Hop ${f.version} · ${megabytes(f.size)}`;
  }
}
