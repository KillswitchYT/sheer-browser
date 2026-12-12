'use strict';

// Tells Sheer which user name or email is typed next to a password field, so a saved or strong password can be stored together with it.
// It reads only that one field (never a password), sends it only to this app, and does nothing on pages without a password field.

const FormScan = (function () {
  const USER_HINT = /user|e-?mail|login|account|identi|phone|mobile|\bid\b/i;
  const NOT_USER = /search|captcha|otp|verif|coupon|promo|zip|postal|card|cvv|code/i;
  const TEXTY = { text: 1, email: 1, tel: 1, '': 1 };
  const FOLLOWING = 4; // Node.DOCUMENT_POSITION_FOLLOWING

  function attrText(i) {
    return [i.name, i.id, i.placeholder, i.getAttribute('aria-label')].join(' ');
  }

  function score(i, pw) {
    const ac = (i.getAttribute('autocomplete') || '').toLowerCase();
    let s = 0;
    if (/\busername\b/.test(ac)) s += 100;
    else if (/\bemail\b/.test(ac)) s += 90;
    if ((i.type || '').toLowerCase() === 'email') s += 80;
    if (USER_HINT.test(attrText(i))) s += 40;
    if (i.compareDocumentPosition(pw) & FOLLOWING) s += 20; // before the password field is far more likely
    return s;
  }

  // {user, hasUser, passwords} for the page, or null when there is no visible password field.
  // user is what is typed in the most likely user name field next to the password field the person is on.
  function analyze(doc, isVisible) {
    const pws = Array.prototype.filter.call(doc.querySelectorAll('input[type=password]'), isVisible);
    if (!pws.length) return null;
    const pw = pws.indexOf(doc.activeElement) >= 0 ? doc.activeElement : pws[0];
    const scope = pw.form || doc;
    let best = null;
    let bestScore = 0;
    Array.prototype.forEach.call(scope.querySelectorAll('input'), function (i) {
      if (i === pw || i.disabled || !isVisible(i)) return;
      if (TEXTY[(i.type || 'text').toLowerCase()] !== 1) return;
      const sc = score(i, pw);
      if (NOT_USER.test(attrText(i)) && sc < 90) return;
      if (sc >= 20 && sc >= bestScore) { best = i; bestScore = sc; } // on a tie the later one wins: it is closer to the password field
    });
    return { user: best ? String(best.value || '').trim().slice(0, 200) : '', hasUser: best !== null, passwords: pws.length };
  }

  return { analyze: analyze };
})();

(function () {
  if (typeof browser === 'undefined') return;
  let timer = null;
  let lastKey = '';

  function visible(el) {
    const r = el.getBoundingClientRect();
    if (r.width <= 0 || r.height <= 0) return false;
    const s = getComputedStyle(el);
    return s.visibility !== 'hidden' && s.display !== 'none';
  }

  function report() {
    timer = null;
    let r;
    try { r = FormScan.analyze(document, visible); } catch (e) { return; }
    if (!r) return;
    const key = r.user + '|' + r.hasUser;
    if (key === lastKey) return;
    lastKey = key;
    browser.runtime.sendMessage({ type: 'form', origin: location.origin, user: r.user, hasUser: r.hasUser }).catch(function () {});
  }

  function soon(ms) {
    if (timer !== null) clearTimeout(timer);
    timer = setTimeout(report, ms);
  }

  // Only moments when a value is settled: leaving a field, moving to another, sending the form. Never every key.
  document.addEventListener('focusin', function () { soon(300); }, true);
  document.addEventListener('change', function () { soon(150); }, true);
  document.addEventListener('submit', function () { soon(0); }, true);
  document.addEventListener('click', function () { soon(150); }, true);
  setTimeout(function () { soon(0); }, 1500);
})();

if (typeof module !== 'undefined') module.exports = FormScan;
