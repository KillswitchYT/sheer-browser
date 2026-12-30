'use strict';

// Watches the responses a page receives and tells the app about the ones that are video, audio or a stream playlist.
// It only reads headers. Sites that sign and split their streams per request (YouTube) are skipped on purpose.

const APP = 'sheerMedia';
const SKIP_HOST = /(^|\.)(googlevideo|youtube|youtube-nocookie|ytimg)\.com$/i;
const PIECE_PATH = /\.(ts|m4s|cmfv|cmfa|vtt|srt|webvtt|aac)$/;
const PIECE_TYPE = /^(video\/mp2t|video\/iso\.segment|audio\/aac|audio\/aacp|application\/x-mpegurl-segment)$/;
const FILE_PATH = /\.(mp4|m4v|mov|webm|mkv|flv|avi|mp3|m4a|ogg|oga|opus|wav|flac)$/;
const GENERIC_TYPE = /^(application|binary)\/octet-stream$/;
const MIN_FILE = 150 * 1024;
const recent = new Map();

function sizeOf(h) {
  const range = h['content-range'];
  if (range) {
    const m = /\/(\d+)$/.exec(range);
    if (m) return Number(m[1]);
  }
  const len = h['content-length'];
  return len ? Number(len) : -1;
}

// Facebook and Instagram hand a video out in slices (bytestart and byteend in the address). Without them it is the whole track.
const SLICE_HOST = /(^|\.)(fbcdn\.net|cdninstagram\.com)$/i;
function wholeAddress(u) {
  const q = u.indexOf('?');
  if (q < 0) return u;
  const keep = u.slice(q + 1).split('#')[0].split('&').filter(function (p) { return !/^(bytestart|byteend)=/.test(p); });
  return u.slice(0, q) + (keep.length ? '?' + keep.join('&') : '');
}

// A site's service worker fetches with no tab of its own. Such a request goes to the tab that last loaded the same site.
const pages = new Map();
function workerPage(d) {
  let origin;
  try { origin = new URL(d.originUrl || d.documentUrl).origin; } catch (e) { return null; }
  if (origin === 'null') return null;
  let found = null;
  for (const entry of pages) if (entry[1].origin === origin) found = { tab: entry[0], url: entry[1].url };
  return found;
}

function onHeaders(d) {
  if (d.statusCode < 200 || d.statusCode >= 400 || d.statusCode === 304) return;
  const worker = d.tabId < 0 ? workerPage(d) : null;
  if (d.tabId < 0 && !worker) return;
  const tab = worker ? worker.tab : d.tabId;
  let url;
  try { url = new URL(d.url); } catch (e) { return; }
  if (url.protocol !== 'http:' && url.protocol !== 'https:') return;
  if (SKIP_HOST.test(url.hostname)) return;
  const h = {};
  for (const x of d.responseHeaders || []) h[x.name.toLowerCase()] = x.value;
  const type = (h['content-type'] || '').split(';')[0].trim().toLowerCase();
  const path = url.pathname.toLowerCase();
  if (PIECE_PATH.test(path) || PIECE_TYPE.test(type)) return;

  let kind = null;
  if (/\.m3u8$/.test(path) || /mpegurl/.test(type)) kind = 'hls';
  else if (/\.mpd$/.test(path) || /dash\+xml/.test(type)) kind = 'dash';
  else if (/^(video|audio)\//.test(type) || (FILE_PATH.test(path) && GENERIC_TYPE.test(type))) kind = 'file';
  if (!kind) return;

  const sliced = SLICE_HOST.test(url.hostname) && /[?&]byte(start|end)=/.test(d.url);
  const address = sliced ? wholeAddress(d.url) : d.url;
  // The size a slice announces is the slice's own, so it says nothing about the whole.
  const size = sliced ? -1 : sizeOf(h);
  if (kind === 'file' && ((size >= 0 && size < MIN_FILE) || url.searchParams.has('range'))) return;

  const key = tab + '|' + address;
  const now = Date.now();
  if (recent.has(key) && now - recent.get(key) < 60000) return;
  recent.set(key, now);
  if (recent.size > 3000) recent.clear();

  const anc = d.frameAncestors;
  const page = worker ? worker.url : anc && anc.length ? anc[anc.length - 1].url : (d.documentUrl || d.originUrl || '');
  browser.runtime.sendNativeMessage(APP, { kind: kind, url: address, mime: type, size: size, tab: tab, page: page }).catch(function () {});
}

browser.webRequest.onHeadersReceived.addListener(
  onHeaders,
  { urls: ['<all_urls>'], types: ['media', 'xmlhttprequest', 'other', 'object'] },
  ['responseHeaders']
);

// A new page in a tab forgets what it was told before, so a reload lists its media again.
if (browser.webNavigation && browser.webNavigation.onBeforeNavigate) {
  browser.webNavigation.onBeforeNavigate.addListener(function (d) {
    if (d.frameId !== 0) return;
    const prefix = d.tabId + '|';
    for (const k of Array.from(recent.keys())) if (k.startsWith(prefix)) recent.delete(k);
  });
}

if (browser.webNavigation && browser.webNavigation.onCommitted) {
  browser.webNavigation.onCommitted.addListener(function (d) {
    if (d.frameId !== 0 || !/^https?:/.test(d.url)) return;
    pages.delete(d.tabId); // so the newest is last
    pages.set(d.tabId, { url: d.url, origin: new URL(d.url).origin });
    if (pages.size > 200) pages.delete(pages.keys().next().value);
  });
}

// The app fetches big files with its own client, so it asks for the cookies the browser would send there. Only the app
// can ask (a web page has no way to this port), and it never asks for a private tab.
function cookiePort() {
  let port;
  try { port = browser.runtime.connectNative('sheerCookies'); } catch (e) { return; }
  port.onMessage.addListener(function (m) {
    browser.cookies.getAll({ url: m.url }).then(function (list) {
      return list.map(function (c) { return (c.name ? c.name + '=' : '') + c.value; }).join('; ');
    }).catch(function () { return ''; }).then(function (s) { port.postMessage({ id: m.id, cookie: s }); });
  });
  port.onDisconnect.addListener(function () { setTimeout(cookiePort, 5000); });
}
if (browser.cookies && browser.runtime.connectNative) cookiePort();

// The user name typed next to a password field, from forms.js. The page's address is checked against the sender so a page cannot speak for another site.
browser.runtime.onMessage.addListener(function (m, sender) {
  if (!m || m.type !== 'form' || !sender || !sender.tab || sender.frameId !== 0) return;
  try { if (new URL(sender.url).origin !== m.origin) return; } catch (e) { return; }
  browser.runtime.sendNativeMessage('sheerForms', { origin: m.origin, user: String(m.user || '').slice(0, 200), hasUser: !!m.hasUser, incognito: !!sender.tab.incognito }).catch(function () {});
});

// ---- Reader view and cookie banners ------------------------------------------------------------------------------------------------------

// Clean copies of article pages (from reader-scan.js), kept in memory only, newest last. A private tab never leaves one.
const articles = new Map();

// What the app says about switched-on features, asked at most every few seconds.
let prefs = { cookieBanners: true };
let prefsAt = 0;
function getPrefs() {
  if (Date.now() - prefsAt < 5000) return Promise.resolve(prefs);
  return browser.runtime.sendNativeMessage('sheerPrefs', { type: 'get' }).then(function (r) {
    if (r && typeof r === 'object') { prefs = { cookieBanners: r.cookieBanners !== false }; prefsAt = Date.now(); }
    return prefs;
  }).catch(function () { return prefs; });
}

browser.runtime.onMessage.addListener(function (m, sender) {
  if (!m || typeof m !== 'object') return undefined;
  if (m.type === 'article') {
    if (!sender || !sender.tab || sender.tab.incognito || sender.frameId !== 0) return undefined;
    try { if (new URL(sender.url).href.split('#')[0] !== m.url) return undefined; } catch (e) { return undefined; }
    if (typeof m.content !== 'string' || m.content.length > 700000) return undefined;
    articles.delete(m.url);
    articles.set(m.url, {
      url: m.url, title: String(m.title || ''), byline: String(m.byline || ''), site: String(m.site || ''), lang: String(m.lang || ''),
      words: Number(m.words) || 0, content: m.content,
    });
    while (articles.size > 12) articles.delete(articles.keys().next().value);
    return undefined;
  }
  if (m.type === 'getArticle') {
    // Only this extension's own pages may ask for a copy, not a web page.
    if (!sender || !sender.url || sender.url.indexOf(browser.runtime.getURL('')) !== 0) return undefined;
    return Promise.resolve(articles.get(String(m.url || '')) || null);
  }
  if (m.type === 'prefs') {
    return getPrefs();
  }
  return undefined;
});

// ---- Custom CSS ----
// The rules written on the Custom CSS page go onto pages as a user style sheet, the way an add-on like Stylus does it: no page script can see
// it or stop it, and a page's content security policy does not apply. A page that is already open gets a change without a reload.
var cssState = { enabled: true, rules: [] };
var cssFrames = new Map(); // "tab:frame" -> { tab, url, css } for every frame this script has seen

function cssKey(tab, frame) { return tab + ':' + frame; }

function cssApply(tab, frame) {
  var key = cssKey(tab, frame), rec = cssFrames.get(key);
  if (!rec) return;
  var css = SheerCss.cssFor(cssState, rec.url);
  if (css === rec.css) return;
  var old = rec.css;
  rec.css = css;
  var drop = old ? browser.tabs.removeCSS(tab, { code: old, cssOrigin: 'user', frameId: frame }).catch(function () {}) : Promise.resolve();
  drop.then(function () {
    if (!css) return undefined;
    return browser.tabs.insertCSS(tab, { code: css, cssOrigin: 'user', frameId: frame, runAt: 'document_start', matchAboutBlank: false })
      .catch(function () { rec.css = ''; });
  });
}

browser.webNavigation.onCommitted.addListener(function (d) {
  if (d.frameId === 0) {
    // A new page in the tab: whatever was inserted into the old page is gone with it.
    cssFrames.forEach(function (rec, key) { if (rec.tab === d.tabId) cssFrames.delete(key); });
  }
  cssFrames.set(cssKey(d.tabId, d.frameId), { tab: d.tabId, url: d.url, css: '' });
  cssApply(d.tabId, d.frameId);
}, { url: [{ schemes: ['http', 'https'] }] });

if (browser.tabs.onRemoved) {
  browser.tabs.onRemoved.addListener(function (tab) {
    cssFrames.forEach(function (rec, key) { if (rec.tab === tab) cssFrames.delete(key); });
  });
}

browser.storage.local.get('sheerCss').then(function (r) {
  if (r.sheerCss && Array.isArray(r.sheerCss.rules)) cssState = r.sheerCss;
  // Pages committed before the rules were read get them now.
  cssFrames.forEach(function (rec, key) { cssApply(rec.tab, Number(key.split(':')[1])); });
});
browser.storage.onChanged.addListener(function (changes, area) {
  if (area !== 'local' || !changes.sheerCss) return;
  cssState = changes.sheerCss.newValue && Array.isArray(changes.sheerCss.newValue.rules) ? changes.sheerCss.newValue : { enabled: true, rules: [] };
  cssFrames.forEach(function (rec, key) { cssApply(rec.tab, Number(key.split(':')[1])); });
});
