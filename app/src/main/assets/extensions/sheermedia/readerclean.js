'use strict';

// Rebuilds an article's HTML from a short list of safe elements and attributes. The article comes from a web page, so nothing in it is
// trusted: no scripts, no event handlers, no styles, no forms, no frames. Anything not listed is dropped and its text is kept.

const ReaderClean = (function () {
  const KEEP = new Set(['P', 'H1', 'H2', 'H3', 'H4', 'H5', 'H6', 'A', 'IMG', 'FIGURE', 'FIGCAPTION', 'BLOCKQUOTE', 'UL', 'OL', 'LI', 'PRE', 'CODE',
    'EM', 'STRONG', 'B', 'I', 'U', 'S', 'SUP', 'SUB', 'BR', 'HR', 'TABLE', 'THEAD', 'TBODY', 'TFOOT', 'TR', 'TH', 'TD', 'CAPTION', 'SPAN', 'DIV',
    'SECTION', 'ARTICLE', 'PICTURE', 'DL', 'DT', 'DD', 'SMALL', 'MARK', 'ABBR', 'CITE', 'Q']);
  const DROP = new Set(['SCRIPT', 'STYLE', 'IFRAME', 'OBJECT', 'EMBED', 'NOSCRIPT', 'TEMPLATE', 'FORM', 'INPUT', 'BUTTON', 'SELECT', 'TEXTAREA',
    'SVG', 'MATH', 'VIDEO', 'AUDIO', 'CANVAS', 'LINK', 'META', 'BASE', 'HEAD', 'TITLE', 'FRAME', 'FRAMESET', 'APPLET']);
  const ATTRS = { A: ['href', 'title'], IMG: ['src', 'alt', 'title'], TD: ['colspan', 'rowspan'], TH: ['colspan', 'rowspan'], ABBR: ['title'] };

  // Only web addresses, and small inline pictures. Never javascript:, data: pages, file: or anything else.
  function safeUrl(v, allowData) {
    const t = String(v || '').trim();
    if (/^https?:\/\//i.test(t)) return t;
    if (allowData && /^data:image\/(png|jpe?g|gif|webp);base64,[A-Za-z0-9+/=]+$/i.test(t) && t.length < 400000) return t;
    return null;
  }

  function copyInto(src, out, doc) {
    for (let n = src.firstChild; n; n = n.nextSibling) {
      if (n.nodeType === 3) {
        out.appendChild(doc.createTextNode(n.nodeValue));
      } else if (n.nodeType === 1) {
        const tag = String(n.tagName).toUpperCase();
        if (DROP.has(tag)) continue;
        if (!KEEP.has(tag)) { copyInto(n, out, doc); continue; }
        let name = tag.toLowerCase();
        const keep = {};
        for (const a of (ATTRS[tag] || [])) {
          const v = n.getAttribute(a);
          if (v === null) continue;
          if (a === 'href') { const u = safeUrl(v, false); if (u) keep.href = u; }
          else if (a === 'src') { const u = safeUrl(v, true); if (u) keep.src = u; }
          else if (a === 'colspan' || a === 'rowspan') { if (/^\d{1,3}$/.test(v)) keep[a] = v; }
          else keep[a] = String(v).slice(0, 300);
        }
        if (tag === 'A' && !keep.href) name = 'span';           // a link with no safe address is just text
        if (tag === 'IMG' && !keep.src) continue;               // a picture with no safe source is nothing
        const e = doc.createElement(name);
        for (const k of Object.keys(keep)) e.setAttribute(k, keep[k]);
        if (name === 'a') { e.setAttribute('target', '_blank'); e.setAttribute('rel', 'noopener noreferrer'); }
        if (name === 'img') { e.setAttribute('loading', 'lazy'); e.setAttribute('referrerpolicy', 'no-referrer'); }
        if (tag !== 'IMG' && tag !== 'BR' && tag !== 'HR') copyInto(n, e, doc);
        out.appendChild(e);
      }
    }
  }

  // A fragment of [doc] holding the cleaned article. [html] is parsed in an inert document, so nothing in it runs while it is read.
  function clean(html, doc) {
    const inert = new doc.defaultView.DOMParser().parseFromString(String(html || ''), 'text/html');
    const frag = doc.createDocumentFragment();
    if (inert.body) copyInto(inert.body, frag, doc);
    return frag;
  }

  return { clean: clean, safeUrl: safeUrl };
})();

if (typeof module !== 'undefined') module.exports = ReaderClean;
