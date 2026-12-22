// Tests the page scripts: the cookie banner reducer and the article sanitizer. Run from tools/: npm install jsdom; node pages.test.js
const { JSDOM } = require('jsdom');
const dir = '../app/src/main/assets/extensions/sheermedia/';
const Banners = require(dir + 'banners.js');
const ReaderClean = require(dir + 'readerclean.js');
let bad = 0, n = 0;
function check(name, ok) { n++; if (!ok) { bad++; console.log('FAIL', name); } else console.log('ok  ', name); }
const yes = () => true;

function scan(body, vis) {
  const dom = new JSDOM('<!DOCTYPE html><html><body>' + body + '</body></html>');
  const r = Banners.scan(dom.window.document, vis || yes);
  return { r, dom };
}

// ---- cookie banners
{
  const { r } = scan('<div id="onetrust-banner-sdk" style="position:fixed;bottom:0"><p>We use cookies</p><button id="onetrust-reject-all-handler">Reject All</button><button id="onetrust-accept-btn-handler">Accept</button></div>');
  check('a known tool: its reject button is pressed', r && r.type === 'click' && r.el.id === 'onetrust-reject-all-handler');
}
{
  const { r } = scan('<div style="position:fixed;bottom:0"><p>This site uses cookies to improve your experience.</p><button>Accept all</button><button>Necessary cookies only</button></div>');
  check('an unknown banner: the necessary-only button is pressed', r && r.type === 'click' && /necessary/i.test(r.el.textContent));
}
{
  const { r } = scan('<div style="position:fixed;bottom:0"><p>We use cookies. By continuing you consent to this.</p><button>Reject</button><button>Accept</button></div>');
  check('plain Reject is pressed', r && r.type === 'click' && r.el.textContent === 'Reject');
}
{
  const { r } = scan('<div style="position:fixed;top:0"><p>We use cookies to make this site work.</p><a href="#" role="button">I agree</a></div>');
  check('a banner that only offers accept is hidden', r && r.type === 'hide');
}
{
  const { r } = scan('<article><p>Our grandmother baked cookies and shared her recipe with us all.</p><button>Decline</button></article>');
  check('a button in the article is left alone', r === null);
}
{
  const { r } = scan('<div style="position:fixed;bottom:0"><p>Subscribe to our newsletter for weekly updates</p><button>No thanks</button><button>Subscribe</button></div>');
  check('a newsletter popup is left alone', r === null);
}
{
  const { r } = scan('<div style="position:fixed;top:0"><a href="/privacy">Privacy</a> <a href="/about">About</a></div>');
  check('a fixed menu is left alone', r === null);
}
{
  const { r } = scan('<div role="dialog"><p>Cookie settings and consent choices for this website</p><button>Reject all</button></div>');
  check('a dialog (not fixed) with a reject button is pressed', r && r.type === 'click');
}
{
  const { r } = scan('<div role="dialog"><p>Cookie settings and consent choices for this website</p><button>Accept</button></div>');
  check('a dialog that is not fixed is never hidden', r === null);
}
{
  const { r } = scan('<div style="position:fixed;bottom:0"><p>We use cookies</p><button>Reject all</button></div>', () => false);
  check('nothing is touched when it is not visible', r === null);
}
{
  const { r } = scan('<div style="position:fixed;bottom:0"><p>We use cookies on this website to give you the best experience.</p><button>Reject cookies for ever and ever and ever</button><button>OK</button></div>');
  check('a long button label is not a reject button', r && r.type === 'hide');
}
{
  const { r, dom } = scan('<div id="b" style="position:fixed;bottom:0"><p>We use cookies on this website.</p><button>Accept</button></div>');
  dom.window.document.body.style.overflow = 'hidden';
  Banners.act(r, dom.window.document);
  const b = dom.window.document.getElementById('b');
  check('hiding sets display none and gives scrolling back', b.style.display === 'none' && dom.window.document.body.style.overflow === '');
}
{
  const dom = new JSDOM('<!DOCTYPE html><html><body><div id="b" style="position:fixed"><p>We use cookies to run this site.</p><button id="rej">Reject all</button></div></body></html>');
  let clicked = false;
  dom.window.document.getElementById('rej').addEventListener('click', () => { clicked = true; });
  Banners.act({ type: 'click', el: dom.window.document.getElementById('rej') }, dom.window.document);
  check('clicking presses the button', clicked);
}
(async () => {
  // a banner that appears after the page loaded
  const dom = new JSDOM('<!DOCTYPE html><html><body><p>hello</p></body></html>');
  const doc = dom.window.document;
  let clicked = false;
  Banners.watch(doc, yes, 3000);
  setTimeout(() => {
    const d = doc.createElement('div');
    d.setAttribute('style', 'position:fixed;bottom:0');
    d.innerHTML = '<p>We use cookies on this website</p><button id="rej">Decline</button>';
    doc.body.appendChild(d);
    doc.getElementById('rej').addEventListener('click', () => { clicked = true; });
  }, 50);
  await new Promise(r => setTimeout(r, 700));
  check('a banner added late is found and pressed', clicked);

  // ---- article sanitizer
  const W = new JSDOM('<!DOCTYPE html><html><body></body></html>').window;
  const doc2 = W.document;
  function clean(html) { const d = doc2.createElement('div'); d.appendChild(ReaderClean.clean(html, doc2)); return d; }
  let c = clean('<p>Hello <b>world</b></p><script>alert(1)</script><p onclick="x()">Two</p>');
  check('scripts are dropped, text and bold stay', !c.innerHTML.includes('script') && c.innerHTML.includes('<b>world</b>') && c.querySelectorAll('p').length === 2);
  check('event handler attributes are dropped', !c.innerHTML.includes('onclick'));
  c = clean('<img src="https://example.com/a.png" onerror="alert(1)" srcset="x 1x" style="x:y">');
  check('an image keeps only src, alt, title and gets lazy loading', c.querySelector('img') && c.querySelector('img').getAttribute('src') === 'https://example.com/a.png' && !c.innerHTML.includes('onerror') && !c.innerHTML.includes('srcset') && !c.innerHTML.includes('style=') && c.querySelector('img').getAttribute('loading') === 'lazy');
  c = clean('<img src="x" onerror="alert(1)"><img src="javascript:alert(1)"><img src="data:image/svg+xml;base64,PHN2Zz4=">');
  check('images with a bad source are dropped (relative, javascript:, svg data)', c.querySelectorAll('img').length === 0);
  c = clean('<img src="data:image/png;base64,iVBORw0KGgo=">');
  check('a small inline png is kept', c.querySelectorAll('img').length === 1);
  c = clean('<a href="javascript:alert(1)">click</a><a href=" JAVASCRIPT:alert(2)">two</a><a href="data:text/html,hi">three</a><a href="//evil.example/x">four</a><a href="file:///etc/passwd">five</a>');
  check('no link keeps a bad address, their text stays', c.querySelectorAll('a').length === 0 && c.textContent === 'clicktwothreefourfive');
  c = clean('<a href="https://ok.example/x?y=1" onmouseover="z()" target="_self">ok</a>');
  const a = c.querySelector('a');
  check('a web link opens in a new tab without referrer rights', a && a.getAttribute('href') === 'https://ok.example/x?y=1' && a.getAttribute('target') === '_blank' && a.getAttribute('rel') === 'noopener noreferrer' && !c.innerHTML.includes('onmouseover'));
  c = clean('<iframe src="https://evil.example"></iframe><object data="x"></object><embed src="x"><form action="https://evil"><input name=p><button>go</button></form><svg onload="alert(1)"><circle/></svg><math><mi>x</mi></math><video src="v.mp4"></video><link rel=stylesheet href="x"><style>p{}</style>');
  check('frames, objects, forms, svg, math, media, styles are all gone with their content', c.innerHTML === '');
  c = clean('<custom-tag>kept text</custom-tag><section><div><span>deep</span></div></section>');
  check('an unknown element keeps its text, known containers stay', c.textContent === 'kept textdeep' && c.querySelector('section div span'));
  c = clean('<table><tr><td colspan="2" style="x">a</td><td colspan="javascript:1">b</td></tr></table>');
  check('table cells keep a numeric colspan only', c.querySelector('td').getAttribute('colspan') === '2' && c.querySelectorAll('td')[1].getAttribute('colspan') === null && !c.innerHTML.includes('style'));
  c = clean('<p>a</p><template><script>alert(1)</script></template><noscript><img src="https://x/y.png"></noscript>');
  check('template and noscript are dropped', c.querySelectorAll('img').length === 0 && c.textContent === 'a');
  c = clean('');
  check('empty input gives nothing', c.innerHTML === '');
  c = clean('<p>' + 'x'.repeat(100000) + '</p>');
  check('a very long paragraph passes through', c.textContent.length === 100000);
  check('safeUrl allows only http and https', ReaderClean.safeUrl('https://a.b') && ReaderClean.safeUrl('HTTP://a.b') && !ReaderClean.safeUrl('ftp://a.b') && !ReaderClean.safeUrl('javascript:1') && !ReaderClean.safeUrl('') && !ReaderClean.safeUrl(null));

  // ---- custom CSS: which rules apply to a page
  const Css = require(dir + 'cssmatch.js');
  check('a site matches itself and its subdomains', Css.matchSite('example.com', 'https://example.com/a') && Css.matchSite('example.com', 'https://www.example.com/') && Css.matchSite('*.example.com', 'http://a.b.example.com/x'));
  check('a similar name does not match', !Css.matchSite('example.com', 'https://notexample.com/') && !Css.matchSite('example.com', 'https://example.com.evil.net/') && !Css.matchSite('example.com', 'https://example.org/'));
  check('a path narrows it', Css.matchSite('example.com/forum', 'https://example.com/forum/t/1') && !Css.matchSite('example.com/forum', 'https://example.com/shop') && Css.matchSite('example.com/forum*', 'https://example.com/Forum/x'));
  check('a star matches every web page and nothing else', Css.matchSite('*', 'https://a.b/') && !Css.matchSite('*', 'about:blank') && !Css.matchSite('*', 'moz-extension://x/y.html') && !Css.matchSite('*', 'file:///a'));
  check('an empty or odd pattern matches nothing', !Css.matchSite('', 'https://a.b/') && !Css.matchSite('   ', 'https://a.b/') && !Css.matchSite('exa mple.com', 'https://a.b/') && !Css.matchSite('example.com', 'not a url'));
  check('a scheme and a port in the pattern are ignored', Css.matchSite('https://example.com:8080', 'http://example.com/'));
  const st = { enabled: true, rules: [{ pattern: 'example.com', css: 'a{color:red}' }, { pattern: '*', css: 'b{margin:0}', enabled: false }, { pattern: 'other.net', css: 'x{}' }, { pattern: '*.example.com', css: 'i{}' }, { pattern: 'example.com', css: '' }] };
  check('cssFor joins the matching enabled rules in order', Css.cssFor(st, 'https://www.example.com/') === 'a{color:red}\ni{}');
  check('cssFor gives nothing when switched off or empty', Css.cssFor({ enabled: false, rules: st.rules }, 'https://example.com/') === '' && Css.cssFor(null, 'https://example.com/') === '' && Css.cssFor({ rules: 5 }, 'https://example.com/') === '');

  // ---- custom CSS: the page where the rules are written
  const fs = require('fs');
  const wait = (ms) => new Promise((r) => setTimeout(r, ms));
  async function stylesPage(initial, search) {
    const dom = new JSDOM(fs.readFileSync(dir + 'styles.html', 'utf8'), { runScripts: 'outside-only', url: 'https://ext.test/styles.html' + (search || '') });
    const store = initial ? { sheerCss: initial } : {};
    dom.window.browser = { storage: { local: { get: async (k) => ({ [k]: store[k] }), set: async (o) => { Object.assign(store, JSON.parse(JSON.stringify(o))); } } } };
    dom.window.SheerCss = Css;
    dom.window.scrollTo = () => {};
    dom.window.eval(fs.readFileSync(dir + 'styles.js', 'utf8'));
    await wait(30);
    const doc = dom.window.document;
    const $ = (id) => doc.getElementById(id);
    const click = async (el) => { el.dispatchEvent(new dom.window.Event('click', { bubbles: true })); await wait(30); };
    return { dom, store, doc, $, click };
  }
  {
    const pg = await stylesPage(null);
    check('styles page: empty at first, switch on', /No rules yet/.test(pg.$('list').textContent) && pg.$('master').checked);
    await pg.click(pg.$('add'));
    check('styles page: Add opens the editor', !pg.$('editor').hidden && pg.$('home').hidden && pg.$('del').hidden);
    await pg.click(pg.$('save'));
    check('styles page: a rule without a site is not saved', !pg.$('editor').hidden && !pg.store.sheerCss && /site/i.test(pg.$('toast').textContent));
    pg.$('name').value = 'Hide the sidebar'; pg.$('pattern').value = 'example.com'; pg.$('css').value = '.side { display: none !important; }';
    await pg.click(pg.$('save'));
    const r0 = pg.store.sheerCss && pg.store.sheerCss.rules[0];
    check('styles page: Save stores the rule and shows the list', r0 && r0.name === 'Hide the sidebar' && r0.pattern === 'example.com' && r0.css.indexOf('.side') === 0 && r0.enabled === true && pg.$('editor').hidden && pg.doc.querySelectorAll('.rule').length === 1);
    const sw = pg.doc.querySelector('.rule input'); sw.checked = false; sw.dispatchEvent(new pg.dom.window.Event('change', { bubbles: true })); await wait(30);
    check('styles page: the switch on a rule turns it off', pg.store.sheerCss.rules[0].enabled === false);
    pg.$('master').checked = false; pg.$('master').dispatchEvent(new pg.dom.window.Event('change', { bubbles: true })); await wait(30);
    check('styles page: the main switch turns everything off', pg.store.sheerCss.enabled === false);
    await pg.click(pg.doc.querySelector('.rule .t'));
    check('styles page: a rule opens for editing with its text', !pg.$('editor').hidden && pg.$('pattern').value === 'example.com' && !pg.$('del').hidden);
    await pg.click(pg.$('del'));
    check('styles page: Delete removes it', pg.store.sheerCss.rules.length === 0 && pg.$('home').hidden === false);
  }
  {
    const pg = await stylesPage({ enabled: true, rules: [{ id: 'a', name: 'n', pattern: 'foo.com', css: 'p{}', enabled: true }] }, '?site=foo.com');
    check('styles page: ?site= opens the rule that already has that site', !pg.$('editor').hidden && pg.$('css').value === 'p{}' && !pg.$('del').hidden);
    const q = await stylesPage(null, '?site=new.example');
    check('styles page: ?site= for a new site opens an empty rule with the site filled in', !q.$('editor').hidden && q.$('pattern').value === 'new.example' && q.$('css').value === '' && q.$('del').hidden);
  }
  console.log(n + ' checks, ' + (n - bad) + ' passed' + (bad ? ', ' + bad + ' FAILED' : ' - ALL PASSED'));
  process.exit(bad ? 1 : 0);
})();
