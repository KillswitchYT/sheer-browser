'use strict';

// The Custom CSS page: the owner's style rules, kept in this extension's storage on the phone. The background script puts them on pages.

(function () {
  const $ = function (id) { return document.getElementById(id); };
  let state = { enabled: true, rules: [] };
  let editing = null; // the rule being edited; a rule not in state.rules yet is a new one

  function newId() { return Date.now().toString(36) + Math.random().toString(36).slice(2, 6); }

  async function load() {
    const r = await browser.storage.local.get('sheerCss');
    const s = r.sheerCss;
    state = { enabled: !s || s.enabled !== false, rules: s && Array.isArray(s.rules) ? s.rules : [] };
  }

  async function save() { await browser.storage.local.set({ sheerCss: state }); }

  function toast(text) {
    const t = $('toast');
    t.textContent = text;
    t.classList.add('on');
    setTimeout(function () { t.classList.remove('on'); }, 1800);
  }

  function drawList() {
    const box = $('list');
    box.textContent = '';
    $('master').checked = state.enabled;
    if (!state.rules.length) {
      const e = document.createElement('div');
      e.className = 'empty';
      e.textContent = 'No rules yet.';
      box.appendChild(e);
      return;
    }
    state.rules.forEach(function (rule) {
      const row = document.createElement('div');
      row.className = 'rule';
      const open = document.createElement('button');
      open.className = 't';
      open.textContent = rule.name || rule.pattern || 'Untitled';
      const sub = document.createElement('small');
      sub.textContent = rule.pattern;
      open.appendChild(sub);
      open.addEventListener('click', function () { edit(rule); });
      const on = document.createElement('input');
      on.type = 'checkbox';
      on.checked = rule.enabled !== false;
      on.setAttribute('aria-label', 'Rule on');
      on.addEventListener('change', async function () { rule.enabled = on.checked; await save(); });
      row.appendChild(open);
      row.appendChild(on);
      box.appendChild(row);
    });
  }

  function show(editor) {
    $('home').hidden = editor;
    $('editor').hidden = !editor;
    window.scrollTo(0, 0);
  }

  function edit(rule) {
    editing = rule;
    const isNew = state.rules.indexOf(rule) < 0;
    $('etitle').textContent = isNew ? 'New rule' : 'Edit rule';
    $('name').value = rule.name || '';
    $('pattern').value = rule.pattern || '';
    $('css').value = rule.css || '';
    $('del').hidden = isNew;
    show(true);
  }

  async function saveRule() {
    const pattern = $('pattern').value.trim();
    if (!SheerCss.parse(pattern)) { toast('Type a site like example.com, or *'); $('pattern').focus(); return; }
    editing.name = $('name').value.trim();
    editing.pattern = pattern;
    editing.css = $('css').value;
    if (editing.enabled === undefined) editing.enabled = true;
    if (state.rules.indexOf(editing) < 0) state.rules.push(editing);
    await save();
    editing = null;
    drawList();
    show(false);
    toast('Saved');
  }

  async function removeRule() {
    state.rules = state.rules.filter(function (r) { return r !== editing; });
    await save();
    editing = null;
    drawList();
    show(false);
    toast('Deleted');
  }

  async function start() {
    await load();
    drawList();
    $('master').addEventListener('change', async function () { state.enabled = $('master').checked; await save(); });
    $('add').addEventListener('click', function () { edit({ id: newId(), name: '', pattern: '', css: '', enabled: true }); });
    $('save').addEventListener('click', saveRule);
    $('cancel').addEventListener('click', function () { editing = null; show(false); });
    $('del').addEventListener('click', removeRule);
    // From the quick menu: ?site=example.com opens the rule for that site, or a new one with the site filled in.
    const site = new URLSearchParams(location.search).get('site');
    if (site) {
      const have = state.rules.filter(function (r) { return r.pattern === site; })[0];
      edit(have || { id: newId(), name: '', pattern: site, css: '', enabled: true });
    }
  }

  start();
})();
