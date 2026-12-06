package edu.cufe.auction.world;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import edu.cufe.auction.world.bank.BankCrisis;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 显式角色目标、本人执行反馈与简短决定依据；不选择候选、选票、预算或订单。 */
public final class RoleDeliberation {
    /** 新决定外壳及输入的冻结标识。 */
    public static final String VERSION = "deliberation-v2";
    /** 权威执行反馈与单人故障隔离的新档标识；v2保持冻结。 */
    public static final String ACCOUNTABLE_VERSION = "deliberation-v3";
    /** @param version 角色合同版本 @return 是否使用显式决定声明合同 */
    public static boolean isDeliberative(String version) { return VERSION.equals(version) || isAccountable(version); }
    /** 相对复查与实际耗时规划合同。 */
    public static final String PLANNING_VERSION = "deliberation-v4";
    /** 本人执行结果与当前决议效果分列的新输入合同。 */
    public static final String CONTEXTUAL_VERSION = "deliberation-v5";
    /** @param version 冻结合同版本 @return 是否使用相对复查及实际耗时规划 */
    public static boolean isPlanning(String version) { return PLANNING_VERSION.equals(version) || CONTEXTUAL_VERSION.equals(version); }
    /** @param version 冻结版本 @return 是否保留权威反馈和单人故障隔离 */
    public static boolean isAccountable(String version) { return ACCOUNTABLE_VERSION.equals(version) || isPlanning(version); }
    // 恢复中的不同世界各有独立作用域。只保留原始输入决定的校验参数，回复始终重新验证。
    private static final ThreadLocal<ReplayInputs> REPLAY_INPUTS = new ThreadLocal<>();

    static final class ReplayInputs implements AutoCloseable {
        private static final int MAX_INPUTS = 1024;
        private static final int MAX_CHARACTERS = 32 * 1024 * 1024;
        private static final int MAX_OBJECTIVES_PER_INPUT = 64;
        private final ReplayInputs previous = REPLAY_INPUTS.get();
        private final Map<String, InputFacts> inputs = new HashMap<>();
        private int characters;

        ReplayInputs() {
            REPLAY_INPUTS.set(this);
        }

        private InputFacts facts(String text) {
            InputFacts known = inputs.get(text);
            if (known != null) return known;
            InputFacts facts = inputFacts(text);
            // 满额后仍完整解析。常驻较早的输入可在复查累积历史时继续使用。
            if (inputs.size() < MAX_INPUTS && facts.objectives().size() <= MAX_OBJECTIVES_PER_INPUT) {
                long size = text.length();
                for (String objective : facts.objectives()) size += objective.length();
                if (size <= MAX_CHARACTERS - characters) {
                    inputs.put(text, facts);
                    characters += (int) size;
                }
            }
            return facts;
        }

        @Override public void close() {
            inputs.clear();
            characters = 0;
            if (previous == null) REPLAY_INPUTS.remove();
            else REPLAY_INPUTS.set(previous);
        }
    }

    static final String EMPTY_WAIT_ARGS = "allow-empty-object-v1";
    static final String CANCEL_IMMEDIATE_ACK = "ignore-immediate-on-cancel-v1";
    private record InputFacts(boolean deliberative, boolean planning, long time, Set<String> objectives,
                              boolean publicPostChoice, boolean marketSessionChoice, boolean emptyWaitArgs,
                              boolean acceptsCancelReminder, Set<String> watchSymbols) {
        private static final InputFacts LEGACY = new InputFacts(false, false, 0L, Set.of(), false, false, false, false, Set.of());
    }

    private static InputFacts inputFacts(String text) {
        JsonNode input;
        try { input = JSON.readTree(text); } catch (java.io.IOException invalid) { return InputFacts.LEGACY; }
        if (input == null) return InputFacts.LEGACY;
        JsonNode engineering = input.path("engineering");
        String version = engineering.path("roleContextVersion").asText();
        if (!isDeliberative(version)) return InputFacts.LEGACY;
        Set<String> objectives = new HashSet<>();
        for (JsonNode goal : engineering.path("deliberation").path("objectives")) {
            objectives.add(goal.path("id").asText());
        }
        Set<String> watchSymbols = new HashSet<>();
        if (RunManifest.PERSONAL_QUOTE_WATCH.equals(engineering.path("marketAttentionPolicy").textValue())) {
            if (input.at("/profile/market").isObject()) RoleInputTables.expand((ObjectNode) input);
            for (JsonNode row : input.at("/profile/market"))
                if (row.path("symbol").isTextual()) watchSymbols.add(row.path("symbol").textValue());
        }
        return new InputFacts(true, isPlanning(version), input.path("time").asLong(), Set.copyOf(objectives),
                "role-choice-v1".equals(engineering.path("publicPostWakePolicy").asText()),
                RunManifest.ROLE_EXPOSURE_CHOICE.equals(engineering.path("marketSessionWakePolicy").textValue()),
                EMPTY_WAIT_ARGS.equals(engineering.path("waitArgsPolicy").asText()),
                CANCEL_IMMEDIATE_ACK.equals(engineering.path("personalCancelWakePolicy").textValue()), Set.copyOf(watchSymbols));
    }

    private static final ObjectMapper JSON = new ObjectMapper();
    static final int MAX_BASIS_UTF16_UNITS = 600;

    /** 仅从本人已收到的技术拒绝与原决定字段说明可直接核实的冲突。 */
    static void describeRejectedWaitField(JsonNode history, boolean acceptsCancelReminder) {
        for (var row : history.path("recentDecisions")) describeRejectedMarketWake(row, acceptsCancelReminder);
        describeRejectedMarketWake(history.path("lastActionResult"), acceptsCancelReminder);
    }

    private static void describeRejectedMarketWake(JsonNode receipt, boolean acceptsCancelReminder) {
        if (!(receipt instanceof ObjectNode row) || !"TECHNICAL_FAILED".equals(row.path("outcome").textValue())
                || !"BAD_DELIBERATION".equals(row.path("protocolReason").textValue()) || !row.path("invalidStatement").asBoolean()
                || !row.path("ownStatement").has("marketSessionWake")) return;
        String tool = row.path("tool").textValue();
        if (acceptsCancelReminder && immediateCancelReminder(tool, row.path("ownStatement"))) return;
        if (tool != null && !tool.isBlank() && !"role.wait".equals(tool))
            row.put("fieldConflict", "本次动作的 decision 需省略 marketSessionWake。仅在本人的等待合同允许时，role.wait 可以填此字段。");
    }

    private static boolean immediateCancelReminder(String tool, JsonNode statement) {
        return PersonalMarket.CANCEL.equals(tool) && "IMMEDIATE".equals(statement.path("marketSessionWake").textValue());
    }
    private static final long MONTH = RolePlanningContext.MAX_REVIEW_AFTER_MILLIS;
    private RoleDeliberation() { }

    /** @param version 角色输入版本 @return 是否具有原evidence-v1资料能力 */
    public static boolean hasEvidence(String version) { return "evidence-v1".equals(version) || isDeliberative(version); }

    /**
     * 新世界一次冻结的有限运行预算；不重置旧运行的累计用量。
     * @param base 原有工具、人物与时延配置
     * @return 跨期运行预算配置（费用仍为未知）
     */
    public static DecisionModel.Config lifecycleBudget(DecisionModel.Config base) {
        var caps = new java.util.TreeMap<String, DecisionModel.Usage>();
        base.budget().personCap().keySet().forEach(person -> caps.put(person,
                DecisionModel.Usage.unknownCost(300, 3_000_000, 600_000)));
        return new DecisionModel.Config(base.providerKind(), base.providerId(), base.pricingVersion(),
                base.thinkMillisByWake(), base.actionMillisByTool(), base.limits(),
                new DecisionModel.Budget(DecisionModel.Usage.unknownCost(3000, 40_000_000, 6_000_000), caps), base.profile());
    }

    /** 为长期实验设置可精确表示的记账上界。角色的工时、动作权限与每次请求限制由各自合同决定。
     * @param base 本档原有的模型和已登记人物
     * @return 按真实已用与在途数量继续计量的配置
     */
    public static DecisionModel.Config longHorizonBudget(DecisionModel.Config base) {
        String policy = DecisionModel.Route.LONG_HORIZON;
        long tokens = DecisionModel.Route.tokenCeiling(policy);
        var allowance = DecisionModel.Usage.unknownCost(DecisionModel.Route.callCeiling(policy), tokens, tokens);
        var persons = new java.util.TreeMap<String, DecisionModel.Usage>();
        base.budget().personCap().keySet().forEach(person -> persons.put(person, allowance));
        return new DecisionModel.Config(base.providerKind(), base.providerId(), base.pricingVersion(),
                base.thinkMillisByWake(), base.actionMillisByTool(), base.limits(),
                new DecisionModel.Budget(allowance, persons), base.profile());
    }

    /**
     * 只使用已按本人权限投影的工程输入与本人的历史决定，追加可审计目标和结果。
     * @param root 已完成权限投影的工程输入
     * @param person 本人
     * @param now 当前时点
     * @param run 决定状态
     * @param pending 权威待办（只据本人动作ID判断是否完成，不输出他人的待办）
     */
    public static void append(ObjectNode root, String person, long now, DecisionRun run, List<PendingTask> pending) {
        var delib = root.putObject("deliberation");
        var objectives = delib.putArray("objectives");
        for (var director : root.path("directorships")) {
            String company = director.path("companyPartyId").asText();
            objectives.addObject().put("id", "director:" + company).put("companyPartyId", company)
                    .put("purpose", "独立评估本公司经营连续性、偿付能力与经理问责；及时形成可执行的批准、否决或补充材料决定，不能以股价代替经营质量。")
                    .put("tradeoff", "无人经营仍可能发生固定费用和折旧；任命不适任经理或超现金预算同样可能损害公司。候选自述未经业绩验证，允许有限任期试任、否决或要求补证，不保证成功。")
                    .put("source", "EXP章程董事职责；本人实际席位，不是自动授权或默认赞成票");
            for (var m : director.path("meetings")) {
                var meeting = (ObjectNode) m;
                long opens = meeting.path("opensAt").asLong(), closes = meeting.path("closesAt").asLong();
                String openWindow = meeting.has("periodReviewProcedure") ? "PERIOD_REVIEW" : "VOTING";
                meeting.put("window", now < opens ? "BEFORE_OPEN" : now < closes ? openWindow : "AFTER_CLOSE");
                meeting.put("attendanceDeadlineExclusive", opens);
                meeting.put("proposalPresent", meeting.has("appointmentRequest") || meeting.has("dividendRequest")
                        || meeting.has("dividendAmendment") || meeting.has("commercializationRequest")
                        || !meeting.path("proposedLines").isEmpty());
                if (meeting.has("periodReviewProcedure")) meeting.set("procedure", meeting.get("periodReviewProcedure"));
                else if (director.has("dividendProcedure") && "DIVIDEND_AUTHORIZATION".equals(meeting.path("topic").asText()))
                    meeting.set("procedure", director.get("dividendProcedure"));
                else meeting.put("procedure", "到会必须在opensAt之前完成；材料与提案须在materialDeadline之前完成。开会后不能补到会或补提案，只能由已到会且读完材料的合格席位独立表决。PASSED也须另行实施。召集/材料/提案/投票是不同动作。任命与预算必须分开议题；普通董事不能召集。安排动作须计入本次思考及工具耗时。");
            }
        }
        for (var manager : root.path("managerships")) {
            String company = manager.path("companyPartyId").asText();
            objectives.addObject().put("id", "manager:" + company).put("companyPartyId", company)
                    .put("purpose", "在实际授权、现金、供货和客户预算内安排履约，避免重复承诺；管理库存、交付、回款和跨期资金，按期报告亏损与风险。允许拒单、停产及请求调整授权。");
        }
        if (objectives.isEmpty()) objectives.addObject().put("id", "person:" + person)
                .put("purpose", "履行观察中实际任职，保护本人或受托财产；依据已知资料独立研究、管理风险或交易，没有岗位/证据时说明缺项，不自造权利。");
        delib.put("replyContract", "只输出一个对象：{tool,decision:{objective:上述id,basis:一句话依据或缺项,nextReviewAt:未来毫秒}}；非WAIT再含args。basis为可审计结论摘要，不要求完整推理。等待必须给具体条件/缺项与下次复查时间；遇本人可见新事件会提前唤醒。理由不是世界事实或授权。");
        delib.putObject("reviewBounds").put("afterExclusive", now).put("latestInclusive", Math.addExact(now, MONTH));
        var recent = delib.putArray("recentDecisions");
        if (run == null) return;
        var own = new ArrayList<>(run.state().decisions().stream().filter(d -> d.personPartyId().equals(person) && !d.attempts().isEmpty()).toList());
        Collections.reverse(own);
        boolean actionResult = false;
        for (var d : own) {
            var attempt = d.attempts().get(d.attempts().size() - 1);
            var row = JSON.createObjectNode().put("actionId", d.actionId()).put("observedAt", d.decisionAtMillis())
                    .put("outcome", d.outcome().name()).put("protocolReason", attempt.reason());
            var dispatch = run.dispatch(attempt.attemptId());
            if (dispatch != null && dispatch.businessReject() != null) row.put("businessReject", dispatch.businessReject());
            var ref = run.actionRef(d.actionId());
            if (ref != null) row.put("execution", pending.stream().anyMatch(p -> p.taskId().equals(ref.taskId()))
                    ? "PENDING" : row.has("businessReject") ? "REJECTED" : "FINISHED_SEE_CURRENT_STATE");
            try { var reply = JSON.readTree(attempt.replyBody()); if (reply != null) {
                row.put("tool", reply.path("tool").asText());
                if (reply.has("decision")) {
                    row.set("ownStatement", reply.get("decision"));
                    var frozen = JSON.readTree(d.inputText());
                    if (isPlanning(frozen.path("engineering").path("roleContextVersion").asText())) {
                        try {
                            validatedAction(d.inputText(), reply);
                            if (d.status() == DecisionModel.Status.RECORDED && reply.has("basedOnNote")
                                    && "v2".equals(frozen.at("/engineering/researchNotes/version").textValue()))
                                row.put("basedOnNote", reply.get("basedOnNote").textValue());
                            if (d.status() == DecisionModel.Status.RECORDED && reply.has("basedOnContactAssessment")
                                    && PersonalContactHistory.VERSION.equals(frozen.at("/engineering/contactHistory/version").textValue()))
                                row.put("basedOnContactAssessment", reply.get("basedOnContactAssessment").textValue());
                            long duration = reply.path("decision").path("reviewAfterMillis").longValue();
                            row.put("reviewAfterMillis", duration).put("derivedReviewAt", Math.addExact(frozen.path("time").longValue(), duration));
                        } catch (IllegalArgumentException | ArithmeticException invalid) { row.put("invalidStatement", true); }
                    }
                }
            }} catch (java.io.IOException ignored) { row.put("invalidReply", true); }
            if (recent.size() < 3) recent.add(row);
            if (!actionResult && d.outcome() != DecisionModel.Outcome.WAIT && d.outcome() != DecisionModel.Outcome.NONE) {
                delib.set("lastActionResult", row); actionResult = true;
            }
            if (recent.size() == 3 && actionResult) break;
        }
    }

    /** 将本人现行投研任职与其机构已经获得的产品授权加入决策依据。 */
    static void appendInvestmentObjectives(ObjectNode engineering, RoleAccess.State access,
                                           String person, long now) {
        var objectives = engineering.withObject("/deliberation").withArray("objectives");
        for (var office : access.appointments()) {
            if (!office.personPartyId().equals(person) || !office.activeAt(now)) continue;
            String purpose = switch (office.role()) {
                case RESEARCHER -> "依据可引用的资料评估授权产品相关证券，记录研究判断及不确定性。";
                case PORTFOLIO_MANAGER -> "结合账户资产、研究与风险约束，评估授权产品的目标持仓或维持现有配置。";
                case RISK_OFFICER -> "检查授权产品的实际风险敞口与约束，评估是否需要采取岗位权限内的风险措施。";
                case EXECUTION_TRADER -> "核对授权产品的目标、可用资产与盘口，评估目标范围内的委托、撤单或等待。";
                default -> null;
            };
            if (purpose == null) continue;
            var products = access.mandates().stream()
                    .filter(m -> m.organizationPartyId().equals(office.organizationPartyId()))
                    .map(RoleAccess.ProductMandate::productOwnerId).toList();
            if (products.isEmpty()) continue;
            var goal = objectives.addObject();
            goal.put("id", "appointment:" + office.id());
            goal.put("appointmentId", office.id());
            goal.put("organizationPartyId", office.organizationPartyId());
            goal.put("role", office.role().name());
            var ids = goal.putArray("productOwnerIds");
            products.forEach(ids::add);
            goal.put("purpose", purpose);
        }
    }

    /** 仅为本人仍在任且当前有应急办公室职权的代表列出职责，业务条件由银行另行审查。 */
    static void appendCrisisOfficeObjectives(ObjectNode engineering, RoleAccess.State access,
                                             String person, long now) {
        if (engineering.at("/issuerCredit/crisisOffices").isEmpty()) return;
        for (var office : access.appointments()) {
            if (!office.personPartyId().equals(person) || !office.activeAt(now)
                    || office.role() != RoleAccess.Role.COMPANY_MANAGER) continue;
            String purpose = switch (office.organizationPartyId()) {
                case BankCrisis.PROVIDER -> "评估本机构的可用资金、应急额度条款及风险，自主决定是否授权。";
                case BankCrisis.AUTHORITY -> "查阅银行处置条件和已有处置进度，独立判断是否依法启动或推进处置。";
                default -> null;
            };
            if (purpose == null) continue;
            engineering.withObject("/deliberation").withArray("objectives").addObject()
                    .put("id", "appointment:" + office.id()).put("appointmentId", office.id())
                    .put("organizationPartyId", office.organizationPartyId()).put("role", office.role().name())
                    .put("purpose", purpose);
        }
    }

    /**
     * 新版只验证决定声明合同并剥离元数据供原工具外壳验证；原回执仍原样持久保存。
     * @param inputText 冻结的程序输入，不能取资料正文作为版本开关
     * @param reply 原回执树
     * @return 原版返回原树，新版返回去掉decision的副本
     * @throws IllegalArgumentException 新版声明非法
     */
    public static JsonNode validatedAction(String inputText, JsonNode reply) {
        var inputs = REPLAY_INPUTS.get();
        InputFacts facts = inputs == null ? inputFacts(inputText) : inputs.facts(inputText);
        if (!facts.deliberative()) return reply;
        if (reply == null || !reply.isObject()) throw new IllegalArgumentException("BAD_DELIBERATION");
        var statement = reply.path("decision");
        boolean planning = facts.planning();
        String reviewField = planning ? "reviewAfterMillis" : "nextReviewAt";
        Set<String> fields = new java.util.HashSet<>(); statement.fieldNames().forEachRemaining(fields::add);
        if (facts.publicPostChoice() && "role.wait".equals(reply.path("tool").asText())
                && fields.remove("publicPostWake")
                && !Set.of("IMMEDIATE", "ON_REVIEW").contains(statement.path("publicPostWake").asText()))
            throw new IllegalArgumentException("BAD_DELIBERATION");
        if (facts.marketSessionChoice() && "role.wait".equals(reply.path("tool").asText())
                && fields.remove("marketSessionWake")
                && !Set.of("IMMEDIATE", "ON_REVIEW").contains(statement.path("marketSessionWake").asText()))
            throw new IllegalArgumentException("BAD_DELIBERATION");
        if (facts.marketSessionChoice() && facts.acceptsCancelReminder()
                && immediateCancelReminder(reply.path("tool").textValue(), statement))
            fields.remove("marketSessionWake");
        boolean watch = planning && !facts.watchSymbols().isEmpty() && "role.wait".equals(reply.path("tool").textValue())
                && fields.remove("marketWatch");
        if (!statement.isObject() || !fields.equals(Set.of("objective", "basis", reviewField))
                || !statement.path("objective").isTextual() || !statement.path("basis").isTextual()
                || statement.path("basis").asText().isBlank() || statement.path("basis").asText().length() > MAX_BASIS_UTF16_UNITS
                || !statement.path(reviewField).isIntegralNumber() || !statement.path(reviewField).canConvertToLong())
            throw new IllegalArgumentException("BAD_DELIBERATION");
        boolean own = facts.objectives().contains(statement.path("objective").asText());
        long now = facts.time(), review = statement.path(reviewField).asLong();
        if (planning) {
            if (!own || review <= 0 || review > MONTH) throw new IllegalArgumentException("BAD_DELIBERATION");
            try {
                long reviewAt = Math.addExact(now, review);
                if (watch) validateWatch(statement.get("marketWatch"), facts, reviewAt);
            } catch (ArithmeticException overflow) { throw new IllegalArgumentException("BAD_DELIBERATION", overflow); }
        } else if (!own || review <= now || review - now > MONTH) throw new IllegalArgumentException("BAD_DELIBERATION");
        var action = (ObjectNode) reply.deepCopy();
        action.remove("decision");
        if (facts.emptyWaitArgs() && "role.wait".equals(action.path("tool").asText())
                && action.path("args").isObject() && action.path("args").isEmpty()) action.remove("args");
        PersonalResearchNotes.validateAndRemove(action, inputText);
        PersonalContactHistory.validateAndRemove(action, inputText);
        return action;
    }

    private static final java.util.regex.Pattern QUOTED_PRICE = java.util.regex.Pattern.compile("[0-9]+(?:\\.[0-9]{1,2})?");

    private static void validateWatch(JsonNode watch, InputFacts facts, long reviewAt) {
        var symbol = watch.path("symbol");
        var until = watch.path("untilMillis");
        if (!watch.isObject() || !symbol.isTextual() || !facts.watchSymbols().contains(symbol.textValue())
                || !until.isIntegralNumber() || !until.canConvertToLong()
                || until.longValue() <= facts.time() || until.longValue() > reviewAt)
            throw new IllegalArgumentException("BAD_DELIBERATION");
        var fields = watch.fields();
        while (fields.hasNext()) {
            var field = fields.next();
            switch (field.getKey()) {
                case "symbol", "untilMillis" -> { }
                case "bidAtLeast", "askAtMost" -> {
                    var price = field.getValue();
                    if (!price.isTextual() || !QUOTED_PRICE.matcher(price.textValue()).matches()
                            || new java.math.BigDecimal(price.textValue()).signum() <= 0)
                        throw new IllegalArgumentException("BAD_DELIBERATION");
                }
                default -> throw new IllegalArgumentException("BAD_DELIBERATION");
            }
        }
    }

    /** @param run 决定状态 @param person 本人 @param fallback 旧版回访时间 @return 最新合法声明的复查时点 */
    public static long reviewAt(DecisionRun run, String person, long fallback) {
        if (run == null) return fallback;
        var list = run.state().decisions();
        for (int i = list.size() - 1; i >= 0; i--) {
            var d = list.get(i);
            if (!d.personPartyId().equals(person) || d.attempts().isEmpty()) continue;
            if (d.outcome() != DecisionModel.Outcome.WAIT && d.outcome() != DecisionModel.Outcome.INTENT) return fallback;
            try { var body = JSON.readTree(d.attempts().get(d.attempts().size()-1).replyBody());
                var frozen = JSON.readTree(d.inputText());
                if (isPlanning(frozen.path("engineering").path("roleContextVersion").asText())) {
                    validatedAction(d.inputText(), body);
                    return Math.addExact(frozen.path("time").asLong(), body.path("decision").path("reviewAfterMillis").asLong());
                }
                return body.path("decision").path("nextReviewAt").asLong(fallback);
            } catch (java.io.IOException | IllegalArgumentException | ArithmeticException bad) { return fallback; }
        }
        return fallback;
    }
}
