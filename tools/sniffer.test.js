// The media sniffer and the cookie port in sheermedia/background.js, with a stand-in for the browser. Run: node sniffer.test.js
const fs = require('fs'), vm = require('vm'), assert = require('assert');
const sent = [], on = {}, port = { posted: [], postMessage(m) { this.posted.push(m); } };
const all = {};
const listener = (name) => ({ addListener: (f) => { (all[name] = all[name] || []).push(f); on[name] = (...a) => all[name].forEach((g) => g(...a)); } });
port.onMessage = listener('port'); port.onDisconnect = listener('gone');
const browser = {
  webRequest: { onHeadersReceived: listener('headers') },
  webNavigation: { onBeforeNavigate: listener('before'), onCommitted: listener('committed') },
  runtime: { sendNativeMessage: (app, m) => { sent.push(m); return Promise.resolve({}); }, connectNative: () => port, onMessage: { addListener() {} } },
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

on.port({ id: 5, url: 'https://site.test/f' });
setTimeout(() => {
  assert.strictEqual(JSON.stringify(port.posted), JSON.stringify([{ id: 5, cookie: 'a=1; b=2' }]));
  console.log('sniffer: all checks passed');
}, 20);
