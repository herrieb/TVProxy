const { chromium } = require('playwright');
(async () => {
  const b = await chromium.launch();
  for (const n of ['account', 'server', 'provider', 'apps']) {
    const p = await b.newPage({ viewport: { width: 1280, height: 860 }, deviceScaleFactor: 2 });
    await p.goto('file://' + __dirname + '/setup/' + n + '.html');
    await p.addStyleTag({ content: '@font-face{font-family:Inter;src:url("file:///mnt/c/Windows/Fonts/segoeui.ttf")}@font-face{font-family:Inter;font-weight:600 700;src:url("file:///mnt/c/Windows/Fonts/segoeuib.ttf")}' });
    if (n === 'account') await p.fill('#code', 'QVXH-4YC7');
    if (n === 'provider') await p.fill('#url', 'https://provider.example/get.php?username=alex&type=m3u_plus');
    await p.waitForTimeout(300);
    await p.screenshot({ path: __dirname + '/setup/' + n + '.png' });
    await p.close();
  }
  await b.close();
})();
