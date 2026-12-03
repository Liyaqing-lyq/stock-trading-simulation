"use strict";

globalThis.NamedLaborDesk = (() => {
  const status = {OFFERED:"待本人答复", ACCEPTED:"已接受，待交报告", DECLINED:"已拒绝",
    EXPIRED:"已到期", SUBMITTED:"已交报告，待运营户验收", COMPLETED:"已确认，尚待付款", COMPLETED_UNPAID:"已确认，尚待付款", PAID:"已实付"};
  const labels = {"labor.propose":"发出劳务要约", "labor.accept":"接受合同", "labor.decline":"拒绝合同",
    "labor.perform":"交付核验报告", "labor.pay":"支付欠款", "labor.subcontract":"发出分包要约",
    "labor.approve":"验收并办理付款", "labor.opsPay":"补付已验收工资", "labor.publish":"发布公开岗位", "labor.apply":"本人报名"};
  let revision = 0;
  const requests = new Map();

  function clear() {
    revision++;
    requests.clear();
    $("person-labor").hidden = true;
    for (const id of ["labor-companies", "labor-postings", "labor-contracts", "labor-feedback", "labor-receipts"]) $(id).replaceChildren();
  }

  function append(parent, tag, content) {
    const node = document.createElement(tag);
    node.textContent = content;
    parent.append(node);
    return node;
  }

  function field(form, title, name, values, mode) {
    const label = append(form, "label", title);
    const control = document.createElement(values ? "select" : name === "findings" ? "textarea" : "input");
    control.name = name;
    control.required = true;
    if (mode) control.inputMode = mode;
    if (mode === "decimal") control.pattern = "[0-9]+([.][0-9]{1,2})?";
    if (mode === "numeric") control.pattern = "[0-9]+";
    if (values) for (const [value, caption] of values) control.add(new Option(caption, value));
    label.append(control);
  }

  function actionForm(parent, tool, inputs, submit) {
    const form = document.createElement("form");
    form.className = "form-grid";
    form.setAttribute("data-person-write", "");
    inputs(form);
    const button = append(form, "button", labels[tool]);
    button.type = "submit";
    form.onsubmit = event => {
      event.preventDefault();
      void submit(button, Object.fromEntries(new FormData(form)));
    };
    parent.append(form);
  }

  async function load(mode, generation) {
    const stamp = ++revision;
    const current = () => stamp === revision && isCurrent(generation) && state.mode === "person";
    if (!["TAKEOVER", "READ_ONLY"].includes(mode)) return;
    const response = await request("GET", "/api/me/labor").catch(() => null);
    if (!current()) return;
    if (!response || response.status !== 200) { clear(); return; }
    const view = response.payload;
    if (!view.companies.length && !view.contracts.length && !view.postings?.length && !view.lastResult && !view.pending?.length) { clear(); return; }
    const acting = mode === "TAKEOVER";
    $("person-labor").hidden = false;
    $("labor-companies").replaceChildren();
    $("labor-postings").replaceChildren();
    $("labor-contracts").replaceChildren();

    async function submit(button, tool, args) {
      if (!acting || !current() || button.disabled) return;
      const key = JSON.stringify([view.personPartyId, view.observedMillis, tool, args]);
      if (!requests.has(key)) requests.set(key, crypto.randomUUID());
      const commandId = requests.get(key);
      if (tool === "labor.propose" || tool === "labor.subcontract") args = {...args, offerId:"report-" + commandId};
      if (tool === "labor.publish") args = {...args, postingId:"job-" + commandId};
      button.disabled = true;
      try {
        const result = await request("POST", "/api/me/labor", {observedMillis:view.observedMillis, commandId, tool, args});
        if (!current()) return;
        $("labor-feedback").textContent = result.status === 200
          ? "已排程，办理时点为 " + worldTimeText(result.payload.dueTimeMillis) + "。"
          : result.payload?.message || "请求未获受理。";
        if (result.status === 200 || result.status === 409) await load(mode, generation);
      } catch {
        if (current()) $("labor-feedback").textContent = "连接中断，请刷新核对本人回执。";
      } finally {
        if (current()) button.disabled = false;
      }
    }

    function deadlines(form) {
      field(form, "答复截止（世界毫秒）", "acceptByMillis", null, "numeric");
      field(form, "交付截止（世界毫秒）", "deliverByMillis", null, "numeric");
    }

    for (const company of view.companies) {
      const row = append($("labor-companies"), "article", "");
      const tool = company.grantId ? "labor.subcontract" : "labor.propose";
      append(row, "h3", company.companyPartyId + (company.grantId ? " · 批次人工结算分包" : " · 委托工程资料核验"));
      append(row, "p", "本期剩余人工预算 " + company.availableLaborBudget + " 元，可用现金 " + company.availableCash + " 元。");
      const scopes = [
        ...company.opportunities.map(o => ({...o, label:o.docId + " v" + o.version})),
        ...(company.completedWorkOrders || []).map(o => ({...o, label:"完工单 " + o.workId + " · " + o.units + " 单位"}))
      ];
      const openings = scopes.filter(o => o.canPublish !== false);
      if (acting && scopes.length && (company.canPublish || (company.canOffer !== false && view.tools.includes(tool) && company.contacts.length))) {
        append(row, "p", "当前世界时点为 " + worldTimeText(view.observedMillis) +
          (company.grantId ? "，代表授权截止 " : "，本期预算截止 ") + worldTimeText(company.periodEndMillis) + "。请为答复、阅读和撰写报告留出时间。");
      }
      if (acting && company.canPublish && view.tools.includes("labor.publish") && openings.length) {
        if (company.publishUntilMillis) append(row, "p", "本岗位最晚报名截止为 " + worldTimeText(company.publishUntilMillis) + "。");
        actionForm(row, "labor.publish", form => {
          field(form, "公开招聘事项", "scope", openings.map((o, index) => [String(index), o.label]));
          field(form, "岗位报酬（元）", "wage", null, "decimal");
          field(form, "报名截止（世界毫秒）", "applyByMillis", null, "numeric");
        }, (button, {scope, ...terms}) => {
          const selected = openings[scope];
          const args = {...terms, companyPartyId:company.companyPartyId, opportunityId:selected.opportunityId};
          if (company.grantId) args.grantId = company.grantId;
          if (selected.workId) args.workId = selected.workId;
          return submit(button, "labor.publish", args);
        });
      }
      if (acting && company.canOffer !== false && view.tools.includes(tool) && scopes.length && company.contacts.length) {
        actionForm(row, tool, form => {
          field(form, "委托事项", "scope", scopes.map((o, index) => [String(index), o.label]));
          field(form, "受邀联系人", "workerPartyId", company.contacts.map(p => [p, p]));
          field(form, "约定报酬（元）", "wage", null, "decimal");
          deadlines(form);
        }, (button, {scope, ...terms}) => {
          const selected = scopes[scope];
          const args = company.grantId ? {...terms, grantId:company.grantId} : {...terms, companyPartyId:company.companyPartyId, opportunityId:selected.opportunityId};
          if (selected.workId) args.workId = selected.workId;
          return submit(button, tool, args);
        });
      }
    }

    for (const job of view.postings || []) {
      const row = append($("labor-postings"), "article", "");
      append(row, "h3", job.title);
      append(row, "p", job.docId + " · 第 " + job.version + " 版");
      if (job.companyPartyId) append(row, "p", job.companyPartyId + " · " + (job.workId || job.opportunityId) +
        " · 报酬 " + job.wage + " 元 · 报名截止 " + worldTimeText(job.applyByMillis));
      const source = append(row, "button", job.read ? "在资料目录查看已读岗位" : "在资料目录查看岗位");
      source.type = "button";
      source.onclick = async () => {
        if (!current()) return;
        await PersonLibrary.search(view.personPartyId, generation, job.docId);
        if (current()) $("person-library").scrollIntoView({block:"start"});
      };
      if (job.applied) append(row, "p", "本人已报名");
      if (acting && job.canApply && view.tools.includes("labor.apply"))
        actionForm(row, "labor.apply", () => {}, button => submit(button, "labor.apply", {postingId:job.postingId}));
      if (Array.isArray(job.applicants))
        append(row, "p", job.applicants.length ? "已报名：" + job.applicants.join("、") : "尚无人报名");
      const company = view.companies.find(c => c.companyPartyId === job.companyPartyId);
      if (!acting || !company || !job.eligibleApplicants?.length) continue;
      const tool = company.grantId ? "labor.subcontract" : "labor.propose";
      if (!view.tools.includes(tool)) continue;
      actionForm(row, tool, form => {
        field(form, "邀请已报名者", "workerPartyId", job.eligibleApplicants.map(p => [p, p]));
        deadlines(form);
      }, (button, terms) => {
        const args = {...terms, postingId:job.postingId, wage:job.wage};
        if (company.grantId) args.grantId = company.grantId;
        else Object.assign(args, {companyPartyId:job.companyPartyId, opportunityId:job.opportunityId});
        if (job.workId) args.workId = job.workId;
        return submit(button, tool, args);
      });
    }

    for (const contract of view.contracts) {
      const row = append($("labor-contracts"), "article", "");
      append(row, "h3", (contract.workId || contract.opportunityId) + " · " + (status[contract.status] || contract.status));
      append(row, "p", contract.companyPartyId + " 委托 " + contract.workerPartyId + "，报酬 " + contract.wage + " 元。");
      append(row, "p", "核验资料 " + contract.docId + " v" + contract.version + "。答复截止 " +
        worldTimeText(contract.acceptByMillis) + "，交付截止 " + worldTimeText(contract.deliverByMillis) + "。");
      if (contract.report) {
        append(row, "p", "已交报告的单位价格 " + contract.report.unitPrice + " 元，总工作量 " + contract.report.totalUnits + "。");
        append(row, "p", contract.report.findings);
      } else if (contract.status === "ACCEPTED" && view.personPartyId === contract.workerPartyId && !contract.actions.includes("labor.perform")) {
        append(row, "p", "请在本人的资料库中阅读这份资料，取得引用资格后再提交报告。");
      }
      if (contract.opsAcceptance) append(row, "p", "验收人 " + contract.opsAcceptance.personPartyId + "，验收时点 " + worldTimeText(contract.opsAcceptance.atMillis) + "。");
      if (acting) for (const tool of contract.actions) actionForm(row, tool, form => {
        if (tool !== "labor.perform") return;
        field(form, contract.opsMandateId ? "批次单位人工（元）" : "核得单位价格（元）", "unitPrice", null, "decimal");
        field(form, contract.workId ? "本单实际工作量" : "分段工作量合计", "totalUnits", null, "numeric");
        field(form, "本人核验意见", "findings");
      }, (button, args) => submit(button, tool, tool === "labor.approve" || tool === "labor.opsPay"
        ? {...args, offerId:contract.offerId, grantId:contract.currentGrantId} : {...args, offerId:contract.offerId}));
    }
    const notices = (view.pending || []).map(p => labels[p.tool] + "待办理，到期 " + worldTimeText(p.dueTimeMillis));
    if (view.lastResult) {
      const r = view.lastResult;
      notices.push((labels[r.tool] || r.tool) + "于 " + worldTimeText(r.timeMillis) + " 办结，结果为 " + (status[r.result] || r.result));
    }
    $("labor-receipts").textContent = notices.join("。");
  }
  return {clear, load};
})();
