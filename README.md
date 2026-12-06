# 多智能体连续竞价股票交易模拟系统

Java 程序设计课程项目（中央财经大学）：用多智能体模拟真实交易所的**连续竞价**机制——
没有外部行情源，价格完全由订单撮合"涌现"出来。

## 快速开始

在仓根运行 `mvnw.cmd compile exec:java`，打开 [本机世界工作台](http://127.0.0.1:18080/)。课程和研究共用这一网页。股票行情查看成交与价格，进入人物视角查看五档、持仓和委托。手工交易在标记的接管子档内办理。“课程竞赛”按当前确认帧查看五类排名，导出排名、委托、成交和办理回执 CSV。未配置模型凭据时仍可查看账本、进行本地操作。已启用部分及验收边界见[当前差距表](docs/2026-12-01-计划差距与分项验收.md)。

原课程规格的桌面界面和样式保存在 [JavaFX 历史对照目录](reference/legacy-javafx/)。

### 30 户与 100 户居民市场

在两个终端分别运行以下命令，可在 18083 和 18084 端口查看两份独立存档。每档都有十家上市公司，家庭合计持有 120 万元现金和 50 万股。登录一位居民的工作台，可以查看职业、家庭计划、账单和本人可用现金。管理员可以推进世界时间，在股票行情中切换到日 K 线查看实际成交。

```powershell
.\mvnw.cmd compile exec:java "-Dexec.args=logs/households-30 - 18083 world-households-30"
.\mvnw.cmd compile exec:java "-Dexec.args=logs/households-100 - 18084 world-households-100"
```

这里的 `-` 启用本地模式。要运行模型，在同一参数位置填写五槽凭据文件的路径，在网页启用所需场景后开始角色运行。保留工作目录可接续该档。用以下命令比较两份已停写的日志，报告覆盖两档共同经历的时段，逐股列出真实成交、成交量和买卖账户。无成交的交易日四价为空。

```powershell
python scripts/compare_household_markets.py logs/households-30/world-households-30-v1.journal logs/households-100/world-households-100-v1.journal
```

十公司世界的管理员可在原首页逐户登记创始股东的具名证券代理，查看生效期限或撤权。市场专项按当前有效授权选人。个人、基金产品和创始股东各用自己的资金与持仓。[九户名单和分时实测](docs/2026-12-01-计划差距与分项验收.md)

新开的居民盘支持个人看盘时间。居民工作台显示本人的看盘节奏参考、最近约定的复查时间和所选的看盘安排。管理员可以在角色运行记录中展开已确认的等待，查看该人选择的证券、截止时刻和提醒价格。同一工作目录里的旧存档沿用该档原有的提醒规则。要体验新版，请在空的工作目录使用上述入口。

持续施工与接续见[实施 Plan](docs/superpowers/plans/2026-11-06-world-implementation.md)。世界基础调试夹具可运行 `mvnw.cmd exec:java -Dexec.mainClass=edu.cufe.auction.app.WorldFoundationDemo`；同一路径重跑复用原付款回报，不重复发钱。它尚未接入股票、公司、银行或模型。

世界交易、制造、治理及人物阅读实验另有独立入口，均为不调用模型的管理夹具：

```bash
# 制造：先保存已交付但尚未收款的状态，再用另一个进程恢复到期末与回款后
mvnw.cmd exec:java -Dexec.mainClass=edu.cufe.auction.app.WorldManufacturingDemo -Dexec.args="logs/my-company prepare"
mvnw.cmd exec:java -Dexec.mainClass=edu.cufe.auction.app.WorldManufacturingDemo -Dexec.args="logs/my-company full"
# 治理：另开一份日志，预算须表决并实施；强制关期保留当时证据并自动复盘
mvnw.cmd exec:java -Dexec.mainClass=edu.cufe.auction.app.WorldGovernanceDemo -Dexec.args="logs/my-governed-company prepare"
mvnw.cmd exec:java -Dexec.mainClass=edu.cufe.auction.app.WorldGovernanceDemo -Dexec.args="logs/my-governed-company full"
# 人物阅读：保存活动阅读，再由独立进程恢复完成；人物视图裁剪权限和正文
mvnw.cmd exec:java -Dexec.mainClass=edu.cufe.auction.app.WorldRoleReadingDemo -Dexec.args="logs/my-role-reading prepare"
mvnw.cmd exec:java -Dexec.mainClass=edu.cufe.auction.app.WorldRoleReadingDemo -Dexec.args="logs/my-role-reading full"
# 四岗交易保存活动子单，再由独立进程恢复并逐条重发完整计划
mvnw.cmd exec:java -Dexec.mainClass=edu.cufe.auction.app.WorldRoleTradingDemo -Dexec.args="logs/my-role-trading prepare"
mvnw.cmd exec:java -Dexec.mainClass=edu.cufe.auction.app.WorldRoleTradingDemo -Dexec.args="logs/my-role-trading full"
mvnw.cmd exec:java -Dexec.mainClass=edu.cufe.auction.app.WorldRoleTradingDemo -Dexec.args="logs/my-role-trading full"
# 重跑原命令会复用已确认的收付款。世界存档放在 logs，课程验收的对照 CSV 写入 logs/verify 下单独的测试目录。
```

制造夹具连接同一世界交易和现金日志，治理夹具加入五席预算表决、经营承诺和固定期间复盘。schema6人物阅读夹具保存任职、固定版本、实际阅读和本人经历。schema7四岗交易夹具通过绑定人物会话依次提交研究、经理目标、风控审核、经理确认及真实子单，prepare保留部分成交后的活动单，full恢复到绝对目标60股，第三次启动逐条重发原计划并保持成交与位置不变。以上独立夹具采用model=none，其历史范围不代表最新十公司 Web 的能力；当前可用项和剩余任务见[实施 Plan](docs/superpowers/plans/2026-11-06-world-implementation.md)，实际证据见[运行记录](docs/05-运行与验证记录.md)。

需要用现有工程与个人模板建立新实例时，可将 [开局草稿示例](src/main/resources/world/opening-copies-example.json) 另存到独立工作目录并命名为 `opening-copies.json`，修改个人与公司的 ID、显示名及董事映射。以该目录作为 `WorldWebApp` 的第一参数，第四参数使用 `world-opening-copies`。新公司初始未上市，新个人和公司初始现金、持股均为零。首次成功建立后，重启从同一目录的 `world-opening-copies-v1.journal` 读取当时的配置。

需要 JDK 17+（本机为 JDK 21）。仓库自带 Maven Wrapper，**无需安装 Maven**。

```bash
# 0) 一键验证：测试套件 + 从 CSV 黑盒复算（加 --with-gui 会真实启动并核验课程网页）
bash scripts/verify.sh --with-gui

# 1) 编译并跑完整测试套件（当前数量见运行记录）
mvnw.cmd test

# 2) 控制台演示：跑 15 秒行情，结束后输出排行榜与 CSV 路径
mvnw.cmd exec:java -Dexec.mainClass=edu.cufe.auction.app.ConsoleApp -Dexec.args="15"

# 3) 课程与十公司网页
mvnw.cmd compile exec:java

# 4) 生成 JavaDoc（交付物）
mvnw.cmd javadoc:javadoc     # 结果在 target/site/apidocs
```

进入十公司网页的“股票行情”，可以按证券查看一分钟、日、周的成交 K 线、收盘走势、成交量和五档报价。在“图形”选“买一 / 卖一走势”，可按原生委托、撤单和成交回报查看最高买价与最低卖价的变化。空侧留空。“历史回看”冻结当前数据，可拖动截止时段。首页的“运行市场角色”按当时有效的本人证券账户和基金授权选人。当前开局为三位个人持股人和同一基金的四位在任人员。基金依次办理研究、目标、风控和交易，四人共用一个产品账户。工作台给有读权的人物提供最近一小时实际成交的分钟量价，以及本人或授权产品的持仓成本。人物自行决定是否交易。按首页提示在“模型与密钥”启用所需场景。选择“开始角色运行”会唤醒全体符合条件的人物。

在 git-bash 中，Maven 自带的 POSIX 脚本会因为 MSYS 路径不转换而报
`ClassNotFoundException: ...classworlds...`，改用仓库外的 shim：
`"C:/Users/JXGU/DevTools/Runtimes/apache-maven-3.9.9/bin/mvn-msys" test`。

## 课程控制台对照演示

在控制台演示中启用真实 LLM 交易员（不配置则 AI agent 自动回退为规则型动量策略）：

```bash
export LLM_API_KEY=<你的 key>     # 或用 cmd: set LLM_API_KEY=...
mvnw.cmd exec:java -Dexec.mainClass=edu.cufe.auction.app.ConsoleApp -Dexec.args="20"
```

- **撮合引擎**：价格-时间优先；限价单挂簿、市价单扫簿后剩余自动撤销；部分成交；撤单；收盘清算。
- **多标的**：每个标的独立订单簿；默认配置使用 V001 / G001 / T001 / S001 四个 A 股模拟标的。
- **A 股价格制度**：按标的档案执行涨跌停限制和 0.01 元最小变动价位，越界委托由撮合引擎拒绝并返回原因。
- **账户**：初始资金 + 初始持仓、下单冻结/成交结算、摊薄成本、已实现盈亏、权益、收益率、胜率、最大回撤。
- **行情广播**：成交与盘口快照推送给已订阅的 CSV 记录器和 agent，监听者异常被隔离；Agent 成交统计以成交广播为唯一来源，覆盖主动与被动成交，自成交按买卖两侧各计一次。
- **Agent**：人类经纪账户（由控制台演示脚本下单）、LLM 交易员（DeepSeek，含限流/价格边界/JSON 校验/失败回退）、
  规则型动量 agent（对照组）、噪音做市 agent（提供初始流动性）。
- **多线程**：agent 在调度线程池中并发决策，撮合走单锁临界区，锁外做广播与落盘。
- **持久化**：`data/orders.csv`、`data/trades.csv`、`data/ranking.csv`；排行榜包含每个 Agent 的累计成交股数，便于与成交流水交叉验证。

## 目录结构

```
src/main/java/edu/cufe/auction/
  model/    不可变领域对象：Order/OrderRequest/OrderResult/Trade/InstrumentProfile/快照
  engine/   MatchingEngine（撮合）、OrderBook（订单簿）、OrderGateway（下单接口）
  account/  Account/AccountManager/Position/PerformanceTracker/PerformanceRank
  market/   MarketDataPublisher / MarketDataListener
  agent/    TradingAgent 及实现：Human / Noise / Momentum / ai（LLM 交易员）
  io/       CsvHistoryRecorder
  config/   SimulationConfig
  sim/      SimulationRunner（装配与调度）
  app/      WorldWebApp（课程与十公司网页）、ConsoleApp（控制台演示）
  gui/      AuctionApp（兼容旧类名，启动 WorldWebApp）
reference/legacy-javafx/  旧课程桌面界面源码和样式
docs/       需求拆解、架构设计（类图/时序图）、接口定义、开发计划、运行与验证记录
```

## 在 IntelliJ IDEA 中打开与运行

1. `File → Open`，选择与本 README 同目录的 [pom.xml](pom.xml)，点击 `Open as Project`。
   右侧出现 **Maven** 面板、且模块名为 `stock-auction-sim`，即导入成功。仓库自带 Maven Wrapper，
   不需要本机安装 Maven。
2. **设置 JDK（必做）**：`File → Project Structure → SDKs → Add SDK → JDK`，
   选 `C:\Users\JXGU\DevTools\Runtimes\Java\current`；再在 `Project` 页把 `SDK` 设为它、
   `Language level` 设为 `17`。

   > 实测提醒：本机 IDEA 里原本没有注册任何 Java JDK，不设这一项会全项目标红、无法运行。
3. 在 Maven 面板运行 `compile`、`exec:java`，或直接运行 `app/WorldWebApp`。控制台给出工作台地址。
4. 右键 `src/test/java` 可运行测试，正式验收使用上面的 `verify.sh --with-gui`。

扩展世界提供`DecisionModel`及schema8决定运行桥，支持冻结人物输入、真实推进屏障、双层预算、有界异步回执和恢复。`WorldDecisionDemo prepare|full <journal>`可按prepare/full/full在三个独立JVM复跑。当前提供方为scripted，费用0.00。新进程须用新的宿主命令接续，队列满时runner保留结果供retryPending重投。标准573项、持久回执审计、真实旧schema7/8交叉续写回读的证据见`docs/05`第20–21节。真实模型、六层认知和完整世界继续按实施Plan推进。

现金分红的`DividendModel`已提供权利登记、除息应收、持有人减值和完整清偿元数据纯核。43项专项及616项组合标准验证、真实证券夹具复算见`docs/05`第22节。实际公司出款、董事会授权验证及NAV/TWR继续按D1–D3接入。

`ValuationModel`与`PerformanceModel`提供明确截止的账户估值、缺价状态、资本流剔除的时间加权收益与回撤。48专项和664项组合标准、CSV/界面及独立复算见`docs/05`第23节，实际世界接线继续沿实施Plan推进。

`BoardModel`已支持现金分红提案、三票授权、关联回避与来源恢复核验。47专项及旧档恢复回归、712项组合标准、真实旧客户端兼容证据见`docs/05`第24节。分红运行闭环按D3继续施工。

制造报表已提供分红义务投影，估值模块可从已确认方案派生除息参考。32专项、744项组合标准及独立账务复算见`docs/05`第25节，实际世界付款与资本流继续接线。

现金分红世界桥提供schema9的实际授权、PUBLIC公告与阅读、登记、除息、足额原账付款及持有人减值。`WorldDividendDemo <目录> prepare|full|replay`为受信管理脚本，支持同一目录依次prepare/full/full在三个独立进程复跑。输出公司资产、负债、权益、利润及世界现金和股份。72专项、816项标准及独立恢复/账务核验见`docs/05`第26节，类型化资本流和运行表现见下一段。

## Web 实验工作台

标准十公司网页使用 JDK 21，在本机运行。

```powershell
.\mvnw.cmd compile exec:java
```

打开启动窗口显示的本机网址即可进入管理员工作台。默认目录为 `logs/web-workbench`，端口为 18080。启动前可通过环境变量 `STOCK_STUDY_KEY_FILE` 指定自己的五槽模型配置文件。需要恢复历史档时，可用 `-Dexec.args="工作目录 凭据文件或- 端口 模式"` 指定原目录和原模式。

新开局包含三制造、工程、银行、研发、资源、水电、数字服务和陈酿，共十家发行人。上帝可核对真实账目、治理、历史和分支，人物只能使用真实任职下的工具。经理和经营预算须经治理建立，不在开局预置。详细步骤与有限需求、实验参数和未开放能力见[十公司开局与调试边界](docs/design/十公司开局与调试边界.md)。

五组 Key 默认遮罩，显式查看后 15 秒清除。当前档案支持机构研究、交易执行、媒体社交和公司治理的有界模型轮次，评估场景仍未接执行器。所有场景默认关闭，启动、阅读和保存配置不会自动调用；在“模型运行”中选择人物及公司并开始一轮。程序检查、真实模型行为与现实校准分别记录，本版不宣称总体合理性已获证明。最新运行证据见[当前实施](docs/CURRENT_IMPLEMENTATION.md)。

## 配置

配置文件在 `src/main/resources/config.properties`：标的与参考价、各类 agent 的数量/初始资金/初始持仓、
AI 决策间隔、LLM 端点与限流、输出目录。要点：

- `agent.<类型>.initial.holdings` 是**必需**的（原始规格只给初始资金，会导致市场上没有任何可卖股票，
  首笔成交永远无法产生，见 `docs/01` 第 5.1 节）。
- 每个标的可配置 `<SYMBOL>.limit.percent` 和 `<SYMBOL>.tick.size`；默认分别为 `10` 和 `0.01`。
- `llm.api.key=${LLM_API_KEY}` 从环境变量注入，密钥不进仓库。
- 当前工程需要 JDK 17 或更高版本，推荐使用本项目验证过的 JDK 21。

类型化资本流已接入新档案的同一现金账，管理端可用 `scheduleCapitalFlow`、`capitalFlows`、`performance` 查询真实出入资与逐帧投资表现。追加资金不计盈利，分红付款不重复计收益，减值回撤保留。42专项、858标准及独立复算见 `docs/05` 第27节。最终交付已确定为Web，上帝五key配置与内部工作台已接入，完整自主工作台继续按Plan施工。

## 文档

| 文档                                    | 内容                               |
| ------------------------------------- | -------------------------------- |
| `docs/01-需求与评分拆解.md`                  | 规格逐条映射到代码、评分项状态、规格缺口说明           |
| `docs/02-系统架构设计.md`                   | 分层、Mermaid 类图与 4 张时序图、线程模型、不变量清单 |
| `docs/03-接口定义.md`                     | 各接口契约（前置/后置、线程安全、异常行为）           |
| `docs/04-开发计划与PR流程.md`                | 里程碑映射、后续任务切分、PR 规范与模板            |
| `docs/05-运行与验证记录.md`                  | 真实运行输出、3 个缺陷的根因与回归测试             |
| `docs/agent-memory/PROJECT_MEMORY.md` | 项目长期不变量（供后续会话/协作者）               |

## 已知边界

世界工作台新增有界 `DeepSeekClient`：固定官方地址、单请求不重试、输入/响应体与总等待时间均有限额，严格区分完整回答、截断和技术失败。它已接入Web研究与交易角色单轮，默认场景关闭；启动、读页和保存配置不自动调用。真实用量及独立验证记录见 `docs/05` 第29、35节。

- 课程页面的指标来自当前世界的实际确认帧。夏普按完整模拟日统计；开局或零波动时显示缺项。个人与产品按账本独立参赛。
- 旧桌面源码及早期控制台样本作为课程对照资料。网页功能及可复算结果见[课程实验](docs/experiments/2026-12-01-课程竞赛与策略分析.md)。
- 世界扩展通过标注AI生成的草稿PR交付，每项代码改动均须至少一名人工review后合入。
- 课程策略实验和可复算数据见[实验报告](docs/experiments/2026-12-01-课程竞赛与策略分析.md)。


真实模型用量纯核已区分“账单未知”和免费脚本，调用前预留运行及个人预算，超额冻结后续尝试。953项标准、真实旧存档交替续写及兼容证据见docs/05第30节；真实场景执行和完整Web世界仍在实施。

场景计划已冻结模型、Key槽位和输入/输出预留；换槽位不会重置累计用量，降低限额会阻止超预算的新尝试。976项标准、58项独审与旧构造兼容证据见docs/05第31节。持久派发及Web真实角色调用继续实施，当前配置不自动发出网络请求。

真实模型持久派发已接入独立schema10档案：只有日志确认后才返回一次调用许可，重启不会重发同attempt或恢复已耗预算。1002项标准、真实三进程恢复和旧档案兼容见docs/05第32节。网络完成与Web角色轮次继续B2c，保存场景配置仍不自动调用模型。

模型完成登记阶段已通过1059项标准验证（含课程GUI/CSV）；真实响应映射和期限竞争见docs/05第34节。Web角色worker与开始/停止/暂停/继续已接线，1085项标准通过。默认使用world-live.journal；第四启动参数scripted可回旧world.journal。保存场景配置不会自动调用；从“模型运行”页明确开始一轮，最多四岗各一次。界面显示真实预算和输入回执，治理/媒体/评估执行与整体设计基线仍待完成，见docs/05第35节。

已有经历的有界回忆已接入独立schema11实验档案与Web信息页，1117项标准通过。人物经历和研究报告正文同步裁剪，真实重读完成后恢复，原始审计保留；管理员可选择人物查看策略、遗忘与完整原文，人物界面不能获取管理审计。第四启动参数`cognition`使用独立`world-cognition.journal`，默认仍为live，原档案不迁移。当前14模拟日/100阈值/8条/12000 UTF16内容字符属于未调优实验配置；偏信、习惯、媒体及总体基线继续按实施Plan推进。验证见docs/05第37节。

显式启动回忆实验工作台（端口被占用时换端口，不会关闭已有服务）：

```powershell
.\mvnw.cmd exec:java "-Dexec.mainClass=edu.cufe.auction.app.WorldWebApp" "-Dexec.args=logs/web-cognition C:/Users/JXGU/api-key/deepseek/java-stock-trade.txt 18080 cognition"
```

判断与学习已接入独立schema12运行档、真实任务、决定输入与Web审计。角色必须实际读完证据才能形成判断，程序按精确时点捕获合同数量；读完核验公告后才更新来源可靠性和实验习惯。市场页分钟/日/周K线与成交量来自真实成交链，无成交空档和未完成柱明确显示。最新本地1186标准、CSV复算、图表回归、真实GUI、JavaDoc、三独立JVM恢复及旧客户端兼容通过；独立审查与PR状态见实施Plan，整体基线仍在推进。

显式启动判断实验工作台（独立日志，不升级旧运行档；使用空闲端口）：

```powershell
.\mvnw.cmd compile exec:java "-Dexec.mainClass=edu.cufe.auction.app.WorldWebApp" "-Dexec.args=logs/web-belief C:/Users/JXGU/api-key/deepseek/java-stock-trade.txt 18080 belief"
```

此档案的来源信任步长、置信权重和三次经历升级习惯均为未校准实验参数。真实失败与修复、浏览器及恢复证据见docs/05第39节。媒体采编、多公司/银行、完整表现回放和长跑验收尚未完成。

媒体采编实验档已接入真实排程与 Web：记者选题、提交，编辑实际读稿、退回或批准、发布，以及更正后的再次审阅都有固定耗时和机构共享工时预算。上帝视角可查原始版本、阅读引用、来源谱系、工时与拒绝；个人仅看到获授权流程和自己实际读过、当前能回忆的版本。模型运行页按档案列出四个交易岗位与四个媒体岗位，媒体场景默认关闭。采访、匿名信源与社交传播仍在后续实施，不代表总体基线完成。验收及独审状态见实施Plan与docs/05第42节。

显式启动媒体实验工作台（独立schema13日志，不改写已有belief档案；使用空闲端口）：

```powershell
.\mvnw.cmd compile exec:java "-Dexec.mainClass=edu.cufe.auction.app.WorldWebApp" "-Dexec.args=logs/web-media C:/Users/JXGU/api-key/deepseek/java-stock-trade.txt 18081 media"
```

同一份开局草稿也可用第四参数 `world-unpriced-reference` 启动独立缺价对照档，日志名为 `world-unpriced-reference-v1.journal`。HY1 保留全部发行股数和历史配售成本，开局参考估值留空。个人与管理页会显示缺价状态，依据不全时净资产、收益和收益名次留空。其他证券继续按各自行情撮合。

启动、浏览和保存模型配置均不会自动调用提供方。要执行模型决定，需启用已接入的场景并显式启动单轮；原始Key只从指定本机文件加载，上帝配置页默认遮罩，人物接口不返回Key。

账户表现页现已实现净资产规模、剔除出入资后的表现指数、当前回撤三条历史曲线，以及逐确认点的精确数值表。区间最多400个确认点，超出直接提示；缺估值或单点区间明确显示不可计算，注资和提款不会算作投资收益。本地1280项标准、CSV、两组Web图表回归和真实GUI通过；真实HTTP浏览器已验证资本流、回撤恢复、区间错误和身份清空。独审、持续网页升级及PR状态以实施Plan为准，详见docs/05第41节。

将上述开局草稿放入新的工作目录，第四参数改为 `world-owner-bank-valuation`，可在个人页查看现金、股票、存款、托管、借款与净资产。有效基金经理可用角色银行表单在产品自己的账户之间划转。新档保存到 `world-owner-bank-valuation-v1.journal`；管理端“账户表现与历史”提供各主体同一确认帧的净资产和期间收益。

常规十公司开局的第四参数为 `world-ten-company-autonomy`。新工作目录按当前冻结版本建立十公司日志（版本和验收见[实施看板](docs/CURRENT_IMPLEMENTATION.md)），包含十家上市公司、61 名各有私人关切的自然人及一个系统刊发身份。本人决定前可查获准阅读材料的预计耗时，完成后才能取得正文。已有第一或第二版日志的目录按原版本打开。仅打开网页即可核对开局，自主调度由运行控制启用。在“世界人物”可分别暂停或恢复某人接受新决定，已排定的业务仍按时复核。独立验证角色暂停的复制实验入口为 `world-person-pause`，使用上文的开局草稿。

开放式基金使用独立工作目录与模式 `world-open-fund`。以投资者本人身份在“基金份额”提交申购、赎回或撤回，可逐笔核对交易日收市确认和下一交易日到账。常规档沿用固定资本基金。制造采购模板的成组变更使用 `world-manufacturing-upgrade`。管理员在“产品经营与扩产”选定制造公司，核对并登记，再应用该批变更。经理经营页显示当前版本及新采购单交期。
