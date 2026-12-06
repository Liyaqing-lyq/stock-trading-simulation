"""用冻结的 Maven 构建运行课程控制台对照或十公司网页验收。"""
import argparse
from decimal import Decimal
from http.cookiejar import CookieJar
import json
import os
from pathlib import Path
import re
import subprocess
import time
from urllib.error import HTTPError
from urllib.request import build_opener, HTTPCookieProcessor, ProxyHandler, Request

from report_owner_performance import build_runtime


def inspect_web(base, households=None):
    browser = build_opener(ProxyHandler({}), HTTPCookieProcessor(CookieJar()))

    def call(path, body=None, status=200):
        headers = {"Origin": base, "X-World-Request": "1", "Content-Type": "application/json"}
        data = None if body is None else json.dumps(body).encode()
        request = Request(base + path, data, headers)
        try:
            reply = browser.open(request, timeout=20)
        except HTTPError as error:
            reply = error
        with reply:
            if reply.status != status:
                raise RuntimeError(f"{path} returned {reply.status}, expected {status}")
            raw = reply.read()
            return json.loads(raw) if path.startswith("/api/") else raw

    if b"/world-home.js" not in call("/") or not call("/world-home.js"):
        raise RuntimeError("首页未连接世界工作台")
    call("/api/admin/world", status=401)
    call("/api/session/local", {})
    world = call("/api/admin/world")
    if len(world["companies"]) != 10 or not world["available"]:
        raise RuntimeError("课程世界未加载十家公司")

    if households:
        people = world["names"]
        new_ids = {f"household-{i:03}" for i in range(13, households + 1)}
        if {p for p in people if p.startswith("household-")} != new_ids:
            raise RuntimeError("居民名册与选定的开局户数不符")
        for index in (13, households):
            person = f"household-{index:03}"
            call("/api/session/person", {"personId": person})
            page = call("/api/me/view")
            life = page["personalResearch"]["householdLife"]
            if not page["personalResearch"].get("marketAttentionRoutine"):
                raise RuntimeError("新居民开局的个人工作台缺少本人的看盘节奏参考")
            if (page["personPartyId"] != person or life["person"] != person
                    or not life["occupation"] or not life["goal"] or Decimal(life["ownWithdrawable"]) <= 0
                    or not life["savingsPlan"]["riskPreference"] or life["savingsPlan"]["investmentHorizonMonths"] <= 0):
                raise RuntimeError("居民工作台未显示本人职业、家庭目标和现金")
            if index == 13:
                chart = call("/api/me/view", {"symbol": "CUFE-A", "period": "day"})["publicMarketBars"]
                if chart["period"] != "day" or chart["selectedSymbol"] != "CUFE-A" or chart["bars"]:
                    raise RuntimeError("无成交的开局应提供空白日 K 线")
            call("/api/admin/world", status=403)
            call("/api/session/local", {})
        print(f"WorldWebApp HTTP OK: {households} households, ten companies, funded wallet, "
              "registered holder, private household profiles and empty daily candles")
        return

    opening = call("/api/admin/course")
    target = int(opening["timeMillis"]) + 1
    call("/api/admin/advance", {"expectedPosition": opening["position"], "targetMillis": str(target)})
    course = call("/api/admin/course")
    if int(course["timeMillis"]) != target or int(course["position"]) <= int(opening["position"]):
        raise RuntimeError("管理员推进后课程报表未读取已确认的新截面")
    categories = {row["category"] for row in course["rows"]}
    if not course["available"] or categories != {"收益率", "夏普比率", "最大回撤", "成交股数"}:
        raise RuntimeError("课程榜缺项，或将未参加模型决策的主体计入 AI 个人榜")
    for table in ("orders", "trades", "receipts"):
        export = call("/api/admin/course/" + table)
        if (export["runId"] != course["runId"] or export["position"] != course["position"]
                or not export["columns"]):
            raise RuntimeError("课程导出与当前世界账本截面不符")

    slots = call("/api/admin/keys")["slots"]
    if len(slots) != 5 or any(slot["configured"] or slot["masked"] for slot in slots):
        raise RuntimeError("验收进程应使用未配置的模型槽位")
    response = call("/api/admin/autonomy", {"action": "start", "expectedPosition": course["position"],
                    "expectedRevision": 0, "targetMillis": target + 3_600_000,
                    "stepMillis": 3_600_000}, status=409)
    if response.get("error") != "NO_MODEL_KEYS":
        raise RuntimeError("缺少凭据时未说明模型启动被拒原因")

    call("/api/session/person", {"personId": "alice"})
    if call("/api/me/view")["personPartyId"] != "alice":
        raise RuntimeError("个人工作台身份不符")
    call("/api/admin/world", status=403)
    call("/api/admin/course", status=403)
    print("WorldWebApp HTTP OK: homepage, ten companies, local clock advance, rankings and "
          "exports, offline model gate, administrator and personal sessions")


def web(java, classpath, work, env, households=None):
    log_path = work / "server.log"
    with log_path.open("xb") as log:
        command = [str(java), "-Dfile.encoding=UTF-8", "-cp", classpath,
                   "edu.cufe.auction.app.WorldWebApp", str(work / "world"), "-", "0"]
        if households:
            command.append(f"world-households-{households}")
        proc = subprocess.Popen(command, cwd=work, env=env, stdout=log, stderr=log,
                                creationflags=getattr(subprocess, "CREATE_NO_WINDOW", 0))
        try:
            deadline = time.monotonic() + 90
            while time.monotonic() < deadline and proc.poll() is None:
                match = re.search(rb"http://127\.0\.0\.1:([0-9]+)", log_path.read_bytes())
                if match:
                    inspect_web(match[0].decode("ascii"), households)
                    return
                time.sleep(0.15)
            raise RuntimeError(f"课程网页启动失败，退出码 {proc.poll()}，见 {log_path}")
        finally:
            if proc.poll() is None:
                proc.terminate()
            try:
                proc.wait(timeout=10)
            except subprocess.TimeoutExpired:
                proc.kill()
                proc.wait()


def main():
    cli = argparse.ArgumentParser(description=__doc__)
    cli.add_argument("mode", choices=("web", "console"))
    cli.add_argument("work", type=Path, help="已创建的独立空目录")
    cli.add_argument("--build", type=Path, default=Path.cwd())
    cli.add_argument("--households", type=int, choices=(30, 100), help="验收指定的居民网页开局")
    args = cli.parse_args()
    work = args.work.resolve(strict=True)
    if any(work.iterdir()):
        raise ValueError("验收输出目录必须为空")
    java, classpath = build_runtime(args.build)
    env = dict(os.environ)
    env.pop("LLM_API_KEY", None)
    env.pop("STOCK_STUDY_KEY_FILE", None)
    if args.mode == "web":
        web(java, classpath, work, env, args.households)
    else:
        subprocess.run([str(java), "-cp", classpath, "edu.cufe.auction.app.ConsoleApp", "8"],
                       cwd=work, env=env, check=True, timeout=90)


if __name__ == "__main__":
    main()
