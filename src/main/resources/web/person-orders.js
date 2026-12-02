"use strict";

globalThis.PersonOrders = (() => {
  let submission = null;
  let revision = 0;

  function clear() {
    revision++;
    submission = null;
    $("person-stock-orders").hidden = true;
    $("stock-account-opening").hidden = true;
    $("stock-account-pending").hidden = true;
    $("stock-account-outcome").hidden = true;
    $("stock-limit-form").reset();
    $("stock-order-result").textContent = "";
    $("stock-open-orders").replaceChildren();
    $("stock-order-receipts").replaceChildren();
    $("stock-order-account").replaceChildren();
    $("stock-order-symbol").replaceChildren();
  }

  function options(select, values) {
    const selected = select.value;
    select.replaceChildren(...values.map(value => new Option(value, value)));
    if (values.includes(selected)) select.value = selected;
  }

  async function load(mode, generation) {
    const latest = ++revision;
    const current = () => latest === revision && isCurrent(generation) && state.mode === "person";
    if (!["TAKEOVER", "READ_ONLY"].includes(mode)) return;
    let result;
    try { result = await request("GET", "/api/me/orders"); }
    catch (error) {
      if (current()) $("stock-order-result").textContent = "未能刷新本人委托。";
      return;
    }
    if (!current()) return;
    if (result.status !== 200 || !result.payload?.enabled) { clear(); return; }
    const view = result.payload, acting = mode === "TAKEOVER";
    $("person-stock-orders").hidden = false;
    $("stock-account-opening").hidden = !acting || !view.canOpenAccount;
    const openAccount = $("stock-open-account");
    openAccount.disabled = false;
    openAccount.onclick = () => { if (view.canOpenAccount) void submit({action:"OPEN_ACCOUNT"}, openAccount); };
    const pending = $("stock-account-pending");
    pending.hidden = view.pendingAccountOpeningDueMillis == null;
    pending.textContent = pending.hidden ? "" : "开户申请待办理。管理员可在停时子档推进到世界时刻 "
      + view.pendingAccountOpeningDueMillis + " 毫秒，再刷新查看本人账户。";
    const outcome = $("stock-account-outcome"), last = view.latestAccountOpeningResult;
    outcome.hidden = !last;
    if (last) {
      const label = {"PERSONAL_SECURITIES_ACCOUNT_OPENED":"已登记本人证券账户",
        "REJECTED:FOCUS_CONFLICT":"办理时间与本人的其他任务重叠，开户未完成",
        "REJECTED:ACCOUNT_INELIGIBLE":"办理时开户资格已变化，开户未完成"}[last.result] || last.result;
      outcome.textContent = "最近的本人开户申请于世界时刻 " + last.timeMillis + " 毫秒办结。" + label + "。";
    }
    const form = $("stock-limit-form");
    options($("stock-order-account"), view.accounts);
    options($("stock-order-symbol"), view.symbols);
    form.hidden = !acting || !view.accounts.length || !view.symbols.length;

    async function submit(fields, button) {
      if (!acting || !current() || button.disabled) return;
      const body = {...fields, observedMillis: String(view.observedMillis)};
      const content = JSON.stringify(body);
      if (submission?.content !== content) submission = {content, commandId: "web-stock-" + crypto.randomUUID()};
      button.disabled = true;
      try {
        const response = await request("POST", "/api/me/orders", {...body, commandId: submission.commandId});
        if (!current()) return;
        $("stock-order-result").textContent = response.status === 200
          ? "已排程 " + response.payload.receipt + "，执行时点 " + response.payload.dueTimeMillis + " 毫秒。停时子档须由管理员推进。在父档「历史回看」重新进入该子档，展开首页「运行状态与调试」，推进至此时，再以本人身份查看回执。"
          : response.payload?.message || "委托未排程。";
        if (response.status === 200 || response.status === 409) await load(mode, generation);
      } catch (error) {
        if (current()) $("stock-order-result").textContent = "请求中断，请刷新核对回执。";
      } finally {
        if (current()) button.disabled = false;
      }
    }

    const place = $("stock-place-limit");
    place.disabled = false;
    const type = $("stock-order-type");
    $("stock-order-type-field").hidden = !view.marketOrders;
    if (!view.marketOrders) type.value = "LIMIT";
    function showOrderType() {
      const market = type.value === "MARKET";
      $("stock-order-price-field").hidden = market;
      $("stock-order-price").disabled = market;
      place.textContent = market ? "提交市价委托" : "提交限价委托";
    }
    type.onchange = showOrderType;
    showOrderType();
    form.onsubmit = event => {
      event.preventDefault();
      const order = {action:type.value, accountId:$("stock-order-account").value, symbol:$("stock-order-symbol").value,
        side:$("stock-order-side").value, quantity:$("stock-order-quantity").value.trim()};
      if (order.action === "LIMIT") order.limitPrice = $("stock-order-price").value.trim();
      void submit(order, place);
    };
    const open = $("stock-open-orders");
    open.replaceChildren();
    for (const row of view.openOrders) {
      const tr = document.createElement("tr");
      for (const value of [row.accountId, row.orderRef, row.symbol, row.side === "BUY" ? "买入" : "卖出",
        row.limitPrice, row.quantity, row.filled, row.remaining]) cell(tr, value);
      const controls = document.createElement("td");
      if (acting) {
        const cancel = document.createElement("button");
        cancel.type = "button"; cancel.textContent = "撤销委托"; cancel.setAttribute("aria-label", "撤销委托 " + row.orderRef);
        cancel.onclick = () => void submit({action:"CANCEL", accountId:row.accountId, orderRef:row.orderRef}, cancel);
        controls.appendChild(cancel);
      }
      tr.appendChild(controls);open.appendChild(tr);
    }
    $("stock-open-empty").hidden = view.openOrders.length > 0;
    const receipts = $("stock-order-receipts");
    receipts.replaceChildren();
    for (const row of view.receipts) {
      const tr = document.createElement("tr");
      const reason = row.cancelledQuantity ? row.reason + "（余 " + row.cancelledQuantity + " 股已撤销）" : row.reason;
      for (const value of [row.timeMillis, {LIMIT:"限价申报", MARKET:"市价申报", CANCEL:"撤销"}[row.action],
        row.commandId, row.accepted ? "已受理" : "已拒绝", reason, row.orderRef, row.status,
        row.filled, row.remaining]) cell(tr, value);
      receipts.appendChild(tr);
    }
    $("stock-receipts-empty").hidden = view.receipts.length > 0;
  }
  return {clear, load};
})();
