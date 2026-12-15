'use strict';
// webOS 6 (2021 LG TVs) runs Chrome 79. Fails the build when the app uses
// something newer: "?." and "??" (Chrome 80), replaceAll and the logical
// assignments (85), .at() (92), flexbox "gap" (84), :focus-visible (86),
// aspect-ratio (88), "inset" (87).
const fs = require('fs');
const path = require('path');
const app = path.join(__dirname, '..', 'app');
const rules = [
  [/\.js$/, /\?\.(?![0-9])/, 'optional chaining "?." (Chrome 80)'],
  [/\.js$/, /\?\?/, 'nullish "??" (Chrome 80)'],
  [/\.js$/, /\.replaceAll\(/, 'String.replaceAll (Chrome 85)'],
  [/\.js$/, /\.at\(-?\d/, 'Array.at (Chrome 92)'],
  [/\.js$/, /\|\|=|&&=|\?\?=/, 'logical assignment (Chrome 85)'],
  [/\.js$/, /\bstructuredClone\(/, 'structuredClone (Chrome 98)'],
  [/\.css$/, /(^|[;{\s])gap\s*:/, 'flexbox/grid "gap" (Chrome 84)'],
  [/\.css$/, /:focus-visible/, ':focus-visible (Chrome 86)'],
  [/\.css$/, /aspect-ratio\s*:/, 'aspect-ratio (Chrome 88)'],
  [/\.css$/, /(^|[;{\s])inset\s*:/, '"inset" (Chrome 87)'],
];
let bad = 0;
// every file in app/js and app/css, also in the sub-folders (the vendored emulator cores)
function filesIn(dir) {
  const out = [];
  const full = path.join(app, dir);
  for (const f of fs.readdirSync(full, { withFileTypes: true })) {
    if (f.isDirectory()) out.push(...filesIn(path.join(dir, f.name)));
    else out.push(path.join(full, f.name));
  }
  return out;
}
for (const dir of ['js', 'css']) {
  for (const file of filesIn(dir)) {
    const f = path.basename(file);
    // comments out (block comments over several lines too), line numbers kept
    const text = fs.readFileSync(file, 'utf8').replace(/\/\*[\s\S]*?\*\//g, (c) => c.replace(/[^\n]/g, ' '));
    text.split('\n').forEach((line, i) => {
      const code = line.replace(/(^|[^:'"])\/\/.*$/, '$1');
      for (const [ext, re, what] of rules) {
        if (ext.test(f) && re.test(code)) { console.log(`${file}:${i + 1}: ${what}`); bad++; }
      }
    });
  }
}
const info = JSON.parse(fs.readFileSync(path.join(app, 'appinfo.json'), 'utf8'));
for (const k of ['id', 'version', 'main', 'title', 'icon']) if (!info[k]) { console.log(`appinfo.json: ${k} missing`); bad++; }
// the version the app shows (Settings, the device list) must be the version of the build
const appJs = fs.readFileSync(path.join(app, 'js', 'app.js'), 'utf8');
const shown = /var VERSION = '([^']+)'/.exec(appJs);
if (!shown) { console.log('app.js: no VERSION'); bad++; }
else if (shown[1] !== info.version) {
  console.log(`app.js: VERSION is ${shown[1]} but appinfo.json says ${info.version}`);
  bad++;
}
if (bad) { console.log(`${bad} problem(s) for webOS 6 / Chrome 79`); process.exit(1); }
console.log('ok: nothing newer than Chrome 79');
