package edu.cufe.auction.world;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;

/**
 * 世界人物决定的不可变纯核：冻结观察输入、提交屏障、尝试身份、预算预留与结算。
 *
 * <p>本类只做纯计算，不做 I/O、不持有线程或队列、不写日志，也不持有任何钱股。经济效果由运行桥
 * 在同一已确认批次内交给人物会话和原世界账；本类产出的只是候选状态与可分类结果。</p>
 *
 * <p><b>时间口径</b>：决定点由调用方按世界时点给出；提交屏障等于决定点加按唤醒原因冻结的思考耗时，
 * 严格晚于决定点。动作耗时由工具合同决定，故动作到期等于屏障加工具耗时，与模型输出无关。任何加法
 * 溢出都拒绝，不回绕。</p>
 *
 * <p><b>预算口径</b>：每次尝试先按冻结的单次上限预留，取得回执后按声明用量结算，差额自动释放。
 * 未知用量的失败按预留保守结算一次；实验费用与人物资产完全分开，当前 scripted 提供方费用恒 0.00 元。</p>
 *
 * <p><b>恢复口径</b>：尝试绑定运行、动作、尝试与恢复代次。重开后必须先 {@link #beginSession} 才能派发或
 * 接受结果；旧代次未消费的尝试只能由可信宿主调用 {@link #resumeDecision} 保守结算并按原输入重试，
 * 旧回执本身不能触发重试。已记录决定不再重问。</p>
 */
public final class DecisionModel {

    /** 本单唯一启用的提供方种类。 */
    public static final String PROVIDER_SCRIPTED = "SCRIPTED";
    /** 真实 HTTP 提供方种类；只有新 profile 才允许。 */
    public static final String PROVIDER_DEEPSEEK_HTTP = "DEEPSEEK_HTTP";

    /** 费用状态：只有 UNKNOWN 一种，缺失表示旧“已知费用”语义。 */
    public enum CostStatus {
        /** 真实费用未知，绝不等于 0.00。 */
        UNKNOWN
    }

    /** 配置档案：旧档案没有该字段（null）。 */
    public enum Profile {
        /** 真实模型 live 运行；费用未知，只按 token 预算。 */
        LIVE_HTTP_V1
    }
    /** 唯一不排业务动作的内建工具。 */
    public static final String TOOL_WAIT = "role.wait";

    /** 五个稳定场景标识；与 Web 现有场景范围一致，世界层不得 import Web。 */
    public static final List<String> SCENE_IDS =
            List.of("governance", "research", "trading", "media", "evaluation");
    /** 五个提供方槽位标识，只引用 key 编号，不携带任何凭据。 */
    public static final List<String> SLOT_IDS =
            List.of("key-1", "key-2", "key-3", "key-4", "key-5");
    /** 本单允许冻结的模型标识。 */
    public static final List<String> ROUTE_MODELS =
            List.of("deepseek-flash", "deepseek-v4-pro");

    /** 固定估算版本：输入预留 = 冻结输入的 UTF-8 字节数 + 1024 个 token 的本地余量。 */
    public static final String ESTIMATE_VERSION = "utf8-plus-1024-v1";
    /** 本地估算余量；只是本地假设，不是提供方账单上限，实际超额仍按回执冻结。 */
    public static final long ESTIMATE_MARGIN_TOKENS = 1024L;
    /** 单次冻结输入允许的最大 UTF-8 字节数。 */
    public static final long MAX_INPUT_BYTES = 60_000L;

    /** 标记新十公司档人物可使用较长的个人材料；既有计划没有该字段。 */
    public static final String EXTENDED_ROLE_INPUT = "131072-chars-262144-utf8-v1";
    /** 新档可发送的最大 UTF-16 代码单元数，与 String.length 的检查一致。 */
    public static final int EXTENDED_INPUT_CHARS = 131_072;
    /** 新档角色观察原文的 UTF-8 上限，HTTP 封装另计。 */
    public static final int EXTENDED_INPUT_BYTES = 262_144;

    /** 返回冻结输入政策允许的 UTF-8 字节数，未知政策拒绝。 */
    public static long inputByteLimit(String policy) {
        if (policy == null) return MAX_INPUT_BYTES;
        if (EXTENDED_ROLE_INPUT.equals(policy)) return EXTENDED_INPUT_BYTES;
        throw new IllegalArgumentException("未知人物输入政策");
    }

    /** 当前 session 未开启。 */
    public static final String REASON_SESSION_NOT_OPEN = "SESSION_NOT_OPEN";
    /** session 已开启。 */
    public static final String REASON_SESSION_ALREADY_OPEN = "SESSION_ALREADY_OPEN";
    /** 回执或请求不属于本次运行。 */
    public static final String REASON_RUN_MISMATCH = "RUN_MISMATCH";
    /** 同一动作标识对应不同冻结输入。 */
    public static final String REASON_ACTION_ID_CONFLICT = "ACTION_ID_CONFLICT";
    /** 唤醒原因没有冻结的思考耗时。 */
    public static final String REASON_UNKNOWN_WAKE_REASON = "UNKNOWN_WAKE_REASON";
    /** 观察截止晚于已确认位置或时点。 */
    public static final String REASON_FUTURE_OBSERVATION = "FUTURE_OBSERVATION";
    /** 输入超过冻结上限。 */
    public static final String REASON_INPUT_TOO_LARGE = "INPUT_TOO_LARGE";
    /** 回执超过冻结上限。 */
    public static final String REASON_REPLY_TOO_LARGE = "REPLY_TOO_LARGE";
    /** 工具不在冻结动作耗时合同内。 */
    public static final String REASON_UNKNOWN_TOOL = "UNKNOWN_TOOL";
    /** 时间加法溢出。 */
    public static final String REASON_TIME_OVERFLOW = "TIME_OVERFLOW";
    /** 预算不足，未发起调用。 */
    public static final String REASON_BUDGET_EXHAUSTED = "BUDGET_EXHAUSTED";
    /** 已消费的尝试身份被不同正文或用量复用。 */
    public static final String REASON_IDENTITY_REUSE = "IDENTITY_REUSE";
    /** 决定已记录。 */
    public static final String REASON_ALREADY_RECORDED = "ALREADY_RECORDED";
    /** 决定已过期。 */
    public static final String REASON_ALREADY_EXPIRED = "ALREADY_EXPIRED";
    /** 尝试已结算。 */
    public static final String REASON_ALREADY_SETTLED = "ALREADY_SETTLED";
    /** 最后未结算尝试不属于旧代次。 */
    public static final String REASON_NOT_STALE = "NOT_STALE";
    /** 回执声明的代次与尝试不一致。 */
    public static final String REASON_GENERATION_MISMATCH = "GENERATION_MISMATCH";
    /** 提供方声明的用量超过预留。 */
    public static final String REASON_USAGE_EXCEEDS_RESERVATION = "USAGE_EXCEEDS_RESERVATION";
    /** 提供方声明的调用次数不是 1。 */
    public static final String REASON_USAGE_ATTEMPTS_INVALID = "USAGE_ATTEMPTS_INVALID";
    /** 提供方声明的费用不是 0.00。 */
    public static final String REASON_USAGE_COST_INVALID = "USAGE_COST_INVALID";
    /** 未知用量按预留保守结算。 */
    public static final String REASON_UNKNOWN_USAGE = "UNKNOWN_USAGE";
    /** 重试预算不足。 */
    public static final String REASON_NO_RETRY_BUDGET = "NO_RETRY_BUDGET";
    /** 回执外壳不是允许的 JSON 对象。 */
    public static final String REASON_BAD_REPLY_SHELL = "BAD_REPLY_SHELL";
    /** 观望回执携带参数。 */
    public static final String REASON_WAIT_WITH_ARGS = "WAIT_WITH_ARGS";

    /** 静态工具参数（DTO）校验失败：属技术失败，不是观望。 */
    public static final String REASON_TOOL_ARGS_INVALID = "TOOL_ARGS_INVALID";

    /** 旧 scripted 档案不能携带提供方计划。 */
    public static final String REASON_PLAN_NOT_ALLOWED = "PLAN_NOT_ALLOWED";
    /** 计划预留超过冻结的单次输入或输出上限。 */
    public static final String REASON_PLAN_EXCEEDS_PER_CALL = "PLAN_EXCEEDS_PER_CALL";
    /** 新计划的 revision 低于已观察到的最高 revision。 */
    public static final String REASON_ROUTE_REVISION_STALE = "ROUTE_REVISION_STALE";
    /** 同一 revision 与场景被绑到不同 Route。 */
    public static final String REASON_ROUTE_CONFLICT = "ROUTE_CONFLICT";

    private static final ObjectMapper MAPPER = new ObjectMapper()
            .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT);
    private static final String ATTEMPT_PREFIX = "ATT-";
    private static final String DIGEST_DOMAIN = "decision-input-v1";

    private DecisionModel() {
    }

    /** 决定的状态；到期与预算耗尽都落 {@link #EXPIRED}。 */
    public enum Status {
        /** 尚未取得可用回执，可以继续尝试。 */
        OPEN,
        /** 已记录决定；WAIT 不再排动作，INTENT 排一次业务动作。 */
        RECORDED,
        /** 不再产生尝试（重试用尽、技术失败或预算耗尽）。 */
        EXPIRED
    }

    /** 决定的分类结果。 */
    public enum Outcome {
        /** 尚无回执。 */
        NONE,
        /** 模型明确观望。 */
        WAIT,
        /** 模型给出可排程的业务意图。 */
        INTENT,
        /** 技术失败：外壳、工具、用量、超时或溢出。 */
        TECHNICAL_FAILED,
        /** 预算不足，未发起调用。 */
        BUDGET_EXHAUSTED
    }

    /** 纯核对外裁决。 */
    public enum Verdict {
        /** 已产生候选状态。 */
        ACCEPTED,
        /** 同一请求或同一回执重复，状态不变。 */
        DUPLICATE,
        /** 旧代次未消费的尝试，只归档不结算。 */
        STALE_GENERATION,
        /** 未知动作或尝试。 */
        UNKNOWN,
        /** 静态或状态冲突拒绝。 */
        REJECTED,
        /** 预算不足，未发起调用。 */
        BUDGET_EXHAUSTED
    }

    /** 用量与费用；费用单位元，固定两位小数。 */
    public record Usage(long attempts, long inputTokens, long outputTokens, BigDecimal cost,
                        @JsonInclude(JsonInclude.Include.NON_NULL) CostStatus costStatus) {

        /** 校验计数非负、费用（已知时）两位非负，并拒绝费用状态混用。 */
        public Usage {
            if (attempts < 0 || inputTokens < 0 || outputTokens < 0) {
                throw new IllegalArgumentException("用量不能为负：" + attempts + "/" + inputTokens
                        + "/" + outputTokens);
            }
            if (cost != null) {
                if (cost.signum() < 0) {
                    throw new IllegalArgumentException("费用不能为负：" + cost);
                }
                try {
                    cost = cost.setScale(2, RoundingMode.UNNECESSARY);
                } catch (ArithmeticException notTwoDecimals) {
                    throw new IllegalArgumentException("费用必须精确到分：" + cost, notTwoDecimals);
                }
            }
            if (costStatus == CostStatus.UNKNOWN) {
                if (cost != null) {
                    throw new IllegalArgumentException("未知费用不能同时携带金额");
                }
            } else if (cost == null) {
                throw new IllegalArgumentException("费用为 null 时必须显式标记 UNKNOWN");
            }
        }

        /** 旧四参构造：费用必须已知（拒绝 null），状态缺省。 */
        public Usage(long attempts, long inputTokens, long outputTokens, BigDecimal cost) {
            this(attempts, inputTokens, outputTokens,
                    Objects.requireNonNull(cost, "费用"), null);
        }

        /** @return 是否已知费用（未知不等于免费） */
        public boolean costKnown() {
            return cost != null;
        }

        /** @return 与实际次数一致、费用未知的用量 */
        public static Usage unknownCost(long attempts, long inputTokens, long outputTokens) {
            return new Usage(attempts, inputTokens, outputTokens, null, CostStatus.UNKNOWN);
        }

        /**
         * 逐项相加；任一侧费用未知则结果未知（未知吸收已知，不会洗成 0）。
         *
         * @param other 另一份用量
         * @return 相加结果
         */
        public Usage plus(Usage other) {
            BigDecimal sum = cost == null || other.cost == null ? null : cost.add(other.cost);
            return new Usage(Math.addExact(attempts, other.attempts),
                    Math.addExact(inputTokens, other.inputTokens),
                    Math.addExact(outputTokens, other.outputTokens), sum,
                    sum == null ? CostStatus.UNKNOWN : null);
        }

        /**
         * 逐项相减；先检查计数，费用未知时结果未知，已知费用仍做非负检查。
         *
         * @param other 被减去的用量
         * @return 差额
         */
        public Usage minus(Usage other) {
            if (attempts < other.attempts || inputTokens < other.inputTokens
                    || outputTokens < other.outputTokens) {
                throw new IllegalArgumentException("用量差额为负");
            }
            BigDecimal difference;
            if (cost == null || other.cost == null) {
                difference = null;
            } else {
                difference = cost.subtract(other.cost);
                if (difference.signum() < 0) {
                    throw new IllegalArgumentException("费用差额为负");
                }
            }
            return new Usage(attempts - other.attempts, inputTokens - other.inputTokens,
                    outputTokens - other.outputTokens, difference,
                    difference == null ? CostStatus.UNKNOWN : null);
        }

        /**
         * 旧预算比较：四项都要够；任一侧费用未知返回 false（未知不能被当成免费通过）。
         *
         * @param other 已用量
         * @return 是否覆盖
         */
        public boolean covers(Usage other) {
            if (attempts < other.attempts || inputTokens < other.inputTokens
                    || outputTokens < other.outputTokens) {
                return false;
            }
            if (cost == null || other.cost == null) {
                return false;
            }
            return cost.compareTo(other.cost) >= 0;
        }

        /** @return 零用量，费用已知 0.00（旧语义） */
        public static Usage zero() {
            return new Usage(0, 0, 0, new BigDecimal("0.00"));
        }
    }

    /**
     * 一次场景路由：冻结场景、槽位、模型、配置版本与预算上限，只含非秘密字段。
     *
     * @param sceneId         五个稳定场景之一
     * @param slotId          提供方槽位 {@code key-1}..{@code key-5}
     * @param model           模型标识
     * @param revision        配置版本，非负
     * @param maxCalls        场景累计调用上限 1..100
     * @param maxTotalTokens  场景输入加输出的 token 总上限 256..1000000
     * @param maxOutputTokens 单次输出预留 128..8192，且不超过总上限
     * @param maxConcurrency  派发并发上限 1..4，且不超过调用上限
     * @param providerPolicy  空值保留关闭思考；deepseek-thinking-high-v1 显式启用思考
     * @param budgetPolicy    空值保留旧上限；lifecycle-v1 显式启用有限跨期预算
     */
    public record Route(String sceneId, String slotId, String model, long revision,
                        int maxCalls, long maxTotalTokens, int maxOutputTokens,
                        int maxConcurrency,
                        @JsonInclude(JsonInclude.Include.NON_NULL) String budgetPolicy,
                        @JsonInclude(JsonInclude.Include.NON_NULL) String providerPolicy) {

        /** 仅用于明确启用长期实验的开局。实际决定和费用仍逐次记账。 */
        public static final String LONG_HORIZON = "long-horizon-v1";

        /** 各版本可配置的调用数上界。单个实验批次有自己的派发上限。 */
        public static int callCeiling(String policy) {
            return LONG_HORIZON.equals(policy) ? Integer.MAX_VALUE : policy == null ? 100 : 5000;
        }

        /** 返回前后端均可精确表示的累计 token 上界。 */
        public static long tokenCeiling(String policy) {
            return LONG_HORIZON.equals(policy) ? 9_007_199_254_740_991L : policy == null ? 1_000_000L : 100_000_000L;
        }

        /** 旧路由保留原有预算边界与序列化形态。 */
        public Route(String sceneId, String slotId, String model, long revision,
                     int maxCalls, long maxTotalTokens, int maxOutputTokens, int maxConcurrency) {
            this(sceneId, slotId, model, revision, maxCalls, maxTotalTokens, maxOutputTokens,
                    maxConcurrency, null);
        }

        /** 旧九参路由保留关闭思考策略。 */
        public Route(String sceneId, String slotId, String model, long revision,
                     int maxCalls, long maxTotalTokens, int maxOutputTokens, int maxConcurrency,
                     String budgetPolicy) {
            this(sceneId, slotId, model, revision, maxCalls, maxTotalTokens, maxOutputTokens,
                    maxConcurrency, budgetPolicy, null);
        }

        /** 校验场景、槽位、模型与各项范围。 */
        public Route {
            if (!SCENE_IDS.contains(sceneId)) {
                throw new IllegalArgumentException("未知场景：" + sceneId);
            }
            if (!SLOT_IDS.contains(slotId)) {
                throw new IllegalArgumentException("未知槽位：" + slotId);
            }
            if (!ROUTE_MODELS.contains(model)) {
                throw new IllegalArgumentException("未知模型：" + model);
            }
            if (revision < 0) {
                throw new IllegalArgumentException("路由版本不能为负：" + revision);
            }
            if (providerPolicy != null && !"deepseek-thinking-high-v1".equals(providerPolicy)) {
                throw new IllegalArgumentException("未知提供方策略");
            }
            if (budgetPolicy != null && !"lifecycle-v1".equals(budgetPolicy) && !LONG_HORIZON.equals(budgetPolicy)) {
                throw new IllegalArgumentException("未知预算策略");
            }
            if (maxCalls < 1 || maxCalls > callCeiling(budgetPolicy)) {
                throw new IllegalArgumentException("场景调用上限超出预算策略范围：" + maxCalls);
            }
            if (maxTotalTokens < 256 || maxTotalTokens > tokenCeiling(budgetPolicy)) {
                throw new IllegalArgumentException("场景 token 总上限超出预算策略范围："
                        + maxTotalTokens);
            }
            if (maxOutputTokens < 128 || maxOutputTokens > 8_192) {
                throw new IllegalArgumentException("单次输出上限必须是 128..8192：" + maxOutputTokens);
            }
            if (maxOutputTokens > maxTotalTokens) {
                throw new IllegalArgumentException("单次输出上限不能超过场景 token 总上限");
            }
            if (maxConcurrency < 1 || maxConcurrency > 4) {
                throw new IllegalArgumentException("并发上限必须是 1..4：" + maxConcurrency);
            }
            if (maxConcurrency > maxCalls) {
                throw new IllegalArgumentException("并发上限不能超过场景调用上限");
            }
        }
    }

    /**
     * 冻结一次决定的提供方计划：路由与冻结输入的 UTF-8 字节数。
     *
     * <p>输入预留 = {@code inputBytes + 1024}，输出预留 = 路由单次输出上限，尝试次数 1；
     * 1024 只是本地估算余量，不是官方账单上限。费用一律未知。</p>
     *
     * @param route      本次决定冻结的路由
     * @param inputBytes 冻结输入的 UTF-8 字节数，上限由冻结输入政策决定
     * @param inputPolicy 本次输入政策，旧档为空
     */
    public record ProviderPlan(Route route, long inputBytes, @JsonInclude(JsonInclude.Include.NON_NULL) String inputPolicy) {

        /** 既有提供方计划保留原 60000 字节边界。 */
        public ProviderPlan(Route route, long inputBytes) { this(route, inputBytes, null); }

        /** 校验路由存在与输入字节范围；与输入正文的一致性由 OpenRequest 与决定核。 */
        public ProviderPlan {
            Objects.requireNonNull(route, "路由");
            long limit = inputByteLimit(inputPolicy);
            if (inputBytes < 1 || inputBytes > limit) {
                throw new IllegalArgumentException("输入字节必须在 1.." + limit
                        + "：" + inputBytes);
            }
        }

        /** @return 输入预留 token 数（字节数加本地估算余量） */
        public long reservedInputTokens() {
            return Math.addExact(inputBytes, ESTIMATE_MARGIN_TOKENS);
        }
    }

    /** 冻结的运行限制。 */
    public record Limits(int maxAttemptsPerDecision, long maxInputChars, long maxReplyChars,
                         long perCallInputTokens, long perCallOutputTokens, int queueCapacity,
                         int maxInFlight, long wallTimeoutMillis,
                         @JsonInclude(JsonInclude.Include.NON_NULL) String inputPolicy) {

        /** 历史配置没有扩展输入政策，沿用原有序列化与限制。 */
        public Limits(int maxAttemptsPerDecision, long maxInputChars, long maxReplyChars, long perCallInputTokens,
                      long perCallOutputTokens, int queueCapacity, int maxInFlight, long wallTimeoutMillis) {
            this(maxAttemptsPerDecision, maxInputChars, maxReplyChars, perCallInputTokens, perCallOutputTokens,
                    queueCapacity, maxInFlight, wallTimeoutMillis, null);
        }

        /** 校验限制为正或非负。 */
        public Limits {
            long bytes = inputByteLimit(inputPolicy);
            if (inputPolicy != null && (maxInputChars != EXTENDED_INPUT_CHARS
                    || perCallInputTokens != bytes + ESTIMATE_MARGIN_TOKENS)) {
                throw new IllegalArgumentException("扩展输入的字符上限或逐次预留不符合冻结政策");
            }
            if (maxAttemptsPerDecision < 1) {
                throw new IllegalArgumentException("每次决定至少允许一次尝试");
            }
            if (maxInputChars < 1 || maxReplyChars < 1) {
                throw new IllegalArgumentException("输入与回执上限必须为正");
            }
            if (perCallInputTokens < 0 || perCallOutputTokens < 0) {
                throw new IllegalArgumentException("单次 token 上限不能为负");
            }
            if (queueCapacity < 1 || maxInFlight < 1 || wallTimeoutMillis < 1) {
                throw new IllegalArgumentException("队列、并发与墙钟超时必须为正");
            }
        }
    }

    /** 冻结的预算：运行上限与逐人上限。 */
    public record Budget(Usage runCap, Map<String, Usage> personCap) {

        /** 冻结逐人上限。 */
        public Budget {
            Objects.requireNonNull(runCap, "运行预算");
            Map<String, Usage> caps = new TreeMap<>();
            if (personCap != null) {
                personCap.forEach((person, cap) -> {
                    if (person == null || person.isBlank()) {
                        throw new IllegalArgumentException("预算人物不能为空");
                    }
                    caps.put(person, Objects.requireNonNull(cap, "个人预算"));
                });
            }
            personCap = Collections.unmodifiableMap(caps);
        }
    }

    /** 冻结配置；由 {@link #open} 一次绑定，后续转换只读 {@link State#config()}。 */
    public record Config(String providerKind, String providerId, String pricingVersion,
                         Map<String, Long> thinkMillisByWake,
                         Map<String, Long> actionMillisByTool,
                         Limits limits, Budget budget,
                         @JsonInclude(JsonInclude.Include.NON_NULL) Profile profile) {

        /** 旧七参构造：profile 为 null，继续严格 scripted-only。 */
        public Config(String providerKind, String providerId, String pricingVersion,
                      Map<String, Long> thinkMillisByWake,
                      Map<String, Long> actionMillisByTool,
                      Limits limits, Budget budget) {
            this(providerKind, providerId, pricingVersion, thinkMillisByWake, actionMillisByTool,
                    limits, budget, null);
        }

        /** 只接受 scripted（旧）或 live HTTP（新 profile）与对应费用预算语义。 */
        public Config {
            requireText(providerId, "提供方标识");
            requireText(pricingVersion, "计价版本");
            Objects.requireNonNull(limits, "限制");
            Objects.requireNonNull(budget, "预算");

            Map<String, Long> think = new TreeMap<>();
            if (thinkMillisByWake == null || thinkMillisByWake.isEmpty()) {
                throw new IllegalArgumentException("必须冻结按唤醒原因的思考耗时");
            }
            thinkMillisByWake.forEach((wake, millis) -> {
                requireText(wake, "唤醒原因");
                if (millis == null || millis < 1) {
                    throw new IllegalArgumentException("思考耗时必须为正：" + wake + "=" + millis);
                }
                think.put(wake, millis);
            });
            thinkMillisByWake = Collections.unmodifiableMap(think);

            Map<String, Long> action = new TreeMap<>();
            if (actionMillisByTool != null) {
                actionMillisByTool.forEach((tool, millis) -> {
                    requireText(tool, "工具");
                    if (TOOL_WAIT.equals(tool)) {
                        throw new IllegalArgumentException("观望工具不排业务动作，不能配置动作耗时");
                    }
                    if (millis == null || millis < 1) {
                        throw new IllegalArgumentException("动作耗时必须为正："
                                + tool + "=" + millis);
                    }
                    action.put(tool, millis);
                });
            }
            actionMillisByTool = Collections.unmodifiableMap(action);

            if (profile == null) {
                // 旧契约：只能 scripted，且费用预算必须是已知 0.00
                if (!PROVIDER_SCRIPTED.equals(providerKind)) {
                    throw new IllegalArgumentException("旧档案只支持 " + PROVIDER_SCRIPTED
                            + " 提供方，收到 " + providerKind);
                }
                if (!allCostsKnownZero(budget)) {
                    throw new IllegalArgumentException("脚本费用预算必须为0.00");
                }
            } else {
                // 新档案：只允许真实 HTTP 提供方，费用预算必须是未知（不能写成 0.00）
                if (!PROVIDER_DEEPSEEK_HTTP.equals(providerKind)) {
                    throw new IllegalArgumentException(
                            "LIVE_HTTP_V1 档案必须使用 " + PROVIDER_DEEPSEEK_HTTP + " 提供方");
                }
                if (anyCostKnown(budget)) {
                    throw new IllegalArgumentException(
                            "live 费用预算必须是未知（null），不能写成 0.00");
                }
            }
        }

        /** @return 是否 live 档案 */
        public boolean live() {
            return profile == Profile.LIVE_HTTP_V1;
        }
    }

    private static boolean allCostsKnownZero(Budget budget) {
        if (budget.runCap().cost() == null || budget.runCap().cost().signum() != 0) {
            return false;
        }
        return budget.personCap().values().stream()
                .allMatch(cap -> cap.cost() != null && cap.cost().signum() == 0);
    }

    private static boolean anyCostKnown(Budget budget) {
        if (budget.runCap().cost() != null) {
            return true;
        }
        return budget.personCap().values().stream().anyMatch(cap -> cap.cost() != null);
    }

    /** 一次调用尝试；未返回时正文与来源为空、结算为零。 */
    public record Attempt(String attemptId, int attemptNo, long recoveryGeneration, String inputDigest,
                          Usage reserved, Usage settled, Usage declaredUsage, boolean replyReceived,
                          String replyBody, String usageSource,
                          Outcome outcome, String reason) {

        /** 校验身份、预留与结算的一致性。 */
        public Attempt {
            requireText(attemptId, "尝试标识");
            if (attemptNo < 1) {
                throw new IllegalArgumentException("尝试序号从 1 开始：" + attemptNo);
            }
            if (recoveryGeneration < 1) {
                throw new IllegalArgumentException("恢复代次从 1 开始：" + recoveryGeneration);
            }
            requireDigest(inputDigest);
            Objects.requireNonNull(reserved, "预留");
            Objects.requireNonNull(settled, "结算");
            if (reserved.attempts() != 1L) {
                throw new IllegalArgumentException("每条尝试只预留一次调用");
            }
            replyBody = replyBody == null ? "" : replyBody;
            usageSource = usageSource == null ? "" : usageSource;
            reason = reason == null ? "" : reason;
            if (settled.attempts() == 0L) {
                if (outcome != Outcome.NONE) {
                    throw new IllegalArgumentException("未结算尝试不能带结果：" + outcome);
                }
                if (!zeroLike(settled) || declaredUsage != null || replyReceived
                        || !replyBody.isEmpty() || !usageSource.isEmpty() || !reason.isEmpty()) {
                    throw new IllegalArgumentException("未结算尝试不能带回执正文");
                }
            } else {
                if (settled.attempts() != 1L) {
                    throw new IllegalArgumentException("已结算尝试只能声明一次调用");
                }
                if (outcome == Outcome.NONE) {
                    throw new IllegalArgumentException("已结算尝试必须带结果");
                }
                if (!replyReceived && (declaredUsage != null || !replyBody.isEmpty()
                        || !usageSource.isEmpty() || outcome != Outcome.TECHNICAL_FAILED)) {
                    throw new IllegalArgumentException("未收到回执只能记录无声明用量的技术失败");
                }
            }
        }

        /** @return 是否已经结算 */
        public boolean settledDone() {
            return settled.attempts() == 1L;
        }
    }

    /** 只在单帧反序列化期间索引其已确认前态；普通建单总是从原文计算。 */
    static final class ReplayInputs implements AutoCloseable {
        private static final ThreadLocal<ReplayInputs> ACTIVE = new ThreadLocal<>();
        private final ReplayInputs enclosing = ACTIVE.get();
        private final Map<String, Decision> decisions = new HashMap<>();
        private final State previousState;

        ReplayInputs(List<Decision> previous) {
            this(previous, null);
        }

        ReplayInputs(State previous) {
            this(previous == null ? List.of() : previous.decisions(), previous);
        }

        private ReplayInputs(List<Decision> previous, State previousState) {
            this.previousState = previousState;
            for (Decision decision : previous) decisions.put(decision.actionId(), decision);
            ACTIVE.set(this);
        }

        static Decision matching(String run, String action, String version, List<String> tools, String text) {
            ReplayInputs scope = ACTIVE.get();
            Decision prior = scope == null ? null : scope.decisions.get(action);
            return prior != null && prior.runId().equals(run) && prior.toolContractVersion().equals(version)
                    && prior.allowedTools().equals(tools) && prior.inputText().equals(text) ? prior : null;
        }

        private static Map<String, Decision> validatedRows(String run, Config config, long generation) {
            ReplayInputs scope = ACTIVE.get();
            if (scope == null || scope.previousState == null) return Map.of();
            State previous = scope.previousState;
            return previous.runId().equals(run) && previous.recoveryGeneration() == generation
                    && previous.config().equals(config)
                    ? scope.decisions : Map.of();
        }

        @Override public void close() {
            if (enclosing == null) ACTIVE.remove();
            else ACTIVE.set(enclosing);
        }
    }

    /** 一个已冻结输入的决定；尝试按序号连续追加。 */
    public record Decision(String runId, String actionId, String personPartyId, String wakeReason,
                           long decisionAtMillis, long barrierAtMillis,
                           long cutoffPosition, long cutoffTimeMillis,
                           String toolContractVersion, List<String> allowedTools,
                           String inputText, String inputDigest,
                           Status status, Outcome outcome, String recordedTool,
                           List<Attempt> attempts,
                           @JsonInclude(JsonInclude.Include.NON_NULL) ProviderPlan plan) {

        /** 旧十六参构造：没有计划，保持 B1 固定规则。 */
        public Decision(String runId, String actionId, String personPartyId, String wakeReason,
                        long decisionAtMillis, long barrierAtMillis,
                        long cutoffPosition, long cutoffTimeMillis,
                        String toolContractVersion, List<String> allowedTools,
                        String inputText, String inputDigest,
                        Status status, Outcome outcome, String recordedTool,
                        List<Attempt> attempts) {
            this(runId, actionId, personPartyId, wakeReason, decisionAtMillis, barrierAtMillis,
                    cutoffPosition, cutoffTimeMillis, toolContractVersion, allowedTools,
                    inputText, inputDigest, status, outcome, recordedTool, attempts, null);
        }

        /** 校验身份、摘要、计划输入字节、尝试连续性与终态。 */
        public Decision {
            requireText(runId, "运行标识");
            requireText(actionId, "动作标识");
            requireText(personPartyId, "人物");
            requireText(wakeReason, "唤醒原因");
            requireText(toolContractVersion, "工具合同版本");
            if (decisionAtMillis < 0) {
                throw new IllegalArgumentException("决定点不能为负");
            }
            if (barrierAtMillis <= decisionAtMillis) {
                throw new IllegalArgumentException("提交屏障必须晚于决定点");
            }
            if (cutoffPosition < 0 || cutoffTimeMillis < 0) {
                throw new IllegalArgumentException("观察截止不能为负");
            }
            if (cutoffTimeMillis > decisionAtMillis) {
                throw new IllegalArgumentException("观察截止不能晚于决定点");
            }
            requireText(inputText, "决定输入");
            requireDigest(inputDigest);

            List<String> tools = normalizeTools(allowedTools);
            allowedTools = tools;
            Decision prior = ReplayInputs.matching(runId, actionId, toolContractVersion, tools, inputText);
            String expectedDigest = prior == null ? canonicalDigest(toolContractVersion, tools, inputText) : prior.inputDigest();
            if (!inputDigest.equals(expectedDigest)) {
                throw new IllegalArgumentException("输入摘要与冻结输入不一致：" + actionId);
            }
            if (plan != null) {
                long expectedBytes = prior != null && prior.plan() != null
                        ? prior.plan().inputBytes() : inputText.getBytes(StandardCharsets.UTF_8).length;
                if (plan.inputBytes() != expectedBytes) {
                    throw new IllegalArgumentException("计划输入字节与冻结输入不一致：" + actionId);
                }
            }

            Objects.requireNonNull(status, "状态");
            Objects.requireNonNull(outcome, "结果");
            recordedTool = recordedTool == null ? "" : recordedTool;
            if (!recordedTool.isEmpty() && !tools.contains(recordedTool)) {
                throw new IllegalArgumentException("已记录工具不在允许集合内：" + recordedTool);
            }
            if (outcome == Outcome.INTENT && TOOL_WAIT.equals(recordedTool)) {
                throw new IllegalArgumentException("观望不能记录为业务工具");
            }

            List<Attempt> copy = List.copyOf(attempts);
            Set<String> ids = new LinkedHashSet<>();
            for (int index = 0; index < copy.size(); index++) {
                Attempt attempt = copy.get(index);
                if (attempt.attemptNo() != index + 1) {
                    throw new IllegalArgumentException("尝试序号不连续：" + actionId);
                }
                if (!ids.add(attempt.attemptId())) {
                    throw new IllegalArgumentException("尝试标识重复：" + attempt.attemptId());
                }
                if (!attempt.inputDigest().equals(inputDigest)) {
                    throw new IllegalArgumentException("尝试输入摘要与决定不一致：" + actionId);
                }
            }
            attempts = copy;

            switch (status) {
                case OPEN -> {
                    if (copy.isEmpty()) {
                        throw new IllegalArgumentException("可派发决定必须有尝试：" + actionId);
                    }
                    if (copy.get(copy.size() - 1).settledDone()) {
                        throw new IllegalArgumentException("OPEN 决定最后尝试必须未结算：" + actionId);
                    }
                }
                case RECORDED -> {
                    if (copy.isEmpty() || !copy.get(copy.size() - 1).settledDone()) {
                        throw new IllegalArgumentException("已记录决定必须有已结算尝试：" + actionId);
                    }
                    if (outcome != Outcome.WAIT && outcome != Outcome.INTENT) {
                        throw new IllegalArgumentException("已记录决定结果非法：" + outcome);
                    }
                    if (outcome == Outcome.INTENT ? recordedTool.isEmpty() : !recordedTool.isEmpty()) {
                        throw new IllegalArgumentException("已记录工具与结果不一致：" + actionId);
                    }
                    if (outcome == Outcome.INTENT) {
                        String bodyTool = bodyTool(lastAttemptOf(copy));
                        if (!recordedTool.equals(bodyTool)) {
                            throw new IllegalArgumentException("已记录工具与回执正文不一致：" + actionId);
                        }
                    }
                }
                case EXPIRED -> {
                    if (!copy.isEmpty() && !copy.get(copy.size() - 1).settledDone()) {
                        throw new IllegalArgumentException("过期决定不能有未结算尝试：" + actionId);
                    }
                    if (outcome != Outcome.TECHNICAL_FAILED && outcome != Outcome.BUDGET_EXHAUSTED) {
                        throw new IllegalArgumentException("过期决定结果非法：" + outcome);
                    }
                    if (!recordedTool.isEmpty()) {
                        throw new IllegalArgumentException("过期决定不能记录工具");
                    }
                }
                default -> throw new IllegalArgumentException("未知状态：" + status);
            }
        }

        /** @return 最后一条尝试 */
        public Attempt lastAttempt() {
            return attempts.get(attempts.size() - 1);
        }
    }

    /** 运行状态：冻结配置、决定、累计用量与已用尝试序号。 */
    public record State(String runId, long seed, Config config, long recoveryGeneration,
                        boolean sessionOpen, List<Decision> decisions, Usage runUsage,
                        Map<String, Usage> personUsage, long nextAttemptSequence) {

        /** 校验运行身份、累计用量与序号。 */
        public State {
            requireText(runId, "运行标识");
            Objects.requireNonNull(config, "配置");
            if (recoveryGeneration < 0) {
                throw new IllegalArgumentException("恢复代次不能为负");
            }
            if (recoveryGeneration == 0 && (sessionOpen || !decisions.isEmpty())) {
                throw new IllegalArgumentException("尚未接续的零代次不能有决定或开放会话");
            }
            List<Decision> copy = List.copyOf(decisions);
            Set<String> actionIds = new LinkedHashSet<>();
            Set<String> attemptIds = new LinkedHashSet<>();
            long previousRevision = -1L;
            Map<String, Route> routeByRevisionScene = new TreeMap<>();
            Map<String, Decision> validated = ReplayInputs.validatedRows(runId, config, recoveryGeneration);
            for (Decision decision : copy) {
                if (!decision.runId().equals(runId)) {
                    throw new IllegalArgumentException("决定不属于本运行：" + decision.actionId());
                }
                if (!actionIds.add(decision.actionId())) {
                    throw new IllegalArgumentException("动作标识重复：" + decision.actionId());
                }
                // 整条决定及校验所用的配置、代次均相同时，前一帧已验证此行的合同。
                if (!decision.equals(validated.get(decision.actionId()))) {
                    validateDecision(config, decision, recoveryGeneration);
                }
                ProviderPlan plan = decision.plan();
                if (plan != null) {
                    if (plan.route().revision() < previousRevision) {
                        throw new IllegalArgumentException("场景路由版本倒退："
                                + decision.actionId());
                    }
                    previousRevision = plan.route().revision();
                    String key = plan.route().revision() + "|" + plan.route().sceneId();
                    Route seen = routeByRevisionScene.put(key, plan.route());
                    if (seen != null && !seen.equals(plan.route())) {
                        throw new IllegalArgumentException("同版本同场景存在不同路由："
                                + decision.actionId());
                    }
                }
                for (Attempt attempt : decision.attempts()) {
                    long sequence = sequenceOf(attempt.attemptId());
                    if (!attempt.attemptId().equals(ATTEMPT_PREFIX + sequence)
                            || !attemptIds.add(attempt.attemptId()) || sequence >= nextAttemptSequence) {
                        throw new IllegalArgumentException("尝试序号未纳入计数：" + attempt.attemptId());
                    }
                }
            }
            decisions = copy;

            Map<String, long[]> sceneObserved = new TreeMap<>();
            for (Decision decision : copy) {
                ProviderPlan plan = decision.plan();
                if (plan == null) {
                    continue;
                }
                String sceneId = plan.route().sceneId();
                long[] observed = sceneObserved.computeIfAbsent(sceneId, ignored ->
                        new long[]{plan.route().maxCalls(), plan.route().maxTotalTokens(), 0L, 0L});
                observed[0] = Math.max(observed[0], plan.route().maxCalls());
                observed[1] = Math.max(observed[1], plan.route().maxTotalTokens());
                for (Attempt attempt : decision.attempts()) {
                    observed[2] = Math.addExact(observed[2], 1L);
                    Usage accounted = attempt.settledDone() ? attempt.settled() : attempt.reserved();
                    observed[3] = Math.addExact(observed[3],
                            Math.addExact(accounted.inputTokens(), accounted.outputTokens()));
                }
            }
            for (Map.Entry<String, long[]> entry : sceneObserved.entrySet()) {
                long[] observed = entry.getValue();
                if (observed[2] > observed[0] || observed[3] > observed[1]) {
                    throw new IllegalArgumentException("场景占额超过已观察到的最高上限："
                            + entry.getKey());
                }
            }

            Map<String, Usage> computedPerson = new TreeMap<>();
            Usage computedRun = zeroUsage(config);
            for (Decision decision : copy) {
                for (Attempt attempt : decision.attempts()) {
                    if (!attempt.settledDone()) {
                        continue;
                    }
                    computedRun = computedRun.plus(attempt.settled());
                    computedPerson.merge(decision.personPartyId(), attempt.settled(), Usage::plus);
                }
            }
            Objects.requireNonNull(runUsage, "运行用量");
            if (!computedRun.equals(runUsage)) {
                throw new IllegalArgumentException("运行累计用量与尝试结算不一致");
            }
            Map<String, Usage> given = new TreeMap<>();
            if (personUsage != null) {
                personUsage.forEach((person, usage) -> {
                    requireText(person, "用量人物");
                    given.put(person, Objects.requireNonNull(usage, "个人用量"));
                });
            }
            if (!given.equals(computedPerson)) {
                throw new IllegalArgumentException("逐人累计用量与尝试结算不一致");
            }
            personUsage = Collections.unmodifiableMap(given);
            if (nextAttemptSequence < 1) {
                throw new IllegalArgumentException("下一尝试序号必须为正");
            }
            if (nextAttemptSequence != Math.addExact((long) attemptIds.size(), 1L)) {
                throw new IllegalArgumentException("尝试序号必须全局连续且不重复");
            }
            validateBudget(config, copy, computedRun, computedPerson);
        }
    }

    private static void validateDecision(Config config, Decision decision, long generation) {
        Long thinkMillis = config.thinkMillisByWake().get(decision.wakeReason());
        if (thinkMillis == null || decision.inputText().length() > config.limits().maxInputChars()
                || decision.attempts().size() > config.limits().maxAttemptsPerDecision()) {
            throw new IllegalArgumentException("决定不符合冻结的原因、输入或尝试限制");
        }
        ProviderPlan plan = decision.plan();
        if (plan != null) {
            if (!config.live()) {
                throw new IllegalArgumentException("旧档案不得携带提供方计划");
            }
            if (!Objects.equals(plan.inputPolicy(), config.limits().inputPolicy())
                    || plan.reservedInputTokens() > config.limits().perCallInputTokens()
                    || plan.route().maxOutputTokens() > config.limits().perCallOutputTokens()) {
                throw new IllegalArgumentException("计划的单次预留超过冻结上限");
            }
        }
        try {
            if (Math.addExact(decision.decisionAtMillis(), thinkMillis) != decision.barrierAtMillis()) {
                throw new IllegalArgumentException("决定屏障与冻结思考耗时不一致");
            }
        } catch (ArithmeticException overflow) {
            throw new IllegalArgumentException("决定屏障溢出", overflow);
        }
        for (String tool : decision.allowedTools()) {
            if (!TOOL_WAIT.equals(tool) && actionDuration(config, tool, decision.inputText()) == null) {
                throw new IllegalArgumentException("决定包含未配置工具");
            }
        }
        long previousGeneration = 0;
        for (int index = 0; index < decision.attempts().size(); index++) {
            Attempt attempt = decision.attempts().get(index);
            if (attempt.recoveryGeneration() > generation
                    || attempt.recoveryGeneration() < previousGeneration
                    || !attempt.reserved().equals(reservationFor(config, decision))) {
                throw new IllegalArgumentException("尝试代次或预留与冻结配置不一致");
            }
            previousGeneration = attempt.recoveryGeneration();
            if (!config.live() && (attempt.settled().costStatus() != null
                    || (attempt.declaredUsage() != null && attempt.declaredUsage().costStatus() != null))) {
                throw new IllegalArgumentException("旧档案不得包含未知费用格式");
            }
            if (index < decision.attempts().size() - 1
                    && (!attempt.settledDone() || attempt.outcome() != Outcome.TECHNICAL_FAILED)) {
                throw new IllegalArgumentException("新尝试只能接续已结算的技术失败");
            }
            if (!attempt.settledDone()) {
                if (!attempt.settled().equals(zeroUsage(config))) {
                    throw new IllegalArgumentException("未结算费用状态与档案不一致");
                }
                continue;
            }
            Usage expectedUsage;
            if (attempt.declaredUsage() != null
                    && exceedsReservation(attempt.declaredUsage(), attempt.reserved())) {
                if (attempt.outcome() != Outcome.TECHNICAL_FAILED) {
                    throw new IllegalArgumentException("超过预留的声明只能形成技术失败");
                }
                expectedUsage = attempt.reserved();
            } else {
                try {
                    expectedUsage = settleUsage(config, attempt.declaredUsage());
                } catch (ReplyFailure invalidUsage) {
                    if (attempt.outcome() != Outcome.TECHNICAL_FAILED) {
                        throw new IllegalArgumentException("非法或未知用量不能形成已记录决定");
                    }
                    expectedUsage = attempt.reserved();
                }
            }
            if (!expectedUsage.equals(attempt.settled())) {
                throw new IllegalArgumentException("尝试结算与原声明或保守预留不一致");
            }
            if (attempt.outcome() == Outcome.TECHNICAL_FAILED) {
                requireText(attempt.reason(), "技术失败原因");
                continue;
            }
            if ((attempt.outcome() != Outcome.WAIT && attempt.outcome() != Outcome.INTENT)
                    || !attempt.reason().isEmpty()
                    || attempt.replyBody().length() > config.limits().maxReplyChars()) {
                throw new IllegalArgumentException("已记录回执结果或长度不合法");
            }
            try {
                Parsed parsed = parse(config, decision.allowedTools(), attempt.replyBody(), decision.inputText());
                Outcome expectedOutcome = parsed.abstain() ? Outcome.WAIT : Outcome.INTENT;
                if (attempt.outcome() != expectedOutcome) {
                    throw new IllegalArgumentException("回执正文与尝试结果不一致");
                }
                if (!parsed.abstain()) {
                    actionDue(decision, config, parsed.tool());
                    if (!parsed.tool().equals(decision.recordedTool())) {
                        throw new IllegalArgumentException("回执工具与决定不一致");
                    }
                }
            } catch (ReplyFailure | ArithmeticException invalidBody) {
                throw new IllegalArgumentException("已记录回执违反冻结工具合同", invalidBody);
            }
        }
        if (decision.attempts().isEmpty()) {
            if (decision.status() != Status.EXPIRED || decision.outcome() != Outcome.BUDGET_EXHAUSTED) {
                throw new IllegalArgumentException("零尝试只允许预算耗尽终态");
            }
            return;
        }
        Outcome expectedOutcome = decision.lastAttempt().outcome();
        if (decision.status() == Status.OPEN && decision.attempts().size() > 1) {
            expectedOutcome = Outcome.TECHNICAL_FAILED;
        }
        if (decision.outcome() != expectedOutcome
                || (decision.status() != Status.RECORDED && !decision.recordedTool().isEmpty())) {
            throw new IllegalArgumentException("决定与最后尝试结果不一致");
        }
    }

    private static void validateBudget(Config config, List<Decision> decisions, Usage usedRun,
                                       Map<String, Usage> usedPerson) {
        Usage outstandingRun = zeroUsage(config);
        Map<String, Usage> outstandingPerson = new TreeMap<>();
        for (Decision decision : decisions) {
            for (Attempt attempt : decision.attempts()) {
                if (!attempt.settledDone()) {
                    outstandingRun = outstandingRun.plus(attempt.reserved());
                    outstandingPerson.merge(decision.personPartyId(), attempt.reserved(), Usage::plus);
                }
            }
        }
        if (!coversFor(config, config.budget().runCap(), usedRun.plus(outstandingRun))) {
            throw new IllegalArgumentException("运行已用与预留超过预算");
        }
        for (Decision decision : decisions) {
            String person = decision.personPartyId();
            Usage used = usedPerson.getOrDefault(person, zeroUsage(config));
            Usage reserved = outstandingPerson.getOrDefault(person, zeroUsage(config));
            if (!coversFor(config, config.budget().personCap().getOrDefault(person,
                    zeroUsage(config)), used.plus(reserved))) {
                throw new IllegalArgumentException("人物已用与预留超过预算");
            }
        }
    }

    /** 开决定的请求；字段全部由可信宿主填充，模型不可见。 */
    public record OpenRequest(String runId, String actionId, String personPartyId, String wakeReason,
                              long decisionAtMillis, long cutoffPosition, long cutoffTimeMillis,
                              String toolContractVersion, List<String> allowedTools,
                              String inputText,
                              @JsonInclude(JsonInclude.Include.NON_NULL) ProviderPlan plan) {

        /** 旧十参构造：没有计划。 */
        public OpenRequest(String runId, String actionId, String personPartyId, String wakeReason,
                           long decisionAtMillis, long cutoffPosition, long cutoffTimeMillis,
                           String toolContractVersion, List<String> allowedTools,
                           String inputText) {
            this(runId, actionId, personPartyId, wakeReason, decisionAtMillis, cutoffPosition,
                    cutoffTimeMillis, toolContractVersion, allowedTools, inputText, null);
        }

        /** 校验静态字段；有计划时核输入字节等于冻结正文的 UTF-8 字节数。 */
        public OpenRequest {
            requireText(runId, "运行标识");
            requireText(actionId, "动作标识");
            requireText(personPartyId, "人物");
            requireText(wakeReason, "唤醒原因");
            requireText(toolContractVersion, "工具合同版本");
            requireText(inputText, "决定输入");
            if (decisionAtMillis < 0 || cutoffPosition < 0 || cutoffTimeMillis < 0) {
                throw new IllegalArgumentException("决定点与观察截止不能为负");
            }
            normalizeTools(allowedTools);
            if (plan != null && plan.inputBytes()
                    != inputText.getBytes(StandardCharsets.UTF_8).length) {
                throw new IllegalArgumentException("计划输入字节与实际输入不一致：" + actionId);
            }
        }
    }

    /** 提供方回执；尝试身份必须与实际尝试逐项一致。 */
    public record Reply(String runId, String actionId, String attemptId, int attemptNo,
                        long recoveryGeneration, String body, Usage usage, String usageSource) {

        /** 校验字段形态。 */
        public Reply {
            requireText(runId, "运行标识");
            requireText(actionId, "动作标识");
            requireText(attemptId, "尝试标识");
            if (attemptNo < 1) {
                throw new IllegalArgumentException("尝试序号从 1 开始：" + attemptNo);
            }
            if (recoveryGeneration < 1) {
                throw new IllegalArgumentException("恢复代次从 1 开始：" + recoveryGeneration);
            }
            body = body == null ? "" : body;
            usageSource = usageSource == null ? "" : usageSource;
        }
    }

    /** 纯核结果；拒绝时 state 原样返回。 */
    public record Result(Verdict verdict, String reason, State state, Decision decision) {
    }

    // ------------------------------------------------------------------
    // 开局与接续
    // ------------------------------------------------------------------

    /**
     * 开一次运行：冻结配置，处于"尚未接续"状态。
     *
     * @param runId  运行标识
     * @param seed   公平排序种子
     * @param config 冻结配置
     * @return 未接续的初始状态
     */
    public static State open(String runId, long seed, Config config) {
        return new State(runId, seed, config, 0L, false, List.of(), zeroUsage(config), Map.of(),
                1L);
    }

    /**
     * 重新装载后回到待接续状态；代次不变，也不清除任何已确认决定。
     *
     * @param state 已确认状态
     * @return 关闭 session 的状态
     */
    public static State recover(State state) {
        return new State(state.runId(), state.seed(), state.config(), state.recoveryGeneration(),
                false, state.decisions(), state.runUsage(), state.personUsage(),
                state.nextAttemptSequence());
    }

    /**
     * 开启新恢复代次；只有开启后才能派发与接受结果。
     *
     * @param state 当前状态
     * @return 新代次状态
     */
    public static Result beginSession(State state) {
        if (state.sessionOpen()) {
            return reject(Verdict.REJECTED, REASON_SESSION_ALREADY_OPEN, state);
        }
        State next = new State(state.runId(), state.seed(), state.config(),
                Math.addExact(state.recoveryGeneration(), 1L), true, state.decisions(),
                state.runUsage(), state.personUsage(), state.nextAttemptSequence());
        return accept(next, null);
    }

    // ------------------------------------------------------------------
    // 决定与回执
    // ------------------------------------------------------------------

    /**
     * 调用前开一个决定：冻结观察截止、完整输入、工具合同、预算预留与最早提交屏障。
     *
     * @param state                 当前状态
     * @param request               可信宿主组装的请求
     * @param confirmedPosition     已确认世界位置
     * @param confirmedTimeMillis   已确认世界时点
     * @return 开决定结果；预算不足时产生零尝试的过期决定
     */
    public static Result openDecision(State state, OpenRequest request, long confirmedPosition,
                                      long confirmedTimeMillis) {
        if (!state.sessionOpen()) {
            return reject(Verdict.REJECTED, REASON_SESSION_NOT_OPEN, state);
        }
        if (!state.runId().equals(request.runId())) {
            return reject(Verdict.REJECTED, REASON_RUN_MISMATCH, state);
        }
        Decision existing = find(state, request.actionId());
        if (existing != null) {
            if (sameFrozenInput(existing, request)) {
                return new Result(Verdict.DUPLICATE, "", state, existing);
            }
            return reject(Verdict.REJECTED, REASON_ACTION_ID_CONFLICT, state);
        }

        Config config = state.config();
        Long think = config.thinkMillisByWake().get(request.wakeReason());
        if (think == null) {
            return reject(Verdict.REJECTED, REASON_UNKNOWN_WAKE_REASON, state);
        }
        if (request.decisionAtMillis() > confirmedTimeMillis
                || request.cutoffTimeMillis() > request.decisionAtMillis()
                || request.cutoffTimeMillis() > confirmedTimeMillis
                || request.cutoffPosition() > confirmedPosition) {
            return reject(Verdict.REJECTED, REASON_FUTURE_OBSERVATION, state);
        }
        if (request.inputText().length() > config.limits().maxInputChars()) {
            return reject(Verdict.REJECTED, REASON_INPUT_TOO_LARGE, state);
        }
        List<String> tools = normalizeTools(request.allowedTools());
        for (String tool : tools) {
            if (!TOOL_WAIT.equals(tool) && actionDuration(config, tool, request.inputText()) == null) {
                return reject(Verdict.REJECTED, REASON_UNKNOWN_TOOL, state);
            }
        }
        long barrier;
        try {
            barrier = Math.addExact(request.decisionAtMillis(), think);
        } catch (ArithmeticException overflow) {
            return reject(Verdict.REJECTED, REASON_TIME_OVERFLOW, state);
        }
        String digest = canonicalDigest(request.toolContractVersion(), tools, request.inputText());

        ProviderPlan plan = request.plan();
        if (plan != null && !config.live()) {
            return reject(Verdict.REJECTED, REASON_PLAN_NOT_ALLOWED, state);
        }
        Usage reserved;
        if (plan != null) {
            if (!Objects.equals(plan.inputPolicy(), config.limits().inputPolicy())
                    || plan.reservedInputTokens() > config.limits().perCallInputTokens()
                    || plan.route().maxOutputTokens() > config.limits().perCallOutputTokens()) {
                return reject(Verdict.REJECTED, REASON_PLAN_EXCEEDS_PER_CALL, state);
            }
            if (plan.route().revision() < highestRevision(state)) {
                return reject(Verdict.REJECTED, REASON_ROUTE_REVISION_STALE, state);
            }
            Route seen = routeAt(state, plan.route().sceneId(), plan.route().revision());
            if (seen != null && !seen.equals(plan.route())) {
                return reject(Verdict.REJECTED, REASON_ROUTE_CONFLICT, state);
            }
            reserved = Usage.unknownCost(1, plan.reservedInputTokens(),
                    plan.route().maxOutputTokens());
        } else {
            reserved = reservation(config);
        }

        boolean liveBlocked = config.live() && liveBudgetBlocked(state);
        boolean budget = !liveBlocked
                && coversFor(config, headroom(state, request.personPartyId()), reserved)
                && (plan == null || sceneCovers(state, plan, reserved));
        if (!budget) {
            Decision blocked = new Decision(state.runId(), request.actionId(),
                    request.personPartyId(), request.wakeReason(), request.decisionAtMillis(),
                    barrier, request.cutoffPosition(), request.cutoffTimeMillis(),
                    request.toolContractVersion(), tools, request.inputText(), digest,
                    Status.EXPIRED, Outcome.BUDGET_EXHAUSTED, "", List.of(), plan);
            State next = append(state, blocked);
            return new Result(Verdict.BUDGET_EXHAUSTED, REASON_BUDGET_EXHAUSTED, next, blocked);
        }

        Attempt attempt = new Attempt(ATTEMPT_PREFIX + state.nextAttemptSequence(), 1,
                state.recoveryGeneration(), digest, reserved, zeroUsage(config), null, false,
                "", "", Outcome.NONE, "");
        Decision decision = new Decision(state.runId(), request.actionId(), request.personPartyId(),
                request.wakeReason(), request.decisionAtMillis(), barrier,
                request.cutoffPosition(), request.cutoffTimeMillis(),
                request.toolContractVersion(), tools, request.inputText(), digest,
                Status.OPEN, Outcome.NONE, "", List.of(attempt), plan);
        State next = append(state, decision, Math.addExact(state.nextAttemptSequence(), 1L));
        return accept(next, decision);
    }

    /**
     * 接受一次提供方回执：先结算，再按结果记录决定或进入有界重试。
     *
     * @param state 当前状态
     * @param reply 提供方回执
     * @return 处理结果
     */
    public static Result submitReply(State state, Reply reply) {
        if (!state.config().live() && reply.usage() != null && reply.usage().costStatus() != null) {
            return reject(Verdict.REJECTED, REASON_USAGE_COST_INVALID, state);
        }
        if (!state.sessionOpen()) {
            return reject(Verdict.REJECTED, REASON_SESSION_NOT_OPEN, state);
        }
        if (!state.runId().equals(reply.runId())) {
            return reject(Verdict.REJECTED, REASON_RUN_MISMATCH, state);
        }
        Decision decision = find(state, reply.actionId());
        if (decision == null) {
            return reject(Verdict.UNKNOWN, "UNKNOWN_DECISION", state);
        }
        Attempt attempt = findAttempt(decision, reply.attemptId());
        if (attempt == null) {
            return reject(Verdict.UNKNOWN, "UNKNOWN_ATTEMPT", state);
        }
        if (attempt.attemptNo() != reply.attemptNo()) {
            return reject(Verdict.UNKNOWN, "UNKNOWN_ATTEMPT", state);
        }
        if (reply.recoveryGeneration() != attempt.recoveryGeneration()) {
            return reject(Verdict.REJECTED, REASON_GENERATION_MISMATCH, state);
        }
        if (attempt.settledDone()) {
            boolean same = attempt.replyReceived() && attempt.replyBody().equals(reply.body())
                    && Objects.equals(attempt.declaredUsage(), reply.usage())
                    && attempt.usageSource().equals(reply.usageSource());
            return same
                    ? new Result(Verdict.DUPLICATE, "", state, decision)
                    : reject(Verdict.REJECTED, REASON_IDENTITY_REUSE, state);
        }
        if (decision.status() != Status.OPEN) {
            return reject(Verdict.REJECTED, decision.status() == Status.RECORDED
                    ? REASON_ALREADY_RECORDED : REASON_ALREADY_EXPIRED, state);
        }
        if (attempt.recoveryGeneration() != state.recoveryGeneration()) {
            return new Result(Verdict.STALE_GENERATION, "OLD_GENERATION", state, decision);
        }

        Config config = state.config();
        if (reply.usage() != null && exceedsReservation(reply.usage(), attempt.reserved())) {
            return settleTechnical(state, decision, attempt, reply,
                    REASON_USAGE_EXCEEDS_RESERVATION, true);
        }
        if (reply.body().length() > config.limits().maxReplyChars()) {
            return settleTechnical(state, decision, attempt, reply, REASON_REPLY_TOO_LARGE, true);
        }
        Outcome outcome;
        String recordedTool;
        try {
            Parsed parsed = parse(config, decision.allowedTools(), reply.body(), decision.inputText());
            outcome = parsed.abstain() ? Outcome.WAIT : Outcome.INTENT;
            recordedTool = parsed.abstain() ? "" : parsed.tool();
            if (!parsed.abstain()) {
                // 记录前先验证动作到期可计算且不溢出；溢出按技术失败处理，不留下无到期时间的记录。
                actionDue(decision, config, parsed.tool());
            }
        } catch (ReplyFailure failure) {
            return settleTechnical(state, decision, attempt, reply, failure.reason, true);
        } catch (ArithmeticException overflow) {
            return settleTechnical(state, decision, attempt, reply, REASON_TIME_OVERFLOW, true);
        }
        Usage settled;
        try {
            settled = settleUsage(config, reply.usage());
        } catch (ReplyFailure failure) {
            return settleTechnical(state, decision, attempt, reply, failure.reason, true);
        }

        Attempt done = new Attempt(attempt.attemptId(), attempt.attemptNo(),
                attempt.recoveryGeneration(), attempt.inputDigest(), attempt.reserved(), settled,
                reply.usage(), true, reply.body(), reply.usageSource(), outcome, "");
        Decision recorded = new Decision(decision.runId(), decision.actionId(),
                decision.personPartyId(), decision.wakeReason(), decision.decisionAtMillis(),
                decision.barrierAtMillis(), decision.cutoffPosition(), decision.cutoffTimeMillis(),
                decision.toolContractVersion(), decision.allowedTools(), decision.inputText(),
                decision.inputDigest(), Status.RECORDED, outcome, recordedTool,
                replaceAttempt(decision.attempts(), done), decision.plan());
        State next = append(state, recorded);
        return accept(next, recorded);
    }

    /**
     * 记录一次调用失败（无回执）：按预留保守结算，并在允许时用原输入与屏障重试。
     *
     * @param state             当前状态
     * @param actionId          动作标识
     * @param attemptNo         尝试序号
     * @param attemptId         尝试标识
     * @param recoveryGeneration 回执所属代次
     * @param reason            失败原因
     * @return 处理结果
     */
    public static Result failAttempt(State state, String actionId, int attemptNo, String attemptId,
                                     long recoveryGeneration, String reason) {
        if (!state.sessionOpen()) {
            return reject(Verdict.REJECTED, REASON_SESSION_NOT_OPEN, state);
        }
        Decision decision = find(state, actionId);
        if (decision == null) {
            return reject(Verdict.UNKNOWN, "UNKNOWN_DECISION", state);
        }
        Attempt attempt = findAttempt(decision, attemptId);
        if (attempt == null || attempt.attemptNo() != attemptNo) {
            return reject(Verdict.UNKNOWN, "UNKNOWN_ATTEMPT", state);
        }
        if (decision.status() == Status.RECORDED) {
            return reject(Verdict.REJECTED, REASON_ALREADY_RECORDED, state);
        }
        if (decision.status() == Status.EXPIRED) {
            return reject(Verdict.REJECTED, REASON_ALREADY_EXPIRED, state);
        }
        if (attempt.settledDone()) {
            return reject(Verdict.REJECTED, REASON_ALREADY_SETTLED, state);
        }
        if (attempt.recoveryGeneration() != state.recoveryGeneration()) {
            return new Result(Verdict.STALE_GENERATION, "OLD_GENERATION", state, decision);
        }
        if (attempt.recoveryGeneration() != recoveryGeneration) {
            return reject(Verdict.REJECTED, REASON_GENERATION_MISMATCH, state);
        }
        String detail = reason == null ? "" : reason;
        return settleTechnical(state, decision, attempt, null,
                REASON_UNKNOWN_USAGE + ":" + detail, false);
    }

    /**
     * 可信宿主以原未消费状态记录一次**已知用量**的技术失败：保留原回执正文、来源与声明用量，
     * 按原输入与屏障有界重试。用于工具参数等静态合同在解析期就失败、但提供方已真实回执的场合。
     *
     * @param state  当前状态
     * @param reply  原提供方回执（正文、声明用量与来源）
     * @param reason 技术失败原因
     * @return 处理结果；同一回执再送回为 {@link Verdict#DUPLICATE}
     */
    public static Result rejectReply(State state, Reply reply, String reason) {
        if (!state.sessionOpen()) {
            return reject(Verdict.REJECTED, REASON_SESSION_NOT_OPEN, state);
        }
        if (!state.runId().equals(reply.runId())) {
            return reject(Verdict.REJECTED, REASON_RUN_MISMATCH, state);
        }
        Decision decision = find(state, reply.actionId());
        if (decision == null) {
            return reject(Verdict.UNKNOWN, "UNKNOWN_DECISION", state);
        }
        Attempt attempt = findAttempt(decision, reply.attemptId());
        if (attempt == null || attempt.attemptNo() != reply.attemptNo()) {
            return reject(Verdict.UNKNOWN, "UNKNOWN_ATTEMPT", state);
        }
        if (reply.recoveryGeneration() != attempt.recoveryGeneration()) {
            return reject(Verdict.REJECTED, REASON_GENERATION_MISMATCH, state);
        }
        if (attempt.settledDone()) {
            boolean same = attempt.replyReceived() && attempt.replyBody().equals(reply.body())
                    && Objects.equals(attempt.declaredUsage(), reply.usage())
                    && attempt.usageSource().equals(reply.usageSource());
            return same
                    ? new Result(Verdict.DUPLICATE, "", state, decision)
                    : reject(Verdict.REJECTED, REASON_IDENTITY_REUSE, state);
        }
        if (decision.status() != Status.OPEN) {
            return reject(Verdict.REJECTED, decision.status() == Status.RECORDED
                    ? REASON_ALREADY_RECORDED : REASON_ALREADY_EXPIRED, state);
        }
        if (attempt.recoveryGeneration() != state.recoveryGeneration()) {
            return new Result(Verdict.STALE_GENERATION, "OLD_GENERATION", state, decision);
        }
        String detail = reason == null || reason.isBlank() ? REASON_TOOL_ARGS_INVALID : reason;
        return settleTechnical(state, decision, attempt, reply, detail, true);
    }

    /**
     * 可信宿主在新代次接续一个旧代次未结算的尝试：保守结算旧尝试，并按原输入与屏障有界重试。
     *
     * @param state    当前状态
     * @param actionId 动作标识
     * @return 接续结果
     */
    public static Result resumeDecision(State state, String actionId) {
        if (!state.sessionOpen()) {
            return reject(Verdict.REJECTED, REASON_SESSION_NOT_OPEN, state);
        }
        Decision decision = find(state, actionId);
        if (decision == null) {
            return reject(Verdict.UNKNOWN, "UNKNOWN_DECISION", state);
        }
        if (decision.status() == Status.RECORDED) {
            return reject(Verdict.REJECTED, REASON_ALREADY_RECORDED, state);
        }
        if (decision.status() == Status.EXPIRED) {
            return reject(Verdict.REJECTED, REASON_ALREADY_EXPIRED, state);
        }
        Attempt last = decision.lastAttempt();
        if (last.settledDone()) {
            return reject(Verdict.REJECTED, REASON_ALREADY_SETTLED, state);
        }
        if (last.recoveryGeneration() == state.recoveryGeneration()) {
            return reject(Verdict.REJECTED, REASON_NOT_STALE, state);
        }
        return settleTechnical(state, decision, last, null, REASON_UNKNOWN_USAGE
                + ":STALE_GENERATION_RESUME", false);
    }

    // ------------------------------------------------------------------
    // 查询
    // ------------------------------------------------------------------

    /**
     * 按动作标识取决定。
     *
     * @param state    当前状态
     * @param actionId 动作标识
     * @return 决定；不存在时为空
     */
    public static Optional<Decision> decision(State state, String actionId) {
        return Optional.ofNullable(find(state, actionId));
    }

    /**
     * 最早未解决屏障；同刻按运行种子与动作标识稳定排序。
     *
     * @param state 当前状态
     * @return 最早屏障所属决定
     */
    public static Optional<Decision> earliestBarrier(State state) {
        Comparator<Decision> order = Comparator.comparingLong(Decision::barrierAtMillis)
                .thenComparing(decision -> WorldScheduler.fairOrder(state.seed(),
                        decision.actionId()))
                .thenComparing(Decision::actionId);
        return state.decisions().stream()
                .filter(decision -> decision.status() == Status.OPEN)
                .min(order);
    }

    /**
     * 已记录业务意图的动作到期：屏障加冻结的工具耗时。
     *
     * @param state    当前状态
     * @param actionId 动作标识
     * @return 动作到期模拟毫秒
     * @throws IllegalStateException    决定尚未记录为业务意图
     * @throws IllegalArgumentException 工具缺少冻结耗时
     * @throws ArithmeticException      时间加法溢出
     */
    public static long actionDueMillis(State state, String actionId) {
        Decision decision = find(state, actionId);
        if (decision == null || decision.status() != Status.RECORDED
                || decision.outcome() != Outcome.INTENT) {
            throw new IllegalStateException("决定尚未记录为业务意图：" + actionId);
        }
        return actionDue(decision, state.config(), decision.recordedTool());
    }

    /**
     * 记录的业务意图回执正文；INTENT 恢复时据此取得原动作全部参数。
     *
     * @param decision 已记录决定
     * @return 原始回执正文
     * @throws IllegalStateException 决定不是已记录的 INTENT
     */
    public static String recordedReplyBody(Decision decision) {
        if (decision.status() != Status.RECORDED || decision.outcome() != Outcome.INTENT) {
            throw new IllegalStateException("决定没有已记录的业务意图：" + decision.actionId());
        }
        return decision.lastAttempt().replyBody();
    }

    /**
     * 该人物剩余可用预算：运行上限与个人上限逐项取较小值，只扣未结算尝试的预留。
     *
     * @param state          当前状态
     * @param personPartyId  人物
     * @return 剩余额度；未登记个人上限时视为零
     */
    public static Usage headroom(State state, String personPartyId) {
        Config config = state.config();
        Usage runCap = config.budget().runCap();
        Usage personCap = config.budget().personCap().getOrDefault(personPartyId,
                zeroUsage(config));
        Usage outstandingRun = zeroUsage(config);
        Usage outstandingPerson = zeroUsage(config);
        for (Decision decision : state.decisions()) {
            for (Attempt attempt : decision.attempts()) {
                if (attempt.settledDone()) {
                    continue;
                }
                outstandingRun = outstandingRun.plus(attempt.reserved());
                if (decision.personPartyId().equals(personPartyId)) {
                    outstandingPerson = outstandingPerson.plus(attempt.reserved());
                }
            }
        }
        Usage runLeft = subtractFor(config, runCap, state.runUsage().plus(outstandingRun));
        Usage personLeft = subtractFor(config, personCap, state.personUsage()
                .getOrDefault(personPartyId, zeroUsage(config)).plus(outstandingPerson));
        return minFor(config, runLeft, personLeft);
    }

    /**
     * 预演一次结算后的剩余额度：把待结算金额计入已用，并排除该尝试的未结算预留。
     *
     * @param state             结算前状态
     * @param personPartyId     人物
     * @param settled           本次结算用量
     * @param excludedAttemptId 即将结算的尝试
     * @return 结算后的剩余额度
     */
    private static Usage headroomAfter(State state, String personPartyId, Usage settled,
                                       String excludedAttemptId) {
        Config config = state.config();
        Usage runCap = config.budget().runCap();
        Usage personCap = config.budget().personCap().getOrDefault(personPartyId,
                zeroUsage(config));
        Usage runUsed = state.runUsage().plus(settled);
        Usage personUsed = state.personUsage().getOrDefault(personPartyId, zeroUsage(config))
                .plus(settled);
        Usage outstandingRun = zeroUsage(config);
        Usage outstandingPerson = zeroUsage(config);
        for (Decision decision : state.decisions()) {
            for (Attempt attempt : decision.attempts()) {
                if (attempt.settledDone() || attempt.attemptId().equals(excludedAttemptId)) {
                    continue;
                }
                outstandingRun = outstandingRun.plus(attempt.reserved());
                if (decision.personPartyId().equals(personPartyId)) {
                    outstandingPerson = outstandingPerson.plus(attempt.reserved());
                }
            }
        }
        return minFor(config, subtractFor(config, runCap, runUsed.plus(outstandingRun)),
                subtractFor(config, personCap, personUsed.plus(outstandingPerson)));
    }

    /**
     * 场景累计已结算用量（只从决定与尝试派生，不维护第二份计数）；费用一律未知。
     *
     * @param state   当前状态
     * @param sceneId 场景标识
     * @return 已结算用量
     */
    public static Usage sceneUsage(State state, String sceneId) {
        requireText(sceneId, "场景");
        SceneTotals totals = sceneTotals(state, sceneId, null);
        return Usage.unknownCost(totals.usedAttempts(), totals.usedInput(), totals.usedOutput());
    }

    /**
     * 场景未结算预留（只从决定与尝试派生）；费用一律未知。
     *
     * @param state   当前状态
     * @param sceneId 场景标识
     * @return 未结算预留
     */
    public static Usage sceneReserved(State state, String sceneId) {
        requireText(sceneId, "场景");
        SceneTotals totals = sceneTotals(state, sceneId, null);
        return Usage.unknownCost(totals.reservedAttempts(), totals.reservedInput(),
                totals.reservedOutput());
    }

    /**
     * 该场景已观察到的最高版本路由；预算不足的零尝试终态也算已观察。
     *
     * @param state   当前状态
     * @param sceneId 场景标识
     * @return 最高版本路由；该场景还没有计划时为空
     */
    public static Optional<Route> latestRoute(State state, String sceneId) {
        requireText(sceneId, "场景");
        Route latest = null;
        for (Decision decision : state.decisions()) {
            ProviderPlan plan = decision.plan();
            if (plan == null || !plan.route().sceneId().equals(sceneId)) {
                continue;
            }
            if (latest == null || plan.route().revision() > latest.revision()) {
                latest = plan.route();
            }
        }
        return Optional.ofNullable(latest);
    }

    // ------------------------------------------------------------------
    // 序列化
    // ------------------------------------------------------------------

    /**
     * 序列化完整状态；读回时由记录构造与交叉校验共同验证语义。
     *
     * @param state 当前状态
     * @return JSON 文本
     */
    public static String toJson(State state) {
        try {
            return MAPPER.writeValueAsString(state);
        } catch (JsonProcessingException failure) {
            throw new IllegalArgumentException("无法序列化决定状态", failure);
        }
    }

    /**
     * 从 JSON 还原状态；身份、摘要、尝试连续性、用量累计与终态都会被验证。
     *
     * @param json JSON 文本
     * @return 还原状态
     * @throws IllegalArgumentException JSON 无法解析或语义不一致
     */
    public static State fromJson(String json) {
        requireText(json, "决定状态JSON");
        try {
            return MAPPER.readValue(json, State.class);
        } catch (JsonProcessingException failure) {
            throw new IllegalArgumentException("无效决定状态JSON", failure);
        }
    }

    // ------------------------------------------------------------------
    // 内部：状态转移
    // ------------------------------------------------------------------

    private static Result accept(State state, Decision decision) {
        return new Result(Verdict.ACCEPTED, "", state, decision);
    }

    private static Result reject(Verdict verdict, String reason, State state) {
        return new Result(verdict, reason, state, null);
    }

    private static State append(State state, Decision decision) {
        return append(state, decision, state.nextAttemptSequence());
    }

    private static State append(State state, Decision decision, long nextSequence) {
        List<Decision> decisions = new ArrayList<>(state.decisions());
        boolean replaced = false;
        for (int index = 0; index < decisions.size(); index++) {
            if (decisions.get(index).actionId().equals(decision.actionId())) {
                decisions.set(index, decision);
                replaced = true;
                break;
            }
        }
        if (!replaced) {
            decisions.add(decision);
        }
        return buildState(state, decisions, nextSequence);
    }

    private static State buildState(State base, List<Decision> decisions, long nextSequence) {
        Usage run = zeroUsage(base.config());
        Map<String, Usage> person = new TreeMap<>();
        for (Decision decision : decisions) {
            for (Attempt attempt : decision.attempts()) {
                if (!attempt.settledDone()) {
                    continue;
                }
                run = run.plus(attempt.settled());
                person.merge(decision.personPartyId(), attempt.settled(), Usage::plus);
            }
        }
        return new State(base.runId(), base.seed(), base.config(), base.recoveryGeneration(),
                base.sessionOpen(), decisions, run,
                Collections.unmodifiableMap(new TreeMap<>(person)), nextSequence);
    }

    /**
     * 保守结算一次尝试，并按剩余尝试次数与预算决定重试或过期。
     *
     * @param state     当前状态
     * @param decision  目标决定
     * @param attempt   未结算尝试
     * @param reply     回执；未知用量时为 null
     * @param reason    结算原因
     * @param useDeclared 是否采用回执声明的实际用量
     * @return 处理结果
     */
    private static Result settleTechnical(State state, Decision decision, Attempt attempt,
                                          Reply reply, String reason, boolean useDeclared) {
        Usage declared = reply == null ? null : reply.usage();
        Usage settled = attempt.reserved();
        String body = reply == null ? "" : reply.body();
        String source = reply == null ? "" : reply.usageSource();
        boolean overrun = declared != null && exceedsReservation(declared, attempt.reserved());
        if (useDeclared && reply != null) {
            if (overrun) {
                // 已知声明超过本 attempt 预留：保留真实声明，按预留保守结算以便全局阻断
                reason = REASON_USAGE_EXCEEDS_RESERVATION;
            } else {
                try {
                    settled = settleUsage(state.config(), declared);
                } catch (ReplyFailure failure) {
                    settled = attempt.reserved();
                    reason = failure.reason;
                }
            }
        }
        boolean liveOverrun = state.config().live() && overrun;
        // 已有超额（来自任何已确认尝试）同样禁止自动重试：当前回执 guard 之外再查派生阻断
        boolean liveBlocked = state.config().live() && liveBudgetBlocked(state);
        boolean canRetry = !liveOverrun && !liveBlocked
                && decision.attempts().size() < state.config().limits().maxAttemptsPerDecision();
        Usage reserved = reservationFor(state.config(), decision);
        boolean budget = canRetry
                && coversFor(state.config(),
                    headroomAfter(state, decision.personPartyId(), settled, attempt.attemptId()),
                    reserved)
                && sceneCoversAfter(state, decision, settled, attempt.attemptId(), reserved);
        if (canRetry && !budget) {
            reason += ":" + REASON_NO_RETRY_BUDGET;
        }
        Attempt done = new Attempt(attempt.attemptId(), attempt.attemptNo(),
                attempt.recoveryGeneration(), attempt.inputDigest(), attempt.reserved(), settled,
                reply == null ? null : reply.usage(), reply != null,
                body, source, Outcome.TECHNICAL_FAILED, reason);

        List<Attempt> attempts = replaceAttempt(decision.attempts(), done);
        if (!budget) {
            Decision expired = withAttempts(decision, attempts, Status.EXPIRED,
                    Outcome.TECHNICAL_FAILED, "");
            State next = append(state, expired);
            return new Result(Verdict.ACCEPTED, canRetry ? REASON_NO_RETRY_BUDGET : "", next, expired);
        }
        long sequence = state.nextAttemptSequence();
        Attempt retry = new Attempt(ATTEMPT_PREFIX + sequence, attempts.size() + 1,
                state.recoveryGeneration(), decision.inputDigest(), reserved,
                zeroUsage(state.config()), null, false, "", "", Outcome.NONE, "");
        attempts.add(retry);
        Decision reopened = withAttempts(decision, attempts, Status.OPEN,
                Outcome.TECHNICAL_FAILED, "");
        State next = buildState(state, replaceDecision(state.decisions(), reopened),
                Math.addExact(sequence, 1L));
        return accept(next, reopened);
    }

    private static Decision withAttempts(Decision decision, List<Attempt> attempts, Status status,
                                         Outcome outcome, String recordedTool) {
        return new Decision(decision.runId(), decision.actionId(), decision.personPartyId(),
                decision.wakeReason(), decision.decisionAtMillis(), decision.barrierAtMillis(),
                decision.cutoffPosition(), decision.cutoffTimeMillis(),
                decision.toolContractVersion(), decision.allowedTools(), decision.inputText(),
                decision.inputDigest(), status, outcome, recordedTool, attempts, decision.plan());
    }

    private static List<Decision> replaceDecision(List<Decision> decisions, Decision decision) {
        List<Decision> copy = new ArrayList<>(decisions);
        for (int index = 0; index < copy.size(); index++) {
            if (copy.get(index).actionId().equals(decision.actionId())) {
                copy.set(index, decision);
                return copy;
            }
        }
        copy.add(decision);
        return copy;
    }

    private static List<Attempt> replaceAttempt(List<Attempt> attempts, Attempt replacement) {
        List<Attempt> copy = new ArrayList<>(attempts);
        for (int index = 0; index < copy.size(); index++) {
            if (copy.get(index).attemptId().equals(replacement.attemptId())) {
                copy.set(index, replacement);
                return copy;
            }
        }
        throw new IllegalStateException("尝试不存在：" + replacement.attemptId());
    }

    // ------------------------------------------------------------------
    // 内部：校验与计算
    // ------------------------------------------------------------------

    /** 取出已记录正文里的工具名；正文不合法时返回 null，由调用方按不一致处理。 */
    private static String bodyTool(String body) {
        try {
            JsonNode node = MAPPER.readTree(body);
            if (node != null && node.isObject() && node.get("tool") != null
                    && node.get("tool").isTextual()) {
                return node.get("tool").asText();
            }
        } catch (JsonProcessingException malformed) {
            return null;
        }
        return null;
    }

    /** @return 最后一条尝试的回执正文；无尝试时为空串 */
    private static String lastAttemptOf(List<Attempt> attempts) {
        return attempts.isEmpty() ? "" : attempts.get(attempts.size() - 1).replyBody();
    }

    private static Decision find(State state, String actionId) {
        for (Decision decision : state.decisions()) {
            if (decision.actionId().equals(actionId)) {
                return decision;
            }
        }
        return null;
    }

    private static Attempt findAttempt(Decision decision, String attemptId) {
        for (Attempt attempt : decision.attempts()) {
            if (attempt.attemptId().equals(attemptId)) {
                return attempt;
            }
        }
        return null;
    }

    private static boolean sameFrozenInput(Decision decision, OpenRequest request) {
        return decision.personPartyId().equals(request.personPartyId())
                && decision.wakeReason().equals(request.wakeReason())
                && decision.decisionAtMillis() == request.decisionAtMillis()
                && decision.cutoffPosition() == request.cutoffPosition()
                && decision.cutoffTimeMillis() == request.cutoffTimeMillis()
                && decision.toolContractVersion().equals(request.toolContractVersion())
                && decision.allowedTools().equals(normalizeTools(request.allowedTools()))
                && decision.inputText().equals(request.inputText())
                && Objects.equals(decision.plan(), request.plan());
    }

    private static Usage reservation(Config config) {
        return config.live()
                ? Usage.unknownCost(1, config.limits().perCallInputTokens(),
                        config.limits().perCallOutputTokens())
                : new Usage(1, config.limits().perCallInputTokens(),
                        config.limits().perCallOutputTokens(), new BigDecimal("0.00"));
    }

    /** 该决定每次尝试的预留：有计划按计划冻结，没有计划沿用旧单次上限。 */
    private static Usage reservationFor(Config config, Decision decision) {
        ProviderPlan plan = decision.plan();
        if (plan != null) {
            return Usage.unknownCost(1, plan.reservedInputTokens(),
                    plan.route().maxOutputTokens());
        }
        return reservation(config);
    }

    /** @return 声明用量是否超过该次尝试的预留 */
    private static boolean exceedsReservation(Usage usage, Usage reserved) {
        return usage.inputTokens() > reserved.inputTokens()
                || usage.outputTokens() > reserved.outputTokens();
    }

    private static Usage settleUsage(Config config, Usage usage) {
        if (usage == null) {
            throw new ReplyFailure(REASON_UNKNOWN_USAGE);
        }
        if (usage.attempts() != 1L) {
            throw new ReplyFailure(REASON_USAGE_ATTEMPTS_INVALID);
        }
        if ((config.live() && usage.costKnown())
                || (!config.live() && (usage.cost() == null || usage.cost().signum() != 0))) {
            throw new ReplyFailure(REASON_USAGE_COST_INVALID);
        }
        if (usage.inputTokens() > config.limits().perCallInputTokens()
                || usage.outputTokens() > config.limits().perCallOutputTokens()) {
            throw new ReplyFailure(REASON_USAGE_EXCEEDS_RESERVATION);
        }
        return usage;
    }

    // ------------------------------------------------------------------
    // profile 相关零值、比较与派生阻断
    // ------------------------------------------------------------------

    /** @return 该档案下的零用量：旧档案已知 0.00，live 档案费用未知 */
    private static Usage zeroUsage(Config config) {
        return config.live() ? Usage.unknownCost(0, 0, 0) : Usage.zero();
    }

    /** @return 是否是零计数（费用可已知 0.00 或未知） */
    private static boolean zeroLike(Usage usage) {
        if (usage.attempts() != 0L || usage.inputTokens() != 0L || usage.outputTokens() != 0L) {
            return false;
        }
        return usage.cost() == null || usage.cost().signum() == 0;
    }

    /** 预算比较：live 只按计数，旧档案仍要求已知费用。 */
    private static boolean coversFor(Config config, Usage cap, Usage used) {
        if (config.live()) {
            return cap.attempts() >= used.attempts() && cap.inputTokens() >= used.inputTokens()
                    && cap.outputTokens() >= used.outputTokens();
        }
        return cap.covers(used);
    }

    private static Usage subtractFor(Config config, Usage cap, Usage used) {
        long attempts = Math.max(0L, cap.attempts() - used.attempts());
        long input = Math.max(0L, cap.inputTokens() - used.inputTokens());
        long output = Math.max(0L, cap.outputTokens() - used.outputTokens());
        if (config.live()) {
            return Usage.unknownCost(attempts, input, output);
        }
        BigDecimal cost = cap.cost().subtract(used.cost());
        if (cost.signum() < 0) {
            cost = new BigDecimal("0.00");
        }
        return new Usage(attempts, input, output, cost);
    }

    private static Usage minFor(Config config, Usage left, Usage right) {
        long attempts = Math.min(left.attempts(), right.attempts());
        long input = Math.min(left.inputTokens(), right.inputTokens());
        long output = Math.min(left.outputTokens(), right.outputTokens());
        if (config.live()) {
            return Usage.unknownCost(attempts, input, output);
        }
        return new Usage(attempts, input, output, left.cost().min(right.cost()));
    }

    // ------------------------------------------------------------------
    // 场景预算派生：只从决定与尝试计算，不维护第二份计数
    // ------------------------------------------------------------------

    /** 某一场景的已结算与未结算汇总。 */
    private record SceneTotals(long usedAttempts, long usedInput, long usedOutput,
                               long reservedAttempts, long reservedInput,
                               long reservedOutput) {
    }

    private static SceneTotals sceneTotals(State state, String sceneId, String excludedAttemptId) {
        long usedAttempts = 0;
        long usedInput = 0;
        long usedOutput = 0;
        long reservedAttempts = 0;
        long reservedInput = 0;
        long reservedOutput = 0;
        for (Decision decision : state.decisions()) {
            ProviderPlan plan = decision.plan();
            if (plan == null || !plan.route().sceneId().equals(sceneId)) {
                continue;
            }
            for (Attempt attempt : decision.attempts()) {
                if (attempt.settledDone()) {
                    usedAttempts = Math.addExact(usedAttempts, 1L);
                    usedInput = Math.addExact(usedInput, attempt.settled().inputTokens());
                    usedOutput = Math.addExact(usedOutput, attempt.settled().outputTokens());
                } else if (!attempt.attemptId().equals(excludedAttemptId)) {
                    reservedAttempts = Math.addExact(reservedAttempts, 1L);
                    reservedInput = Math.addExact(reservedInput, attempt.reserved().inputTokens());
                    reservedOutput = Math.addExact(reservedOutput, attempt.reserved().outputTokens());
                }
            }
        }
        return new SceneTotals(usedAttempts, usedInput, usedOutput, reservedAttempts,
                reservedInput, reservedOutput);
    }

    /** 新请求的 scene 预算：上限取该场景已观察到的最高版本路由（含本请求）。 */
    private static boolean sceneCovers(State state, ProviderPlan plan, Usage reserved) {
        String sceneId = plan.route().sceneId();
        try {
            Route cap = latestRoute(state, sceneId).orElse(null);
            if (cap == null || cap.revision() < plan.route().revision()) {
                cap = plan.route();
            }
            SceneTotals totals = sceneTotals(state, sceneId, null);
            long usedTokens = Math.addExact(totals.usedInput(), totals.usedOutput());
            long outstandingTokens = Math.addExact(totals.reservedInput(),
                    totals.reservedOutput());
            long newTokens = Math.addExact(reserved.inputTokens(), reserved.outputTokens());
            long calls = Math.addExact(Math.addExact(totals.usedAttempts(),
                    totals.reservedAttempts()), 1L);
            return Math.addExact(Math.addExact(usedTokens, outstandingTokens), newTokens)
                    <= cap.maxTotalTokens() && calls <= cap.maxCalls();
        } catch (ArithmeticException overflow) {
            return false;
        }
    }

    /** retry 的 scene 预算：上限仍取该场景当前已观察的最新路由，不能借旧高 cap 绕过。 */
    private static boolean sceneCoversAfter(State state, Decision decision, Usage settled,
                                            String excludedAttemptId, Usage reserved) {
        ProviderPlan plan = decision.plan();
        if (plan == null) {
            return true;
        }
        String sceneId = plan.route().sceneId();
        try {
            Route cap = latestRoute(state, sceneId).orElse(plan.route());
            SceneTotals totals = sceneTotals(state, sceneId, excludedAttemptId);
            long usedInput = Math.addExact(totals.usedInput(), settled.inputTokens());
            long usedOutput = Math.addExact(totals.usedOutput(), settled.outputTokens());
            long usedAttempts = Math.addExact(totals.usedAttempts(), settled.attempts());
            long usedTokens = Math.addExact(usedInput, usedOutput);
            long outstandingTokens = Math.addExact(totals.reservedInput(),
                    totals.reservedOutput());
            long newTokens = Math.addExact(reserved.inputTokens(), reserved.outputTokens());
            long calls = Math.addExact(Math.addExact(usedAttempts, totals.reservedAttempts()), 1L);
            return Math.addExact(Math.addExact(usedTokens, outstandingTokens), newTokens)
                    <= cap.maxTotalTokens() && calls <= cap.maxCalls();
        } catch (ArithmeticException overflow) {
            return false;
        }
    }

    /** 全状态中已观察到的最高路由版本；没有任何计划时为 -1。 */
    private static long highestRevision(State state) {
        long highest = -1L;
        for (Decision decision : state.decisions()) {
            ProviderPlan plan = decision.plan();
            if (plan != null && plan.route().revision() > highest) {
                highest = plan.route().revision();
            }
        }
        return highest;
    }

    /** 该场景在该版本上已绑定的路由；没有时返回 null。 */
    private static Route routeAt(State state, String sceneId, long revision) {
        for (Decision decision : state.decisions()) {
            ProviderPlan plan = decision.plan();
            if (plan != null && plan.route().sceneId().equals(sceneId)
                    && plan.route().revision() == revision) {
                return plan.route();
            }
        }
        return null;
    }

    /**
     * 从已确认尝试的声明与预留派生 live 阻断：任一已知声明超过其预留即冻结。
     *
     * @param state 当前状态
     * @return 需要阻断新的 live 调用时返回 true
     */
    public static boolean liveBudgetBlocked(State state) {
        if (!state.config().live()) {
            return false;
        }
        for (Decision decision : state.decisions()) {
            for (Attempt attempt : decision.attempts()) {
                Usage declared = attempt.declaredUsage();
                if (declared == null) {
                    continue;
                }
                if (declared.inputTokens() > attempt.reserved().inputTokens()
                        || declared.outputTokens() > attempt.reserved().outputTokens()) {
                    return true;
                }
            }
        }
        return false;
    }

    private static Long actionDuration(Config config, String tool, String input) {
        if (PersonalAccountOpening.TOOL.equals(tool) || PersonalProperty.TOOL.equals(tool) || tool.startsWith("labor.")) {
            try {
                var root = MAPPER.readTree(input);
                if (root == null || !root.path("person").isTextual()) return null;
                if (PersonalProperty.TOOL.equals(tool)) {
                    var offer=root.at("/engineering/personalPropertyApplication");
                    if (!DecisionRun.includesPersonalProperty(offer.path("version").textValue())
                            || !root.path("person").equals(offer.path("personPartyId"))) return null;
                } else if (PersonalAccountOpening.TOOL.equals(tool)) {
                    var offer = root.at("/engineering/personalAccountApplication");
                    if (!DecisionRun.includesPersonalAccount(offer.path("version").textValue())
                            || !root.path("person").equals(offer.path("personPartyId"))) return null;
                } else {
                    var labor = root.at("/engineering/namedLabor");
                    if (!DecisionRun.includesNamedLabor(labor.path("version").textValue())
                            || !root.path("person").equals(labor.path("personPartyId"))) return null;
                    boolean offered = false;
                    for (var name : labor.path("tools")) if (tool.equals(name.textValue())) offered = true;
                    if (!offered) return null;
                }
            } catch (JsonProcessingException invalid) { return null; }
        }
        return DecisionRun.toolDuration(config, tool);
    }

    private static long actionDue(Decision decision, Config config, String tool) {
        Long millis = actionDuration(config, tool, decision.inputText());
        if (millis == null) {
            throw new IllegalArgumentException("工具缺少冻结动作耗时：" + tool);
        }
        if (TOOL_WAIT.equals(tool)) {
            throw new IllegalArgumentException("观望没有业务动作到期");
        }
        return Math.addExact(decision.barrierAtMillis(), millis);
    }

    private static Parsed parse(Config config, List<String> allowedTools, String body, String inputText) {
        JsonNode node;
        try {
            node = MAPPER.readTree(body);
        } catch (JsonProcessingException failure) {
            throw new ReplyFailure(REASON_BAD_REPLY_SHELL);
        }
        if (node == null || !node.isObject()) {
            throw new ReplyFailure(REASON_BAD_REPLY_SHELL);
        }
        try { node = RoleDeliberation.validatedAction(inputText, node); }
        catch (IllegalArgumentException invalid) { throw new ReplyFailure("BAD_DELIBERATION"); }
        Set<String> fields = new LinkedHashSet<>();
        node.fieldNames().forEachRemaining(fields::add);
        if (!fields.contains("tool") || !node.get("tool").isTextual()) {
            throw new ReplyFailure(REASON_BAD_REPLY_SHELL);
        }
        String tool = node.get("tool").asText();
        if (tool.isBlank() || !allowedTools.contains(tool)) {
            throw new ReplyFailure(REASON_UNKNOWN_TOOL);
        }
        if (TOOL_WAIT.equals(tool)) {
            if (fields.size() != 1) {
                throw new ReplyFailure(REASON_WAIT_WITH_ARGS);
            }
            return new Parsed(tool, true);
        }
        if (!fields.equals(Set.of("tool", "args"))) {
            throw new ReplyFailure(REASON_BAD_REPLY_SHELL);
        }
        if (!node.get("args").isObject()) {
            throw new ReplyFailure(REASON_BAD_REPLY_SHELL);
        }
        if (actionDuration(config, tool, inputText) == null) {
            throw new ReplyFailure(REASON_UNKNOWN_TOOL);
        }
        return new Parsed(tool, false);
    }

    private static List<String> normalizeTools(List<String> tools) {
        if (tools == null || tools.isEmpty()) {
            throw new IllegalArgumentException("允许工具不能为空");
        }
        TreeMap<String, Boolean> sorted = new TreeMap<>();
        for (String tool : tools) {
            requireText(tool, "工具");
            sorted.put(tool, Boolean.TRUE);
        }
        List<String> ordered = new ArrayList<>(sorted.keySet());
        if (!ordered.contains(TOOL_WAIT)) {
            throw new IllegalArgumentException("允许工具必须包含 " + TOOL_WAIT);
        }
        return List.copyOf(ordered);
    }

    private static String canonicalDigest(String toolContractVersion, List<String> tools,
                                          String inputText) {
        ObjectNode node = MAPPER.createObjectNode();
        node.put("domain", DIGEST_DOMAIN);
        node.put("toolContractVersion", toolContractVersion);
        ArrayNode array = node.putArray("allowedTools");
        tools.forEach(array::add);
        node.put("inputText", inputText);
        String canonical;
        try {
            canonical = MAPPER.writeValueAsString(node);
        } catch (JsonProcessingException failure) {
            throw new IllegalArgumentException("无法生成规范输入编码", failure);
        }
        return sha256(canonical);
    }

    private static String sha256(String text) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(text.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("运行环境缺少 SHA-256", impossible);
        }
    }

    private static long sequenceOf(String attemptId) {
        if (attemptId == null || !attemptId.startsWith(ATTEMPT_PREFIX)) {
            throw new IllegalArgumentException("尝试标识格式非法：" + attemptId);
        }
        try {
            long value = Long.parseLong(attemptId.substring(ATTEMPT_PREFIX.length()));
            if (value < 1) {
                throw new IllegalArgumentException("尝试序号必须从 1 开始：" + attemptId);
            }
            return value;
        } catch (NumberFormatException failure) {
            throw new IllegalArgumentException("尝试标识格式非法：" + attemptId, failure);
        }
    }

    private static void requireText(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + "不能为空");
        }
    }

    private static void requireDigest(String digest) {
        requireText(digest, "输入摘要");
        if (digest.length() != 64) {
            throw new IllegalArgumentException("输入摘要必须是 64 位十六进制：" + digest);
        }
    }

    /** 解析后的回执意图。 */
    private record Parsed(String tool, boolean abstain) {
    }

    /** 回执校验失败，按技术失败处理。 */
    private static final class ReplyFailure extends RuntimeException {
        private final String reason;

        private ReplyFailure(String reason) {
            super(reason, null, false, false);
            this.reason = reason;
        }
    }
}
