'use strict';

// Looks at a page once it has loaded. When it reads like an article it keeps a clean copy (made with Readability, the code Firefox uses for
// its reader view) in the extension's memory, so Reader view opens at once, with what is on screen, without fetching the page a second time.
// The copy never leaves the phone and is dropped when the app closes. Private tabs are skipped.

(function () {
  if (typeof document === 'undefined' || typeof Readability === 'undefined' || typeof browser === 'undefined') return;
  if (!/^https?:$/.test(location.protocol) || window !== window.top) return;
  if (document.contentType && !/html/i.test(document.contentType)) return;

  // Enough long paragraphs to be an article. Cheap, so it can run on every page.
  function readerable(doc) {
    const nodes = doc.querySelectorAll('p, pre, article');
    let score = 0;
    const max = Math.min(nodes.length, 300);
    for (let i = 0; i < max; i++) {
      const len = (nodes[i].textContent || '').trim().length;
      if (len < 140) continue;
      score += Math.sqrt(len - 140);
      if (score > 20) return true;
    }
    return false;
  }

  function run() {
    try {
      if (!readerable(document)) return;
      const art = new Readability(document.cloneNode(true), { charThreshold: 300 }).parse();
      if (!art || !art.content || art.content.length > 700000) return;
      browser.runtime.sendMessage({
        type: 'article',
        url: location.href.split('#')[0],
        title: String(art.title || document.title || '').slice(0, 300),
        byline: String(art.byline || '').slice(0, 200),
        site: String(art.siteName || location.hostname || '').slice(0, 100),
        lang: String(art.lang || document.documentElement.lang || '').slice(0, 20),
        words: String(art.textContent || '').split(/\s+/).length,
        content: art.content,
      }).catch(function () {});
    } catch (e) { /* a page that cannot be read is simply not offered */ }
  }

  // Pages that build themselves after loading get a moment first.
  setTimeout(run, 1500);
})();
