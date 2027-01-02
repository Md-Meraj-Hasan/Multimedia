const fs = require('fs');
const path = require('path');

const roots = process.argv.slice(2);
if (!roots.length) roots.push('dist');
let failed = false;
for (const root of roots) {
  const htmlFiles = ['index.html', 'video-player.html', 'stream.html'];
  for (const htmlName of htmlFiles) {
    const indexPath = path.join(root, htmlName);
    if (!fs.existsSync(indexPath)) {
      console.error(`[asset-check] Missing ${indexPath}`);
      failed = true;
      continue;
    }
    const html = fs.readFileSync(indexPath, 'utf8');
    const refs = [...html.matchAll(/(?:src|href)=["']([^"']+)["']/g)]
      .map(m => m[1])
      .filter(ref => !/^(?:https?:|data:|#|\/\/)/i.test(ref));
    if (!refs.some(ref => /\.js(?:\?|$)/i.test(ref))) {
      console.error(`[asset-check] ${indexPath} has no local JavaScript bundle reference`);
      failed = true;
    }
    if (!refs.some(ref => /\.css(?:\?|$)/i.test(ref))) {
      console.error(`[asset-check] ${indexPath} has no local CSS reference`);
      failed = true;
    }
    for (const ref of refs) {
      const clean = decodeURIComponent(ref.split('?')[0]);
      const filePath = path.resolve(root, path.dirname(htmlName), clean);
      if (!filePath.startsWith(path.resolve(root) + path.sep) || !fs.existsSync(filePath)) {
        console.error(`[asset-check] ${indexPath} references missing asset: ${ref}`);
        failed = true;
      }
    }
    // Guard against silently shipping the old one-row video controls. This check
    // runs both on Vite output and on the copied Android public assets.
    if (htmlName === 'video-player.html') {
      const requiredMarkup = ['video-overlay-transport', 'video-overlay-utility', 'video-overlay-previous', 'video-overlay-display'];
      for (const token of requiredMarkup) {
        if (!html.includes(token)) {
          console.error(`[asset-check] ${indexPath} is missing required new GUI markup: ${token}`);
          failed = true;
        }
      }
      const cssRefs = refs.filter(ref => /\.css(?:\?|$)/i.test(ref));
      const cssText = cssRefs.map(ref => {
        const clean = decodeURIComponent(ref.split('?')[0]);
        const filePath = path.resolve(root, path.dirname(htmlName), clean);
        return fs.existsSync(filePath) ? fs.readFileSync(filePath, 'utf8') : '';
      }).join('\n');
      for (const token of ['.video-overlay-transport', '.video-overlay-utility']) {
        if (!cssText.includes(token)) {
          console.error(`[asset-check] ${indexPath} CSS is missing the new GUI layout rule: ${token}`);
          failed = true;
        }
      }
      if (html.includes('class=\"video-overlay-actions\"')) {
        console.error(`[asset-check] ${indexPath} still contains the retired one-row controls container`);
        failed = true;
      }
    }
    if (!failed) console.log(`[asset-check] OK: ${indexPath} references existing local JS/CSS assets`);
  }
}
if (failed) process.exit(1);
