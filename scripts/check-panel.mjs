import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { runInNewContext } from 'node:vm';

const panel = readFileSync(new URL('../src/main/resources/static/index.html', import.meta.url), 'utf8');
const helpers = panel.slice(panel.indexOf('const $'), panel.indexOf('function toast'));
const renderer = panel.slice(panel.indexOf('function draftCard'), panel.indexOf('async function renderFeed'));
const markup = runInNewContext(helpers + renderer + `
    draftCard({id: 42, hasVideo: false, imageUrl: 'javascript:alert(1)',
      channelUrl: 'javascript:alert(2)', text:'<img src=x onerror=alert(3)>'}, true)
`);
assert.match(markup, /src="#"/);
assert.match(markup, /href="#"/);
assert.match(markup, /&lt;img src=x onerror=alert\(3\)&gt;/);
assert.doesNotMatch(markup, /javascript:|<img src=x/);
assert.match(panel, /'ed-detail'\)\.textContent/);
console.log('PASS: проверка реального JS-рендерера на синтетических строках, без браузера.');
