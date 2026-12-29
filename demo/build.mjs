/*
 * Builds the online demo: the app's own page files, plus the replay script, next to an existing recording.json.
 *
 *   node demo/build.mjs target/site
 */
import { copyFileSync, existsSync, readFileSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';

const site = process.argv[2];
if (!site || !existsSync(join(site, 'recording.json'))) throw new Error('Run demo/record.mjs first, then: node demo/build.mjs <folder>');

const PAGE = 'src/main/resources/static';
const REPOSITORY = 'https://github.com/Rachit3021/TrustDesk-AI-Support-Operations-Agent';

let html = readFileSync(join(PAGE, 'index.html'), 'utf8').replaceAll('\r\n', '\n');
/** Fails when index.html has changed and the text is not there exactly once, instead of publishing a broken page. */
function replace(from, to) {
  if (html.split(from).length !== 2) throw new Error(`index.html should contain this once: ${from}`);
  html = html.replace(from, () => to);
}

// The site is in a folder (/TrustDesk-.../), so addresses may not start with a slash
replace('href="/favicon.ico"', 'href="favicon.ico"');
replace('<link rel="stylesheet" href="/app.css">', '<link rel="stylesheet" href="app.css">\n  <link rel="stylesheet" href="demo.css">');
replace('<script src="/app.js" defer></script>', '<script src="demo.js" defer></script>\n  <script src="app.js" defer></script>');
replace('<title>TrustDesk</title>', '<title>TrustDesk online demo</title>');
replace('<noscript>', `<div class="demo-banner" role="note">
    <span>Online demo: it replays answers recorded from the real app with its offline mock AI. Nothing is sent anywhere.</span>
    <a href="${REPOSITORY}">Code on GitHub</a>
    <button id="demo-reset" type="button">Start again</button>
  </div>
  <noscript>`);
replace('<form id="login-form">', `<div class="demo-enter"><button type="button" class="primary"></button><button type="button" class="primary"></button></div>
    <form id="login-form">`);

writeFileSync(join(site, 'index.html'), html);
for (const file of ['app.js', 'app.css', 'favicon.ico']) copyFileSync(join(PAGE, file), join(site, file));
for (const file of ['demo.js', 'demo.css']) copyFileSync(join('demo', file), join(site, file));
console.log(`Built the online demo in ${site}`);
