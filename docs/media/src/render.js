// Renders film.html frame by frame (deterministic renderAt(t)) and encodes the README media.
//   node render.js            full render -> ../vayu-film.mp4, ../vayu-film.webp
//   node render.js --stills   a few PNG stills for checking
const { chromium } = require('playwright');
const { execFileSync } = require('child_process');
const fs = require('fs'), path = require('path');

const FPS = 30;
const OUT = path.resolve(__dirname, '..');
const FRAMES = path.join(require('os').tmpdir(), 'vayu-frames');

(async () => {
  const stills = process.argv.includes('--stills');
  const browser = await chromium.launch();
  const page = await browser.newPage({ viewport: { width: 1920, height: 1080 }, deviceScaleFactor: 1 });
  await page.goto('file://' + path.join(__dirname, 'film.html'));
  await page.waitForFunction(() => window.ready === true);
  const T = await page.evaluate(() => window.T);
  if (stills) {
    const times = process.argv.slice(3).map(Number);
    for (const t of (times.length ? times : [1.4, 2.3, 4.6, 6.0, 7.2, 8.4, 9.8, 13.8, 18.9, 21.9, 22.8, 25.2])) {
      await page.evaluate(t => window.renderAt(t), t);
      await page.screenshot({ path: path.join(process.env.STILLS_DIR || require('os').tmpdir(), `still-${t}.png`) });
    }
    await browser.close(); return;
  }
  fs.rmSync(FRAMES, { recursive: true, force: true }); fs.mkdirSync(FRAMES, { recursive: true });
  const n = Math.round(T * FPS);
  for (let i = 0; i < n; i++) {
    await page.evaluate(t => window.renderAt(t), i / FPS);
    await page.screenshot({ path: path.join(FRAMES, `f${String(i).padStart(4, '0')}.png`) });
    if (i % 60 === 0) console.log(`frame ${i}/${n}`);
  }
  await browser.close();
  const ff = (...a) => execFileSync('ffmpeg', ['-y', '-hide_banner', '-loglevel', 'error', ...a], { stdio: 'inherit' });
  ff('-framerate', String(FPS), '-i', path.join(FRAMES, 'f%04d.png'), '-c:v', 'libx264', '-preset', 'slow', '-crf', '17', '-pix_fmt', 'yuv420p', '-movflags', '+faststart', path.join(OUT, 'vayu-film.mp4'));
  ff('-i', path.join(OUT, 'vayu-film.mp4'), '-vf', 'fps=20,scale=1100:-2:flags=lanczos', '-c:v', 'libwebp_anim', '-quality', '72', '-compression_level', '6', '-loop', '0', '-an', path.join(OUT, 'vayu-film.webp'));
  console.log('done');
})();
