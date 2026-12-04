package edu.cufe.auction.world;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * 决定子集：唯一世界日志里的不可变运行包装。
 *
 * <p>本类型承载四样东西，缺一不可：</p>
 * <ul>
 *   <li>{@link #state()}：纯核 {@link DecisionModel.State}（冻结配置、决定、尝试、预算）；</li>
 *   <li>{@link #bindings()}：决定打开时冻结的人物与观察任职，供完成期按原绑定复核；</li>
 *   <li>{@link #actionRefs()}：每个已记录业务意图对应的内部任务标识、工具与到期；</li>
 *   <li>{@link #archives()}：旧代次或重复回执的只读归档，不改变预算、决定与经济状态。</li>
 * </ul>
 *
 * <p><b>不保存</b>现金、持仓、订单或成交：这些只存在于同批的账户、证券与撮合子集里。</p>
 *
 * @param state      纯核决定状态（不可变）
 * @param bindings   动作标识 → 打开时冻结的人物与任职
 * @param actionRefs 动作标识 → 业务任务引用
 * @param archives   旧回执归档（只增不改）
 */
public record DecisionRun(DecisionModel.State state, Map<String, Binding> bindings,
                          Map<String, ActionRef> actionRefs, List<Archive> archives,
                          @JsonInclude(JsonInclude.Include.NON_NULL)
                          Map<String, Dispatch> dispatches) {

    /**
     * 旧四参构造：没有派发映射，保持 schema1..9 的 JSON 形状。
     *
     * @param state      纯核决定状态
     * @param bindings   观察绑定
     * @param actionRefs 任务引用
     * @param archives   旧回执归档
     */
    public DecisionRun(DecisionModel.State state, Map<String, Binding> bindings,
                       Map<String, ActionRef> actionRefs, List<Archive> archives) {
        this(state, bindings, actionRefs, archives, null);
    }

    /** 工具合同版本；输入摘要把它与规范化输入一起冻结。 */
    public static final String TOOL_CONTRACT_VERSION = "role-decision-tools-v1";

    /** 信念档案的工具合同版本（新增三个认知工具）。 */
    public static final String TOOL_CONTRACT_VERSION_V2 = "role-decision-tools-v2";
    /** schema15：逐轮访谈工具参数的完整合同。 */
    public static final String TOOL_CONTRACT_VERSION_V3 = "role-decision-tools-v3";
    /** schema16：匿名私有证据 + 身份共享工具参数的完整合同。 */
    public static final String TOOL_CONTRACT_VERSION_V4 = "role-decision-tools-v4";
    /** schema17：在一对一消息档案上追加社交工具参数的完整合同。 */
    public static final String TOOL_CONTRACT_VERSION_V5 = "role-decision-tools-v5";
    /** schema18b：董事/经理工具合同；仅 18 档案使用，v1–v5 文本不变。 */
    public static final String TOOL_CONTRACT_VERSION_V6 = "role-decision-tools-v6";

    /** 决定动作内部命令前缀。 */
    private static final String PREFIX_COMMAND = "dec";

    /** 决定动作内部任务前缀。 */
    private static final String PREFIX_TASK = "decT";

    private static final ObjectMapper MAPPER = new ObjectMapper();

    /** 校验索引一致性与冻结集合。 */
    public DecisionRun {
        Objects.requireNonNull(state, "决定状态");
        Map<String, Binding> frozenBindings = new TreeMap<>();
        if (bindings != null) {
            bindings.forEach((actionId, binding) -> {
                Objects.requireNonNull(binding, "绑定");
                if (!actionId.equals(binding.actionId())) {
                    throw new IllegalArgumentException("绑定索引键与动作标识不一致：" + actionId);
                }
                frozenBindings.put(actionId, binding);
            });
        }
        bindings = Collections.unmodifiableMap(frozenBindings);
        Map<String, ActionRef> frozenRefs = new TreeMap<>();
        if (actionRefs != null) {
            actionRefs.forEach((actionId, ref) -> {
                Objects.requireNonNull(ref, "动作引用");
                if (!actionId.equals(ref.actionId())) {
                    throw new IllegalArgumentException("动作引用索引键与动作标识不一致：" + actionId);
                }
                frozenRefs.put(actionId, ref);
            });
        }
        actionRefs = Collections.unmodifiableMap(frozenRefs);
        archives = List.copyOf(archives == null ? List.of() : archives);
        Map<String, Dispatch> frozenDispatches = null;
        if (dispatches != null) {
            frozenDispatches = new TreeMap<>();
            for (Map.Entry<String, Dispatch> entry : dispatches.entrySet()) {
                Dispatch dispatch = Objects.requireNonNull(entry.getValue(), "派发事实");
                if (!entry.getKey().equals(dispatch.attemptId())) {
                    throw new IllegalArgumentException("派发索引键与尝试标识不一致："
                            + entry.getKey());
                }
                frozenDispatches.put(entry.getKey(), dispatch);
            }
            frozenDispatches = Collections.unmodifiableMap(frozenDispatches);
        }
        dispatches = frozenDispatches;
    }

    /**
     * 空决定子集。
     *
     * @param runId  运行标识
     * @param seed   公平顺序种子
     * @param config 冻结配置
     * @return 尚未接续、没有任何决定的子集
     */
    public static DecisionRun opening(String runId, long seed, DecisionModel.Config config) {
        return new DecisionRun(DecisionModel.open(runId, seed, config), Map.of(), Map.of(),
                List.of(), config.live() ? Map.of() : null);
    }

    /**
     * 用候选纯核状态替换；绑定、引用与归档保持不变。
     *
     * @param next 候选状态
     * @return 替换后的子集
     */
    public DecisionRun withState(DecisionModel.State next) {
        return new DecisionRun(next, bindings, actionRefs, archives, dispatches);
    }

    /**
     * 追加一份观察绑定；同动作只允许同内容。
     *
     * @param binding 绑定
     * @return 追加后的子集
     */
    public DecisionRun withBinding(Binding binding) {
        Binding existing = bindings.get(binding.actionId());
        if (existing != null) {
            if (!existing.equals(binding)) {
                throw new IllegalArgumentException("同一动作的观察绑定不得改写：" + binding.actionId());
            }
            return this;
        }
        Map<String, Binding> next = new TreeMap<>(bindings);
        next.put(binding.actionId(), binding);
        return new DecisionRun(state, next, actionRefs, archives, dispatches);
    }

    /**
     * 追加一条业务任务引用；同动作只允许同内容。
     *
     * @param ref 引用
     * @return 追加后的子集
     */
    public DecisionRun withActionRef(ActionRef ref) {
        ActionRef existing = actionRefs.get(ref.actionId());
        if (existing != null) {
            if (!existing.equals(ref)) {
                throw new IllegalArgumentException("同一动作的任务引用不得改写：" + ref.actionId());
            }
            return this;
        }
        Map<String, ActionRef> next = new TreeMap<>(actionRefs);
        next.put(ref.actionId(), ref);
        return new DecisionRun(state, bindings, next, archives, dispatches);
    }

    /**
     * 追加一条旧回执归档；同标识同内容幂等。
     *
     * @param archive 归档
     * @return 追加后的子集
     */
    public DecisionRun withArchive(Archive archive) {
        Objects.requireNonNull(archive, "归档");
        for (Archive existing : archives) {
            if (existing.sameKey(archive)) {
                if (existing.equals(archive)) {
                    return this;
                }
                throw new IllegalArgumentException("同一回执身份的归档内容不得改写："
                        + archive.actionId() + "/" + archive.attemptId());
            }
        }
        List<Archive> next = new ArrayList<>(archives);
        next.add(archive);
        return new DecisionRun(state, bindings, actionRefs, next, dispatches);
    }

    /**
     * 追加一条持久派发事实；同一尝试同一事实幂等，异事实拒绝。
     *
     * @param dispatch 派发事实
     * @return 追加后的子集
     */
    public DecisionRun withDispatch(Dispatch dispatch) {
        Objects.requireNonNull(dispatch, "派发事实");
        Dispatch existing = dispatch(dispatch.attemptId());
        if (existing != null) {
            if (!existing.equals(dispatch)) {
                throw new IllegalArgumentException("同一尝试的派发事实不得改写："
                        + dispatch.attemptId());
            }
            return this;
        }
        Map<String, Dispatch> next = dispatches == null
                ? new TreeMap<>() : new TreeMap<>(dispatches);
        next.put(dispatch.attemptId(), dispatch);
        return new DecisionRun(state, bindings, actionRefs, archives, next);
    }

    /**
     * 按尝试标识取派发事实。
     *
     * @param attemptId 尝试标识
     * @return 派发事实；没有返回 null
     */
    public Dispatch dispatch(String attemptId) {
        return dispatches == null ? null : dispatches.get(attemptId);
    }

    /**
     * 给已持久派发事实补一条业务拒绝（schema17 专用）。
     *
     * <p>只允许在原有字段逐字不变的前提下补一次：模型的回执与选择不改写，拒绝作为该次派发的
     * 独立结果存在。重复补同一内容返回自身，异内容直接拒绝。</p>
     *
     * @param attemptId 尝试标识
     * @param reason    业务拒绝原因（纯核状态名）
     * @return 新决定子集
     * @throws IllegalArgumentException 没有该派发事实或拒绝理由不同
     */
    public DecisionRun withDispatchRejection(String attemptId, String reason) {
        requireText(reason, "业务拒绝原因");
        Dispatch existing = dispatch(attemptId);
        if (existing == null) {
            throw new IllegalArgumentException("没有可补拒绝的派发事实：" + attemptId);
        }
        Dispatch replaced = new Dispatch(existing.attemptId(), existing.actionId(),
                existing.attemptNo(), existing.recoveryGeneration(), existing.planDigest(),
                existing.inputDigest(), existing.dispatchPosition(), existing.dispatchTimeMillis(),
                existing.authorizedAtEpochMillis(), reason);
        if (replaced.equals(existing)) {
            return this;
        }
        if (existing.businessReject() != null) {
            throw new IllegalArgumentException("同一派发事实的拒绝理由不得改写：" + attemptId);
        }
        Map<String, Dispatch> next = new TreeMap<>(dispatches);
        next.put(attemptId, replaced);
        return new DecisionRun(state, bindings, actionRefs, archives, next);
    }

    /**
     * 归档里是否已有同一身份同一内容的记录。
     *
     * @param key 待查归档
     * @return 已归档返回 true
     */
    public boolean archived(Archive key) {
        for (Archive existing : archives) {
            if (existing.sameKey(key)) {
                return existing.equals(key);
            }
        }
        return false;
    }

    /** @return 该动作的观察绑定；不存在返回 null */
    public Binding binding(String actionId) {
        return bindings.get(actionId);
    }

    /** @return 该动作的业务任务引用；不存在返回 null */
    public ActionRef actionRef(String actionId) {
        return actionRefs.get(actionId);
    }

    /**
     * 动作内部命令标识：长度编码，前后都带长度边界，{@code foo} 的后缀不会撞上 {@code foo-2}。
     *
     * @param actionId 动作标识
     * @return 内部命令标识
     */
    public static String actionCommandId(String actionId) {
        requireText(actionId, "动作标识");
        return PREFIX_COMMAND + ":" + actionId.length() + ":" + actionId + ":"
                + actionId.length();
    }

    /**
     * 动作内部任务标识基名：长度编码，且保留原动作标识便于审计。
     *
     * @param actionId 动作标识
     * @return 内部任务标识基名
     */
    public static String actionTaskId(String actionId) {
        requireText(actionId, "动作标识");
        return PREFIX_TASK + ":" + actionId.length() + ":" + actionId + ":"
                + actionId.length();
    }

    /**
     * 由一份已确认世界投影生成规范化输入正文。
     *
     * <p>只包含本人获权资产、市场、目录、本人已读全文、授权研究/目标/子单/回报、本人未完成动作
     * 摘要与可用工具合同；不含观察截止位置、尝试标识、恢复代次、全局订单号或经历序号。</p>
     *
     * @param view                本次观察视图
     * @param wakeReason          唤醒原因
     * @param cutoffTimeMillis    观察截止时点
     * @param pending             本人尚未完成的业务动作（动作标识、工具、到期）
     * @param tools               允许返回的工具（含 {@code role.wait}）
     * @param config              冻结配置
     * @return 规范 JSON 正文
     */
    public static String inputText(RoleTradingView view, String wakeReason, long cutoffTimeMillis,
                                   List<PendingAction> pending, List<String> tools,
                                   DecisionModel.Config config) {
        return inputText(view, wakeReason, cutoffTimeMillis, pending, tools, config,
                TOOL_CONTRACT_VERSION);
    }

    /**
     * 显式工具合同版本的输入：信念档案使用 v2，旧档案仍 v1（逐字不变）。
     *
     * @param view                本次观察视图
     * @param wakeReason          唤醒原因
     * @param cutoffTimeMillis    观察截止时点
     * @param pending             本人尚未完成的业务动作
     * @param tools               允许返回的工具
     * @param config              冻结配置
     * @param toolContractVersion 工具合同版本
     * @return 规范 JSON 正文
     */
    public static String inputText(RoleTradingView view, String wakeReason, long cutoffTimeMillis,
                                   List<PendingAction> pending, List<String> tools,
                                   DecisionModel.Config config, String toolContractVersion) {
        return inputText(view, wakeReason, cutoffTimeMillis, pending, tools, config,
                toolContractVersion, null);
    }

    /**
     * 带本人员工采访观察的输入文本；null 或非 v3 时与旧输入逐字一致。
     *
     * @param interview v3 的确定性本人采访投影；旧档传 null
     */
    public static String inputText(RoleTradingView view, String wakeReason, long cutoffTimeMillis,
                                   List<PendingAction> pending, List<String> tools,
                                   DecisionModel.Config config, String toolContractVersion,
                                   com.fasterxml.jackson.databind.JsonNode interview) {
        return inputText(view, wakeReason, cutoffTimeMillis, pending, tools, config,
                toolContractVersion, interview, null);
    }

    /**
     * 带工程治理/经营角色投影的输入文本（仅 v6）。
     *
     * <p>投影由可信运行层按本人真实席位、任职、已读且仍可回忆的机会与材料裁剪生成；
     * 不含隐藏总额、他人选票或未读条款。v1–v5 与无投影的 v6 输入逐字保持不变。</p>
     *
     * @param engineering v6 的公司/董事会角色投影；其他版本必须为 null
     */
    public static String inputText(RoleTradingView view, String wakeReason, long cutoffTimeMillis,
                                   List<PendingAction> pending, List<String> tools,
                                   DecisionModel.Config config, String toolContractVersion,
                                   com.fasterxml.jackson.databind.JsonNode interview,
                                   com.fasterxml.jackson.databind.JsonNode engineering) {
        return inputText(view, wakeReason, cutoffTimeMillis, pending, tools, config,
                toolContractVersion, interview, engineering, null);
    }

    /**
     * 带群组/平台投影的输入文本（仅 v6，schema20）。
     *
     * <p>投影由可信运行层按本人真实成员段、发给本人的待处理邀请与真实平台目录裁剪生成；
     * 不含他人私群、邀请对象以外的人物或未发表版本。v1–v5 与无投影的 v6 输入逐字保持不变。</p>
     *
     * @param groups 群组/平台投影；其他版本或无群组模块必须为 null
     */
    public static String inputText(RoleTradingView view, String wakeReason, long cutoffTimeMillis,
                                   List<PendingAction> pending, List<String> tools,
                                   DecisionModel.Config config, String toolContractVersion,
                                   com.fasterxml.jackson.databind.JsonNode interview,
                                   com.fasterxml.jackson.databind.JsonNode engineering,
                                   com.fasterxml.jackson.databind.JsonNode groups) {
        return inputText(view, wakeReason, cutoffTimeMillis, pending, tools, config, toolContractVersion,
                interview, engineering, groups, Map.of(), null);
    }

    static String inputText(RoleTradingView view, String wakeReason, long cutoffTimeMillis,
                            List<PendingAction> pending, List<String> tools, DecisionModel.Config config,
                            String toolContractVersion, com.fasterxml.jackson.databind.JsonNode interview,
                            com.fasterxml.jackson.databind.JsonNode engineering, com.fasterxml.jackson.databind.JsonNode groups,
                            Map<String, Long> ownVisibleReadTimes, String roleInputFormat) {
        return inputText(view, wakeReason, cutoffTimeMillis, pending, tools, config, toolContractVersion,
                interview, engineering, groups, ownVisibleReadTimes, Map.of(), roleInputFormat);
    }

    static String inputText(RoleTradingView view, String wakeReason, long cutoffTimeMillis,
                            List<PendingAction> pending, List<String> tools, DecisionModel.Config config,
                            String toolContractVersion, com.fasterxml.jackson.databind.JsonNode interview,
                            com.fasterxml.jackson.databind.JsonNode engineering, com.fasterxml.jackson.databind.JsonNode groups,
                            Map<String, Long> ownVisibleReadTimes, Map<String, Long> visibleReadingDurations, String roleInputFormat) {
        Objects.requireNonNull(view, "观察视图");
        Objects.requireNonNull(config, "冻结配置");
        Objects.requireNonNull(toolContractVersion, "工具合同版本");
        ObjectNode root = MAPPER.createObjectNode();
        root.put("toolContractVersion", toolContractVersion);
        if ((TOOL_CONTRACT_VERSION_V3.equals(toolContractVersion)
                || TOOL_CONTRACT_VERSION_V4.equals(toolContractVersion)
                || TOOL_CONTRACT_VERSION_V5.equals(toolContractVersion)
                || TOOL_CONTRACT_VERSION_V6.equals(toolContractVersion)) && interview != null) {
            root.set("interview", interview);
        }
        if (TOOL_CONTRACT_VERSION_V6.equals(toolContractVersion) && engineering != null) {
            // 只给本人岗位可见的公司/董事投影：actor/seat/company 由服务端绑定，模型不能自授
            root.set("engineering", engineering);
        }
        if (TOOL_CONTRACT_VERSION_V6.equals(toolContractVersion) && groups != null) {
            // 只给本人真实成员段、发给本人的待邀请与真实平台目录；成员资格与来源仍由服务端复核
            root.set("groups", groups);
        }
        root.put("person", view.personPartyId());
        root.put("wakeReason", wakeReason);
        root.put("observedAt", cutoffTimeMillis);
        root.put("time", view.timeMillis());
        RoleView.RecallMetadata recall = view.profile().recall();
        if (recall != null) {
            // 只告诉模型"本次回忆是否被预算截断"，不给实验校准参数
            root.put("recallTruncated", recall.budgetTruncated());
        }

        ArrayNode appointments = root.putArray("appointments");
        for (RoleTradingView.Appointment appointment
                : sorted(view.appointments(), RoleTradingView.Appointment::appointmentId)) {
            ObjectNode node = appointments.addObject();
            node.put("appointmentId", appointment.appointmentId());
            node.put("organizationPartyId", appointment.organizationPartyId());
            node.put("role", appointment.role().name());
            node.put("endsAt", appointment.endsAt());
        }

        ObjectNode profile = root.putObject("profile");
        if (view.profile().portfolios() != null && !view.profile().portfolios().isEmpty()) {
            profile.set("portfolios", MAPPER.valueToTree(view.profile().portfolios()));
        }
        ArrayNode accounts = profile.putArray("accounts");
        for (RoleView.Account account : sorted(view.profile().accounts(), RoleView.Account::accountId)) {
            ObjectNode node = accounts.addObject();
            node.put("accountId", account.accountId());
            node.put("kind", account.kind().name());
            node.put("cash", money(account.cash()));
            node.put("frozenCash", money(account.frozenCash()));
            node.put("availableCash", money(account.availableCash()));
        }
        ArrayNode holdings = profile.putArray("holdings");
        for (RoleView.Holding holding : sorted(view.profile().holdings(), DecisionRun::holdingKey)) {
            ObjectNode node = holdings.addObject();
            node.put("accountId", holding.accountId());
            node.put("symbol", holding.symbol());
            node.put("quantity", holding.quantity());
            node.put("frozen", holding.frozen());
            node.put("available", holding.available());
        }
        ArrayNode market = profile.putArray("market");
        for (RoleView.Market quote : sorted(view.profile().market(), RoleView.Market::symbol)) {
            ObjectNode node = market.addObject();
            node.put("symbol", quote.symbol());
            node.put("lastPrice", quote.lastPrice() == null ? null : money(quote.lastPrice()));
            node.put("lastTradeQuantity", quote.lastTradeQuantity());
            node.put("lastTradeAtMillis", quote.lastTradeAtMillis());
            node.put("bestBid", quote.bestBid() == null ? null : money(quote.bestBid()));
            node.put("bestAsk", quote.bestAsk() == null ? null : money(quote.bestAsk()));
            if (quote.bestBidQuantity() != null) { node.put("bestBidQuantity",quote.bestBidQuantity()); node.put("bestAskQuantity",quote.bestAskQuantity()); }
            if (quote.bestBidQuantity() != null && engineering != null && engineering.path("personalMarket").has("bestLevelQuantityScope"))
                PersonalMarket.addBestLevelQuantities(node, quote, engineering.path("personalMarket").path("openOrders"));
            if (quote.priceBand() != null) node.set("priceBand", MAPPER.valueToTree(quote.priceBand()));
            if (quote.issuerResolution() != null) node.set("issuerResolution", MAPPER.valueToTree(quote.issuerResolution()));
            if (engineering != null && RunManifest.ROLE_MARKET_VALUATION.equals(engineering.path("marketValuationPolicy").asText())) {
                var reference = quote.reference();
                if (reference != null) {
                    node.put("referencePrice", reference.price() == null ? null : money(reference.price()));
                    node.put("referenceSource", reference.source().name());
                    node.put("referenceAtMillis", reference.asOfMillis());
                    node.put("referenceAgeMillis", reference.ageMillis());
                }
            }
        }
        ArrayNode catalog = profile.putArray("catalog");
        boolean discovery = engineering != null && RunManifest.DISCOVERY_CATALOG_VERSION.equals(
                engineering.at("/librarySearch/catalogPolicy").asText());
        var entries = discovery ? CatalogDiscovery.preview(view.profile().catalog())
                : sorted(view.profile().catalog(), InformationModel.CatalogEntry::docId);
        for (InformationModel.CatalogEntry entry : entries) {
            ObjectNode node = catalog.addObject();
            node.put("docId", entry.docId());
            node.put("version", entry.version());
            node.put("title", discovery ? CatalogDiscovery.title(entry.title()) : entry.title());
            Long duration = visibleReadingDurations.get(entry.docId());
            if (duration != null) node.put("readDurationMillis", duration.longValue());
            Long lastRead = ownVisibleReadTimes.get(entry.docId());
            if (lastRead != null) node.put("lastReadAtMillis", lastRead);
        }
        ArrayNode observations = profile.putArray("readExperiences");
        for (RoleView.Experience experience
                : sorted(view.profile().observations(),
                item -> item.ref().docId() + "#" + item.ref().version())) {
            ObjectNode node = observations.addObject();
            node.put("docId", experience.ref().docId());
            node.put("version", experience.ref().version());
            node.put("title", experience.title());
            node.put("body", experience.body());
            node.put("source", experience.publicSourceDescription());
            node.put("publishedAt", experience.publishedAt());
            if (engineering != null && engineering.has("crossBorderComparisonMillis")) {
                node.put("publishedAtLocalUTC8", MediaDesks.displayClock(experience.publishedAt()));
                node.put("publishedAtDeskUTC0", MediaDesks.displayClock(experience.publishedAt() - 8 * 3_600_000L));
            }
            node.put("completedAt", experience.completedAt());
            if (experience.recall() != null) {
                ObjectNode origin = node.putObject("lastReadRef");
                origin.put("docId", experience.recall().lastReadRef().docId());
                origin.put("version", experience.recall().lastReadRef().version());
                origin.put("index", experience.recall().lastReadRef().index());
                node.put("lastReadAt", experience.recall().lastReadAt());
            }
        }
        ArrayNode readings = profile.putArray("activeReadings");
        for (RoleView.Reading reading
                : sorted(view.profile().readings(), item -> item.ref().docId())) {
            ObjectNode node = readings.addObject();
            node.put("docId", reading.ref().docId());
            node.put("version", reading.ref().version());
            node.put("index", reading.ref().index());
            node.put("dueAt", reading.dueAt());
        }

        RoleView.Cognition cognition = view.profile().cognition();
        if (cognition != null) {
            ObjectNode node = root.putObject("cognition");
            ArrayNode beliefs = node.putArray("beliefs");
            for (RoleView.BeliefCard card : cognition.beliefs()) {
                ObjectNode item = beliefs.addObject();
                item.put("beliefId", card.beliefId());
                item.put("companyId", card.companyId());
                item.put("metric", card.metric());
                item.put("comparator", card.comparator().name());
                item.put("threshold", card.threshold());
                item.put("formedAt", card.formedAtMillis());
                item.put("targetAsOf", card.targetAsOfMillis());
                item.put("status", card.status());
                item.put("confidenceBand", card.confidenceBand());
                item.put("rationale", card.rationale());
                ArrayNode refs = item.putArray("evidence");
                for (RoleView.ReadingRef ref : card.evidence()) {
                    ObjectNode entry = refs.addObject();
                    entry.put("docId", ref.docId());
                    entry.put("version", ref.version());
                    entry.put("index", ref.index());
                }
                item.put("adoptedClaimId", card.adoptedClaimId());
                item.put("sourcePartyId", card.sourcePartyId());
                item.put("verificationPublisher", card.verificationPublisherPartyId());
                item.put("evaluatedAt", card.evaluatedAtMillis());
                item.put("factValue", card.factValue());
                item.put("evaluatedFactId", card.evaluatedFactId());
            }
            ArrayNode sources = node.putArray("sourceReliability");
            for (RoleView.SourceBand band : cognition.sources()) {
                ObjectNode item = sources.addObject();
                item.put("sourcePartyId", band.sourcePartyId());
                item.put("band", band.competenceBand());
            }
            ArrayNode habits = node.putArray("habits");
            for (RoleView.HabitCard habit : cognition.habits()) {
                ObjectNode item = habits.addObject();
                item.put("kind", habit.kind().name());
                item.put("level", habit.level());
                item.put("updatedAt", habit.updatedAtMillis());
            }
            ArrayNode claims = node.putArray("claims");
            for (RoleView.VisibleClaim claim : cognition.claims()) {
                ObjectNode item = claims.addObject();
                item.put("claimId", claim.claimId());
                item.put("kind", claim.kind());
                item.put("docId", claim.docId());
                item.put("version", claim.version());
                item.put("companyId", claim.companyId());
                item.put("metric", claim.metric());
                if (claim.comparator() != null) {
                    item.put("comparator", claim.comparator().name());
                }
                if (claim.threshold() >= 0) {
                    item.put("threshold", claim.threshold());
                }
                if (claim.targetAsOfMillis() >= 0) {
                    item.put("targetAsOf", claim.targetAsOfMillis());
                }
                item.put("authorPartyId", claim.authorPartyId());
                if (claim.value() >= 0) {
                    item.put("value", claim.value());
                }
                if (claim.asOfMillis() >= 0) {
                    item.put("asOf", claim.asOfMillis());
                }
            }
        }

        ArrayNode research = root.putArray("research");
        for (RoleTradingView.ResearchView note : sorted(view.research(),
                RoleTradingView.ResearchView::researchId)) {
            ObjectNode node = research.addObject();
            node.put("researchId", note.researchId());
            node.put("organizationPartyId", note.organizationPartyId());
            node.put("productOwnerId", note.productOwnerId());
            node.put("symbol", note.symbol());
            node.put("docId", note.docId());
            node.put("docVersion", note.docVersion());
            node.put("title", note.title());
            node.put("read", note.read());
            if (note.read() && note.body() != null) {
                node.put("body", note.body());
            }
            if (recall != null) {
                // 新档显式区分"引用资格"与"当前正文可得性"，不给已忘内容留旁路
                node.put("bodyAvailable", note.body() != null);
            }
        }

        ArrayNode targets = root.putArray("targets");
        for (RoleTradingView.TargetView target
                : sorted(view.targets(), RoleTradingView.TargetView::targetId)) {
            ObjectNode node = targets.addObject();
            node.put("targetId", target.targetId());
            node.put("organizationPartyId", target.organizationPartyId());
            node.put("productOwnerId", target.productOwnerId());
            node.put("accountId", target.accountId());
            node.put("symbol", target.symbol());
            node.put("status", target.status().name());
            node.put("version", target.current().version());
            node.put("absoluteTarget", target.current().absoluteTarget());
            node.put("baseQuantity", target.current().baseQuantity());
            node.put("changeQuantity", target.current().changeQuantity());
            node.put("side", target.current().side() == null ? null
                    : target.current().side().name());
            node.put("priceLimit", money(target.current().priceLimit()));
            node.put("deadlineMillis", target.current().deadlineMillis());
            node.put("filled", target.filled());
            node.put("leaves", target.leaves());
            node.put("remaining", target.remaining());
            if (target.current().sourceResearchId() != null) {
                node.put("sourceResearchId", target.current().sourceResearchId());
                node.put("haltedUntilMillis", target.haltedUntilMillis());
                RoleTradingView.ReviewView review = target.review();
                if (review == null) {
                    node.putNull("review");
                } else {
                    node.putObject("review").put("riskRevision", review.revision()).put("approved", review.approved())
                            .put("maxTotalQuantity", review.maxTotal()).put("maxChildQuantity", review.maxChild())
                            .put("priceLimit", money(review.priceLimit())).put("validUntilMillis", review.validUntil())
                            .put("reason", review.reason());
                }
            }
        }

        ArrayNode children = root.putArray("children");
        for (RoleTradingView.ChildView child : sorted(FundChildHistory.visible(root, view),
                item -> item.ref().childId())) {
            ObjectNode node = children.addObject();
            node.put("parentId", child.ref().parentId());
            node.put("childId", child.ref().childId());
            node.put("parentVersion", child.parentVersion());
            node.put("quantity", child.quantity());
            node.put("filled", child.filled());
            node.put("leaves", child.leaves());
            node.put("limitPrice", money(child.limitPrice()));
            node.put("status", child.status());
        }

        var businessHistory = MediaRoleHistory.project(root,view);
        ArrayNode notices = root.putArray("notices");
        for (RoleTradingView.Notice notice : sorted(businessHistory.notices(),
                item -> item.clientTaskId() + "#" + item.timeMillis())) {
            ObjectNode node = notices.addObject();
            node.put("clientTaskId", notice.clientTaskId());
            node.put("kind", notice.kind());
            node.put("accepted", notice.accepted());
            node.put("reason", notice.reason());
            node.put("timeMillis", notice.timeMillis());
        }

        boolean editorialOffice = TOOL_CONTRACT_VERSION_V6.equals(toolContractVersion)
                && engineering != null && engineering.has("editorialProcedure");
        if ((TOOL_CONTRACT_VERSION_V4.equals(toolContractVersion) || editorialOffice)
                && view.media() != null && !view.media().isEmpty()) {
            // schema16 最小稿件投影：只用于让模型拿到本人可见的 storyId/版次/状态与实际可读标识，
            // 不含真实根、私证、策略、其他机构或隐藏字段；旧 v1–v3 输入逐字不变。
            ArrayNode stories = root.putArray("media");
            for (RoleTradingView.MediaStory story : sorted(businessHistory.media(),
                    item -> item.storyId())) {
                ObjectNode node = stories.addObject();
                node.put("storyId", story.storyId());
                node.put("template", story.template());
                node.put("status", story.status());
                node.put("revisionNo", story.revisionNo());
                node.put("topic", story.topic());
                node.put("own", story.own());
                node.put("canReview", story.canReview());
                node.put("canPublish", story.canPublish());
                if (story.draftVersion() == null) {
                    node.put("draftStatus", "AWAITING_SUBMISSION");
                } else {
                    node.put("draftDocId", story.draftDocId());
                    node.put("draftVersion", story.draftVersion());
                }
                node.put("publicDocId", story.publicDocId());
                node.put("publicVersion", story.publicVersion());
                if (story.withdrawWorkMillis() != null) node.put("withdrawWorkMillis", story.withdrawWorkMillis());
                if (story.reviewNotes() != null) {
                    ArrayNode notes = node.putArray("reviewNotes");
                    for (var note : story.reviewNotes())
                        notes.addObject().put("revisionNo", note.revisionNo()).put("docId", note.docId())
                                .put("version", note.version()).put("read", note.read());
                }
            }
        }

        if ((TOOL_CONTRACT_VERSION_V5.equals(toolContractVersion)
                || TOOL_CONTRACT_VERSION_V6.equals(toolContractVersion)) && view.social() != null) {
            // schema17 人物社交投影：只本人 inbox/outbox 与合法联系人，不含正文与他人消息
            ObjectNode social = root.putObject("social");
            var visibleMail = root.at("/engineering/historyLookup").isObject()
                    ? SocialMessageHistory.preview(root, social, view) : null;
            ArrayNode inbox = social.putArray("inbox");
            for (SocialMessageModel.EnvelopeView envelope : sorted(view.social().inbox(),
                    item -> item.messageId())) {
                if (visibleMail != null && !visibleMail.contains(envelope.messageId())) continue;
                ObjectNode node = inbox.addObject();
                node.put("messageId", envelope.messageId());
                node.put("docId", envelope.docId());
                node.put("version", envelope.version());
                node.put("from", envelope.from());
                node.put("channel", envelope.channel());
                node.put("deliveredAt", envelope.deliveredAt());
                node.put("read", view.social().read(envelope.messageId()));
            }
            ArrayNode outbox = social.putArray("outbox");
            for (SocialMessageModel.OutboxView entry : sorted(view.social().outbox(),
                    item -> item.messageId())) {
                if (visibleMail != null && !visibleMail.contains(entry.messageId())) continue;
                ObjectNode node = outbox.addObject();
                node.put("messageId", entry.messageId());
                node.put("to", entry.to());
                node.put("channel", entry.channel());
                node.put("sentAt", entry.sentAt());
                node.put("dueAt", entry.dueAt());
                node.put("status", entry.status().name());
            }
            ArrayNode contacts = social.putArray("contacts");
            for (InterviewRun.ContactEntry entry : sorted(view.social().contacts(),
                    item -> item.targetPartyId() + "|" + item.channel() + "|" + item.docId())) {
                ObjectNode node = contacts.addObject();
                node.put("targetPartyId", entry.targetPartyId());
                node.put("channel", entry.channel());
                node.put("docId", entry.docId());
                node.put("version", entry.version());
                if (engineering != null && FUND_OFFICE_CONTEXT_V1.equals(engineering.path("fundOfficeContextPolicy").textValue())
                        && FundOfficeContacts.isDirectoryEntry(entry)) {
                    node.put("description", entry.description());
                }
            }
        }

        ArrayNode pendingActions = root.putArray("pendingActions");
        List<PendingAction> ordered = new ArrayList<>(pending == null ? List.of() : pending);
        ordered.sort((left, right) -> {
            int byDue = Long.compare(left.dueMillis(), right.dueMillis());
            return byDue != 0 ? byDue : left.actionId().compareTo(right.actionId());
        });
        for (PendingAction action : ordered) {
            ObjectNode node = pendingActions.addObject();
            node.put("actionId", action.actionId());
            node.put("tool", action.tool());
            node.put("dueMillis", action.dueMillis());
            try {
                node.set("args", MAPPER.readTree(action.argsJson()));
            } catch (com.fasterxml.jackson.core.JsonProcessingException failure) {
                throw new IllegalArgumentException("未完成动作的业务参数无效", failure);
            }
        }

        ArrayNode toolNodes = root.putArray("tools");
        for (String tool : new TreeSet<>(tools)) {
            ObjectNode node = toolNodes.addObject();
            node.put("name", tool);
            if (engineering != null && includesMediaTargetGuide(
                    engineering.path("mediaSubscriptions").path("targetPolicy").textValue())
                    && (MediaSubscriptions.JOIN.equals(tool) || MediaSubscriptions.LEAVE.equals(tool)
                    || MediaSubscriptions.RELEASE.equals(tool))) {
                boolean release = MediaSubscriptions.RELEASE.equals(tool);
                node.put("targetSource", MediaSubscriptions.targetSource(release));
                node.put("procedure", release ? "本人自愿授权向该社订户刊载自己的一段已结束采访原话。选中该段后，将其 turnId 原样填入 args.target。"
                        : "在本人的试刊清单选刊物，将该项的 organization 原样填入 args.target。");
            }
            if (PersonalProperty.TOOL.equals(tool))
                node.put("procedure","本人可自愿登记独立个人财产主体，args 为 {}。初始现金和持股均为零，登记后可另行开户或签劳务合同。");
            if (HouseholdLife.PAY.equals(tool))
                node.put("procedure","从自己 householdLife.serviceOffer 选择 offerId，由自己的现金账户支付给服务方。继续原计划或等待可暂缓购买。");
            if (PersonalAccountOpening.TOOL.equals(tool))
                node.put("procedure", engineering != null && engineering.has("householdLife")
                        ? "本人可自愿在现有生活账户开通证券交易，原有余额保留，args 为 {}。开户不提交买卖。"
                        : "本人可自愿开立一个现金和持股均为零的个人证券账户，args 为 {}。开户不转入资金，不提交买卖。");
            if (NamedLabor.PROPOSE.equals(tool))
                node.put("procedure", "从本人 namedLabor.companies 选择公司、可委托事项和联系人，自定报酬。核验机会选 opportunities 中的 opportunityId；核验已完工工单选 completedWorkOrders 中的 opportunityId 和 workId。要约占用本期人工预算。答复截止须早于交付截止，两者使用绝对模拟毫秒，交付截至 periodEndMillis。");
            if (NamedLabor.PERFORM.equals(tool))
                node.put("procedure", "从本人已接受的合同中选择 offerId。读完指定文号与版次后，提交核得的单位价格、总工作量和本人意见。实际交付后才确认报酬。");
            if (NamedLabor.PERFORM.equals(tool) && engineering != null
                    && includesOpsLabor(engineering.path("namedLabor").path("version").asText()))
                node.put("procedure", "读完合同指定文号与版次，再填写单位价格、总工作量和本人意见。制造批次填单位人工和实际数量，提交后由运营户验收。");
            if (NamedLabor.SUBCONTRACT.equals(tool))
                node.put("procedure", "在本人运营户授权下，从 completedWorkOrders 与 contacts 选真实完工批次和联系人。选择报酬、答复和交付截止世界毫秒。验收后从本户付款。");
            if (NamedLabor.APPROVE.equals(tool) || NamedLabor.OPS_PAY.equals(tool))
                node.put("procedure", "选择本人可办理的合同，用 currentGrantId 填 grantId。验收须核对签名报告、实际数量与单位人工，已验收欠款可补付。");
            Long millis = toolDuration(config, tool);
            node.put("actionMillis", millis == null ? 0L : millis);
            if (RoleTradingView.TOOL_ISSUER_DIVIDEND_AMEND.equals(tool)
                    || (RoleTradingView.TOOL_ISSUER_DIVIDEND_PROPOSE.equals(tool)
                        && tools.contains(RoleTradingView.TOOL_ISSUER_DIVIDEND_AMEND))) {
                node.put("terms", "每股现金股息 perShare 为正金额。登记、除息和付款使用模拟毫秒，"
                        + "recordAtMillis < exAtMillis <= payAtMillis，除息须在交易日当天 09:30 开市之前。");
                if (RoleTradingView.TOOL_ISSUER_DIVIDEND_AMEND.equals(tool))
                    node.put("procedure", "schemeId 与 expectedVersion 取自本公司董事席位下的 amendableAnnouncements。"
                            + "operation 与 reason 分别为处理方式及公开理由。CANCEL 只填这两项及公司、会议、方案和版本。"
                            + "REPLACE 另须填齐 perShare、recordAtMillis、exAtMillis、payAtMillis。"
                            + "本次提交是新会议的提案。须经董事表决和主席实施，在原登记时点前发布新公告。");
            }
            if (engineering != null && RunManifest.ROLE_ARGUMENTS_VERSION.equals(engineering.path("roleToolArguments").asText())) {
                if (RoleTradingView.TOOL_TARGET_REVIEW.equals(tool)) {
                    var review = node.putObject("reviewArguments");
                    review.put("target", "targetId、expectedVersion 取自本人能审的母目标及当前版本。");
                    review.put("priceLimit", "批准与拒绝都须给正价格，精确到分。拒绝时可沿用母目标的限价。");
                    review.put("validUntilMillis", "批准与拒绝都用绝对模拟毫秒，须晚于审核实际办结，且不晚于该版本的 deadlineMillis。");
                    review.put("approved", "批准时总数不超过目标变动股数且不少于已执行数量，单笔为正且不超过总数。买价不得高于母目标限价，卖价不得低于母目标限价。");
                    review.put("rejected", "拒绝用 approved=false、非空 reason；maxTotalQuantity 和 maxChildQuantity 可同时为 0。拒绝不会授权报单。");
                }
                if (RoleTradingView.TOOL_BOARD_PROPOSE_BUDGET.equals(tool))
                    node.put("lines", "每项均须给 period（非负整数期号）、category（PROCUREMENT 或 PRODUCTION_LABOR）、amount（非负金额，精确到分）。明确填 0.00 表示该期该类新承诺上限为零；表决并实施后才生效。");
                if (RoleTradingView.TOOL_GROUP_POST.equals(tool) || RoleTradingView.TOOL_GROUP_CORRECT.equals(tool)
                        || RoleTradingView.TOOL_PLATFORM_POST.equals(tool) || RoleTradingView.TOOL_PLATFORM_CORRECT.equals(tool)) {
                    node.putObject("arrayItems").putObject("cites").put("docId", "string").put("version", "long");
                    node.put("citationSource", "引用本人实际读完且可引用的文号与版次。无引用可省略 cites 或给空数组 []。");
                }
                if (RoleTradingView.TOOL_INTERVIEW_RESPOND.equals(tool)) {
                    var shape = node.putObject("responseArguments");
                    shape.put("requestId", "取自本人作为收件人的待回应邀请。");
                    shape.putObject("accept").put("accept", true).put("startMillis",
                            "整数毫秒，不早于回应办结时刻和 windowStartMillis，两者取较晚值。开始时间加 durationMillis 不得超过 windowEndMillis。");
                    shape.putObject("decline").put("accept", false).put("startMillis", -1);
                    shape.put("deadline", "接受或拒绝都须在 expiresAtMillis 之前办结。拒绝时须显式填整数 -1。接受时还要核对双方预约冲突和发起媒体的可用工时。");
                }
            }
            if (RoleTradingView.TOOL_INTERVIEW_SPEAK.equals(tool) && interview != null && interview.has("deadlineTerms")) {
                node.put("readingTime", "readDurationMillis 是对方阅读这段发言的正整数毫秒下限。正文每个汉字计一单位，"
                        + "其余连续的非汉字字母和数字合计一单位，标点和空格分隔单位；每单位 200 毫秒。实际读时取两者较大值。"
                        + "对方须先读完本轮发言且仍能回忆，才能在有效窗口内作答。可按剩余时间选择发言、等待或结束。");
            }
            if (RoleTradingView.TOOL_MEDIA_WITHDRAW.equals(tool)) {
                var reasons = node.putObject("publicReasons");
                for (var reason : MediaModel.WithdrawalReason.values()) reasons.put(reason.name(), reason.label());
                node.put("publicVersionRule", "列有 withdrawWorkMillis 的本社稿件可签发撤稿公告。expectedPublicVersion 取该稿的 publicVersion，publicReason 选公开原因代码。历次公开版本保留。");
            }
            if (RoleTradingView.TOOL_MEDIA_SUBMIT.equals(tool) && editorialOffice
                    && "personal-read-index-v1".equals(engineering.path("editorialEvidenceContract").asText())) {
                var items = node.putObject("arrayItems");
                items.putObject("evidence").put("docId", "string").put("version", "long").put("index", "long");
                items.putObject("aliases").put("rootDocId", "string").put("rootVersion", "long").put("label", "string");
                node.put("evidenceSource", "每条从本人 profile.readExperiences 中仍可引用的 lastReadRef 取齐三项。"
                        + "index 是本人该版本的阅读序号，目录、他人提及和转述均不授予原件引用权。"
                        + "aliases 可省略。每个标签需绑定本版证据中的真实根及版本。");
            }
            if (ResearchDecisionTools.BOARD.equals(tool) && engineering != null
                    && engineering.path("directorships").findValue("researchBoardProcedure") != null) {
                node.put("argumentSource","action 为 PROPOSE 或 IMPLEMENT；根据同公司董事席位 researchBoardProcedure 及本次会议 materials 填写。");
                node.putObject("arrayItems").putObject("evidence").put("materialId","string")
                        .put("sourceRef","string（同一材料的 docId）").put("version","long").put("asOf","long（同一材料的模拟毫秒）");
            }
            if (IssuerCreditDecisions.CRISIS.equals(tool) && engineering != null
                    && engineering.at("/issuerCredit/crisisOffices/0").has("actionArguments"))
                node.put("argumentSource","在 engineering.issuerCredit.crisisOffices 中按 bank 和本职 actions 选 kind；lineId 与 amount 的具体填法见该行 actionArguments[kind]。");
            if (RoleTradingView.TOOL_RESEARCH_SUBMIT.equals(tool) && engineering != null
                    && FUND_OFFICE_CONTEXT_V1.equals(engineering.path("fundOfficeContextPolicy").textValue())) {
                node.putObject("arrayItems").putObject("citations").put("docId", "string").put("version", "long");
                node.put("citationSource", "citations 至少一项。从本人已读且仍可引用的资料取 docId 和正整数 version。");
                node.put("reportIdentifiers", "researchId 为本篇新研究的编号，docId 为新报告文号。两者须在各自登记簿中未使用。引用的资料文号填在 citations 内。");
            }
            if (engineering != null && engineering.has("orderPredictionRules")) {
                if (RoleTradingView.TOOL_BELIEF_ASSERT.equals(tool)) {
                    node.putObject("arrayItems").putObject("evidence")
                            .put("docId", "string").put("version", "long").put("index", "long");
                    node.put("evidenceSource", "从本人 profile.readExperiences 中取 1 至 " + BeliefModel.MAX_EVIDENCE
                            + " 条仍可引用的 lastReadRef。人物由当前身份确定。对象、比较方式、期限与核验见 engineering.orderPredictionRules。");
                }
                if (RoleTradingView.TOOL_FORECAST_PUBLISH.equals(tool))
                    node.put("publication", "署名发布公开预测，targetAsOfMillis 须晚于实际发表时刻。指标、公司和比较方式见 engineering.orderPredictionRules。");
                if (RoleTradingView.TOOL_COMPANY_REPORT_ORDERS.equals(tool))
                    node.put("publication", "从 engineering.orderPredictionRules.canReportCompanyIds 选择本人有权披露的公司。"
                            + "asOfMillis 须为未来精确模拟毫秒；到点从公司账取数并公开。");
            }
            ArrayNode parameters = node.putArray("parameters");
            for (String[] field : toolParameters(tool, toolContractVersion)) {
                ObjectNode parameter = parameters.addObject();
                parameter.put("name", field[0]);
                parameter.put("type", field[1]);
            }
            if (engineering != null && includesLaborRecruitment(engineering.path("namedLabor").path("version").textValue())) {
                if (LaborRecruitment.PUBLISH.equals(tool))
                    node.put("procedure", "代表本户选择有预算的具名事项，自定该职位报酬与报名截止时刻。工程事项填写机会编号，制造批次还须填写本户的授权和工单。职位公开后由读者自愿报名。");
                if (LaborRecruitment.APPLY.equals(tool))
                    node.put("procedure", "读完该职位公告后，可用 postingId 向此职位报名。接受劳务合同是另一次本人决定。");
                if (NamedLabor.PROPOSE.equals(tool) || NamedLabor.SUBCONTRACT.equals(tool)) {
                    parameters.addObject().put("name", "postingId").put("type", "string (optional)");
                    node.put("applicantInvitation", "要向本职位报名人另发合同，请填写其报名的 postingId，沿用同一雇主、工作及报酬。双方取得的联系权限仅用于这份职位。");
                }
            }
            if (RoleTradingView.TOOL_BOARD_ATTEND.equals(tool) && engineering != null
                    && BOARD_ATTENDANCE_V1.equals(engineering.path("boardAttendancePolicy").textValue())) {
                parameters.addObject().put("name", "recused").put("type", "boolean (optional)");
                node.put("attendance", "省略或 false 表示本人到会；true 表示本人到会并登记回避。已到会者仍可在开会前登记回避。再次填 false 不会撤销已登记的回避。不能代其他席位登记。");
            }
            if (RoleTradingView.TOOL_INTERVIEW_SPEAK.equals(tool) && interview != null
                    && interview.at("/activeTurn/sourceBasisEnabled").asBoolean()) {
                parameters.addObject().put("name","sourceBasis").put("type","object (optional)");
                node.put("sourceBasis", "可省略。亲身观察用 {kind:'DIRECT_OBSERVATION'}，是发言者自述。"
                        + "转述用 {kind:'READ_SOURCE',sources:[{docId,version},…]}，列出本人已读且仍有权阅读的原件及准确版次；同一来源不重复计。"
                        + "提问或未核实用 {kind:'UNVERIFIED'}。省略也按未核实处理，可正常发言，不增加独立佐证。");
            }
            if (discovery && PersonalLibrarySearch.TOOL.equals(tool)) {
                parameters.addObject().put("name","cursor").put("type","string (optional)");
            }
        }

        if (recall != null) {
            // 新档：当前准确权限，只含本人可见范围的状态，不含策略或内部标识
            ArrayNode permissionNodes = root.putArray("permissions");
            for (RoleView.Permission permission : sorted(view.profile().permissions(),
                    item -> item.action().name() + "|" + item.scope())) {
                ObjectNode node = permissionNodes.addObject();
                node.put("action", permission.action().name());
                node.put("scope", permission.scope());
                node.put("decision", permission.decision().name());
            }
        }
        PublicationRoleHistory.project(root);
        RolePlanningContext.append(root, wakeReason, config);
        EngineeringManagerHistory.project(root);
        PersonalContactHistory.project(root);
        if (BoardProcedureView.VERSION.equals(roleInputFormat) || RoleInputTables.enabled(roleInputFormat)) BoardProcedureView.project(root);
        return renderInput(root, roleInputFormat, config.limits().maxInputChars(), DecisionModel.inputByteLimit(config.limits().inputPolicy()));
    }

    static String renderInput(ObjectNode root, String format, long maxChars) {
        return renderInput(root, format, maxChars, DecisionModel.MAX_INPUT_BYTES);
    }

    private static String renderInput(ObjectNode root, String format, long maxChars, long maxBytes) {
        try {
            String ordinary = MAPPER.writeValueAsString(root);
            if (root.get("engineering") instanceof ObjectNode fields && fields.has("marketDecisionFacts")
                    && !fitsInput(ordinary, maxChars, maxBytes)) {
                fields.remove("marketDecisionFacts");
                ordinary = MAPPER.writeValueAsString(root);
            }
            if (!RoleInputTables.enabled(format) || fitsInput(ordinary, maxChars, maxBytes)) return ordinary;
            RoleInputTables.compact(root);
            String tables = MAPPER.writeValueAsString(root);
            boolean mixedMarket = RoleInputTables.MIXED_MARKET_FORMAT.equals(format);
            if (!(RoleInputTables.BOARD_VERSION.equals(format) || mixedMarket) || fitsInput(tables, maxChars, maxBytes)) return tables;
            RoleInputTables.compactBoardConditions(root);
            String board = MAPPER.writeValueAsString(root);
            if (!mixedMarket || fitsInput(board, maxChars, maxBytes)) return board;
            RoleInputTables.compactMixedMarket(root);
            String market = MAPPER.writeValueAsString(root);
            if (fitsInput(market, maxChars, maxBytes)) return market;
            RoleInputTables.compactPlanningAndHistory(root);
            return MAPPER.writeValueAsString(root);
        } catch (com.fasterxml.jackson.core.JsonProcessingException failure) {
            throw new IllegalStateException("无法生成决定输入", failure);
        }
    }

    private static boolean fitsInput(String text, long maxChars, long maxBytes) {
        return text.length() <= maxChars && text.getBytes(java.nio.charset.StandardCharsets.UTF_8).length <= maxBytes;
    }

    /** 本人同帧的证券交易与持仓观察版本。 */
    public static final String MARKET_OBSERVATION_V1 = "role-market-minute-cost-v1";

    /** 具名董事会议参与及任命席位回避条件观察。 */
    public static final String BOARD_ATTENDANCE_V1 = "role-board-self-recusal-v1";

    /** 本产品在岗联系人的岗位说明和基金业务工具合同。 */
    public static final String FUND_OFFICE_CONTEXT_V1 = "role-fund-office-context-v1";

    /** 本人联系评语及决定字段回执的说明版本。 */
    public static final String DECISION_FIELD_GUIDE_V1 = "role-decision-field-guide-v1";

    /** 新的工作台决定允许具备资格的本人自愿开立证券账户。 */
    public static final String PERSONAL_ACCOUNT_GUIDE_V1 = "role-decision-field-guide-account-v2";

    /** 具名工程核验合同及本人开户的角色工具说明版本。 */
    public static final String NAMED_LABOR_GUIDE_V1 = "role-decision-field-guide-labor-v3";

    /** 具名劳务与本人证券操作使用同一段工时的决定合同。 */
    public static final String NAMED_LABOR_GUIDE_V2 = "role-decision-field-guide-labor-v4";

    /** 工程劳务邀请名单仅列出本人可联系且已登记自然人财产主体的工人。 */
    public static final String NAMED_LABOR_GUIDE_V3 = "role-decision-field-guide-labor-v5";
    /** 在人物本人观察中增加真实制造运营户分包。 */
    public static final String NAMED_LABOR_GUIDE_V4 = "role-decision-field-guide-labor-v6";
    /** 本人可自愿登记个人财产主体，个人计划按本帧已开立的本人账户计算。 */
    public static final String NAMED_LABOR_GUIDE_V5 = "role-decision-field-guide-labor-v7";
    /** 董事会可召集的预算议题及提案权限按具体公司投影和受理。 */
    public static final String BOARD_BUDGET_SCOPE_GUIDE_V1 = "role-decision-field-guide-labor-v8";

    /** 在冻结决定中标明媒体试刊与本人话轮授权分别使用的参数来源。 */
    public static final String MEDIA_SUBSCRIPTION_TARGET_GUIDE_V1 = "role-decision-field-guide-labor-v9";
    /** 具名雇主可公开有预算的职位，读完公告者可自愿报名并另行签约。 */
    public static final String LABOR_RECRUITMENT_GUIDE_V1 = "role-decision-field-guide-labor-v10";
    /** 居民市场角色观察中的本人盘口份额及交易决策字段约定。 */
    public static final String HOUSEHOLD_MARKET_GUIDE_V1 = "role-decision-field-guide-household-v11";

    static boolean includesLaborRecruitment(String guide) {
        return LABOR_RECRUITMENT_GUIDE_V1.equals(guide) || HOUSEHOLD_MARKET_GUIDE_V1.equals(guide);
    }

    static boolean includesMediaTargetGuide(String guide) {
        return MEDIA_SUBSCRIPTION_TARGET_GUIDE_V1.equals(guide) || includesLaborRecruitment(guide);
    }

    static boolean includesBoardBudgetScope(String guide) {
        return BOARD_BUDGET_SCOPE_GUIDE_V1.equals(guide) || includesMediaTargetGuide(guide);
    }

    static boolean includesPersonalProperty(String guide) {
        return NAMED_LABOR_GUIDE_V5.equals(guide) || includesBoardBudgetScope(guide);
    }

    static boolean includesLaborOrderFocus(String guide) {
        return NAMED_LABOR_GUIDE_V2.equals(guide) || includesEligibleLaborContacts(guide);
    }
    static boolean includesEligibleLaborContacts(String guide) {
        return NAMED_LABOR_GUIDE_V3.equals(guide) || includesOpsLabor(guide);
    }

    static boolean includesOpsLabor(String guide) {
        return NAMED_LABOR_GUIDE_V4.equals(guide) || includesPersonalProperty(guide);
    }

    static boolean includesNamedLabor(String guide) {
        return NAMED_LABOR_GUIDE_V1.equals(guide) || includesLaborOrderFocus(guide);
    }

    static boolean includesPersonalAccount(String guide) {
        return PERSONAL_ACCOUNT_GUIDE_V1.equals(guide) || includesNamedLabor(guide);
    }

    static Long toolDuration(DecisionModel.Config config, String tool) {
        if (HouseholdLife.PAY.equals(tool)) return config.actionMillisByTool().get(PersonalMarket.SUBMIT);
        if (PersonalProperty.TOOL.equals(tool)) return PersonalAccountOpening.duration(config, PersonalAccountOpening.TOOL);
        return tool.startsWith("labor.") ? NamedLabor.duration(config, tool) : PersonalAccountOpening.duration(config, tool);
    }

    /** 一次开决定的请求；字段全部由可信宿主填充，模型不可见。 */
    public record Request(String personPartyId, String actionId, String wakeReason,
                          @JsonInclude(JsonInclude.Include.NON_NULL)
                          DecisionModel.Route route,
                          @JsonInclude(JsonInclude.Include.NON_NULL) String marketObservationPolicy,
                          @JsonInclude(JsonInclude.Include.NON_NULL) String boardAttendancePolicy,
                          @JsonInclude(JsonInclude.Include.NON_NULL) String fundOfficeContextPolicy,
                          @JsonInclude(JsonInclude.Include.NON_NULL) String decisionFieldGuidePolicy) {

        /** 沿用原请求中的联系人评语说明。 */
        public Request(String personPartyId, String actionId, String wakeReason, DecisionModel.Route route,
                       String marketObservationPolicy, String boardAttendancePolicy, String fundOfficeContextPolicy) {
            this(personPartyId, actionId, wakeReason, route, marketObservationPolicy, boardAttendancePolicy, fundOfficeContextPolicy, null);
        }

        /** 已冻结请求继续使用其原来登记的基金通讯录格式。 */
        public Request(String personPartyId, String actionId, String wakeReason, DecisionModel.Route route,
                       String marketObservationPolicy, String boardAttendancePolicy) {
            this(personPartyId, actionId, wakeReason, route, marketObservationPolicy, boardAttendancePolicy, null);
        }

        /** 沿用旧档的董事会工具合同。 */
        public Request(String personPartyId, String actionId, String wakeReason, DecisionModel.Route route,
                       String marketObservationPolicy) {
            this(personPartyId, actionId, wakeReason, route, marketObservationPolicy, null);
        }

        /** 既有决定请求沿用其原始观察字段。 */
        public Request(String personPartyId, String actionId, String wakeReason, DecisionModel.Route route) {
            this(personPartyId, actionId, wakeReason, route, null);
        }

        /** 旧三参构造：没有场景路由（schema1..9）。 */
        public Request(String personPartyId, String actionId, String wakeReason) {
            this(personPartyId, actionId, wakeReason, null);
        }

        /** 校验静态字段。 */
        public Request {
            requireText(personPartyId, "人物");
            requireText(actionId, "动作标识");
            requireText(wakeReason, "唤醒原因");
            if (marketObservationPolicy != null && !MARKET_OBSERVATION_V1.equals(marketObservationPolicy)) {
                throw new IllegalArgumentException("未知证券观察版本");
            }
            if (boardAttendancePolicy != null && !BOARD_ATTENDANCE_V1.equals(boardAttendancePolicy))
                throw new IllegalArgumentException("未知董事会参与版本");
            if (fundOfficeContextPolicy != null && !FUND_OFFICE_CONTEXT_V1.equals(fundOfficeContextPolicy))
                throw new IllegalArgumentException("未知基金岗位观察版本");
            if (decisionFieldGuidePolicy != null && !DECISION_FIELD_GUIDE_V1.equals(decisionFieldGuidePolicy)
                    && !includesPersonalAccount(decisionFieldGuidePolicy))
                throw new IllegalArgumentException("未知决定字段说明版本");
        }
    }

    /** 一次派发描述：只含程序绑定字段与冻结输入，不含人物、任职或命令标识。 */
    public record Call(String runId, String actionId, String attemptId, int attemptNo,
                       long recoveryGeneration, String wakeReason, List<String> allowedTools,
                       String inputText,
                       @JsonInclude(JsonInclude.Include.NON_NULL)
                       DecisionModel.ProviderPlan plan) {

        /** 旧八参构造：没有冻结计划（schema1..9）。 */
        public Call(String runId, String actionId, String attemptId, int attemptNo,
                    long recoveryGeneration, String wakeReason, List<String> allowedTools,
                    String inputText) {
            this(runId, actionId, attemptId, attemptNo, recoveryGeneration, wakeReason,
                    allowedTools, inputText, null);
        }

        /** 冻结集合。 */
        public Call {
            requireText(runId, "运行标识");
            requireText(actionId, "动作标识");
            requireText(attemptId, "尝试标识");
            requireText(wakeReason, "唤醒原因");
            requireText(inputText, "决定输入");
            allowedTools = List.copyOf(allowedTools);
        }
    }

    /** 最早未解决屏障：时间与同刻全部动作标识（稳定排序）。 */
    public record Barrier(long timeMillis, List<String> actionIds) {

        /** 校验字段。 */
        public Barrier {
            if (timeMillis < 0) {
                throw new IllegalArgumentException("屏障时间不能为负");
            }
            actionIds = List.copyOf(actionIds);
        }
    }

    /** 本人尚未完成的业务动作摘要；不含内部任务标识。 */
    public record PendingAction(String actionId, String tool, long dueMillis, String argsJson) {
        /** 校验字段。 */
        public PendingAction {
            requireText(actionId, "动作标识");
            requireText(tool, "工具");
            requireText(argsJson, "原业务参数");
            if (dueMillis <= 0) {
                throw new IllegalArgumentException("动作到期必须为正：" + dueMillis);
            }
        }
    }

    /**
     * 工具参数合同：字段名与类型名，用于让模型知道每个工具能返回什么。
     *
     * @param tool 工具名
     * @return 有序字段列表；未知工具返回空表
     */
    public static List<String[]> toolParameters(String tool) {
        return toolParameters(tool, TOOL_CONTRACT_VERSION);
    }

    /**
     * 按工具合同版本返回参数：v3 才补充采访工具字段，旧 1–14 输入保持原样。
     *
     * @param tool 工具名
     * @param version 工具合同版本
     * @return 有序字段列表
     */
    public static List<String[]> toolParameters(String tool, String version) {
        if (tool == null) {
            return List.of();
        }
        if (TOOL_CONTRACT_VERSION_V6.equals(version)) {
            if (MediaSubscriptions.JOIN.equals(tool) || MediaSubscriptions.LEAVE.equals(tool) || MediaSubscriptions.RELEASE.equals(tool))
                return List.<String[]>of(new String[]{"target", "string"});
            if (RunManifest.PARTICIPANT_HISTORY_TOOL.equals(tool)) return List.of(new String[]{"section","interview|media|notices|messages|fund-children|publications"},
                    new String[]{"id","string (optional)"},new String[]{"before","string (optional)"});
            if (PersonalLibrarySearch.TOOL.equals(tool)) return List.<String[]>of(new String[]{"query", "string"});
            // 只声明模型可选的业务对象；actor/seat 由运行层按本人真实任职派生，不能自授
            switch (tool) {
                case "fund.subscribe", "fund.redeem" -> {
                    return List.of(new String[]{"requestId","string"}, new String[]{"amount","decimal"});
                }
                case "fund.cancel" -> { return List.<String[]>of(new String[]{"requestId","string"}); }
                case PersonalAccountOpening.TOOL, PersonalProperty.TOOL -> { return List.of(); }
                case HouseholdLife.PAY -> { return java.util.Collections.singletonList(new String[]{"offerId","string"}); }
                case LaborRecruitment.PUBLISH -> {
                    return List.of(new String[]{"postingId","string"}, new String[]{"companyPartyId","string"},
                            new String[]{"opportunityId","string"}, new String[]{"workId","string (optional)"},
                            new String[]{"grantId","string (optional)"}, new String[]{"wage","decimal"},
                            new String[]{"applyByMillis","long"});
                }
                case LaborRecruitment.APPLY -> { return List.<String[]>of(new String[]{"postingId","string"}); }
                case "labor.propose" -> {
                    return List.of(new String[]{"companyPartyId","string"}, new String[]{"offerId","string"},
                            new String[]{"workerPartyId","string"}, new String[]{"opportunityId","string"}, new String[]{"workId","string (optional)"},
                            new String[]{"wage","decimal"}, new String[]{"acceptByMillis","long"},
                            new String[]{"deliverByMillis","long"});
                }
                case "labor.accept", "labor.decline", "labor.pay" -> {
                    return List.<String[]>of(new String[]{"offerId","string"});
                }
                case NamedLabor.SUBCONTRACT -> {
                    return List.of(new String[]{"grantId","string"},new String[]{"offerId","string"},
                            new String[]{"workerPartyId","string"},new String[]{"workId","string"},new String[]{"wage","decimal"},
                            new String[]{"acceptByMillis","long"},new String[]{"deliverByMillis","long"});
                }
                case NamedLabor.APPROVE, NamedLabor.OPS_PAY -> {
                    return List.of(new String[]{"offerId","string"},new String[]{"grantId","string"});
                }
                case "labor.perform" -> {
                    return List.of(new String[]{"offerId","string"}, new String[]{"unitPrice","decimal"},
                            new String[]{"totalUnits","long"}, new String[]{"findings","string"});
                }
                case PersonalMarket.SUBMIT -> {
                    return List.of(new String[]{"accountId", "string"}, new String[]{"symbol", "string"},
                            new String[]{"side", "BUY|SELL"}, new String[]{"limitPrice", "decimal"},
                            new String[]{"quantity", "long"});
                }
                case PersonalMarket.MARKET -> {
                    return List.of(new String[]{"accountId", "string"}, new String[]{"symbol", "string"},
                            new String[]{"side", "BUY|SELL"}, new String[]{"quantity", "long"});
                }
                case PersonalMarket.CANCEL -> {
                    return List.of(new String[]{"accountId", "string"}, new String[]{"orderRef", "string"});
                }
                case RoleTradingView.TOOL_GROUP_JOIN -> {
                    return List.<String[]>of(new String[]{"groupId", "string"});
                }
                case RoleTradingView.TOOL_GROUP_INVITE -> {
                    return List.of(new String[]{"groupId", "string"},
                            new String[]{"inviteePartyId", "string"});
                }
                case RoleTradingView.TOOL_GROUP_RESPOND -> {
                    return List.of(new String[]{"inviteId", "string"},
                            new String[]{"accept", "boolean"});
                }
                case RoleTradingView.TOOL_GROUP_LEAVE -> {
                    return List.<String[]>of(new String[]{"groupId", "string"});
                }
                case RoleTradingView.TOOL_GROUP_POST -> {
                    return List.of(new String[]{"groupId", "string"},
                            new String[]{"title", "string"}, new String[]{"body", "string"},
                            new String[]{"cites", "array"});
                }
                case RoleTradingView.TOOL_GROUP_CORRECT -> {
                    return List.of(new String[]{"docId", "string"},
                            new String[]{"basedOnVersion", "long"},
                            new String[]{"title", "string"}, new String[]{"body", "string"},
                            new String[]{"cites", "array"});
                }
                case RoleTradingView.TOOL_PLATFORM_POST -> {
                    return List.of(new String[]{"title", "string"},
                            new String[]{"body", "string"}, new String[]{"cites", "array"});
                }
                case RoleTradingView.TOOL_PLATFORM_CORRECT -> {
                    return List.of(new String[]{"docId", "string"},
                            new String[]{"basedOnVersion", "long"},
                            new String[]{"title", "string"}, new String[]{"body", "string"},
                            new String[]{"cites", "array"});
                }
                case RoleTradingView.TOOL_ISSUER_DIVIDEND_CONVENE -> {
                    return List.of(new String[]{"companyPartyId","string"},new String[]{"meetingId","string"},
                            new String[]{"materialDeadline","long"},new String[]{"opensAt","long"},new String[]{"closesAt","long"});
                }
                case RoleTradingView.TOOL_ISSUER_DIVIDEND_PROPOSE -> {
                    return List.of(new String[]{"companyPartyId","string"},new String[]{"meetingId","string"},
                            new String[]{"schemeId","string"},new String[]{"perShare","string"},
                            new String[]{"recordAtMillis","long"},new String[]{"exAtMillis","long"},new String[]{"payAtMillis","long"});
                }
                case RoleTradingView.TOOL_ISSUER_DIVIDEND_AMEND -> {
                    return List.of(new String[]{"companyPartyId", "string"}, new String[]{"meetingId", "string"},
                            new String[]{"schemeId", "string"}, new String[]{"expectedVersion", "int"},
                            new String[]{"operation", "CANCEL|REPLACE"}, new String[]{"reason", "string"},
                            new String[]{"perShare", "string"}, new String[]{"recordAtMillis", "long"},
                            new String[]{"exAtMillis", "long"}, new String[]{"payAtMillis", "long"});
                }
                case RoleTradingView.TOOL_ISSUER_DIVIDEND_AUTHORIZE -> {
                    return List.of(new String[]{"companyPartyId","string"},new String[]{"meetingId","string"});
                }
                case DividendClaimDecisions.IMPAIR -> {
                    return List.of(new String[]{"claimId","string"},new String[]{"amount","string"},new String[]{"evidenceRef","string"});
                }
                case DividendClaimDecisions.RETRY -> {
                    return java.util.Collections.singletonList(new String[]{"schemeId","string"});
                }
                case RoleTradingView.TOOL_BOARD_CONVENE -> {
                    return List.of(new String[]{"companyPartyId", "string"},
                            new String[]{"meetingId", "string"},
                            new String[]{"materialDeadline", "long"},
                            new String[]{"opensAt", "long"}, new String[]{"closesAt", "long"},
                            new String[]{"topic", "string"});
                }
                case RoleTradingView.TOOL_BOARD_ATTEND -> {
                    return List.of(new String[]{"companyPartyId", "string"},
                            new String[]{"meetingId", "string"});
                }
                case RoleTradingView.TOOL_BOARD_MATERIAL -> {
                    return List.of(new String[]{"companyPartyId", "string"},
                            new String[]{"meetingId", "string"},
                            new String[]{"materialId", "string"},
                            new String[]{"sourceRef", "string"}, new String[]{"version", "long"});
                }
                case RoleTradingView.TOOL_BOARD_VOTE -> {
                    return List.of(new String[]{"companyPartyId", "string"},
                            new String[]{"meetingId", "string"},
                            new String[]{"vote", "string"});
                }
                case RoleTradingView.TOOL_BOARD_PROPOSE_BUDGET -> {
                    return List.of(new String[]{"companyPartyId", "string"},
                            new String[]{"meetingId", "string"},
                            new String[]{"lines", "array"});
                }
                case RoleTradingView.TOOL_BOARD_PROPOSE_APPOINTMENT -> {
                    return List.of(new String[]{"companyPartyId", "string"},
                            new String[]{"meetingId", "string"},
                            new String[]{"appointmentId", "string"},
                            new String[]{"personPartyId", "string"},
                            new String[]{"action", "string"},
                            new String[]{"effectiveAt", "long"}, new String[]{"endsAt", "long"});
                }
                case RoleTradingView.TOOL_BOARD_PROPOSE_WAIVER -> {
                    // 只能提出具体债权：客户账户与公司由运行层从冻结配置派生
                    return List.of(new String[]{"companyPartyId", "string"},
                            new String[]{"meetingId", "string"},
                            new String[]{"waiverId", "string"},
                            new String[]{"contractId", "string"},
                            new String[]{"amount", "decimal"},
                            new String[]{"purpose", "string"});
                }
                case RoleTradingView.TOOL_BOARD_IMPLEMENT -> {
                    return List.of(new String[]{"companyPartyId", "string"},
                            new String[]{"meetingId", "string"});
                }
                case RoleTradingView.TOOL_ENGINEERING_SIGN -> {
                    return List.of(new String[]{"companyPartyId", "string"},
                            new String[]{"contractId", "string"});
                }
                case IssuerCreditDecisions.CRISIS -> {
                    return List.of(new String[]{"bank","string"},new String[]{"kind","string"},
                            new String[]{"lineId","string|null"},new String[]{"amount","decimal|null"});
                }
                case IssuerCreditDecisions.REQUEST -> {
                    return List.of(new String[]{"bank","string"}, new String[]{"borrower","string"}, new String[]{"loanId","string"},
                            new String[]{"amount","decimal"}, new String[]{"rateU","long"}, new String[]{"tenorMs","long"}, new String[]{"purpose","string"});
                }
                case IssuerCreditDecisions.ACCEPT, IssuerCreditDecisions.APPROVE, IssuerCreditDecisions.DRAW -> {
                    return List.<String[]>of(new String[]{"loanId","string"});
                }
                case IssuerCreditDecisions.INTEREST, IssuerCreditDecisions.REPAY,
                     IssuerCreditDecisions.IMPAIR, IssuerCreditDecisions.WRITE_OFF -> {
                    return List.of(new String[]{"loanId","string"}, new String[]{"amount","decimal"});
                }
                case IssuerCreditDecisions.MOVE -> {
                    return List.of(new String[]{"bank","string"}, new String[]{"customer","string"},
                            new String[]{"sourceToken","string"}, new String[]{"payeeToken","string"}, new String[]{"amount","decimal"});
                }
                case IssuerCreditDecisions.DEPOSIT, IssuerCreditDecisions.WITHDRAW -> {
                    return List.of(new String[]{"bank","string"}, new String[]{"borrower","string"}, new String[]{"amount","decimal"});
                }
                case ResourcePrimaryEquity.TOOL -> { return List.of(new String[]{"meetingId", "string"}, new String[]{"shares", "long"}); }
                case ResourceDecisionTools.ACT, HydroDecisionTools.ACT, DigitalDecisionTools.ACT, AgedDecisionTools.ACT -> {
                    return List.of(new String[]{"action", "string"}, new String[]{"arguments", "object"});
                }
                case CompanyOperationsDecisionTools.ACT -> {
                    return List.of(new String[]{"companyId", "string"}, new String[]{"action", "string"}, new String[]{"fields", "object"});
                }
                case ResearchDecisionTools.ACT -> {
                    return List.of(new String[]{"action", "string"}, new String[]{"projectId", "string"},
                            new String[]{"stage", "string"}, new String[]{"meetingId", "string"});
                }
                case ResearchLicensing.TOOL -> {
                    return List.of(new String[]{"action", "string"}, new String[]{"projectId", "string"});
                }
                case ResearchDecisionTools.BOARD -> {
                    return List.of(new String[]{"companyPartyId", "string"},
                            new String[]{"meetingId", "string"}, new String[]{"action", "string"},
                            new String[]{"projectId", "string"}, new String[]{"evidence", "array"});
                }
                case ManufacturingDecisionTools.ACT -> {
                    return List.of(new String[]{"action", "string"}, new String[]{"businessId", "string"},
                            new String[]{"resultId", "string"}, new String[]{"quantity", "long"},
                            new String[]{"unitPrice", "decimal"}, new String[]{"promisedDeliveryAt", "long"},
                            new String[]{"period", "long"}, new String[]{"fundSource", "string"});
                }
                case RoleTradingView.TOOL_ENGINEERING_START_WORK -> {
                    return List.of(new String[]{"companyPartyId", "string"},
                            new String[]{"contractId", "string"},
                            new String[]{"workId", "string"}, new String[]{"units", "long"},
                            new String[]{"period", "long"});
                }
                case RoleTradingView.TOOL_ENGINEERING_INVOICE,
                     RoleTradingView.TOOL_ENGINEERING_TERMINATE -> {
                    return List.of(new String[]{"companyPartyId", "string"},
                            new String[]{"contractId", "string"},
                            new String[]{"reason", "string"});
                }
                case RoleTradingView.TOOL_ENGINEERING_PAY_SUPPLIER,
                     RoleTradingView.TOOL_ENGINEERING_IMPAIR,
                     RoleTradingView.TOOL_ENGINEERING_WRITE_OFF -> {
                    return List.of(new String[]{"companyPartyId", "string"},
                            new String[]{"amount", "decimal"});
                }
                case RoleTradingView.TOOL_ENGINEERING_RECOVER -> {
                    // 核销后追索：只提出请求；客户是否还款由冻结客户响应决定
                    return List.of(new String[]{"companyPartyId", "string"},
                            new String[]{"contractId", "string"},
                            new String[]{"amount", "decimal"});
                }
                case RoleTradingView.TOOL_ENGINEERING_REQUEST_ACCEPTANCE,
                     RoleTradingView.TOOL_ENGINEERING_REQUEST_PAYMENT,
                     RoleTradingView.TOOL_ENGINEERING_REQUEST_RETENTION -> {
                    // 请求只是意图：客户是否验收/付款由冻结外部计划决定
                    return List.of(new String[]{"companyPartyId", "string"},
                            new String[]{"contractId", "string"},
                            new String[]{"trancheIndex", "int"});
                }
                case RoleTradingView.TOOL_ENGINEERING_WAIVE -> {
                    return List.of(new String[]{"companyPartyId", "string"},
                            new String[]{"contractId", "string"},
                            new String[]{"amount", "decimal"},
                            new String[]{"purpose", "string"},
                            new String[]{"authorizationRef", "string"});
                }
                case RoleTradingView.TOOL_PERIODIC_PREPARE -> {
                    return List.of(new String[]{"companyPartyId", "string"},
                            new String[]{"period", "long"}, new String[]{"note", "string"});
                }
                case RoleTradingView.TOOL_PERIODIC_SCORE -> {
                    return List.of(new String[]{"companyPartyId", "string"},
                            new String[]{"period", "long"}, new String[]{"metrics", "array"},
                            new String[]{"rationale", "string"});
                }
                case RoleTradingView.TOOL_PERIODIC_APPROVE -> {
                    return List.of(new String[]{"companyPartyId", "string"},
                            new String[]{"period", "long"}, new String[]{"draftId", "string"},
                            new String[]{"draftVersion", "long"});
                }
                case RoleTradingView.TOOL_PERIODIC_AUTHORIZE -> {
                    return List.of(new String[]{"companyPartyId", "string"},
                            new String[]{"period", "long"}, new String[]{"draftId", "string"},
                            new String[]{"draftVersion", "long"},
                            new String[]{"publisherPersonId", "string"},
                            new String[]{"expiresAt", "long"});
                }
                case RoleTradingView.TOOL_PERIODIC_PUBLISH -> {
                    return List.of(new String[]{"companyPartyId", "string"},
                            new String[]{"period", "long"}, new String[]{"draftId", "string"},
                            new String[]{"draftVersion", "long"},
                            new String[]{"authorizationId", "string"});
                }
                default -> {
                }
            }
        }
        if (TOOL_CONTRACT_VERSION_V5.equals(version) || TOOL_CONTRACT_VERSION_V6.equals(version)) {
            switch (tool) {
                case RoleTradingView.TOOL_SOCIAL_SEND -> {
                    return List.of(new String[]{"toPartyId", "string"},
                            new String[]{"channel", "string"},
                            new String[]{"title", "string"}, new String[]{"body", "string"});
                }
                case RoleTradingView.TOOL_SOCIAL_BLOCK,
                     RoleTradingView.TOOL_SOCIAL_UNBLOCK -> {
                    return List.<String[]>of(new String[]{"targetPartyId", "string"});
                }
                default -> {
                }
            }
        }
        if (TOOL_CONTRACT_VERSION_V4.equals(version) || TOOL_CONTRACT_VERSION_V5.equals(version)
                || TOOL_CONTRACT_VERSION_V6.equals(version)) {
            switch (tool) {
                case RoleTradingView.TOOL_MEDIA_EVIDENCE_SHARE -> {
                    return List.of(new String[]{"rootDocId", "string"},
                            new String[]{"rootVersion", "long"},
                            new String[]{"recipientPartyId", "string"},
                            new String[]{"note", "string"});
                }
                case RoleTradingView.TOOL_MEDIA_SUBMIT -> {
                    // 别名只给根与标签：稿件与提交次数由真实投稿派生，模型不能指定
                    return List.of(new String[]{"storyId", "string"},
                            new String[]{"expectedRevision", "int"},
                            new String[]{"title", "string"}, new String[]{"body", "string"},
                            new String[]{"publicSourceDescription", "string"},
                            new String[]{"evidence", "array"}, new String[]{"aliases", "array"});
                }
                default -> {
                }
            }
        }
        if (TOOL_CONTRACT_VERSION_V3.equals(version) || TOOL_CONTRACT_VERSION_V4.equals(version)
                || TOOL_CONTRACT_VERSION_V5.equals(version)
                || TOOL_CONTRACT_VERSION_V6.equals(version)) {
            switch (tool) {
                case OnsiteVisit.TOOL -> {
                    return List.of(new String[]{"requestId","string"},new String[]{"action","string"});
                }
                case RoleTradingView.TOOL_INTERVIEW_INVITE -> {
                    return List.of(new String[]{"requestClientId", "string"},
                            new String[]{"toPartyId", "string"}, new String[]{"topic", "string"},
                            new String[]{"windowStartMillis", "long"},
                            new String[]{"windowEndMillis", "long"},
                            new String[]{"durationMillis", "long"});
                }
                case RoleTradingView.TOOL_INTERVIEW_RESPOND -> {
                    return List.of(new String[]{"requestId", "string"},
                            new String[]{"accept", "boolean"}, new String[]{"startMillis", "long"});
                }
                case RoleTradingView.TOOL_INTERVIEW_CANCEL,
                     RoleTradingView.TOOL_INTERVIEW_END -> {
                    return List.<String[]>of(new String[]{"requestId", "string"});
                }
                case RoleTradingView.TOOL_INTERVIEW_SPEAK -> {
                    return List.of(new String[]{"requestId", "string"},
                            new String[]{"title", "string"}, new String[]{"body", "string"},
                            new String[]{"readDurationMillis", "long"});
                }
                default -> {
                }
            }
        }
        return toolParametersV1(tool);
    }

    private static List<String[]> toolParametersV1(String tool) {
        return switch (tool) {
            case RoleTradingView.TOOL_READING_START -> List.of(
                    new String[]{"docId", "string"}, new String[]{"version", "long"});
            case RoleTradingView.TOOL_READING_CANCEL -> List.of(
                    new String[]{"docId", "string"}, new String[]{"version", "long"},
                    new String[]{"index", "long"});
            case RoleTradingView.TOOL_RESEARCH_SUBMIT -> List.of(
                    new String[]{"researchId", "string"},
                    new String[]{"organizationPartyId", "string"},
                    new String[]{"productOwnerId", "string"}, new String[]{"symbol", "string"},
                    new String[]{"docId", "string"}, new String[]{"title", "string"},
                    new String[]{"body", "string"}, new String[]{"citations", "array"});
            case RoleTradingView.TOOL_TARGET_SET -> List.of(
                    new String[]{"targetId", "string"}, new String[]{"expectedVersion", "int"},
                    new String[]{"organizationPartyId", "string"},
                    new String[]{"productOwnerId", "string"},
                    new String[]{"accountId", "string"}, new String[]{"symbol", "string"},
                    new String[]{"absoluteTargetQuantity", "long"},
                    new String[]{"priceLimit", "decimal"}, new String[]{"deadlineMillis", "long"},
                    new String[]{"sourceResearchId", "string"});
            case RoleTradingView.TOOL_TARGET_REVIEW -> List.of(
                    new String[]{"targetId", "string"}, new String[]{"expectedVersion", "int"},
                    new String[]{"approved", "boolean"},
                    new String[]{"maxTotalQuantity", "long"},
                    new String[]{"maxChildQuantity", "long"},
                    new String[]{"priceLimit", "decimal"},
                    new String[]{"validUntilMillis", "long"}, new String[]{"reason", "string"});
            case RoleTradingView.TOOL_TARGET_HALT -> List.of(
                    new String[]{"haltId", "string"}, new String[]{"targetId", "string"},
                    new String[]{"expectedVersion", "int"}, new String[]{"untilMillis", "long"},
                    new String[]{"reason", "string"});
            case RoleTradingView.TOOL_TARGET_CONFIRM -> List.of(
                    new String[]{"targetId", "string"}, new String[]{"expectedVersion", "int"},
                    new String[]{"riskRevision", "int"});
            case RoleTradingView.TOOL_TARGET_CANCEL -> List.of(
                    new String[]{"targetId", "string"}, new String[]{"expectedVersion", "int"});
            case RoleTradingView.TOOL_CHILD_SUBMIT -> List.of(
                    new String[]{"parentId", "string"}, new String[]{"parentVersion", "int"},
                    new String[]{"riskRevision", "int"}, new String[]{"childId", "string"},
                    new String[]{"quantity", "long"}, new String[]{"limitPrice", "decimal"});
            case RoleTradingView.TOOL_CHILD_CANCEL -> List.of(
                    new String[]{"parentId", "string"}, new String[]{"childId", "string"});
            case RoleTradingView.TOOL_BELIEF_ASSERT -> List.of(
                    new String[]{"beliefId", "string"}, new String[]{"companyId", "string"},
                    new String[]{"comparator", "string"}, new String[]{"threshold", "long"},
                    new String[]{"targetAsOfMillis", "long"},
                    new String[]{"adoptedClaimId", "string|null"},
                    new String[]{"evidence", "array"}, new String[]{"rationale", "string|null"});
            case RoleTradingView.TOOL_FORECAST_PUBLISH -> List.of(
                    new String[]{"claimId", "string"}, new String[]{"docId", "string"},
                    new String[]{"title", "string"}, new String[]{"body", "string"},
                    new String[]{"publicSourceDescription", "string"},
                    new String[]{"readDurationMillis", "long"}, new String[]{"companyId", "string"},
                    new String[]{"comparator", "string"}, new String[]{"threshold", "long"},
                    new String[]{"targetAsOfMillis", "long"});
            case RoleTradingView.TOOL_COMPANY_REPORT_ORDERS -> List.of(
                    new String[]{"companyId", "string"}, new String[]{"asOfMillis", "long"});
            case RoleTradingView.TOOL_MEDIA_PROPOSE -> List.of(
                    new String[]{"storyId", "string"}, new String[]{"template", "string"},
                    new String[]{"topic", "string"});
            case RoleTradingView.TOOL_MEDIA_SUBMIT -> List.of(
                    new String[]{"storyId", "string"}, new String[]{"expectedRevision", "int"},
                    new String[]{"title", "string"}, new String[]{"body", "string"},
                    new String[]{"publicSourceDescription", "string"},
                    new String[]{"evidence", "array"});
            case RoleTradingView.TOOL_MEDIA_REVIEW -> List.of(
                    new String[]{"storyId", "string"}, new String[]{"expectedRevision", "int"},
                    new String[]{"approve", "boolean"}, new String[]{"note", "string"});
            case RoleTradingView.TOOL_MEDIA_WITHDRAW -> List.of(new String[]{"storyId", "string"},
                    new String[]{"expectedPublicVersion", "long"}, new String[]{"publicReason", "string"});
            case RoleTradingView.TOOL_MEDIA_PUBLISH -> List.of(
                    new String[]{"storyId", "string"}, new String[]{"expectedRevision", "int"});
            case RoleTradingView.TOOL_MEDIA_CORRECTION -> List.of(
                    new String[]{"storyId", "string"}, new String[]{"expectedRevision", "int"});
            case RoleTradingView.TOOL_MEDIA_CANCEL -> List.of();
            case DecisionModel.TOOL_WAIT -> List.of();
            default -> List.of();
        };
    }

    /** 决定打开时冻结的人物与观察任职。 */
    public record Binding(String actionId, String personPartyId, String wakeReason,
                          Map<String, String> appointments,
                          @JsonInclude(JsonInclude.Include.NON_NULL) String marketObservationPolicy,
                          @JsonInclude(JsonInclude.Include.NON_NULL) String boardAttendancePolicy,
                          @JsonInclude(JsonInclude.Include.NON_NULL) String fundOfficeContextPolicy,
                          @JsonInclude(JsonInclude.Include.NON_NULL) String decisionFieldGuidePolicy) {

        /** 旧账沿用决定打开时的联系人评语说明。 */
        public Binding(String actionId, String personPartyId, String wakeReason, Map<String, String> appointments,
                       String marketObservationPolicy, String boardAttendancePolicy, String fundOfficeContextPolicy) {
            this(actionId, personPartyId, wakeReason, appointments, marketObservationPolicy, boardAttendancePolicy, fundOfficeContextPolicy, null);
        }

        /** 旧账重开时使用当时的基金观察版本。 */
        public Binding(String actionId, String personPartyId, String wakeReason, Map<String, String> appointments,
                       String marketObservationPolicy, String boardAttendancePolicy) {
            this(actionId, personPartyId, wakeReason, appointments, marketObservationPolicy, boardAttendancePolicy, null);
        }

        /** 沿用已持久化的旧工具合同和证券观察版本。 */
        public Binding(String actionId, String personPartyId, String wakeReason, Map<String, String> appointments,
                       String marketObservationPolicy) {
            this(actionId, personPartyId, wakeReason, appointments, marketObservationPolicy, null);
        }

        /** 旧记录按其原有任职与观察内容恢复。 */
        public Binding(String actionId, String personPartyId, String wakeReason, Map<String, String> appointments) {
            this(actionId, personPartyId, wakeReason, appointments, null);
        }

        /** 校验字段并冻结映射。 */
        public Binding {
            requireText(actionId, "动作标识");
            requireText(personPartyId, "人物");
            requireText(wakeReason, "唤醒原因");
            appointments = Collections.unmodifiableMap(new TreeMap<>(
                    appointments == null ? Map.of() : appointments));
        }

        /** @return 组织 → 任职标识（不可变，已排序） */
        @Override
        public Map<String, String> appointments() {
            return appointments;
        }
    }

    /** 已记录业务意图对应的内部任务引用。 */
    public record ActionRef(String actionId, String taskId, String tool, long dueMillis) {

        /** 校验字段。 */
        public ActionRef {
            requireText(actionId, "动作标识");
            requireText(taskId, "任务标识");
            requireText(tool, "工具");
            if (dueMillis <= 0) {
                throw new IllegalArgumentException("动作到期必须为正：" + dueMillis);
            }
        }
    }

    /**
     * 一次已持久派发的授权事实：先于网络返回、永不删除，重启后仍阻止同一尝试再次授权。
     *
     * @param attemptId              尝试标识（同时是索引键）
     * @param actionId               动作标识
     * @param attemptNo              尝试序号
     * @param recoveryGeneration     恢复代次
     * @param planDigest             冻结计划的稳定序列化摘要
     * @param inputDigest            冻结输入摘要
     * @param dispatchPosition       授权批次的已确认提交位置
     * @param dispatchTimeMillis     授权批次的世界时间
     * @param authorizedAtEpochMillis 宿主许可墙钟（只是审计点，不是提供方物理起点）
     */
    public record Dispatch(String attemptId, String actionId, int attemptNo,
                           long recoveryGeneration, String planDigest, String inputDigest,
                           long dispatchPosition, long dispatchTimeMillis,
                           long authorizedAtEpochMillis,
                           @JsonInclude(JsonInclude.Include.NON_NULL) String businessReject) {

        private static final java.util.regex.Pattern DIGEST =
                java.util.regex.Pattern.compile("[0-9a-f]{64}");

        /**
         * 旧九参构造：没有业务拒绝（schema1–16 的 JSON 形状逐字不变）。
         */
        public Dispatch(String attemptId, String actionId, int attemptNo,
                        long recoveryGeneration, String planDigest, String inputDigest,
                        long dispatchPosition, long dispatchTimeMillis,
                        long authorizedAtEpochMillis) {
            this(attemptId, actionId, attemptNo, recoveryGeneration, planDigest, inputDigest,
                    dispatchPosition, dispatchTimeMillis, authorizedAtEpochMillis, null);
        }

        /** 校验身份、序号、位置时间与 64 位小写十六进制摘要。 */
        public Dispatch {
            requireText(attemptId, "尝试标识");
            requireText(actionId, "动作标识");
            if (attemptNo < 1) {
                throw new IllegalArgumentException("派发尝试序号从 1 开始：" + attemptNo);
            }
            if (recoveryGeneration < 1) {
                throw new IllegalArgumentException("派发恢复代次从 1 开始：" + recoveryGeneration);
            }
            if (planDigest == null || !DIGEST.matcher(planDigest).matches()) {
                throw new IllegalArgumentException("计划摘要必须是 64 位小写十六进制");
            }
            if (inputDigest == null || !DIGEST.matcher(inputDigest).matches()) {
                throw new IllegalArgumentException("输入摘要必须是 64 位小写十六进制");
            }
            if (dispatchPosition < 1) {
                throw new IllegalArgumentException("派发提交位置必须为正：" + dispatchPosition);
            }
            if (dispatchTimeMillis < 0 || authorizedAtEpochMillis < 0) {
                throw new IllegalArgumentException("派发时间不能为负");
            }
        }
    }

    /** 旧代次或重复回执的只读归档；不参与预算结算。 */
    public record Archive(String actionId, String attemptId, int attemptNo, long generation,
                          String body, DecisionModel.Usage usage, String usageSource,
                          String verdict, String reason) {
        /** 校验身份字段。 */
        public Archive {
            requireText(actionId, "动作标识");
            requireText(attemptId, "尝试标识");
            if (attemptNo < 1 || generation < 1) {
                throw new IllegalArgumentException("归档身份必须从 1 开始");
            }
            body = body == null ? "" : body;
            usageSource = usageSource == null ? "" : usageSource;
            verdict = verdict == null ? "" : verdict;
            reason = reason == null ? "" : reason;
        }

        /**
         * 身份是否相同（不含结算结果）。
         *
         * @param other 另一条归档
         * @return 身份字段全等返回 true
         */
        public boolean sameKey(Archive other) {
            return other != null && actionId.equals(other.actionId)
                    && attemptId.equals(other.attemptId) && attemptNo == other.attemptNo
                    && generation == other.generation;
        }
    }

    private static String money(BigDecimal value) {
        return value == null ? null : value.setScale(2, RoundingMode.UNNECESSARY).toPlainString();
    }

    private static <T> List<T> sorted(List<T> items, java.util.function.Function<T, String> key) {
        List<T> copy = new ArrayList<>(items);
        copy.sort((left, right) -> key.apply(left).compareTo(key.apply(right)));
        return copy;
    }

    /** 持仓排序键：账户 + 代码。 */
    private static String holdingKey(RoleView.Holding holding) {
        return holding.accountId() + "#" + holding.symbol();
    }

    private static void requireText(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + "不能为空");
        }
    }

    /** 供恢复期复核使用的动作任务 JSON 重组键。 */
    static Map<String, String> sortedAppointments(Map<String, String> appointments) {
        return new LinkedHashMap<>(new TreeMap<>(appointments));
    }
}
