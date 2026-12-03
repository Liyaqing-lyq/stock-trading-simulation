(() => {
  "use strict";
  const node = id => document.getElementById(id);
  const labels = {ELIGIBLE:"可自愿登记",PENDING:"办理中",REGISTERED:"本人已登记",OPENING:"开局已登记",UNAVAILABLE:"当前不可登记"};
  const personBox = node("personal-property-identity"), adminBox = node("property-registry");
  const submit = node("property-person-register");
  let revision = 0, adminRevision = 0, mode, generation, view, pending, rows = [];
  function clearPerson() {
    revision++; mode = null; view = null; pending = null;
    personBox.hidden = true; submit.hidden = true; submit.disabled = false;
    for (const id of ["property-person-description","property-person-time","property-person-status"]) node(id).textContent="";
    node("property-person-cut").value="";
  }
  function clearAdmin() {
    adminRevision++; rows=[]; adminBox.open=false; adminBox.hidden=true;
    node("property-admin-search").reset(); node("property-admin-rows").replaceChildren(); node("property-admin-status").textContent="";
  }
  function duration(millis) {
    const seconds = Number(millis) / 1000;
    if (!Number.isFinite(seconds) || seconds<=0) return "";
    const mins=Math.floor(seconds/60), rest=seconds-mins*60;
    return (mins ? mins+" 分钟" : "") + (rest ? rest+" 秒" : "");
  }
  async function showPerson(cut) {
    const seq=++revision, current=()=>seq===revision && isCurrent(generation) && state.mode==="person";
    submit.hidden=true;
    try {
      const res=await request("GET","/api/me/property-identity"+(cut ? "?position="+encodeURIComponent(cut) : ""));
      if(!current())return;
      if(res.status!==200) {
        view=null;node("property-person-status").textContent=res.payload?.message || "未取得该确认帧的本人记录。";return;
      }
      view=res.payload;personBox.hidden=view.status==="UNAVAILABLE";
      if(personBox.hidden)return;
      const status=labels[view.status] || view.status;
      const summary = view.status==="ELIGIBLE" ? "本人可自愿登记零资产财产主体。登记后可以用本人名义签有酬合同；证券账户需另行申请。" :
        view.status==="PENDING" ? "本人申请已受理，等待世界时间到达办理时点。" : status + (view.ownerId ? "，财产主体 "+view.ownerId : "") + "。";
      node("property-person-description").textContent=summary;
      const info=["第 "+view.position+" 帧"];
      if(view.status==="ELIGIBLE" && view.workDurationMillis) info.push("预计办理用时 "+duration(view.workDurationMillis));
      if(view.pendingDueMillis!=null) info.push("到期世界时点 "+worldTimeText(view.pendingDueMillis)+"（"+view.pendingDueMillis+" 毫秒）");
      if(view.registeredPosition!=null) info.push("登记帧 "+view.registeredPosition);
      if(view.registeredMillis!=null) info.push("登记世界时点 "+worldTimeText(view.registeredMillis));
      node("property-person-time").textContent=info.join(" · ");
      submit.hidden=!!cut || mode!=="TAKEOVER" || view.status!=="ELIGIBLE"; submit.disabled=false;
    } catch {
      if(current()){view=null;node("property-person-status").textContent="读取本人登记失败。";}
    }
  }
  async function load(value,session) {
    mode=value;generation=session;
    if(!["READ_ONLY","TAKEOVER"].includes(mode)){clearPerson();return;}
    await showPerson(node("property-person-cut").value.trim());
  }
  submit.addEventListener("click",async()=>{
    if(submit.hidden||submit.disabled||!view||view.status!=="ELIGIBLE"||mode!=="TAKEOVER")return;
    submit.disabled=true;
    const frame=view.position,person=view.personPartyId,session=generation;
    if(!pending||pending.frame!==frame||pending.person!==person) pending={frame,person,id:crypto.randomUUID()};
    try{
      const res=await request("POST","/api/me/property-identity",{observedMillis:view.timeMillis,commandId:pending.id});
      if(!isCurrent(session)||state.mode!=="person")return;
      node("property-person-status").textContent=res.status===200 ? "已受理本人登记，到期世界毫秒 "+res.payload.dueTimeMillis+"。" : res.payload?.message || "登记未受理。";
      await showPerson("");
    }catch{if(isCurrent(session))node("property-person-status").textContent="连接中断，请查询本人记录核对办理状态。";}
    finally{if(isCurrent(session))submit.disabled=false;}
  });
  node("property-person-search").addEventListener("submit",e=>{
    e.preventDefault();node("property-person-status").textContent="";void showPerson(node("property-person-cut").value.trim());
  });
  function renderAdmin() {
    const filter=node("property-admin-filter").value,tbody=node("property-admin-rows");tbody.replaceChildren();
    for(const r of rows.filter(r=>!filter||r.status===filter)) {
      const tr=document.createElement("tr");
      for(const value of [r.personName ? r.personName+"（"+r.personPartyId+"）" : r.personPartyId,labels[r.status]||r.status,r.ownerId||"—",r.registeredPosition||"—"]) {
        const td=document.createElement("td");td.textContent=value;tr.append(td);
      }
      tbody.append(tr);
    }
  }
  async function loadAdmin() {
    if(adminBox.hidden||!adminBox.open||state.mode!=="admin"||state.page!=="overview")return;
    const seq=++adminRevision,session=state.generation,cut=node("property-admin-cut").value.trim();
    const current=()=>seq===adminRevision&&isCurrent(session)&&state.mode==="admin"&&state.page==="overview";
    try{
      const res=await request("GET","/api/admin/property-identities"+(cut?"?position="+encodeURIComponent(cut):""));
      if(!current())return;
      if(res.status!==200){rows=[];node("property-admin-status").textContent=res.payload?.message||"读取登记簿失败。";}
      else {rows=res.payload.persons;node("property-admin-status").textContent="第 "+res.payload.position+" 帧，共 "+rows.length+" 人。";}
      renderAdmin();
    }catch{if(current()){rows=[];renderAdmin();node("property-admin-status").textContent="读取登记簿失败。";}}
  }
  node("property-admin-filter").addEventListener("change",renderAdmin);
  node("property-admin-search").addEventListener("submit",e=>{e.preventDefault();void loadAdmin();});
  adminBox.addEventListener("toggle",()=>{if(adminBox.open)void loadAdmin();});
  globalThis.PropertyIdentityDesk={load,clearPerson,clearAdmin};
})();
