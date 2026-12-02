"use strict";
window.WorldMarketChart = (() => {
  const $ = id => document.getElementById(id);
  let active = false;
  let run = null;
  let symbol = "";
  let revision = 0;
  let timer;
  let cut = null;

  function resetView() {
    cut = null;
    $("stock-ohlcv").replaceChildren();
    $("stock-ohlcv").setAttribute("hidden", "");
    $("stock-book-rows").replaceChildren();
    $("stock-book-empty").textContent = "";
    $("stock-chart-cut").textContent = "";
    $("stock-bar-values").textContent = "";
    const quotes = $("stock-style").value === "quotes";
    $("stock-chart-title").textContent = quotes ? "盘口报价走势" : "成交走势";
    $("stock-period-label").hidden = quotes;
    $("stock-quote-legend").hidden = !quotes;
    $("world-quote").hidden = false;
    $("stock-chart-caption").textContent = quotes ? "正在读取盘口报价…" : "正在读取成交记录…";
    $("stock-history-controls").hidden = true;
    $("stock-book").hidden = false;
    $("stock-mode").value = "live";
    $("stock-period").disabled = quotes;
  }

  function book(view) {
    const rows = $("stock-book-rows");
    rows.replaceChildren();
    for (const side of ["BUY", "SELL"]) {
      const levels = (view.orderBook || []).filter(level => level.side === side);
      levels.forEach((level, i) => {
        const tr = document.createElement("tr");
        for (const value of [(side === "BUY" ? "买" : "卖") + (i + 1), level.price, level.quantity]) {
          const td = document.createElement("td");
          td.textContent = value;
          tr.appendChild(td);
        }
        rows.appendChild(tr);
      });
    }
    $("stock-book-empty").textContent = rows.children.length ? "" : "当前没有有效限价报价。";
  }

  function render() {
    if (!cut) return;
    const history = $("stock-mode").value === "history";
    const style = $("stock-style").value;
    const quotes = style === "quotes";
    $("stock-chart-title").textContent = quotes ? "盘口报价走势" : "成交走势";
    $("stock-period-label").hidden = quotes;
    $("stock-quote-legend").hidden = !quotes;
    $("stock-history-controls").hidden = quotes || !history || cut.bars.length === 0;
    $("stock-book").hidden = history;
    $("world-quote").hidden = history;
    $("stock-period").disabled = quotes || history;
    const time = BigInt(cut.timeMillis);
    const millis = time % 1000n;
    const clock = marketAxisTime(time, "minute") + ":" + String(time / 1000n % 60n).padStart(2, "0")
      + (millis ? "." + String(millis).padStart(3, "0") : "");
    const summary = [(history ? "载入快照" : "实时截止") + " " + clock + "（第 " + cut.position + " 帧）"];
    if (!history || quotes) summary.push(marketSessionText(cut));
    if (!quotes) summary.push(basisLabel(cut.basis));
    $("stock-chart-cut").textContent = summary.join(" · ");
    if (!history) book(cut);
    if (quotes) {
      const last = cut.quoteChanges?.at(-1);
      $("stock-bar-values").textContent = cut.quoteChanges && cut.quoteHistoryComplete !== false ? marketAxisTime(cut.timeMillis, "minute") + " 截至第 " + cut.position
        + " 帧　买一 " + (last?.bid == null ? "无报价" : last.bid + " 元")
        + "　卖一 " + (last?.ask == null ? "无报价" : last.ask + " 元") : "";
      api.drawQuotes(cut, $("stock-ohlcv"), $("stock-chart-caption"));
      return;
    }
    const slider = $("stock-history-end");
    slider.max = String(Math.max(1, cut.bars.length));
    if (!history) slider.value = slider.max;
    const end = history ? Math.min(cut.bars.length, Number(slider.value)) : cut.bars.length;
    let start = Math.max(0, end - 80);
    const lastBar = cut.bars[end - 1];
    const lastDay = lastBar && BigInt(lastBar.startMillis) / 86400000n;
    const selectedEnd = history && lastBar ? BigInt(lastBar.endMillis ?? cut.timeMillis) : time;
    const chartCutMillis = String(selectedEnd < time ? selectedEnd : time);
    if (lastBar && cut.minuteTradingDays?.[lastDay.toString()] && BigInt(chartCutMillis) / 86400000n === lastDay
      && BigInt(cut.bars[start].startMillis) / 86400000n === lastDay) {
      while (start > 0 && BigInt(cut.bars[start - 1].startMillis) / 86400000n === lastDay) start--;
    }
    const visible = cut.bars.slice(start, end);
    if (visible.length) {
      const last = visible[visible.length - 1];
      const clock = marketAxisTime(last.startMillis, cut.period);
      $("stock-history-date").textContent = clock;
      $("stock-bar-values").textContent = clock + "　开 " + last.open + "　高 " + last.high + "　低 " + last.low
        + "　收 " + last.close + "　成交 " + (last.volume ?? "未知") + " 股" + (last.complete ? "" : "　当前时段");

      api.draw({...cut, bars: visible, chartCutMillis, history}, $("stock-ohlcv"), $("stock-chart-caption"), style,
        !history && cut.period === "minute" ? cut.timeMillis : null);
    } else {
      $("stock-bar-values").textContent = "";
      if (cut.minuteTradingDays?.[(time / 86400000n).toString()]) {
        api.draw(cut, $("stock-ohlcv"), $("stock-chart-caption"), style, cut.timeMillis);
        return;
      }
      $("stock-ohlcv").replaceChildren();
      $("stock-ohlcv").setAttribute("hidden", "");
      $("stock-chart-caption").textContent = (cut.selectedSymbol || "所选证券") +
        (cut.available ? " 尚无实际成交，成交量为 0 股。" : " 尚未启用撮合。");
    }
  }

  async function refresh() {
    clearTimeout(timer);
    if (!active || !run || !api.load || $("stock-mode").value === "history" || document.hidden) return;
    const own = ++revision;
    try {
      const requested = symbol || (cut?.bars.length ? cut.selectedSymbol : "");
      const next = await api.load(requested, $("stock-period").value);
      if (!next || own !== revision || next.runId !== run || (symbol && next.selectedSymbol !== symbol)) return;
      if (!cut || cut.position !== next.position || cut.period !== next.period || cut.selectedSymbol !== next.selectedSymbol) {
        cut = next;
        render();
        if (!symbol && next.selectedSymbol) api.onDefault?.(next.selectedSymbol);
        if (next.selectedSymbol) api.onQuote?.(next);
      }
    } catch (failure) {
      if (own === revision) $("stock-chart-caption").textContent = "没能刷新本次行情，将再次读取。";
    } finally {
      if (active && own === revision && !document.hidden && $("stock-mode").value === "live") {
        timer = setTimeout(refresh, 4000);
      }
    }
  }

  function restart() {
    ++revision;
    clearTimeout(timer);
    resetView();
    void refresh();
  }

  const api = {
    load: null, draw: null, drawQuotes: null, onDefault: null, onQuote: null,
    snapshot() { return cut; },
    configure(nextRun, nextSymbol) {
      if (run === nextRun && symbol === nextSymbol) return;
      run = nextRun;
      symbol = nextSymbol;
      restart();
    },
    setActive(visible) {
      if (visible === active) return;
      active = visible;
      ++revision;
      clearTimeout(timer);
      if (visible) void refresh();
    },
    clear() {
      active = false;
      run = null;
      symbol = "";
      ++revision;
      clearTimeout(timer);
      resetView();
    }
  };
  $("stock-period").addEventListener("change", restart);
  $("stock-style").addEventListener("change", render);
  $("stock-mode").addEventListener("change", () => {
    ++revision;
    clearTimeout(timer);
    if ($("stock-mode").value === "history" && !cut) $("stock-mode").value = "live";
    render();
    if ($("stock-mode").value === "live") void refresh();
  });
  $("stock-history-end").addEventListener("input", render);
  document.addEventListener("visibilitychange", () => {
    ++revision;
    clearTimeout(timer);
    if (!document.hidden) void refresh();
  });
  return api;
})();
