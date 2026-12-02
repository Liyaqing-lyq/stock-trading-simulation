(() => {
  "use strict";
  const node = name => document.getElementById("ops-mandates-" + name);
  const panel = node("panel");
  const names = {"mfg-tech-ops":"技术制造运营户", "mfg-struct-ops":"结构制造运营户", "mfg-versa-ops":"多用途制造运营户"};
  let data = null, revision = 0, busy = false;
  function render() {
    const owner = data?.owners.find(row => row.ownerId === node("owner").value);
    node("fields").disabled = busy || !owner;
    node("refresh").disabled = busy;
    node("history").replaceChildren();
    if (!owner) return;
    node("clock").textContent = "当前世界毫秒 " + data.timeMillis + " · 第 " + data.position + " 帧 · " + owner.accountId;
    if (!owner.grants.length) node("history").textContent = "该户尚无分包授权。";
    for (const g of owner.grants) {
      const expired = BigInt(data.timeMillis) >= BigInt(g.endsAt);
      const person = data.persons.find(p => p.id === g.personPartyId);
      const row = document.createElement("p");
      const status = g.revokedAt !== null ? "已撤销" : expired ? "已到期" : BigInt(data.timeMillis) < BigInt(g.startsAt) ? "待生效" : "有效";
      row.textContent = (person?.name || g.personPartyId) + "（" + g.personPartyId + "） · " + status + " · " + g.budget
        + " 元 · 生效 " + g.startsAt + "，到期 " + g.endsAt + (g.revokedAt !== null ? "，撤销 " + g.revokedAt : "");
      if (!expired && g.revokedAt === null) {
        const button = document.createElement("button");
        button.type = "button"; button.textContent = "撤销此授权"; button.disabled = busy;
        button.addEventListener("click", () => change({action:"revoke",grantId:g.grantId}));
        row.append(" ",button);
      }
      node("history").append(row);
    }
  }
  async function change(fields) {
    if (busy || state.mode !== "admin" || state.page !== "overview" || !panel.open || panel.hidden) return;
    const generation = state.generation, page = state.pageVersion, ticket = ++revision;
    const selected = node("owner").value, person = node("person").value;
    if (fields && (!data || !selected)) return;
    busy = true; render();
    try {
      const body = fields && {...fields,ownerId:selected,expectedPosition:data.position};
      const response = await request(body ? "POST" : "GET","/api/admin/ops-labor-mandates",body || undefined);
      if (!isCurrent(generation) || state.pageVersion !== page || revision !== ticket) return;
      if (response.status !== 200 || !response.payload?.available) {
        node("status").textContent = response.payload?.message || (response.status === 409 ? "登记已有变化，请刷新。" : "无法办理授权。");
        return;
      }
      data = response.payload;
      node("owner").replaceChildren(...data.owners.map(p => new Option(names[p.ownerId] || p.ownerId,p.ownerId)));
      if (data.owners.some(p => p.ownerId === selected)) node("owner").value = selected;
      node("person").replaceChildren(new Option("请选择受托人",""),...data.persons.map(p => new Option(p.name+"（"+p.id+"）",p.id)));
      if (data.persons.some(p => p.id === person)) node("person").value = person;
      node("status").textContent = fields?.action === "register" ? "已登记分包授权。" : fields?.action === "revoke" ? "已撤销授权。" : "";
    } catch {
      if (ticket === revision && isCurrent(generation)) node("status").textContent = "连接中断，请刷新登记核对回执。";
    } finally {
      if (ticket === revision) { busy = false; render(); }
    }
  }
  panel.addEventListener("toggle", () => { if (panel.open) change(); });
  node("refresh").addEventListener("click", () => change());
  node("owner").addEventListener("change", () => { node("form").querySelectorAll("input").forEach(i => i.value=""); node("person").value=""; render(); });
  node("form").addEventListener("submit", event => {
    event.preventDefault();
    change({action:"register",personPartyId:node("person").value,budget:node("budget").value.trim(),
      endsAt:node("end").value.trim(),permissions:[data.permission]});
  });
  globalThis.OpsLaborMandatesPanel = {clear() {
    revision++; busy=false; data=null; panel.open=false; panel.hidden=true;
    node("form").reset(); node("owner").replaceChildren(); node("person").replaceChildren();
    node("clock").textContent=""; node("status").textContent=""; render();
  }};
})();
