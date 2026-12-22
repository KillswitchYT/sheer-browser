'use strict';

// Reader view: an article without the page around it. The article comes from the copy that reader-scan.js made while the page was open,
// from the reading list when opened from there, or failing both from a fresh plain fetch of the address (without cookies) read with Readability.
// Whatever the source, it is rebuilt through ReaderClean before it is shown.

(function () {
  const params = new URLSearchParams(location.search);
  const target = params.get('url') || '';
  const fromList = params.get('saved') === '1';
  const autoSave = params.get('save') === '1';
  const root = document.documentElement;
  const $ = function (id) { return document.getElementById(id); };
  let article = null;

  const prefs = {
    get: function (k, d) { try { const v = localStorage.getItem('reader.' + k); return v === null ? d : v; } catch (e) { return d; } },
    set: function (k, v) { try { localStorage.setItem('reader.' + k, String(v)); } catch (e) { /* not kept */ } },
  };
  const THEMES = ['auto', 'light', 'sepia', 'dark'];
  const THEME_NAMES = { auto: 'Auto', light: 'Light', sepia: 'Sepia', dark: 'Dark' };

  function applyLook() {
    const size = Math.min(32, Math.max(14, Number(prefs.get('size', 19)) || 19));
    root.style.setProperty('--fs', size + 'px');
    const theme = THEMES.indexOf(prefs.get('theme', 'auto')) >= 0 ? prefs.get('theme', 'auto') : 'auto';
    if (theme === 'auto') root.removeAttribute('data-theme'); else root.setAttribute('data-theme', theme);
    document.body.classList.toggle('serif', prefs.get('font', 'sans') === 'serif');
    $('theme').textContent = THEME_NAMES[theme];
    $('font').textContent = prefs.get('font', 'sans') === 'serif' ? 'Sans' : 'Serif';
  }

  let toastTimer = null;
  function toast(text) {
    const t = $('toast');
    t.textContent = text;
    t.classList.add('show');
    if (toastTimer) clearTimeout(toastTimer);
    toastTimer = setTimeout(function () { t.classList.remove('show'); }, 2200);
  }

  function fail(text) {
    const page = $('page');
    page.textContent = '';
    const p = document.createElement('p');
    p.id = 'status';
    p.textContent = text;
    page.appendChild(p);
    if (/^https?:\/\//i.test(target)) {
      const a = document.createElement('a');
      a.className = 'home';
      a.href = target;
      a.textContent = 'Open the page itself';
      page.appendChild(a);
    }
    $('save').disabled = true;
  }

  function show(a) {
    article = a;
    document.title = a.title || 'Reader view';
    const page = $('page');
    page.textContent = '';
    const h1 = document.createElement('h1');
    h1.textContent = a.title || target;
    page.appendChild(h1);
    const meta = document.createElement('p');
    meta.className = 'meta';
    const bits = [];
    if (a.site) bits.push(a.site);
    if (a.byline) bits.push(a.byline);
    if (a.words > 0) bits.push(Math.max(1, Math.round(a.words / 220)) + ' min read');
    meta.textContent = bits.join('  \u00b7  ');
    page.appendChild(meta);
    const body = document.createElement('div');
    body.id = 'body';
    if (a.lang) body.lang = a.lang;
    body.appendChild(ReaderClean.clean(a.content, document));
    page.appendChild(body);
    if (/^https?:\/\//i.test(a.url || target)) {
      const a2 = document.createElement('a');
      a2.className = 'home';
      a2.href = a.url || target;
      a2.target = '_blank';
      a2.rel = 'noopener noreferrer';
      a2.textContent = 'Open the page itself';
      page.appendChild(a2);
    }
    $('save').disabled = false;
    refreshSave();
  }

  // The reading list: kept in the extension's own storage, on this phone only.
  async function list() {
    const r = await browser.storage.local.get('readingList');
    return Array.isArray(r.readingList) ? r.readingList : [];
  }

  async function refreshSave() {
    try {
      const have = (await list()).some(function (x) { return x.url === article.url; });
      $('save').textContent = have ? 'Saved' : 'Save';
      $('save').classList.toggle('on', have);
    } catch (e) { /* storage not there */ }
  }

  async function saveToList() {
    if (!article) return;
    const items = await list();
    const i = items.findIndex(function (x) { return x.url === article.url; });
    if (i >= 0) {
      items.splice(i, 1);
      await browser.storage.local.set({ readingList: items });
      toast('Removed from your reading list');
    } else {
      items.unshift({
        url: article.url, title: article.title, site: article.site, byline: article.byline, lang: article.lang, words: article.words,
        content: article.content, added: Date.now(),
      });
      await browser.storage.local.set({ readingList: items.slice(0, 200) });
      toast('Saved to your reading list, readable without internet');
    }
    refreshSave();
  }

  async function fetchArticle(url) {
    const res = await fetch(url, { credentials: 'omit', redirect: 'follow' });
    if (!res.ok) throw new Error('status ' + res.status);
    const html = await res.text();
    const doc = new DOMParser().parseFromString(html, 'text/html');
    const base = doc.createElement('base');
    base.href = res.url || url;
    doc.head.insertBefore(base, doc.head.firstChild);
    const a = new Readability(doc, { charThreshold: 300 }).parse();
    if (!a || !a.content) throw new Error('not an article');
    return {
      url: url, title: a.title || '', byline: a.byline || '', site: a.siteName || new URL(url).hostname, lang: a.lang || '',
      words: String(a.textContent || '').split(/\s+/).length, content: a.content,
    };
  }

  async function load() {
    if (!/^https?:\/\//i.test(target)) { fail('This page cannot be shown in Reader view.'); return; }
    const clean = target.split('#')[0];
    try {
      if (fromList) {
        const hit = (await list()).find(function (x) { return x.url === clean; });
        if (hit) { show(hit); return; }
      }
      const cached = await browser.runtime.sendMessage({ type: 'getArticle', url: clean });
      if (cached) { show(cached); return; }
      show(await fetchArticle(clean));
    } catch (e) {
      fail('Reader view is not available for this page. It may not be an article, or it may need you to be signed in.');
      return;
    }
    if (autoSave) {
      try { if (!(await list()).some(function (x) { return x.url === article.url; })) await saveToList(); else toast('Already in your reading list'); } catch (e) { /* storage not there */ }
    }
  }

  $('smaller').addEventListener('click', function () { prefs.set('size', Math.max(14, Number(prefs.get('size', 19)) - 2)); applyLook(); });
  $('bigger').addEventListener('click', function () { prefs.set('size', Math.min(32, Number(prefs.get('size', 19)) + 2)); applyLook(); });
  $('font').addEventListener('click', function () { prefs.set('font', prefs.get('font', 'sans') === 'serif' ? 'sans' : 'serif'); applyLook(); });
  $('theme').addEventListener('click', function () {
    const i = THEMES.indexOf(prefs.get('theme', 'auto'));
    prefs.set('theme', THEMES[(i + 1) % THEMES.length]);
    applyLook();
  });
  $('save').addEventListener('click', function () { saveToList().catch(function () { toast('Could not save it'); }); });

  applyLook();
  load();
})();
