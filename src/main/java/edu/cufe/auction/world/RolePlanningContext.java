package edu.cufe.auction.world;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.List;

/** v4 planning facts from the person's existing projection and frozen runtime configuration only. */
public final class RolePlanningContext {
    public static final long MILLIS_PER_DAY = 86_400_000L;
    public static final long MAX_REVIEW_AFTER_MILLIS = 30L * MILLIS_PER_DAY;
    private RolePlanningContext() { }

    private static boolean watchesMarketSessions(JsonNode input) {
        for (var holding : input.at("/profile/holdings"))
            if (holding.path("quantity").asLong() > 0) return true;
        if (!input.at("/engineering/personalMarket/openOrders").isEmpty()) return true;
        for (var target : input.path("targets"))
            if (target.path("leaves").asLong() > 0) return true;
        for (var child : input.path("children"))
            if (child.path("leaves").asLong() > 0) return true;
        return hasFundDesk(input, null);
    }

    private static boolean hasFundDesk(JsonNode input, JsonNode target) {
        for (var office : input.path("appointments"))
            if (List.of("PORTFOLIO_MANAGER", "RISK_OFFICER", "EXECUTION_TRADER").contains(office.path("role").asText()))
                for (var product : input.at("/engineering/authorizedProducts"))
                    if (product.path("organizationPartyId").equals(office.path("organizationPartyId"))
                            && (target == null || (target.path("organizationPartyId").equals(product.path("organizationPartyId"))
                            && target.path("productOwnerId").equals(product.path("productOwnerId"))))) return true;
        return false;
    }

    private static String attentionRoutine(JsonNode input) {
        var eng = input.path("engineering");
        boolean fund = hasFundDesk(input, null);
        if (fund) {
            long now = input.path("time").asLong();
            for (var target : input.path("targets")) {
                if (!hasFundDesk(input, target) || !"ACTIVE".equals(target.path("status").textValue())
                        || target.path("deadlineMillis").asLong() <= now) continue;
                var review = target.path("review");
                if (target.has("review") && (!review.path("approved").asBoolean() || review.path("validUntilMillis").asLong() <= now)) continue;
                if (target.path("remaining").asLong() > 0 || target.path("leaves").asLong() > 0)
                    return "受托任务尚有余量，可在履行授权期间关注相关报价数分钟，约5至15分钟或到任务期限复查；任务完成后按例行工时安排。";
            }
        }
        if (!eng.at("/personalMarket/openOrders").isEmpty())
            return "本人有在簿委托，可在下一段空闲时间关注相关报价5至15分钟，约15至30分钟或委托到期时复查；本人回报另行送达。";
        if (fund)
            return "当前有受托岗位和产品授权，可在值岗时段按下一项工作或30至60分钟复查，无执行任务时通常无需盯盘。";
        var life = eng.path("householdLife");
        if (new java.math.BigDecimal(life.path("essentialCashShortfall").asText("0")).signum() > 0)
            return "近期基本生活费有缺口，可在下一次家庭收支办理前核对可提现余额，日常工作间隙再复查；不必为账单持续看盘。";
        if (life.at("/savingsPlan/investmentHorizonMonths").asInt() >= 24)
            for (var holding : input.at("/profile/holdings"))
                if (holding.path("quantity").asLong() > 0)
                    return "本人有持仓，家庭投资期限至少两年，可在下一次资料更新、收工或下一交易日复查；无临时事务时可不设盯盘窗口。";
        if (life.has("occupation") || "EMPLOYED".equals(eng.at("/personalDuty/tier").textValue()))
            return "可将看盘安排在午间、交班后或当日下一段空闲时间，临时有事时可只看5至10分钟，再回到本职工作。";
        return "按个人空闲时段或下一项实际事务安排复查，可整日不看行情。";
    }

    /** Append timing after the complete decision root is built; never infer rights from document text. */
    public static void append(ObjectNode input, String wake, DecisionModel.Config config) {
        if (!(input.path("engineering") instanceof ObjectNode eng)
                || !RoleDeliberation.isPlanning(eng.path("roleContextVersion").asText())) return;
        long now = input.path("time").longValue();
        Long think = config.thinkMillisByWake().get(wake);
        var planning = eng.putObject("planning").put("nowMillis", now).put("millisPerDay", MILLIS_PER_DAY);
        if (think != null) planning.put("thinkMillis", think); else planning.put("thinkMillisStatus", "UNKNOWN");
        planning.put("scope", "本人已投影事实的必要条件，不是完整合法性或成功保证；执行器在实际开始及完成时重新校验权限、焦点、状态、参数和时间。阅读/施工等后继任务耗时另见工具与资料事实。");
        var actions = planning.putObject("actions");
        for (var tool : input.path("tools")) {
            String name = tool.path("name").asText();
            var row = actions.putObject(name);
            Long action = DecisionRun.toolDuration(config, name);
            if ("role.wait".equals(name)) action = 0L;
            if (action == null || think == null) { row.put("timingStatus", "UNKNOWN"); continue; }
            row.put("actionMillis", action);
            try { row.put("earliestCompletionMillis", Math.addExact(Math.addExact(now, think), action)); }
            catch (ArithmeticException overflow) { row.put("timingStatus", "UNKNOWN_OVERFLOW"); }
        }
        InterviewWindowTiming.completePlanning(input, actions);
        var delib = (ObjectNode) eng.path("deliberation");
        delib.put("replyContract", "只输出一个对象：{tool,decision:{objective:上述id,basis:一句话依据或缺项,reviewAfterMillis:正整数毫秒时长}}；非role.wait再含args。decision仅有这三个字段，不得输出绝对复查时点。basis只写可审计结论摘要，不写完整推理；等待说明条件或缺项。复查由本次冻结input.time加时长精确推导，事件可提前唤醒。");
        delib.putObject("reviewBounds").put("durationAfterExclusive", 0L)
                .put("durationLatestInclusive", MAX_REVIEW_AFTER_MILLIS).put("anchorMillis", now);
        if (eng.path("decisionGuide") instanceof ObjectNode guide) {
            guide.put("waitContract", "等待输出{tool:role.wait,decision:{objective:本人目标id,basis:条件或缺项,reviewAfterMillis:正整数毫秒时长}}，不得带args。时长不超过30日，不能使用绝对复查字段；等待不会执行后继动作。");
            guide.put("decisionCadence", "本人可见新事实、本人动作完成或声明的相对复查时长到期会重新评估；每次一个动作。严格格式失败耗尽重试后，本人相同事实暂停调用，真实新事实可重新唤醒，其他人继续运行。");
        }
        if ("role-choice-v1".equals(eng.path("publicPostWakePolicy").asText())) {
            String wakeEffect = "IMMEDIATE（默认）表示新事实提前唤醒。"
                    + "ON_REVIEW表示仅将陌生人的新广场帖留到本次复查。联系人、私信、正式报道、更正及其他事实变化仍可提前唤醒。";
            String contract = "每轮一个JSON对象，包含tool与decision（objective、basis、reviewAfterMillis）。"
                    + "复查时长为从本次input.time起的正整数毫秒，至多30日。等待说明条件或缺项且不带args，其余动作按工具合同提供args。"
                    + "仅role.wait的decision可选publicPostWake。" + wakeEffect + " 可选顶层privateNote记录本人判断，结构见engineering.researchNotes.contract。";
            boolean typed = RunManifest.TYPED_REVIEW_FIELDS.equals(eng.path("decisionEnvelopeGuide").textValue());
            if (typed) {
                boolean marketChoice = RunManifest.ROLE_EXPOSURE_CHOICE.equals(eng.path("marketSessionWakePolicy").textValue());
                boolean watch = RunManifest.PERSONAL_QUOTE_WATCH.equals(eng.path("marketAttentionPolicy").textValue());
                if (marketChoice) eng.put("marketSessionWakeDefault", watchesMarketSessions(input) ? "IMMEDIATE" : "ON_REVIEW");
                contract = "整份回复是单个JSON对象，字段名不得重复，最多" + config.limits().maxReplyChars() + "个UTF-16单元。"
                        + "顶层tool是本次tools中的名称字符串。顶层decision是对象，"
                        + (watch ? "以下三项必填，等待可另填下述提醒选择。" : "必填且仅有以下三项，"
                        + (marketChoice ? "等待另有两项可选字段。" : "等待另有一项可选字段。"))
                        + "objective是字符串，精确取本次engineering.deliberation.objectives中一行的id。"
                        + "basis是含非空白字符的字符串，长度1至" + RoleDeliberation.MAX_BASIS_UTF16_UNITS + "个UTF-16单元。写简短依据，等待时说明条件或缺项。"
                        + "reviewAfterMillis是JSON整数，从input.time起算，范围1至" + MAX_REVIEW_AFTER_MILLIS + "毫秒（含两端），相加须在有符号64位整数范围内。"
                        + "仅当tool为role.wait时，decision.publicPostWake可选，值是字符串IMMEDIATE或ON_REVIEW。" + wakeEffect
                        + (marketChoice ? "仅在本次等待中，decision.marketSessionWake可另选IMMEDIATE（普通开市、午休、复市、收市即时提醒）或ON_REVIEW（留到复查）。"
                        + "省略时沿用本人的engineering.marketSessionWakeDefault，由可见证券持仓、在簿委托或在岗产品投资、风控、执行职责确定。"
                        + (watch ? "停复牌、本人委托回报、生活任务、来信和复查期限仍照常提醒。" : "停复牌、行情、本人委托回报、来信和复查期限仍按原规则提醒。") : "")
                        + "等待通常省略顶层args，本档也接受空对象{}。其他工具必须有顶层args对象，按对应工具合同填写。"
                        + "可选的顶层笔记和联系人评语字段见engineering.researchNotes及engineering.contactHistory，其余字段不接收。";
                if (RoleDeliberation.CANCEL_IMMEDIATE_ACK.equals(eng.path("personalCancelWakePolicy").textValue()))
                    contract += "本人撤单只需填写账户与活动委托引用。若在撤单的decision中附marketSessionWake=IMMEDIATE，按原指令撤单，此字段不改变提醒安排；其他等待选项须省略。";
                if (watch) {
                    eng.put("marketAttentionRoutine", attentionRoutine(input) + "这是参考节奏，时段、时长及是否订阅由本人决定。");
                    contract += "仅role.wait可在decision另填marketWatch。省略时普通行情留到本人主动复查。"
                            + "对象必填symbol（取本人profile.market中的标的）和untilMillis（绝对整数，晚于input.time且不晚于本次复查）。"
                            + "可选bidAtLeast、askAtMost，用正数十进制字符串，单位元、最多两位小数。只在截止前提醒："
                            + "买一或卖一有其他受益主体的挂单，该侧才有对手报价。无门槛时关注该股对手报价的出现、消失或变价。"
                            + "有门槛时买卖两侧独立，以选定等待时的可见价为准：起初未达或无对手，随后达到时提醒；"
                            + "起初已达的那一侧本次不再提醒，下次等待可换条件。受托目标涉及多个有权产品时，"
                            + "任一相关产品在相应一侧有符合条件的对手报价即可提醒。单纯同价挂量变化无须复查。"
                            + "提醒只供本人重新判断，不会下单。订阅截止不会单独叫醒本人。";
                }
            }
            delib.put("replyContract", contract);
            if (eng.path("decisionGuide") instanceof ObjectNode guide) {
                guide.put("waitContract", typed ? "等待通常省略args，也接受空对象{}。完整字段见engineering.deliberation.replyContract。" : contract);
            }
        }
        for (var director : eng.path("directorships")) {
            var d = (ObjectNode) director;
            correctProcedure(d);
            d.put("implementationInvocationRight", "本人真实董事席位可调用implement；不要求chair、此前到会或本人投票。调用权与ADOPTED、实施窗口及执行合法性分别复核。");
            if (d.has("dividendProcedure")) d.put("implementationInvocationRight", "普通议题沿用各自的实施权限。分红授权议题由本发行人主席通过 issuer.dividend.authorize 实施。");
            for (var node : d.path("meetings")) {
                var m = (ObjectNode) node;
                correctProcedure(m);
                var constraints = m.putObject("planningPrerequisites");
                constraints.put("currentPhase", m.path("status").asText("UNKNOWN"));
                boolean periodReview = m.has("periodReviewProcedure");
                boolean dividend = d.has("dividendProcedure") && "DIVIDEND_AUTHORIZATION".equals(m.path("topic").asText());
                if (periodReview) constraints.put("completionWindow", "董事须在 opensAt 前完成到会；periodic.score 的完成时间须在 [opensAt, closesAt) 内。");
                else if (dividend) constraints.put("completionWindow", "本人到会完成 < opensAt。材料与分红提案完成 <= materialDeadline。合格席位须在 [opensAt, closesAt) 内完成表决。通过后主席实施时须已过 closesAt，且实施及公告须早于登记时点。");
                else constraints.put("completionWindow", "到会完成 < opensAt；材料/提案完成 <= materialDeadline；投票须当前VOTING且完成在[opensAt,closesAt)；任免实施须当前ADOPTED且完成在[closesAt,effectiveAt]。未来动作还须另花一轮思考和工具工时，不能把通过当作已实施。");
                for (String tool : List.of("board.attend", "board.addMaterial", "board.proposeAppointment", "board.proposeBudget", "board.vote", "board.implement")) {
                    // Actual public tool names are used below; tools absent from the offered set remain unoffered.
                    if (!actions.has(tool)) continue;
                    var row = constraints.putObject(tool);
                    row.set("timing", actions.path(tool).deepCopy());
                    ArrayNode blockers = row.putArray("blockers"), unknown = row.putArray("unknown");
                    if ("board.proposeBudget".equals(tool) && !d.path("budgetProposalSupported").asBoolean(true)) {
                        blockers.add(WorldRuntime.REASON_COMPANY_GOVERNANCE_TOPIC_NOT_SUPPORTED);
                        row.put("status", "BLOCKED").put("executorRevalidates", true);
                        continue;
                    }
                    if ((periodReview && ("board.vote".equals(tool) || "board.implement".equals(tool)))
                            || (dividend && "board.implement".equals(tool))) {
                        blockers.add("WRONG_TOPIC");
                        row.put("status", "BLOCKED").put("executorRevalidates", true);
                        continue;
                    }
                    JsonNode finish = actions.path(tool).path("earliestCompletionMillis");
                    if (!finish.isIntegralNumber()) unknown.add("UNKNOWN_COMPLETION_TIME");
                    boolean implement = tool.equals("board.implement"), vote = tool.equals("board.vote"), attend = tool.equals("board.attend");
                    requireText(m, "status", implement ? "ADOPTED" : vote ? "VOTING" : "CONVENED", blockers, unknown);
                    if (!implement && !attend) { requireBoolean(m,"attended",true,blockers,unknown); requireBoolean(m,"recused",false,blockers,unknown); }
                    if (attend) { before(finish,m.path("opensAt"),false,"ATTENDANCE_DEADLINE",blockers,unknown); }
                    else if (vote) {
                        if (!m.has("ownBallot")) unknown.add("UNKNOWN_OWN_BALLOT");
                        else if (!m.path("ownBallot").asText().isEmpty()) blockers.add("BALLOT_ALREADY_CAST");
                        if (!m.path("materials").isArray()) unknown.add("UNKNOWN_MATERIALS");
                        else if (m.path("requiredMaterialUnavailable").asBoolean(false)) blockers.add("REQUIRED_MATERIAL_UNAVAILABLE");
                        else if (m.path("materials").isEmpty() && !m.path("requiredMaterialRecalled").asBoolean(false)) blockers.add("NO_ACTUAL_MATERIALS");
                        for (var material : m.path("materials")) {
                            requireBoolean(material,"read",true,blockers,unknown);
                            requireBoolean(material,"recalled",true,blockers,unknown);
                        }
                        atOrAfter(finish,m.path("opensAt"),"VOTING_NOT_OPEN",blockers,unknown);
                        before(finish,m.path("closesAt"),false,"VOTING_CLOSED",blockers,unknown);
                    } else if (implement) {
                        atOrAfter(finish,m.path("closesAt"),"IMPLEMENTATION_NOT_DUE",blockers,unknown);
                        if ("MANAGER_APPOINTMENT".equals(m.path("topic").asText())) {
                            before(finish,m.path("appointmentRequest").path("effectiveAt"),true,"APPOINTMENT_IMPLEMENTATION_DEADLINE",blockers,unknown);
                        } else unknown.add("TOPIC_SPECIFIC_IMPLEMENTATION_NOT_PROVEN");
                    } else {
                        before(finish,m.path("materialDeadline"),true,"MATERIAL_DEADLINE",blockers,unknown);
                        if (tool.equals("board.proposeAppointment") && !"MANAGER_APPOINTMENT".equals(m.path("topic").asText())) blockers.add("WRONG_TOPIC");
                        if (tool.equals("board.proposeAppointment") && m.has("appointmentRequest")) blockers.add("PROPOSAL_EXISTS");
                        if (tool.equals("board.proposeAppointment") && m.has("appointmentCandidateAttendance")) {
                            unknown.add("NOMINEE_ATTENDANCE_DEPENDS_ON_SELECTED_PERSON");
                            row.put("nomineeCondition", "核对本会 appointmentCandidateAttendance。ATTENDED_NEEDS_SELF_RECUSAL 表示候选席位已到会，"
                                    + "须由该席本人在开会前登记回避，完成后才能提出对该人的任命。其他董事陈述其将回避不能代办。"
                                    + "RECUSED 或 NOT_ATTENDED 只说明这项条件未阻断，UNKNOWN_TO_THIS_SEAT 需先核对。");
                        }
                        if (tool.equals("board.proposeBudget") && !"BUDGET".equals(m.path("topic").asText())) blockers.add("WRONG_TOPIC");
                        if (RoleDeliberation.CONTEXTUAL_VERSION.equals(eng.path("roleContextVersion").asText())
                                && tool.equals("board.proposeBudget") && "BUDGET".equals(m.path("topic").asText())
                                && m.path("proposedLines").isArray() && !m.path("proposedLines").isEmpty()) blockers.add("PROPOSAL_EXISTS");
                    }
                    row.put("status", !blockers.isEmpty() ? "BLOCKED" : !unknown.isEmpty() ? "NOT_PROVEN" : "NECESSARY_CONDITIONS_MET");
                    row.put("executorRevalidates", true);
                }
            }
        }
    }
    private static void correctProcedure(ObjectNode row) {
        if (row.path("procedure").isTextual()) row.put("procedure",row.path("procedure").asText().replace("PASSED","ADOPTED"));
    }
    private static void requireBoolean(JsonNode n,String key,boolean expected,ArrayNode blockers,ArrayNode unknown) {
        if (!n.path(key).isBoolean()) unknown.add("UNKNOWN_"+key);
        else if (n.path(key).booleanValue()!=expected) blockers.add("REQUIRES_"+key+"_"+expected);
    }
    private static void requireText(JsonNode n,String key,String expected,ArrayNode blockers,ArrayNode unknown) {
        if (!n.path(key).isTextual()) unknown.add("UNKNOWN_"+key);
        else if (!expected.equals(n.path(key).textValue())) blockers.add("REQUIRES_"+expected);
    }
    private static void before(JsonNode finish,JsonNode end,boolean inclusive,String reason,ArrayNode blockers,ArrayNode unknown) {
        if (!end.isIntegralNumber()) unknown.add("UNKNOWN_"+reason);
        else if (finish.isIntegralNumber() && (inclusive ? finish.longValue()>end.longValue() : finish.longValue()>=end.longValue())) blockers.add(reason);
    }
    private static void atOrAfter(JsonNode finish,JsonNode begin,String reason,ArrayNode blockers,ArrayNode unknown) {
        if (!begin.isIntegralNumber()) unknown.add("UNKNOWN_"+reason);
        else if (finish.isIntegralNumber() && finish.longValue()<begin.longValue()) blockers.add(reason);
    }
}
