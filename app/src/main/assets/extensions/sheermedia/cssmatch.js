'use strict';

// Which of the owner's style rules apply to a page. Plain functions with no browser API, so the background script, the Custom CSS page
// and the tests all run the same code.

(function (root) {
  // "example.com" (the site and its subdomains), "*.example.com" (the same), "example.com/forum" (only paths that start so) or "*" (every site).
  // Returns null for anything that cannot be used.
  function parse(pattern) {
    var p = String(pattern || '').trim().toLowerCase();
    if (!p) return null;
    if (p === '*') return { all: true };
    p = p.replace(/^https?:\/\//, '');
    var slash = p.indexOf('/');
    var host = slash < 0 ? p : p.slice(0, slash);
    var path = slash < 0 ? '' : p.slice(slash).replace(/\*+$/, '');
    host = host.replace(/^\*\./, '').replace(/:\d+$/, '');
    if (!host || /[^a-z0-9.\-]/.test(host)) return null;
    return { host: host, path: path };
  }

  function matchSite(pattern, url) {
    var rule = parse(pattern);
    if (!rule) return false;
    var u;
    try { u = new URL(url); } catch (e) { return false; }
    if (u.protocol !== 'http:' && u.protocol !== 'https:') return false;
    if (rule.all) return true;
    var h = u.hostname.toLowerCase();
    if (h !== rule.host && !h.endsWith('.' + rule.host)) return false;
    return !rule.path || u.pathname.toLowerCase().indexOf(rule.path) === 0;
  }

  // The CSS to put on a page: the enabled rules that match, in the order they are listed, so a later rule wins a tie.
  function cssFor(state, url) {
    if (!state || state.enabled === false || !Array.isArray(state.rules)) return '';
    var out = [];
    for (var i = 0; i < state.rules.length; i++) {
      var r = state.rules[i];
      if (r && r.enabled !== false && r.css && matchSite(r.pattern, url)) out.push(String(r.css));
    }
    return out.join('\n');
  }

  var api = { parse: parse, matchSite: matchSite, cssFor: cssFor };
  root.SheerCss = api;
  if (typeof module !== 'undefined' && module.exports) module.exports = api;
})(typeof self !== 'undefined' ? self : this);
