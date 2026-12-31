// The media sniffer and the cookie port in sheermedia/background.js, with a stand-in for the browser. Run: node sniffer.test.js
const fs = require('fs'), vm = require('vm'), assert = require('assert');
// Without "geckoViewAddons" the engine takes every message to the app for a desktop helper program and drops it, silently.
const manifest = JSON.parse(fs.readFileSync(__dirname + '/../app/src/main/assets/extensions/sheermedia/manifest.json', 'utf8'));
['geckoViewAddons', 'nativeMessaging'].forEach((p) => assert(manifest.permissions.includes(p), 'manifest permission ' + p));
const sent = [], on = {}, port = { posted: [], postMessage(m) { this.posted.push(m); } };
const all = {};
const listener = (name) => ({ addListener: (f) => { (all[name] = all[name] || []).push(f); on[name] = (...a) => all[name].forEach((g) => g(...a)); } });
port.onMessage = listener('port'); port.onDisconnect = listener('gone');
const browser = {
  webRequest: { onHeadersReceived: listener('headers') },
  webNavigation: { onBeforeNavigate: listener('before'), onCommitted: listener('committed') },
  runtime: { sendNativeMessage: (app, m) => { sent.push(m); return Promise.resolve({}); }, connectNative: () => port, onMessage: listener('message') },
  storage: { local: { get: () => Promise.resolve({}) }, onChanged: listener('stored') },
  tabs: { insertCSS: () => Promise.resolve(), removeCSS: () => Promise.resolve(), onRemoved: listener('closed'), onUpdated: listener('updated'), sendMessage: () => Promise.resolve(), query: () => Promise.resolve([]) },
  cookies: { getAll: () => Promise.resolve([{ name: 'a', value: '1' }, { name: 'b', value: '2' }]) },
};
vm.runInNewContext(fs.readFileSync(__dirname + '/../app/src/main/assets/extensions/sheermedia/background.js', 'utf8'), { browser, URL, setTimeout, console, SheerCss: { cssFor: () => '' } });
const ask = (url, more) => on.headers(Object.assign({ url, statusCode: 206, tabId: 3, documentUrl: 'https://site.test/p',
  responseHeaders: [{ name: 'Content-Type', value: 'video/mp4' }, { name: 'Content-Range', value: 'bytes 0-9/1000' }] }, more));

ask('https://v.fbcdn.net/x.mp4?bytestart=0&byteend=9&oh=a%2Fb');
ask('https://v.fbcdn.net/x.mp4?bytestart=10&byteend=19&oh=a%2Fb');
assert.strictEqual(sent.length, 1, 'two slices are one video');
assert.strictEqual(sent[0].url, 'https://v.fbcdn.net/x.mp4?oh=a%2Fb', 'the rest of the address is left as it was');
assert.strictEqual(sent[0].size, -1);

ask('https://cdn.test/w.m3u8', { tabId: -1, originUrl: 'https://site.test/sw.js' });
assert.strictEqual(sent.length, 1, 'a worker request with no known tab is dropped');
on.committed({ tabId: 7, frameId: 0, url: 'https://site.test/watch' });
ask('https://cdn.test/w.m3u8', { tabId: -1, originUrl: 'https://site.test/sw.js' });
assert.deepStrictEqual([sent[1].tab, sent[1].page], [7, 'https://site.test/watch']);
ask('https://cdn.test/own.m3u8', { tabId: -1, originUrl: undefined, documentUrl: undefined });
assert.strictEqual(sent.length, 2, "the app's own requests are not listed");

const seen = (url, type, size, tab, extra) => {
  const before = sent.length;
  const h = [{ name: 'Content-Type', value: type }, { name: 'Content-Length', value: String(size) }].concat(extra || []);
  ask(url, { statusCode: 200, tabId: tab, responseHeaders: h });
  return sent.length > before;
};
assert(seen('https://a.test/s.aac', 'audio/aac', 4000000, 20), 'an aac file');
assert(seen('https://a.test/live', 'audio/aacp', -1, 20), 'an aac radio stream');
assert(seen('https://a.test/c.mp3', 'audio/mpeg', 100000, 20), 'a short clip');
assert(!seen('https://a.test/blip.mp3', 'audio/mpeg', 5000, 20), 'not a click sound');
assert(seen('https://a.test/get?id=1', 'application/ogg', 4000000, 20), 'application/ogg');
assert(seen('https://a.test/get?id=2', 'application/octet-stream', 4000000, 20, [{ name: 'Content-Disposition', value: 'attachment; filename="Song.MP3"' }]), 'named by the header');
assert.strictEqual(sent[sent.length - 1].mime, 'audio/mp3');
assert(seen('https://a.test/t?range=0-999&k=1', 'audio/mp4', 1000, 20), 'a slice by range');
assert.strictEqual(sent[sent.length - 1].url, 'https://a.test/t?k=1');
assert(seen('https://a.test/x.mpd', 'application/dash+xml', 900, 21), 'a manifest');
assert.strictEqual(sent[sent.length - 1].kind, 'dash');
assert(!seen('https://a.test/seg1.aac', 'audio/aac', 4000000, 21), 'aac pieces stay out once there is a playlist');
assert(!seen('https://a.test/seg1.ts', 'video/mp2t', 4000000, 21), 'and ts pieces');
assert(!seen('https://a.test/seg1.m4s', 'audio/mp4', 4000000, 20), 'm4s never');

// A player that made no request (media.js heard it): listed a moment later, with the size an earlier request announced.
const player = (url, tab) => on.message({ type: 'media', url: url, audio: true }, { tab: { id: tab, url: 'https://site.test/again' }, url: 'https://site.test/again' });
assert(seen('https://a.test/held.mp3', 'audio/mpeg', 1400000, 30), 'first request');
on.before({ tabId: 30, frameId: 0 });
player('https://a.test/held.mp3', 30);
player('https://a.test/never-asked.mp3', 30);
player('https://a.test/blip.mp3', 30);
// Heard from resource timing: sized when the page fetched it whole, and left out on a page that has a playlist (its pieces).
const timed = (url, tab, size) => on.message({ type: 'media', url: url, audio: true, fetched: true, size: size }, { tab: { id: tab, url: 'https://site.test/again' } });
timed('https://a.test/stored.mp3', 30, 90000);
timed('https://a.test/tiny.mp3', 30, 4000);
assert(seen('https://a.test/list.m3u8', 'application/vnd.apple.mpegurl', 900, 31), 'a playlist');
const atList = sent.length;
timed('https://a.test/piece7.m4a', 31, -1);
const before = atList;
setTimeout(() => {
  const late = sent.slice(before).map((m) => [m.url.split('/').pop(), m.size, m.mime]);
  assert.strictEqual(JSON.stringify(late), JSON.stringify([['held.mp3', 1400000, 'audio/mpeg'], ['never-asked.mp3', -1, 'audio/mp3'], ['stored.mp3', 90000, 'audio/mp3']]));
  console.log('sniffer: page players passed');
}, 1700);

on.port({ id: 5, url: 'https://site.test/f' });
setTimeout(() => {
  assert.strictEqual(JSON.stringify(port.posted), JSON.stringify([{ id: 5, cookie: 'a=1; b=2' }]));
  console.log('sniffer: all checks passed');
}, 20);
