import { build } from 'esbuild';
import { readFileSync, writeFileSync, mkdirSync } from 'node:fs';
const r = await build({ entryPoints: ['src/studio.js'], bundle: true, minify: true, format: 'iife', target: ['chrome100', 'safari16'], write: false, legalComments: 'none' });
let js = r.outputFiles[0].text.replace(/<\/script/gi, '<\\/script');
const html = readFileSync('src/template.html', 'utf8').replace('/*__BUNDLE__*/', () => js);
mkdirSync('out', { recursive: true });
mkdirSync('../app/src/main/assets/www/studio',{recursive:true}); writeFileSync('../app/src/main/assets/www/studio/index.html', html);
console.log('studio.html', (html.length / 1024).toFixed(0) + ' KB, js', (js.length / 1024).toFixed(0) + ' KB');
// «Il film del giro»: only the library, film.js is written by hand
await build({ entryPoints: ['src/media.js'], bundle: true, minify: true, format: 'iife', target: ['chrome100'], outfile: '../pocket/src/main/assets/www/js/media.js', legalComments: 'none' });
