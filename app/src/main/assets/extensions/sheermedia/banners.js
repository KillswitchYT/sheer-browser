'use strict';

// Reduces cookie banners. It presses "reject" or "necessary only" on the consent tools that are common, and hides a banner that only offers
// "accept". It looks for a few seconds after a page loads and then stops, and it only acts on a banner that stays fixed on the screen and talks
// about cookies or consent. The app says whether it is switched on (Settings > Pages and links). Button words are matched in English only.

const Banners = (function () {
  // The reject buttons of the common consent tools.
  const REJECT_SELECTORS = [
    '#onetrust-reject-all-handler', '.ot-pc-refuse-all-handler',
    '#CybotCookiebotDialogBodyButtonDecline', '#CybotCookiebotDialogBodyLevelButtonLevelOptinDeclineAll',
    '#didomi-notice-disagree-button', '[data-testid="uc-deny-all-button"]', '.cmplz-deny', '.cky-btn-reject',
    '.fc-cta-do-not-consent', '#cn-refuse-cookie', '[data-tid="banner-decline"]', '.osano-cm-denyAll',
    '.iubenda-cs-reject-btn', '.cm-btn-decline', '#truste-consent-required',
  ];
  const BANNER_TEXT = /cookie|consent|gdpr|ccpa|your privacy|privacy choices/i;
  const REJECT_TEXT = /^(reject|decline|refuse|deny|disagree)( all)?( cookies)?$|^(only )?(strictly )?(necessary|essential|required)( cookies)?( only)?$|^(use )?(necessary|essential) cookies only$|^continue without (accepting|agreeing)$|^no,? thanks?$/;
  const ACCEPT_TEXT = /^(accept|agree|allow|ok|okay|got it|i agree|i accept|yes,? i agree)\b/;

  function norm(s) { return String(s || '').replace(/\s+/g, ' ').trim(); }
  function labelOf(el) { return norm(el.value || el.textContent || el.getAttribute('aria-label')).toLowerCase().replace(/[.!]+$/, ''); }
  function clickables(root) {
    return Array.prototype.slice.call(root.querySelectorAll('button, a, [role=button], input[type=button], input[type=submit]'));
  }

  // Fixed or sticky on the screen: that is what a banner is. A box inside the article is never touched.
  function isFixed(box) {
    const w = box.ownerDocument.defaultView;
    const p = w.getComputedStyle(box).position;
    return p === 'fixed' || p === 'sticky';
  }

  function isDialog(box) {
    return box.tagName === 'DIALOG' || box.getAttribute('role') === 'dialog' || box.getAttribute('role') === 'alertdialog' || box.getAttribute('aria-modal') === 'true';
  }

  // The first banner found: { type: 'click', el } for a reject button, { type: 'hide', el } for a banner that only offers accept, else null.
  function scan(doc, isVisible) {
    for (const sel of REJECT_SELECTORS) {
      let el = null;
      try { el = doc.querySelector(sel); } catch (e) { el = null; }
      if (el && isVisible(el)) return { type: 'click', el: el };
    }
    const boxes = doc.querySelectorAll('div, section, aside, form, dialog, [role=dialog], [role=alertdialog]');
    let hide = null;
    for (let i = 0; i < boxes.length; i++) {
      const box = boxes[i];
      const fixed = isFixed(box);
      if (!fixed && !isDialog(box)) continue;
      if (!isVisible(box)) continue;
      const text = norm(box.textContent);
      if (text.length < 20 || text.length > 2500 || !BANNER_TEXT.test(text)) continue;
      const buttons = clickables(box);
      if (!buttons.length) continue;
      const reject = buttons.find(function (b) { return REJECT_TEXT.test(labelOf(b)) && isVisible(b); });
      if (reject) return { type: 'click', el: reject };
      if (fixed && !hide && buttons.some(function (b) { return ACCEPT_TEXT.test(labelOf(b)); })) hide = box;
    }
    return hide ? { type: 'hide', el: hide } : null;
  }

  // A page that locks scrolling while its banner is up gets its scrolling back.
  function unlockScroll(doc) {
    [doc.documentElement, doc.body].forEach(function (el) {
      if (el && el.style && /hidden/.test(el.style.overflow || '')) el.style.removeProperty('overflow');
    });
  }

  function act(found, doc) {
    if (found.type === 'click') {
      found.el.click();
    } else {
      found.el.style.setProperty('display', 'none', 'important');
      unlockScroll(doc);
    }
  }

  // Looks now and whenever the page changes, for [ms] milliseconds, and stops after the first banner it deals with.
  function watch(doc, isVisible, ms) {
    const win = doc.defaultView;
    const t0 = Date.now();
    let done = false;
    let timer = null;
    const mo = new win.MutationObserver(function () { if (timer === null && !done) timer = win.setTimeout(check, 250); });
    function stop() { done = true; mo.disconnect(); }
    function check() {
      timer = null;
      if (done) return;
      const found = scan(doc, isVisible);
      if (found) { act(found, doc); stop(); return; }
      if (Date.now() - t0 > ms) stop();
    }
    mo.observe(doc.documentElement, { childList: true, subtree: true });
    check();
    win.setTimeout(stop, ms);
  }

  function seen(el) {
    const cs = el.ownerDocument.defaultView.getComputedStyle(el);
    if (cs.display === 'none' || cs.visibility === 'hidden' || cs.opacity === '0') return false;
    const r = el.getBoundingClientRect();
    return r.width > 0 && r.height > 0;
  }

  if (typeof document !== 'undefined' && typeof browser !== 'undefined' && /^https?:$/.test(location.protocol) && window === window.top) {
    browser.runtime.sendMessage({ type: 'prefs' }).then(function (p) {
      if (p && p.cookieBanners === false) return;
      watch(document, seen, 8000);
    }).catch(function () {});
  }

  return { scan: scan, act: act, watch: watch };
})();

if (typeof module !== 'undefined') module.exports = Banners;
