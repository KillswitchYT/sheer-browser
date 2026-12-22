// Tests the page script that finds the user name field. Run from tools/: npm install jsdom; node forms.test.js
const { JSDOM } = require('jsdom');
const FormScan = require('../app/src/main/assets/extensions/sheermedia/forms.js');
let bad = 0, n = 0;
function run(name, html, want, vis) {
  n++;
  const dom = new JSDOM(html);
  const r = FormScan.analyze(dom.window.document, vis || (() => true));
  const ok = (want === null) ? r === null : (r && r.user === want.user && r.hasUser === want.hasUser && (want.pw === undefined || r.passwords === want.pw));
  if (!ok) { bad++; console.log('FAIL', name, JSON.stringify(r)); } else console.log('ok  ', name);
}
run('login with email field', '<form><input name=email type=email value="a@b.c"><input type=password></form>', { user: 'a@b.c', hasUser: true });
run('login with plain username', '<form><input name=login value=" bob "><input type=password></form>', { user: 'bob', hasUser: true });
run('sign up: email + username + password + confirm (autocomplete)', '<form><input type=email name=e value="x@y.z"><input autocomplete=username value="newbie"><input type=password><input type=password></form>', { user: 'newbie', hasUser: true, pw: 2 });
run('sign up: email only', '<form><input type=text name=emailaddr value="m@n.o"><input type=password name=p><input type=password name=p2></form>', { user: 'm@n.o', hasUser: true });
run('reset page: two password fields only', '<form><input type=password><input type=password></form>', { user: '', hasUser: false, pw: 2 });
run('no password field at all', '<form><input name=email value="a@b.c"></form>', null);
run('search box in another form is ignored', '<form><input name=q value="cats"></form><form><input type=password></form>', { user: '', hasUser: false });
run('captcha field is not the user name', '<form><input name=captcha value="XJ4"><input name=email type=email value="a@b.c"><input type=password></form>', { user: 'a@b.c', hasUser: true });
run('hidden username field is ignored', '<form><input id=u autocomplete=username value="ghost"><input type=password></form>', { user: '', hasUser: false }, (el) => el.id !== 'u');
run('no form element: inputs in divs', '<div><input name=user value="zed"></div><div><input type=password></div>', { user: 'zed', hasUser: true });
run('phone login', '<form><input type=tel name=phone value="+201000"><input type=password></form>', { user: '+201000', hasUser: true });
run('empty user field still counts as present', '<form><input name=username><input type=password></form>', { user: '', hasUser: true });
run('field after the password is a weaker guess but still ok when nothing else', '<form><input type=password><input name=username value="late"></form>', { user: 'late', hasUser: true });
run('checkbox and hidden inputs ignored', '<form><input type=hidden name=user value="h"><input type=checkbox name=remember><input name=email value="e@f.g"><input type=password></form>', { user: 'e@f.g', hasUser: true });
run('value is cut to 200 characters and trimmed', '<form><input name=email value="' + ' ' + 'a'.repeat(300) + '"><input type=password></form>', { user: 'a'.repeat(200), hasUser: true });
console.log(`${n} cases, ${bad} failed`);
process.exit(bad ? 1 : 0);
