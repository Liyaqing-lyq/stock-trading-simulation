// Run with Node: node scripts/test-market-chart.cjs [path/to/app.js]
// Exercise the real drawing function with a minimal DOM; browser layout is verified separately.
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');

function element(tag = 'div') {
  return { tag, attrs: {}, children: [], hidden: false, textContent: '', handlers: {},
    addEventListener(name, listener) { this.handlers[name] = listener; },
    setAttribute(key, value) { this.attrs[key] = value; },
    removeAttribute(key) { delete this.attrs[key]; },
    appendChild(child) { this.children.push(child); },
    replaceChildren(...children) { this.children = children; } };
}
const nodes = new Map();
const document = {
  getElementById(id) {
    if (!nodes.has(id)) {
      const node = element(id === 'candle-chart' ? 'svg' : 'div');
      if (id === 'candle-chart') node.attrs.hidden = '';
      nodes.set(id, node);
    }
    return nodes.get(id);
  },
  hidden: false, addEventListener() {},
  createElement(tag) { return element(tag); },
  createElementNS(namespace, tag) { return element(tag); }
};
const context = vm.createContext({ document });
const source = fs.readFileSync(process.argv[2] || path.join(__dirname, '../src/main/resources/web/app.js'), 'utf8');
vm.runInContext(source.split('// ---------------------------------------------------------------- 绑定')[0], context);
function draw(open, close, volume = '9223372036854775807', complete = true) {
  const increasing = BigInt(open.replace('.', '')) <= BigInt(close.replace('.', ''));
  context.view = { selectedSymbol: 'A', period: 'minute', totalBars: '1', bars: [{
    startMillis: '9007199254740993', endMillis: '9007199254800000',
    firstTradeId: '1', lastTradeId: '2', count: '2', open, close,
    low: increasing ? open : close, high: increasing ? close : open,
    volume, amount: '184467440737095516.17', complete
  }] };
  vm.runInContext('renderCandleChart(view)', context);
  const svg = nodes.get('candle-chart');
  assert.equal('hidden' in svg.attrs, false, 'SVG must remove the hidden attribute to become visible');
  for (const node of svg.children) for (const key of ['x', 'y', 'x1', 'y1', 'x2', 'y2', 'width', 'height']) {
    if (key in node.attrs) assert.ok(Number.isFinite(Number(node.attrs[key])), `${key} must be finite`);
  }
  return svg.children.find(node => node.tag === 'rect' && node.attrs.class.includes('chart-body'));
}

let body = draw('92233720368547758.08', '92233720368547758.09');
assert.ok(Number(body.attrs.height) > 50, 'one cent above Number precision must remain visible');
assert.ok(body.attrs.class.includes('chart-up'));
assert.ok(body.children[0].textContent.includes('92233720368547758.09'));
body = draw('92233720368547758.09', '92233720368547758.08');
assert.ok(body.attrs.class.includes('chart-down'), 'large down tick must not become flat/up');
for (const flat of ['0.01', '0.05', '1.00', '3.99', '4.00', '10.00', '92233720368547758.08']) {
  assert.equal(Number(draw(flat, flat).attrs.height), 1, `flat ${flat} must render without dividing by zero`);
}
const enormous = '1' + '0'.repeat(309);
body = draw(enormous + '.00', enormous + '.01', null, false);
assert.ok(Number(body.attrs.height) > 50);
assert.ok(body.attrs.class.includes('chart-incomplete'));
assert.ok(body.children[0].textContent.includes('未完成'));
assert.ok(nodes.get('candle-chart').children.some(node =>
  String(node.attrs.class).includes('chart-volume-unknown')), 'overflow is unknown, not zero');
draw('10.00', '11.00');
assert.ok(nodes.get('candle-chart').children.some(node =>
  node.attrs.class === 'chart-volume' && Number(node.attrs.height) === 70));
console.log('MARKET_CHART_PASS precision, direction, seven flat prices, finite coordinates, volume and partial bars');

{
  const printed = { startMillis: '35040000', endMillis: '35100000', open: '9.00', high: '9.00',
    low: '9.00', close: '9.00', volume: '17', amount: '153.00', complete: true };
  const svg = element('svg'), caption = element();
  Object.assign(context, {printedView: {selectedSymbol: 'A', period: 'minute', totalBars: '1', bars: [printed]}, printedSvg: svg, printedCaption: caption});
  for (const style of ['line', 'candles']) {
    context.printStyle = style;
    vm.runInContext("renderCandleChart(printedView, printedSvg, printedCaption, printStyle, '40811200')", context);
    const marks = svg.children.filter(n => (n.attrs.class || '').includes('chart-body') || n.attrs.class === 'chart-price-point');
    assert.equal(marks.length, 1);
    assert.ok(Number(marks[0].attrs.cx ?? marks[0].attrs.x) <= 80, '09:44 print stays at the start of the elapsed interval');
    assert.equal(svg.children.filter(n => n.attrs.class === 'chart-volume').length, 1);
    assert.equal(svg.children.filter(n => n.attrs.class === 'chart-price-line').length, 0);
    assert.ok(svg.children.some(n => n.textContent === '第0日 11:20'));
  }
  vm.runInContext("renderCandleChart(printedView, printedSvg, printedCaption, 'line')", context);
  assert.equal(Number(svg.children.find(n => n.attrs.class === 'chart-price-point').attrs.cx), 480);
  assert.ok(!svg.children.some(n => n.textContent === '第0日 11:20'), 'historical selection excludes the live cutoff');
}
console.log('MARKET_ELAPSED_TIME_PASS single print, empty tail, real volume and historical cutoff');

function quoteDrawing(changes, end = '34010000', complete = true, truncated = false) {
  const svg = element('svg'), caption = element();
  Object.assign(context, {quoteView:{selectedSymbol:'A',timeMillis:end,quoteChanges:changes,quoteHistoryComplete:complete,quoteHistoryTruncated:truncated},quoteSvg:svg,quoteCaption:caption});
  vm.runInContext('renderQuoteChart(quoteView,quoteSvg,quoteCaption)',context);
  return {svg,caption};
}
const change = (position, timeMillis, bid, ask) => ({position:String(position),timeMillis:String(timeMillis),bid,ask});
const changes = [change(1,34000000,'9.01',null), change(2,34002000,'9.01','9.05'),
  change(3,34003000,'9.02','9.05'), change(4,34005000,null,'9.05'),
  change(5,34007000,'9.03','9.05'), change(6,34008000,'9.03',null)];
const {svg:quoteSvg,caption:quoteCaption} = quoteDrawing(changes);
const quotePath = side => quoteSvg.children.find(n=>n.tag==='path' && n.attrs.class==='chart-quote-'+side).attrs.d;
assert.equal((quotePath('bid').match(/M/g)||[]).length,2,'the bid restarts after a true empty interval');
assert.equal((quotePath('bid').match(/V/g)||[]).length,1,'a new best bid makes a step');
assert.ok(quotePath('bid').endsWith('H910'),'the outstanding bid continues to the observed time');
assert.ok(quotePath('ask').endsWith('H744'),'the ask ends at its actual removal');
assert.equal(quoteSvg.children.filter(n=>n.tag==='circle').length,4,'only true price starts/changes get markers');
assert.ok(quoteSvg.children.filter(n=>n.tag==='circle').some(n=>n.children[0].textContent.includes('第 3 帧')));
assert.ok(!quoteSvg.children.some(n=>String(n.attrs.class).includes('volume') || n.tag==='rect'));
assert.ok(quoteCaption.textContent.includes('6 次盘口变化'));
assert.equal('hidden' in quoteDrawing([]).svg.attrs,true,'no quotes produce no series');
assert.ok(quoteDrawing(undefined).caption.textContent.includes('未提供盘口报价历史'));
const partial = quoteDrawing(changes,'34010000',false);
assert.equal('hidden' in partial.svg.attrs,true);
assert.ok(partial.caption.textContent.includes('历史撤单时点记录不足'));
assert.ok(quoteDrawing(changes,'34010000',true,true).caption.textContent.includes('仅显示最近 500 段'));
const single = quoteDrawing([change(1,34000000,null,'92233720368547758.08')],'34000000').svg;
assert.equal(single.children.filter(n=>n.tag==='path').length,1);
assert.equal(single.children.find(n=>n.tag==='circle').attrs.cx,'490');
assert.ok(single.children.some(n=>n.textContent==='92233720368547758.08'));
const sameTime = quoteDrawing([change(1,34000000,'9.00',null),change(2,34000000,'9.01',null)],'34000000').svg;
assert.equal(sameTime.children.filter(n=>n.tag==='circle').length,2,'different frames at the same millisecond keep their individual prices');
console.log('MARKET_QUOTE_PASS two-sided steps, empty gaps, single-side and same-time states, exact axes, no trade marks');

async function verifyWorkbenchChart() {
  const win = {};
  const timers = new Map();
  const sandbox = vm.createContext({window: win, document,
    marketAxisTime: context.marketAxisTime, marketSessionText: context.marketSessionText, basisLabel: context.basisLabel,
    setTimeout(fn) { const id = Symbol(); timers.set(id, fn); return id; },
    clearTimeout(id) { timers.delete(id); }});
  const root = path.join(__dirname, '../src/main/resources/web');
  vm.runInContext(fs.readFileSync(path.join(root, 'market-chart.js'), 'utf8'), sandbox);
  const api = win.WorldMarketChart;
  const calls = [];
  api.load = (symbol, period) => new Promise(resolve => calls.push({symbol, period, resolve}));
  api.draw = (payload, svg, caption, style, liveMinuteCut) => {
    svg.removeAttribute('hidden');
    svg.drawn = payload.bars.length;
    svg.liveMinuteCut = liveMinuteCut;
    svg.chartCutMillis = payload.chartCutMillis;
  };
  api.drawQuotes = (payload, svg, caption) => {
    Object.assign(context, {quoteView:payload,quoteSvg:svg,quoteCaption:caption});
    vm.runInContext('renderQuoteChart(quoteView,quoteSvg,quoteCaption)',context);
  };
  const period = document.getElementById('stock-period'), mode = document.getElementById('stock-mode');
  period.value = 'minute';
  const cut = (id, position, bars, levels = []) => ({runId: 'test', selectedSymbol: id, position, period: 'minute',
    available:true, bars, orderBook:levels, quoteChanges:changes, timeMillis:'34010123', selectedSessionStatus:'SECURITY_HALTED',
    basis:'UNADJUSTED_EXPERIMENT', totalBars:String(bars.length)});
  const a = {startMillis:'34200000',endMillis:'34260000',open:'9.00',high:'10.00',low:'9.00',close:'9.75',volume:'5',complete:true};
  api.configure('test','');
  api.setActive(true);
  assert.equal(calls.length,1);
  api.configure('test','B');
  calls[0].resolve(cut('A','1',[a]));
  calls[1].resolve(cut('B','2',[],[{side:'SELL',price:'7.00',quantity:'5'}]));
  await new Promise(setImmediate);
  assert.equal(api.snapshot().selectedSymbol,'B');
  assert.equal(document.getElementById('stock-book-rows').children.length,1);
  assert.ok(document.getElementById('stock-chart-caption').textContent.includes('尚无实际成交'));
  const cutLabel = document.getElementById('stock-chart-cut');
  assert.match(cutLabel.textContent, /09:26:50\.123.*该证券暂停交易.*未复权/);
  assert.equal('hidden' in document.getElementById('stock-ohlcv').attrs,true);
  const style = document.getElementById('stock-style');
  style.value='quotes'; style.handlers.change();
  assert.equal('hidden' in document.getElementById('stock-ohlcv').attrs,false,'quotes plot without any executions');
  assert.ok(document.getElementById('stock-bar-values').textContent.includes('买一 9.03 元'));
  assert.ok(!cutLabel.textContent.includes('未复权'), 'quote labels do not describe a trade price basis');
  assert.ok(document.getElementById('stock-bar-values').textContent.includes('卖一 无报价'));
  assert.equal(document.getElementById('stock-period-label').hidden,true);
  style.value='candles'; style.handlers.change();
  assert.equal('hidden' in document.getElementById('stock-ohlcv').attrs,true);
  assert.equal(document.getElementById('stock-quote-legend').hidden,true);
  const tick = [...timers.values()][0];
  tick();
  calls[2].resolve(cut('B','3',[a,{...a,startMillis:'34260000'}]));
  await new Promise(setImmediate);
  assert.equal(document.getElementById('stock-ohlcv').drawn,2);
  assert.equal(document.getElementById('stock-ohlcv').liveMinuteCut,'34010123');
  mode.value='history'; mode.handlers.change();
  const range = document.getElementById('stock-history-end'); range.value='1'; range.handlers.input();
  assert.equal(document.getElementById('stock-ohlcv').drawn,1);
  assert.equal(document.getElementById('stock-ohlcv').liveMinuteCut,null);
  assert.match(cutLabel.textContent,/载入快照.*未复权/);
  assert.ok(!cutLabel.textContent.includes('暂停交易'), 'the end-of-cut session cannot be attributed to a past candle');
  assert.equal(document.getElementById('stock-book').hidden,true);
  assert.equal(timers.size,0);
  style.value='quotes'; style.handlers.change();
  assert.equal(document.getElementById('stock-history-controls').hidden,true);
  assert.equal(document.getElementById('stock-book').hidden,true);
  assert.equal(timers.size,0,'historical best quotes freeze the same confirmed cut');
  style.value='line'; style.handlers.change();
  assert.equal(document.getElementById('stock-history-controls').hidden,false);
  assert.equal(document.getElementById('stock-ohlcv').drawn,1);
  mode.value='live'; mode.handlers.change();
  api.clear();
  calls.at(-1).resolve(cut('B','4',[a]));
  await new Promise(setImmediate);
  assert.equal(api.snapshot(),null,'identity changes discard a late quote');
  assert.equal(document.getElementById('stock-book-rows').children.length,0);
  api.configure('test',''); api.setActive(true);
  calls.at(-1).resolve(cut('A','5',[]));
  await new Promise(setImmediate);
  [...timers.values()][0]();
  assert.equal(calls.at(-1).symbol,'','an empty market keeps searching all securities');
  calls.at(-1).resolve(cut('A','6',[],[{side:'SELL',price:'9.00',quantity:'3'}]));
  await new Promise(setImmediate);
  [...timers.values()][0]();
  assert.equal(calls.at(-1).symbol,'','an ask alone does not pin the automatic symbol');
  calls.at(-1).resolve(cut('B','7',[a]));
  await new Promise(setImmediate);
  assert.equal(api.snapshot().selectedSymbol,'B','first executed trade outranks the first displayed quote');
  [...timers.values()][0]();
  assert.equal(calls.at(-1).symbol,'B','an automatic traded symbol remains stable');
  api.configure('test','A');
  calls.at(-1).resolve(cut('A','8',[],[{side:'SELL',price:'9.00',quantity:'3'}]));
  await new Promise(setImmediate);
  [...timers.values()][0]();
  assert.equal(calls.at(-1).symbol,'A','a manual quote-only selection is preserved despite trading elsewhere');
  const minutes=Array.from({length:100},(_,i)=>({...a,startMillis:String(34200000+i*60000),endMillis:String(34260000+i*60000)}));
  api.configure('test','C');
  calls.at(-1).resolve({...cut('C','9',minutes),timeMillis:'41000000',
    minuteTradingDays:{'0':{startMillis:'34200000',endMillis:'41000000',interruptions:[]}}});
  await new Promise(setImmediate);
  assert.equal(document.getElementById('stock-ohlcv').drawn,100,'a single-day open axis cannot hide earlier real trades behind the old 80-bar limit');
  mode.value='history';mode.handlers.change();
  const graph = document.getElementById('stock-ohlcv');
  assert.equal(graph.chartCutMillis,minutes.at(-1).endMillis,'the maximum history slider stops at the last execution bar, including on the snapshot day');
  range.value='5';range.handlers.input();
  assert.equal(document.getElementById('stock-ohlcv').drawn,5);
  assert.equal(graph.chartCutMillis,minutes[4].endMillis);
  mode.value='live';mode.handlers.change();
  assert.equal(graph.chartCutMillis,'41000000');
  api.clear();
  console.log('MARKET_WORKBENCH_PASS stale identity, live quotes, exact empty state, frozen history and polling teardown');
}
verifyWorkbenchChart().catch(error => { console.error(error); process.exitCode = 1; });
// The frozen market calendar is supplied by the read-only Java projection.
{
  const s = element('svg'), c = element();
  const from = 34200000, at = 46910600;
  context.sessionView = {selectedSymbol:'HY1', period:'minute', timeMillis:String(at), totalBars:'1', available:true,
    minuteTradingDays:{'0':{startMillis:String(from),endMillis:String(at),interruptions:[
      {startMillis:'37800000',endMillis:'39600000',status:'SECURITY_HALTED'},
      {startMillis:'41400000',endMillis:'46800000',status:'LUNCH_BREAK'}]}},
    bars:[{startMillis:'35040000',endMillis:'35100000',open:'9.00',high:'9.00',low:'9.00',close:'9.00',volume:'25',amount:'225.00',complete:true}]};
  Object.assign(context,{sessionSvg:s,sessionCaption:c});
  const paint=()=>vm.runInContext("renderCandleChart(sessionView,sessionSvg,sessionCaption,'line',sessionView.timeMillis)",context);
  const marks=kind=>s.children.filter(n=>String(n.attrs.class||'').split(' ').includes(kind));
  paint();
  assert.ok(Number(marks('chart-price-point')[0].attrs.cx)>80,'unused minutes before first trade must appear');
  assert.deepEqual(marks('chart-session-band').map(n=>n.attrs['data-status']),['SECURITY_HALTED','LUNCH_BREAK']);
  assert.match(c.textContent,/13:01:50\.600/);
  context.sessionView.bars=[];paint();
  assert.equal('hidden' in s.attrs,false);assert.equal(marks('chart-price-point').length,0);assert.equal(marks('chart-volume').length,0);
  assert.equal(marks('chart-time-axis').length,1);assert.equal(marks('chart-empty-label')[0].textContent,'该时段无成交');
  assert.match(c.textContent,/无.*成交/);assert.match(c.textContent,/09:30/);
  context.sessionView.chartCutMillis='38400000';paint();
  assert.deepEqual(marks('chart-session-band').map(n=>n.attrs['data-status']),['SECURITY_HALTED']);
  assert.match(c.textContent,/10:40/);assert.doesNotMatch(c.textContent,/午间休市|13:01/);
  context.sessionView.chartCutMillis='43200000';paint();
  assert.match(c.textContent,/11:30–12:00 午间休市/);assert.doesNotMatch(c.textContent,/13:00/);
  context.sessionView.minuteTradingDays['0'].interruptions.push({startMillis:'37810123',endMillis:'37850000',status:'ISSUER_RESOLUTION_HALTED'});
  paint();
  const subminute=marks('chart-session-band').find(n=>n.attrs['data-status']==='ISSUER_RESOLUTION_HALTED');
  assert.match(subminute.children[0].textContent,/10:30:10\.123–10:30:50/);
  assert.match(c.textContent,/10:30:10\.123–10:30:50/);
  context.sessionView.chartCutMillis='86400000';context.sessionView.bars=[];paint();
  assert.equal('hidden' in s.attrs,true,'a weekend or preopen day with no window stays outside the chart');
  const sample={startMillis:'35040000',endMillis:'35100000',open:'9.00',high:'9.00',low:'9.00',close:'9.00',volume:'1',amount:'9.00',complete:true};
  context.sessionView.bars=[sample,{...sample,startMillis:'121440000',endMillis:'121500000'}];
  context.sessionView.chartCutMillis='121500000';paint();
  assert.equal(marks('chart-session-band').length,0);assert.equal(marks('chart-price-point').length,2);
  assert.equal(marks('chart-price-line').length,0,'multi-day sparse views keep their original gaps');
}
