'use strict';

// The pages saved with Save in Reader view. They are kept in the extension's storage on this phone and open without internet.

(function () {
  const box = document.getElementById('items');
  const count = document.getElementById('count');

  function ago(ms) {
    const d = Math.floor((Date.now() - ms) / 86400000);
    if (d <= 0) return 'today';
    if (d === 1) return 'yesterday';
    if (d < 30) return d + ' days ago';
    return Math.floor(d / 30) + ' months ago';
  }

  async function items() {
    const r = await browser.storage.local.get('readingList');
    return Array.isArray(r.readingList) ? r.readingList : [];
  }

  async function remove(url, row) {
    row.classList.add('gone');
    setTimeout(async function () {
      const rest = (await items()).filter(function (x) { return x.url !== url; });
      await browser.storage.local.set({ readingList: rest });
      draw();
    }, 260);
  }

  async function draw() {
    const list = await items();
    box.textContent = '';
    count.textContent = list.length === 0 ? 'Nothing saved yet. Open an article, tap Reader view in the menu, then Save.' : (list.length === 1 ? '1 page, readable without internet' : list.length + ' pages, readable without internet');
    list.forEach(function (it, i) {
      const row = document.createElement('div');
      row.className = 'item';
      row.style.animationDelay = Math.min(i, 10) * 30 + 'ms';
      const a = document.createElement('a');
      a.className = 'open';
      a.href = 'reader.html?saved=1&url=' + encodeURIComponent(it.url);
      const t = document.createElement('div');
      t.className = 't';
      t.textContent = it.title || it.url;
      const s = document.createElement('div');
      s.className = 's';
      s.textContent = [it.site, it.words > 0 ? Math.max(1, Math.round(it.words / 220)) + ' min' : '', ago(it.added)].filter(Boolean).join('  \u00b7  ');
      a.appendChild(t);
      a.appendChild(s);
      const del = document.createElement('button');
      del.textContent = 'Remove';
      del.addEventListener('click', function () { remove(it.url, row); });
      row.appendChild(a);
      row.appendChild(del);
      box.appendChild(row);
    });
  }

  draw().catch(function () { count.textContent = 'The reading list could not be opened.'; });
})();
