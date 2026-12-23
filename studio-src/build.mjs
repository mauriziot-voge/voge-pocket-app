import { build } from 'esbuild';
import { readFileSync, writeFileSync, mkdirSync } from 'node:fs';
const r = await build({ entryPoints: ['src/studio.js'], bundle: true, minify: true, format: 'iife', target: ['chrome100', 'safari16'], write: false, legalComments: 'none' });
let js = r.outputFiles[0].text.replace(/<\/script/gi, '<\\/script');
const html = readFileSync('src/template.html', 'utf8').replace('/*__BUNDLE__*/', () => js);
mkdirSync('out', { recursive: true });
mkdirSync('../app/src/main/assets/www/studio',{recursive:true}); writeFileSync('../app/src/main/assets/www/studio/index.html', html);
console.log('studio.html', (html.length / 1024).toFixed(0) + ' KB, js', (js.length / 1024).toFixed(0) + ' KB');
