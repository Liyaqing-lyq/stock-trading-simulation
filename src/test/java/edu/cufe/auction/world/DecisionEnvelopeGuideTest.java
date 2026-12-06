package edu.cufe.auction.world;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import edu.cufe.auction.model.OrderType;
import edu.cufe.auction.model.Side;
import edu.cufe.auction.world.composed.ComposedIndustryScenario;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class DecisionEnvelopeGuideTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    @TempDir Path directory;

    @Test void previousOpeningRetainsTheExactReplyContractSentToBea() throws Exception {
        try (var world = ComposedIndustryScenario.openEditorialTenCompanyStudy(directory.resolve("v5.journal"))) {
            var input = world.autonomyRoleObservation("bea");
            assertTrue(input.at("/engineering/decisionEnvelopeGuide").isMissingNode());
            String contract = input.at("/engineering/deliberation/replyContract").textValue();
            // v5 全员校准原始 call-81 的 replyContract UTF-8 SHA-256。
            assertEquals("7a06b107dd078a6941e659f3063a9b19992f42f0382f151a0e184f6c5b91467c",
                    HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(contract.getBytes(StandardCharsets.UTF_8))));
        }
    }

    @Test void currentGuideMatchesTheActualReplyParserAtItsBoundaries() throws Exception {
        try (var world = ComposedIndustryScenario.openPersonalTenCompanyStudy(directory.resolve("v6.journal"))) {
            world.beginDecisionSession("typed-session");
            var route = new DecisionModel.Route("media", "key-1", "deepseek-flash", 1, 60, 1_000_000, 1024, 1, "lifecycle-v1", null);
            world.openDecisions("typed-open", List.of(new DecisionRun.Request("bea", "typed-bea", "wake", route)));
            var call = world.dispatchLiveDecision("typed-dispatch", "typed-bea").call();
            assertNotNull(call);
            var state = world.snapshot().decisions().orElseThrow().state();
            var input = JSON.readTree(call.inputText());
            String contract = input.at("/engineering/deliberation/replyContract").textValue();
            assertEquals(RunManifest.TYPED_REVIEW_FIELDS, input.at("/engineering/decisionEnvelopeGuide").textValue());
            assertEquals("等待通常省略args，也接受空对象{}。完整字段见engineering.deliberation.replyContract。",
                    input.at("/engineering/decisionGuide/waitContract").textValue());
            assertEquals(call.inputText().indexOf("字段名不得重复"), call.inputText().lastIndexOf("字段名不得重复"));
            for (String phrase : List.of("顶层decision是对象", "engineering.deliberation.objectives", "含非空白字符",
                    "1至600个UTF-16单元", "JSON整数", "1至2592000000毫秒", "decision.publicPostWake", "IMMEDIATE或ON_REVIEW",
                    "空对象{}", "字段名不得重复", "最多" + state.config().limits().maxReplyChars() + "个UTF-16单元")) {
                assertTrue(contract.contains(phrase), phrase);
            }

            var reply = JSON.createObjectNode().put("tool", "role.wait");
            var fields = reply.putObject("decision");
            fields.put("objective", input.at("/engineering/deliberation/objectives/0/id").textValue());
            String fullBasis = "🌱".repeat(300);
            fields.put("basis", fullBasis).put("reviewAfterMillis", RolePlanningContext.MAX_REVIEW_AFTER_MILLIS);
            assertEquals(DecisionModel.Outcome.WAIT, parse(state, call, reply.toString()).outcome());
            fields.put("publicPostWake", "ON_REVIEW");
            reply.putObject("args");
            assertEquals(DecisionModel.Outcome.WAIT, parse(state, call, reply.toString()).outcome());
            fields.put("basis", fullBasis + "甲");
            assertEquals("BAD_DELIBERATION", parse(state, call, reply.toString()).lastAttempt().reason());
            fields.put("basis", "  ");
            assertEquals("BAD_DELIBERATION", parse(state, call, reply.toString()).lastAttempt().reason());
            fields.put("basis", "查阅本人资料").put("reviewAfterMillis", 1);

            // 复现原始 #81：查资料时附等待专用字段。只移除该字段，同一冻结观察可受理查询。
            reply.put("tool", "role.library.search");
            ((ObjectNode) reply.required("args")).put("query", "桥");
            assertEquals("BAD_DELIBERATION", parse(state, call, reply.toString()).lastAttempt().reason());
            fields.remove("publicPostWake");
            assertEquals(DecisionModel.Outcome.INTENT, parse(state, call, reply.toString()).outcome());
            reply.put("publicPostWake", "IMMEDIATE");
            assertEquals("BAD_REPLY_SHELL", parse(state, call, reply.toString()).lastAttempt().reason());
            reply.remove("publicPostWake");
            assertEquals("BAD_REPLY_SHELL", parse(state, call, reply + " {}").lastAttempt().reason());
            assertEquals("BAD_REPLY_SHELL", parse(state, call,
                    reply.toString().replace("\"tool\":", "\"tool\":\"role.wait\",\"tool\":")).lastAttempt().reason());
        }
    }

    private DecisionModel.Decision parse(DecisionModel.State state, DecisionRun.Call call, String body) {
        var reply = new DecisionModel.Reply(call.runId(), call.actionId(), call.attemptId(), call.attemptNo(),
                call.recoveryGeneration(), body, DecisionModel.Usage.unknownCost(1, 60, 20), "typed-field-fixture");
        return DecisionModel.submitReply(state, reply).decision();
    }

    @Test void onlyAnExplicitCancellationMayCarryTheRedundantImmediateReminder() {
        var input = JSON.createObjectNode().put("time", 34_316_000);
        var engineering = input.putObject("engineering");
        engineering.put("roleContextVersion", RoleDeliberation.CONTEXTUAL_VERSION)
                .put("marketSessionWakePolicy", RunManifest.ROLE_EXPOSURE_CHOICE);
        engineering.putObject("deliberation").putArray("objectives").addObject().put("id", "household:household-017");
        var reply = JSON.createObjectNode().put("tool", PersonalMarket.CANCEL);
        reply.putObject("args").put("accountId", "HOUSEHOLD-017").put("orderRef", "HOUSEHOLD-017/2");
        var statement = reply.putObject("decision").put("objective", "household:household-017")
                .put("basis", "撤掉9.50元的卖单，保留10元卖单。").put("reviewAfterMillis", 1_800_000)
                .put("marketSessionWake", "IMMEDIATE");
        assertThrows(IllegalArgumentException.class, () -> RoleDeliberation.validatedAction(input.toString(), reply));
        engineering.put("personalCancelWakePolicy", "ignore-immediate-on-cancel-v1");
        var expected = reply.deepCopy();
        expected.remove("decision");
        assertEquals(expected, RoleDeliberation.validatedAction(input.toString(), reply));
        assertEquals("IMMEDIATE", statement.get("marketSessionWake").textValue());
        for (String wake : List.of("ON_REVIEW", "IGNORE", "")) {
            statement.put("marketSessionWake", wake);
            assertThrows(IllegalArgumentException.class, () -> RoleDeliberation.validatedAction(input.toString(), reply));
        }
        statement.put("marketSessionWake", "IMMEDIATE").put("publicPostWake", "IMMEDIATE");
        assertThrows(IllegalArgumentException.class, () -> RoleDeliberation.validatedAction(input.toString(), reply));
        statement.remove("publicPostWake");
        reply.put("tool", PersonalMarket.SUBMIT);
        assertThrows(IllegalArgumentException.class, () -> RoleDeliberation.validatedAction(input.toString(), reply));
    }

    @Test void residentCancelsOnlyTheNamedOrderAndTheRawStatementReopens() throws Exception {
        Path file = directory.resolve("resident-cancel.journal");
        String account = "HOUSEHOLD-017";
        String person = "household-017";
        String action = "resident-cancel";
        String raw;
        try (var world = ComposedIndustryScenario.openHouseholdMarket(file, 30)) {
            world.scheduleOrder("keep", "keep", MarketSessions.OPEN, person, account, "MV1", Side.SELL,
                    OrderType.LIMIT, new BigDecimal("10.00"), 300);
            world.scheduleOrder("remove", "remove", MarketSessions.OPEN, person, account, "MV1", Side.SELL,
                    OrderType.LIMIT, new BigDecimal("9.50"), 300);
            world.advanceTo(MarketSessions.OPEN);
            long before = SecuritiesLedger.available(world.snapshot().securities().orElseThrow(), account, "MV1", 0);
            world.beginDecisionSession("resident-session");
            var route = new DecisionModel.Route("trading", "key-1", "deepseek-flash", 1, 25, 1_000_000, 2048, 1);
            world.openDecisions("open", List.of(new DecisionRun.Request(person, action, "wake", route,
                    null, null, null, DecisionRun.HOUSEHOLD_MARKET_GUIDE_V1)));
            var call = world.dispatchLiveDecision("dispatch", action).call();
            assertNotNull(call);
            var input = JSON.readTree(call.inputText());
            assertEquals(account + "/2", input.at("/engineering/personalMarket/openOrders/1/orderRef").textValue());
            assertTrue(input.at("/engineering/deliberation/replyContract").textValue().contains("撤单"));
            var reply = JSON.createObjectNode().put("tool", PersonalMarket.CANCEL);
            reply.putObject("args").put("accountId", account).put("orderRef", account + "/2");
            reply.putObject("decision").put("objective", "household:" + person)
                    .put("basis", "HY1卖300股已成交，现金升至3035.59，其中2700于86400000零时可转出，已足额覆盖61217000到期的2349.15必需账单（仅迟数小时待补）。故不必再在9.50亏损卖MV1，撤掉该低价单以免无谓损失150元；保留10.00成本价卖单继续等真实买盘。")
                    .put("reviewAfterMillis", 1_800_000)
                    .put("marketSessionWake", "IMMEDIATE");
            raw = reply.toString();
            var completion = new DecisionModel.Reply(call.runId(), action, call.attemptId(), call.attemptNo(),
                    call.recoveryGeneration(), raw, DecisionModel.Usage.unknownCost(1, 100, 30), "fixture");
            assertEquals(WorldRuntime.CompletionOffer.QUEUED,
                    world.offerLiveDecisionCompletion(LiveCompletionInbox.Completion.business(completion)));
            world.drainDecisionCallbacks();
            var ref = world.snapshot().decisions().orElseThrow().actionRef(action);
            assertNotNull(ref);
            world.advanceTo(ref.dueMillis());
            assertEquals(before + 300, SecuritiesLedger.available(world.snapshot().securities().orElseThrow(), account, "MV1", 0));
            assertTrue(world.snapshot().exchange().orElseThrow().report(ref.taskId()).accepted());
        }
        try (var world = ComposedIndustryScenario.openHouseholdMarket(file, 30)) {
            var orders = PersonalMarket.ownOrders(world.snapshot().exchange().orElseThrow(), account);
            assertTrue(orders.get(account + "/1").live());
            assertEquals(WorldExchange.OrderStatus.CANCELLED, orders.get(account + "/2").status());
            var decision = world.snapshot().decisions().orElseThrow().state().decisions().get(0);
            assertEquals(raw, decision.lastAttempt().replyBody());
            assertEquals(DecisionModel.Outcome.INTENT, decision.outcome());
        }
    }
}
