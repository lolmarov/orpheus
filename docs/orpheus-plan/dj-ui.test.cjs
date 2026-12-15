// Requires Playwright and a local Chromium browser. No network or account required.
const { chromium } = require('playwright')
const assert = require('node:assert')
const { pathToFileURL } = require('node:url')
const path = require('node:path')


async function checkDJ(page, assert) {
  await page.setViewportSize({ width: 1260, height: 940 });
  const articles = page.locator('article');
  assert.equal(await articles.count(), 3);

  for (let i = 0; i < 3; i++) {
    const art = articles.nth(i);
    await art.locator('.reset').click();
    assert.equal(await art.locator('.idea').count(), 2);
    assert.equal(await art.locator('.badgeDJ').isVisible(), false);

    await art.locator('.idea').first().click();
    const artSong = art.locator('.song');
    await assertSongNotEmpty(artSong, assert);
    await assertAria(art.locator('.start'), 'Пауза', assert);

    await art.locator('.start').click();
    const songText = await artSong.textContent();
    await art.locator('.toPlayer').click();
    await art.locator('.badgeDJ').waitFor({ state: 'visible' });

    await art.locator('.badgeDJ').click();
    assert.strictEqual(await artSong.textContent(), songText);
    await assertAria(art.locator('.start'), 'Продолжить', assert);

    await art.locator('form input').fill('ОСТ Гачиакуты');
    await art.locator('form button').click();
    await expectTextContains(artSong, 'Fiery', assert);

    for (let k = 0; k < 4; k++) await art.locator('.skip').click();
    await expectTextContains(artSong, 'Дальше', assert);
    await art.locator('.skip').click();
    await expectTextAbsent(artSong, 'Дальше', assert);

    await art.locator('form input').fill('ОСТ Гачиакуты целиком');
    await art.locator('form button').click();
    await expectTextContains(artSong, 'По порядку', assert);
    await art.locator('.freeFlow').click();
    await expectTextAbsent(artSong, 'Taku', assert);

    await art.locator('.reset').click();
  }

  async function expectTextContains(locator, text, assert) {
    await locator.filter({ hasText: text }).first().waitFor({ state: 'attached' });
    assert.ok((await locator.textContent()).includes(text));
  }
  async function expectTextAbsent(locator, text, assert) {
    assert.ok(!(await locator.textContent()).includes(text));
  }
  async function assertSongNotEmpty(locator, assert) {
    await locator.waitFor({ state: 'attached' });
    assert.ok((await locator.textContent()).trim().length > 0);
  }
  async function assertAria(locator, label, assert) {
    assert.strictEqual(await locator.getAttribute('aria-label'), label);
  }
}

async function checkYears(page, assert) {
  for (const width of [320, 375, 412, 960]) {
    await page.setViewportSize({ width, height: 860 });
    await page.reload();
    await page.waitForLoadState('domcontentloaded');

    const article = page.locator('article').first();
    const periodsButtons = article.locator('.periods button');
    await periodsButtons.first().waitFor({ state: 'attached' });
    assert.equal(await periodsButtons.count(), 4);

    assert.equal(await article.locator('.mediaSwitch').count(),0)
    const feed=await article.innerText()
    assert(!/Слушали снова в другой день|Повторных включений|Дослушано до конца/.test(feed))
    for (const text of ['10 ч 50 мин','DARE','Снова часто слушаете','Новые для вас артисты','Прослушали хотя бы 90% трека'])assert(feed.includes(text),text)
    assert(await article.evaluate(el=>el.scrollWidth<=el.clientWidth+1),'Overflow in stats at width '+width)
    assert(await article.getByText('Чаще всего смотрели',{exact:true}).isVisible())
    await article.locator('.calPick').press('Home')
    assert.match(await article.locator('#dayNote').textContent(), /7 дек/)
    await periodsButtons.last().click();

    const yearsButtons = article.locator('.years button');
    await yearsButtons.first().waitFor({ state: 'attached' });
    assert.equal(await yearsButtons.count(), 3);

    await yearsButtons.filter({ hasText: '2024' }).first().click();
    await article.filter({ hasText: 'декабрь 2024' }).first().waitFor({ state: 'attached' });
    assert.ok((await article.textContent()).includes('декабрь 2024'));
    assert.equal(await article.locator('.annual button').count(), 12);

    const toggle = page.locator('#toggleHistory');
    const isInArticle = await toggle.evaluate(el => !!el.closest('article'));
    assert.ok(!isInArticle);
    await toggle.click();
    await page.waitForFunction(
      () => document.querySelectorAll('article .periods button').length === 3
    );
    assert.equal(await page.locator('article .periods button').count(), 3);
    assert.ok(!(await article.textContent()).includes('Прошлые годы'));

    const docWidth = await page.evaluate(() => document.documentElement.scrollWidth);
    const viewportWidth = await page.evaluate(() => window.innerWidth);
    await toggle.click();
    assert.equal(await periodsButtons.count(),4);
    await periodsButtons.last().click();
    await page.keyboard.press('Escape');
    assert.equal(await yearsButtons.count(),0);
    assert.ok(docWidth <= viewportWidth, `document width ${docWidth} > viewport ${viewportWidth}`);
  }
}

async function checkCoverLoop(page, url){
  await page.setViewportSize({width:1140,height:840})
  await page.goto(url+'?capture#c')
  const cover = page.locator('article.C')
  const p=page
  async function pixelDelta(a,b){
  if(a.equals(b))return 0
  return p.evaluate(async frames=>{
    const canvas=document.createElement('canvas'),ctx=canvas.getContext('2d',{willReadFrequently:true})
    let prev,delta=0
    for(const src of frames){
      const img=new Image()
      img.src='data:image/png;base64,'+src
      await img.decode()
      canvas.width=img.width;canvas.height=img.height
      ctx.drawImage(img,0,0)
      const data=ctx.getImageData(0,0,img.width,img.height).data
      if(prev)data.forEach((value,i)=>{delta=Math.max(delta,Math.abs(value-prev[i]))})
      prev=data
    }
    return delta
  },[a,b].map(img=>img.toString('base64')))
}
  const swap = .38+.58*(.5-Math.sin(Math.PI/18))
  const draw = step => page.evaluate(step => {
    all[2].drawPhase(step*2*Math.PI/3)
    const canvases=[...document.querySelectorAll('.deck canvas')]
    return {ids:canvases.map(v=>v.dataset.cover),front:canvases.sort((a,b)=>b.style.zIndex-a.style.zIndex)[0].dataset.cover}
  },step)
  const ids=[]
  for(let n=0;n<9;n++){
    ids.push((await draw(n)).front)
    const orbit=await page.evaluate(n=>{
      const positions=[]
      for(let j=0;j<=90;j++){
        all[2].drawPhase((n+j/90)*2*Math.PI/3)
        positions.push([...document.querySelectorAll('.deck canvas')].map(v=>{
          const rect=v.getBoundingClientRect()
          return [rect.x+rect.width/2,rect.y+rect.height/2,getComputedStyle(v).opacity]
        }))
      }
      return positions
    },n)
    for(let i=1;i<orbit.length;i++) orbit[i].forEach(([x,y,a],j)=>{
      const [x0,y0]=orbit[i-1][j]
      assert.equal(a,'1')
      assert(Math.hypot(x-x0,y-y0)<6,'Discontinuity in sleeve motion')
    })
    const before=await draw(n+swap-1e-10)
    const snapshot=await cover.screenshot()
    const after=await draw(n+swap+1e-10)
    assert.notDeepEqual(before.ids,after.ids)
    assert((await pixelDelta(snapshot,await cover.screenshot()))<=1,'Visible cover swap on turn '+n)
  }
  assert.equal(new Set(ids).size,9)
  assert.equal(ids[0],(await draw(9)).front)
  await page.goto(url+'?empty#c')
  assert(await page.locator('.C .fallback').isVisible())
  await page.locator('.C .start').click()
  assert(await page.locator('.C .deck').isVisible())
}
async function run(){
 const browser = await chromium.launch({executablePath:process.env.CHROME_PATH || undefined, headless:true})
 try{
  const page=await browser.newPage()
  const errors=[]
  page.setDefaultTimeout(3000)
  page.on('pageerror',err=>errors.push(err.message))
  const url=file=>pathToFileURL(path.resolve(__dirname,file)).href
  await page.goto(url('dj-variants.html'))
  await checkDJ(page,assert)
  console.log('DJ entry, pause, return, prompt and free flow passed for A/B/C')
  await checkCoverLoop(page,url('dj-variants.html'))
  console.log('Nine unique covers, occluded swaps, continuous paths, repeat and empty profile passed')
  await page.goto(url('demo.html')+'#8')
  await checkYears(page,assert)
  console.log('Year selector and empty history passed on four widths')
  assert.deepStrictEqual(errors,[])
 }finally{await browser.close()}
}
run().catch(e=>{console.error(e);process.exitCode=1})
