#!/usr/bin/env bash
# 项目验证入口：一条命令跑完「测试套件 + 黑盒复算 + Web 图表 [ + 界面启动 ]」。
#
#   bash scripts/verify.sh              # 套件 + 黑盒复算
#   bash scripts/verify.sh --with-gui   # 额外真实启动十公司网页并核对管理员与个人工作台
#
# 在 git-bash 中运行；Windows 侧通过 cmd.exe 调 mvnw.cmd（Maven 输出为 GBK，已 iconv 处理）。
set -u
cd "$(dirname "$0")/.." || exit 2
PROJ="$(pwd)"
LOG="logs/verify"          # 注意：不能放 target/，第 1 步的 clean 会把它删掉
mkdir -p "$LOG"
FAIL=0
ok()  { echo "  [OK]   $*"; }
bad() { echo "  [FAIL] $*"; FAIL=1; }
gbk() { iconv -f GBK -t UTF-8 "$1" 2>/dev/null; }

# cmd.exe 的开关写法必须实测后自选，不能假定。
# MSYS 环境会把 /c 当成路径转换掉（/c → C:\），cmd.exe 收不到开关后以交互方式启动，
# 打印一行版本横幅就退出——真正的命令从未执行，日志里只剩横幅，表现为「瞬间失败」。
# GitHub Actions 的 runner 正是这种情况（MSYS_NO_PATHCONV 未设置）；
# 而本机 Hermes 会话设了 MSYS_NO_PATHCONV=1，/c 反而正常。
# 转义写法 //c 只在「转换已开启」时有效，在转换被关闭的环境里会退化回同样的交互启动。
# 因此这里真跑一次探针，挑出本环境下确实可用的那一种。
CMD_C=/c
if ! cmd.exe /c 'echo __probe__' </dev/null 2>/dev/null | tr -d '\r' | grep -q '__probe__'; then
  CMD_C=//c
fi
if ! cmd.exe "$CMD_C" 'echo __probe__' </dev/null 2>/dev/null | tr -d '\r' | grep -q '__probe__'; then
  echo "无法通过 cmd.exe 执行命令（/c 与 //c 均失效），请检查 MSYS 路径转换设置。" >&2
  exit 2
fi
echo "  [INFO] cmd.exe 调用开关实测为：$CMD_C"

echo "== 1/4 测试套件：mvnw.cmd clean test =="
cmd.exe "$CMD_C" "mvnw.cmd -B clean test" > "$LOG/suite.log" 2>&1
suite_code=$?
if [ "$suite_code" -eq 0 ] && grep -q "BUILD SUCCESS" "$LOG/suite.log" && gbk "$LOG/suite.log" | grep -qE "Tests run: [0-9]+, Failures: 0, Errors: 0"; then
  ok "$(gbk "$LOG/suite.log" | grep -E '^\[INFO\] Tests run: .*Skipped: 0$' | tail -1)"
else
  bad "套件未通过，详见 $LOG/suite.log"
fi

echo "== 2/4 黑盒复算：真跑一次模拟，从原始产物核对口径 =="
# 每次在独立工作目录启动对照，保留外层 data 与并行运行的 CSV。
DEMO_DIR=$(mktemp -d "$LOG/console-XXXXXXXX") || exit 2
PYTHONIOENCODING=utf-8 python -B scripts/verify_course_entry.py console "$DEMO_DIR" > "$LOG/demo.log" 2>&1
demo_code=$?
# 判据不能依赖日志里的中文：控制台编码随运行环境的区域设置变化——中文 Windows 输出
# GBK，英文环境（如 CI runner）被 JVM 有损替换成 ?。用中文当判据，断言就只在本机成立。
# 这里改为核对两件与编码无关的事实：收盘后确实写出了排行榜文件，
# 且日志里出现了收盘那一行（其中的 ranking.csv 是 ASCII，任何编码下都原样保留）。
if [ "$demo_code" -eq 0 ] && [ -s "$DEMO_DIR/data/ranking.csv" ] && grep -qa "ranking\.csv" "$LOG/demo.log"; then
  ok "模拟运行并正常收盘"
else
  bad "模拟未正常收盘，详见 $LOG/demo.log"
fi
# PYTHONIOENCODING=utf-8：下面这段会 print 中文，而 Python 的 stdout 编码跟随区域设置。
# 英文环境（CI runner）下是 cp1252，打印中文会直接抛 UnicodeEncodeError，让检查在跑完之前
# 就死掉——失败与数据无关，只是「本机恰好是中文环境」这个隐藏前提。这里把检查自身的输出
# 钉成 UTF-8，使结果不再取决于运行环境的区域设置。
# （脚本读 CSV 已逐个显式写 encoding="utf-8"，本来就不受区域设置影响。）
if PYTHONIOENCODING=utf-8 python - "$DEMO_DIR/data" > "$LOG/csv.log" 2>&1 <<'PY'
import csv, sys, pathlib
d = pathlib.Path(sys.argv[1])
ok = True
def bad(m):
    global ok; ok = False; print(f"  [FAIL] {m}")
try:
    trades = list(csv.DictReader(open(d / "trades.csv", encoding="utf-8")))
    orders = list(csv.DictReader(open(d / "orders.csv", encoding="utf-8")))
    ranks  = list(csv.DictReader(open(d / "ranking.csv", encoding="utf-8")))
except FileNotFoundError as e:
    print(f"  [FAIL] 缺少产物 {e.filename}"); sys.exit(1)
if not trades:
    bad("trades.csv 无成交记录")
for t in trades:
    if abs(float(t["成交金额"]) - float(t["成交价"]) * int(t["数量"])) > 0.005:
        bad(f"成交金额 ≠ 价格×数量：{t}")
    if int(t["数量"]) <= 0:
        bad(f"非正成交量：{t}")
ids = [t["成交ID"] for t in trades]
if len(set(ids)) != len(ids):
    from collections import Counter
    c = Counter(ids)
    dup = [f"{k}x{v}" for k, v in c.items() if v > 1]
    hdrs = sum(1 for t in trades if (t.get("时间") or "").strip() == "时间")
    bad(f"成交 ID 重复：{dup[:6]}；数据行里出现表头 {hdrs} 次；总行数 {len(trades)}")
for o in orders:
    q, f = int(o["数量"]), int(o["已成交"])
    if q <= 0 or not 0 <= f <= q:
        bad(f"订单数量口径异常：{o}")
    if o["状态"] == "REJECTED" and f:
        bad(f"被拒订单却有成交量：{o}")
prev = None
for i, r in enumerate(ranks, 1):
    init, eq, ret = float(r["初始权益"]), float(r["期末权益"]), float(r["收益率"])
    if int(r["名次"]) != i:
        bad(f"名次不连续：{r['名次']}")
    if init <= 0 or abs((eq - init) / init - ret) > 1e-5:
        bad(f"收益率与权益口径不一致：{r}")
    if prev is not None and ret > prev + 1e-9:
        bad(f"排行榜未按收益率降序：{r}")
    prev = ret
print(f"  [OK]   trades {len(trades)} 笔、orders {len(orders)} 条、ranking {len(ranks)} 行，口径一致")
sys.exit(0 if ok else 1)
PY
then
  cat "$LOG/csv.log"
else
  bad "黑盒复算未通过"; cat "$LOG/csv.log"
fi

if PYTHONIOENCODING=utf-8 python -B -m unittest discover -s scripts -p 'test_ten_company*.py' > "$LOG/ten-company-audit.log" 2>&1 \
    && PYTHONIOENCODING=utf-8 python -B -m unittest discover -s scripts -p 'test_named_labor_accounting.py' >> "$LOG/ten-company-audit.log" 2>&1 \
    && PYTHONIOENCODING=utf-8 python -B -m unittest discover -s scripts -p 'test_compare_household_markets.py' >> "$LOG/ten-company-audit.log" 2>&1; then
  ok "十公司原生账本审计回归"
else
  bad "十公司原生账本审计回归失败"
  cat "$LOG/ten-company-audit.log"
fi

echo "== 3/4 Web 图表、采访身份隔离与页面结构 =="
if node --check src/main/resources/web/app.js > "$LOG/web-chart.log" 2>&1 \
    && node --check src/main/resources/web/person-takeover.js >> "$LOG/web-chart.log" 2>&1 \
    && node --check src/main/resources/web/person-library.js >> "$LOG/web-chart.log" 2>&1 \
    && node --check src/main/resources/web/research.js >> "$LOG/web-chart.log" 2>&1 \
    && node --check src/main/resources/web/newsletters.js >> "$LOG/web-chart.log" 2>&1 \
    && node --check src/main/resources/web/person-orders.js >> "$LOG/web-chart.log" 2>&1 \
    && node --check src/main/resources/web/named-labor.js >> "$LOG/web-chart.log" 2>&1 \
    && node --check src/main/resources/web/interview-coordination.js >> "$LOG/web-chart.log" 2>&1 \
    && node --check src/main/resources/web/market-chart.js >> "$LOG/web-chart.log" 2>&1 \
    && node --check src/main/resources/web/world-home.js >> "$LOG/web-chart.log" 2>&1 \
    && node src/test/js/world-home-check.cjs >> "$LOG/web-chart.log" 2>&1 \
    && node scripts/test-market-chart.cjs >> "$LOG/web-chart.log" 2>&1 \
    && node scripts/test-performance-chart.cjs >> "$LOG/web-chart.log" 2>&1 \
    && node scripts/test-interview-view.cjs >> "$LOG/web-chart.log" 2>&1 \
    && node scripts/test-thinking-routes.cjs >> "$LOG/web-chart.log" 2>&1 \
    && node src/test/js/person-takeover-check.cjs >> "$LOG/web-chart.log" 2>&1 \
    && node src/test/js/engineering-form-check.cjs >> "$LOG/web-chart.log" 2>&1 \
    && node src/test/js/governance-live-scene-check.cjs >> "$LOG/web-chart.log" 2>&1 \
    && node src/test/js/history-page-check.cjs >> "$LOG/web-chart.log" 2>&1 \
    && node src/test/js/history-ui-async-probe.cjs >> "$LOG/web-chart.log" 2>&1 \
    && node src/test/js/branch-ui-async-probe.cjs >> "$LOG/web-chart.log" 2>&1 \
    && node src/test/js/groups-check.cjs >> "$LOG/web-chart.log" 2>&1 \
    && node src/test/js/groups-entry-check.cjs >> "$LOG/web-chart.log" 2>&1 \
    && node src/test/js/bank-page-check.cjs >> "$LOG/web-chart.log" 2>&1 \
    && PYTHONIOENCODING=utf-8 python scripts/test-interview-layout.py >> "$LOG/web-chart.log" 2>&1; then
  ok "Web 图表、采访身份隔离与页面结构"
else
  bad "Web 图表未通过（需要 Node.js），详见 $LOG/web-chart.log"
fi

echo "== 4/4 界面（可选）=="
if [ "${1:-}" = "--with-gui" ]; then
  WEB_DIR=$(mktemp -d "$LOG/web-XXXXXXXX") || exit 2
  if PYTHONIOENCODING=utf-8 python -B scripts/verify_course_entry.py web "$WEB_DIR" > "$LOG/gui.log" 2>&1; then
    ok "十公司网页、业务数据和两种身份验收通过"
  else
    bad "课程网页验收失败，详见 $LOG/gui.log"
    cat "$LOG/gui.log"
  fi
  for households in 30 100; do
    HOUSE_DIR=$(mktemp -d "$LOG/households-$households-XXXXXXXX") || exit 2
    if PYTHONIOENCODING=utf-8 python -B scripts/verify_course_entry.py web "$HOUSE_DIR" --households "$households" >> "$LOG/gui.log" 2>&1; then
      ok "$households 户居民名册、个人工作台和开局日 K 线"
    else
      bad "$households 户居民网页验收失败，详见 $LOG/gui.log"
    fi
  done
else
  echo "  [SKIP] 未指定 --with-gui"
fi

echo
[ "$FAIL" -eq 0 ] && echo "全部通过。（日志目录：$LOG）" || echo "存在失败项，见上。"
exit "$FAIL"
