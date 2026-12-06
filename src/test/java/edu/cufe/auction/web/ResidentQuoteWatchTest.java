package edu.cufe.auction.web;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import edu.cufe.auction.model.OrderType;
import edu.cufe.auction.model.Side;
import edu.cufe.auction.world.DecisionModel;
import edu.cufe.auction.world.DecisionRun;
import edu.cufe.auction.world.HouseholdMarketOpening;
import edu.cufe.auction.world.InformationModel;
import edu.cufe.auction.world.LiveCompletionInbox;
import edu.cufe.auction.world.OpenFundUnits;
import edu.cufe.auction.world.RoleInputTables;
import edu.cufe.auction.world.RoleTradingModel;
import edu.cufe.auction.world.RunManifest;
import edu.cufe.auction.world.WorldRoleSession;
import edu.cufe.auction.world.WorldRuntime;
import edu.cufe.auction.world.composed.ComposedIndustryScenario;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class ResidentQuoteWatchTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String GUIDE = DecisionRun.HOUSEHOLD_MARKET_GUIDE_V1;
    private static final long OPEN = 570 * 60_000L, WAIT_AT = OPEN + 100;
    private static final long UNTIL = WAIT_AT + 20_000, REVIEW = WAIT_AT + 60_000;
    @TempDir Path directory;

    @Test void reopenedHouseholdsReactOnlyToExecutableWatchedPricesOrTheirOwnBusiness() throws Exception {
        Path file = directory.resolve("watched.journal");
        JsonNode emptyMarket;
        try (var world = ComposedIndustryScenario.openHouseholdMarket(file, 30)) {
            world.advanceTo(OPEN);
            var empty = (ObjectNode) world.autonomyRoleObservation(HouseholdMarketOpening.personId(17));
            RoleInputTables.expand(empty);
            emptyMarket = empty.at("/profile/market").deepCopy();
            order(world, "own-ask", 17, "MV1", Side.SELL, "9.40");
            world.advanceTo(WAIT_AT);
            world.beginDecisionSession("start");
            waitForReview(world, 17, JSON.createObjectNode().put("symbol", "MV1").put("untilMillis", UNTIL)
                    .put("bidAtLeast", "9.20").put("askAtMost", "9.40"));
            waitForReview(world, 24, JSON.createObjectNode().put("symbol", "MV1").put("untilMillis", UNTIL));
            waitForReview(world, 22, null);
            world.advanceTo(WAIT_AT + 1100);
        }

        var opened = new AtomicReference<WorldRuntime>();
        try (var host = new WorldWebHost(() -> {
            var world = ComposedIndustryScenario.openHouseholdMarket(file, 30);
            opened.set(world);
            return new WorldWebHost.Opened(world, world.profile().manifest().runId());
        })) {
            host.adminSnapshot();
            host.call(() -> {
                var world = opened.get();
                var owner = observation(world, 17);
                var plainOwner = (ObjectNode) world.autonomyRoleObservation(HouseholdMarketOpening.personId(17));
                RoleInputTables.expand(plainOwner);
                var sameAccountWithEmptyQuotes = plainOwner.deepCopy();
                sameAccountWithEmptyQuotes.withObject("/profile").set("market", emptyMarket);
                // 本人业务回报独立即时提醒；这里固定账户和回报，单独检查本人独占的新报价。
                assertFalse(wakes(host, sameAccountWithEmptyQuotes, plainOwner), "无字段指南时也不能把自己的卖一当成对手");
                assertEquals(UNTIL, owner.at("/engineering/deliberation/recentDecisions/0/ownStatement/marketWatch/untilMillis").longValue());
                assertEquals(REVIEW, world.autonomyNextReviewAt(HouseholdMarketOpening.personId(17), -1));
                var noWatch = observation(world, 22);
                var anyPrice = observation(world, 24);

                order(world, "unrelated-stock", 18, "CUFE-A", Side.BUY, "9.10");
                assertFalse(wakes(host, owner, observation(world, 17)));
                assertFalse(wakes(host, anyPrice, observation(world, 24)));
                assertFalse(wakes(host, noWatch, observation(world, 22)));

                order(world, "below-bid-trigger", 18, "MV1", Side.BUY, "9.10");
                assertFalse(wakes(host, owner, observation(world, 17)), "本人独占符合卖价阈值的最优卖档");
                assertTrue(wakes(host, anyPrice, observation(world, 24)), "首次出现他人买价");
                assertFalse(wakes(host, noWatch, observation(world, 22)));
                owner = observation(world, 17);
                order(world, "exact-bid-trigger", 18, "MV1", Side.BUY, "9.20");
                var hit = observation(world, 17);
                assertTrue(wakes(host, owner, hit));
                assertTrue(wakes(host, owner, hit.deepCopy().put("time", UNTIL - 1)));
                assertFalse(wakes(host, owner, hit.deepCopy().put("time", UNTIL)));
                assertFalse(wakes(host, owner, hit.deepCopy().put("time", UNTIL + 1)));

                anyPrice = observation(world, 24);
                order(world, "more-at-same-price", 1, "MV1", Side.BUY, "9.20");
                assertFalse(wakes(host, hit, observation(world, 17)), "同价增量不会重复越过阈值");
                assertFalse(wakes(host, anyPrice, observation(world, 24)));

                owner = observation(world, 17);
                var noGuideBefore = (ObjectNode) world.autonomyRoleObservation(HouseholdMarketOpening.personId(17));
                order(world, "other-joins-my-ask", 27, "MV1", Side.SELL, "9.40");
                assertTrue(wakes(host, owner, observation(world, 17)), "相同卖价首次出现可成交的他人数量");
                var noGuideAfter = (ObjectNode) world.autonomyRoleObservation(HouseholdMarketOpening.personId(17));
                assertTrue(wakes(host, noGuideBefore, noGuideAfter), "不加载字段说明的宿主也能区分本人独占与出现他人同价委托");
                assertFalse(wakes(host, noWatch, observation(world, 22)));

                order(world, "new-personal-order", 22, "MV1", Side.BUY, "9.00");
                var ownOrder = observation(world, 22);
                assertTrue(wakes(host, noWatch, ownOrder));
                order(world, "own-fill", 22, "MV1", Side.BUY, "9.40");
                assertFalse(world.snapshot().exchange().orElseThrow().report("own-fill").tradeIds().isEmpty());
                var filled = observation(world, 22);
                assertTrue(wakes(host, ownOrder, filled));

                long due = world.snapshot().timeMillis() + 1;
                world.schedulePublishDocument("letter", "deliver", due, "official-letter", "nina",
                        InformationModel.Audience.direct(HouseholdMarketOpening.personId(22)),
                        "正式回函", "收到项目资料", "公司通知", 1000L, List.of());
                world.advanceTo(due);
                var letter = observation(world, 22);
                assertTrue(wakes(host, filled, letter));
                var halt = letter.deepCopy();
                halt.withObject("/engineering/exchangeSessions/scheduledHalt").put("active", true);
                assertTrue(wakes(host, letter, halt));
                return null;
            });
        }
    }

    @Test void returnToInitiallyQualifyingBidAndNewAskAtExpiryWaitForIndependentReview() throws Exception {
        Path file = directory.resolve("timer.journal");
        String person = HouseholdMarketOpening.personId(22);
        try (var world = ComposedIndustryScenario.openHouseholdMarket(file, 100)) {
            order(world, "bid-at-wait", 1, "MV1", Side.BUY, "9.20");
            world.advanceTo(WAIT_AT);
            long bid = world.snapshot().exchange().orElseThrow().report("bid-at-wait").orderId();
            world.scheduleCancelOrder("bid-leaves", "bid-leaves", WAIT_AT + 5_000, HouseholdMarketOpening.personId(1), bid);
            world.scheduleOrder("bid-returns", "bid-returns", WAIT_AT + 10_000, HouseholdMarketOpening.personId(1),
                    HouseholdMarketOpening.accountId(1), "MV1", Side.BUY, OrderType.LIMIT, new BigDecimal("9.20"), 100);
            world.scheduleOrder("at-expiry", "at-expiry", UNTIL, OpenFundUnits.PRODUCT, OpenFundUnits.OPERATING,
                    "MV1", Side.SELL, OrderType.LIMIT, new BigDecimal("9.40"), 100);
        }
        var calls = new CopyOnWriteArrayList<Long>();
        try (var routes = SceneRoutes.open(directory)) {
            routes.replace(routes.view().revision(), routes.view().routes().stream().map(r ->
                    new SceneRoutes.Route(r.scene(), r.slotId(), r.model(), r.scene().id().equals("trading"),
                            20, 1_000_000, 2048, 1, "lifecycle-v1")).toList());
            try (var host = new WorldWebHost(() -> {
                var world = ComposedIndustryScenario.openHouseholdMarket(file, 100);
                return new WorldWebHost.Opened(world, world.profile().manifest().runId());
            }, routes, (call, timeout) -> {
                JsonNode input = assertDoesNotThrow(() -> JSON.readTree(call.inputText()));
                long now = input.path("time").longValue();
                calls.add(now);
                var reply = JSON.createObjectNode().put("tool", "role.wait");
                var decision = reply.putObject("decision").put("objective", input.at("/engineering/deliberation/objectives/0/id").asText())
                        .put("basis", "到时再看").put("reviewAfterMillis", REVIEW - WAIT_AT);
                if (now == WAIT_AT) decision.putObject("marketWatch").put("symbol", "MV1")
                        .put("bidAtLeast", "9.20").put("askAtMost", "9.40").put("untilMillis", UNTIL);
                return LiveCompletionInbox.Completion.business(new DecisionModel.Reply(call.runId(), call.actionId(),
                        call.attemptId(), call.attemptNo(), call.recoveryGeneration(), reply.toString(),
                        DecisionModel.Usage.unknownCost(1, 70, 40), "fixture"));
            })) {
                host.startAutonomy(Long.parseLong(host.autonomyStatus().position()), routes.view().revision(),
                        REVIEW + 2500, 3_600_000L, Set.of(person));
                long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
                while (host.autonomyStatus().running() && System.nanoTime() < deadline) Thread.sleep(10);
                assertEquals("TARGET_REACHED", host.autonomyStatus().reason());
                assertEquals(List.of(WAIT_AT, REVIEW), calls);
            }
        }
        try (var world = ComposedIndustryScenario.openHouseholdMarket(file, 100)) {
            var book = world.snapshot().exchange().orElseThrow();
            assertTrue(book.report("bid-leaves").accepted());
            assertTrue(book.report("bid-returns").accepted());
            assertEquals(WAIT_AT + 10_000, book.report("bid-returns").timeMillis());
            var report = book.report("at-expiry");
            assertTrue(report.accepted());
            assertEquals(UNTIL, report.timeMillis());
        }
    }

    @Test void reopeningAV1HouseholdJournalPreservesImmediatePublicQuoteWakes() throws Exception {
        Path file = directory.resolve("legacy.journal");
        // 新建入口默认选择最新版；仅为建立旧版首帧显式选择原有发行标识。
        var factory = ComposedIndustryScenario.class.getDeclaredMethod("openCompanyInformationOperating", Path.class, String.class);
        factory.setAccessible(true);
        try (var world = (WorldRuntime) factory.invoke(null, file, RunManifest.HOUSEHOLD_30_RUN_ID)) {
            assertEquals("ten-company-households-30-v1", world.profile().manifest().runId());
            world.advanceTo(WAIT_AT);
            world.beginDecisionSession("start");
            waitForReview(world, 22, null);
            world.advanceTo(WAIT_AT + 1100);
        }
        var opened = new AtomicReference<WorldRuntime>();
        try (var host = new WorldWebHost(() -> {
            var world = ComposedIndustryScenario.openHouseholdMarket(file, 30);
            opened.set(world);
            return new WorldWebHost.Opened(world, world.profile().manifest().runId());
        })) {
            host.adminSnapshot();
            host.call(() -> {
                var world = opened.get();
                var before = observation(world, 22);
                assertTrue(before.at("/engineering/marketAttentionPolicy").isMissingNode());
                order(world, "unrelated-bid", 18, "MV1", Side.BUY, "9.10");
                assertTrue(wakes(host, before, observation(world, 22)));
                return null;
            });
        }
    }

    @Test void onlyExternalLiquidityAtTheBestBidTriggersTheSelectedFundObjective() throws Exception {
        var opened = new AtomicReference<WorldRuntime>();
        try (var host = new WorldWebHost(() -> {
            var world = ComposedIndustryScenario.openHouseholdMarket(directory.resolve("fund.journal"), 30);
            opened.set(world);
            return new WorldWebHost.Opened(world, world.profile().manifest().runId());
        })) {
            host.adminSnapshot();
            host.call(() -> {
                var world = opened.get();
                var price = new BigDecimal("9.40");
                authorizeFundBid(world, price);
                long last = world.snapshot().timeMillis(), review = last + 60_000;
                world.beginDecisionSession("waits");
                var watch = JSON.createObjectNode().put("symbol", "DIGITAL").put("untilMillis", last + 20_000).put("bidAtLeast", "9.40");
                // Dave执行、Bob管理同一产品；Carol也在该基金任职，却为本次等待选择个人目标。
                waitForReview(world, 9, watch, "appointment:A-4");
                waitForReview(world, 7, watch, "appointment:A-2");
                waitForReview(world, 8, watch, "person:carol");
                world.advanceTo(last + 1100);
                var before = Map.of(9, observation(world, 9), 7, observation(world, 7), 8, observation(world, 8));
                long at = world.snapshot().timeMillis() + 1;
                world.openRoleSession("dave").submitChild("child", "child", at,
                        new WorldRoleSession.ChildDraft("target", 1, 1, "child", 100, price));
                world.advanceTo(at);
                var sole = Map.of(9, observation(world, 9), 7, observation(world, 7), 8, observation(world, 8));
                assertEquals(100, sole.get(9).at("/children/0/leaves").intValue());
                assertTrue(sole.get(7).path("children").isEmpty(), "经理不应读到执行员的单号");
                for (int index : List.of(9, 7, 8)) {
                    var current = sole.get(index);
                    assertTrue(current.at("/engineering/marketWatchProductTops/fund-a/DIGITAL/bid").asBoolean());
                    // 仅比较真实盘口前后两个切面：委托受理、目标和子单回报本身仍须独立提醒。
                    var sameBusiness = current.deepCopy();
                    sameBusiness.withObject("/profile").set("market", before.get(index).at("/profile/market"));
                    var previousTops = before.get(index).at("/engineering/marketWatchProductTops");
                    if (previousTops.isMissingNode()) sameBusiness.withObject("/engineering").remove("marketWatchProductTops");
                    else sameBusiness.withObject("/engineering").set("marketWatchProductTops", previousTops);
                    assertEquals(index == 8, host.newFactsRequireWake(current, host.wakeFacts(sameBusiness), last, review));
                }
                assertTrue(observation(world, 22).at("/engineering/marketWatchProductTops/fund-a").isMissingNode());
                order(world, "outside-bid", 18, "DIGITAL", Side.BUY, "9.40");
                for (int index : List.of(9, 7, 8)) {
                    var mixed = observation(world, index);
                    assertFalse(mixed.at("/engineering/marketWatchProductTops/fund-a/DIGITAL/bid").asBoolean());
                    assertEquals(index != 8, host.newFactsRequireWake(mixed, host.wakeFacts(sole.get(index)), last, review));
                }
                return null;
            });
        }
    }

    private static void authorizeFundBid(WorldRuntime world, BigDecimal price) throws Exception {
        world.advanceTo(OPEN);
        String mandate = "fund-mandate:cufe:fund-a";
        read(world, "alice", mandate);
        long due = world.snapshot().timeMillis() + 1;
        world.openRoleSession("alice").submitResearch("note", "note", due, new WorldRoleSession.ResearchDraft(
                "R", "cufe", OpenFundUnits.PRODUCT, "DIGITAL", "desk-note", "产品研究", "已读产品委托书。",
                List.of(new WorldRoleSession.Citation(mandate, 1))));
        world.advanceTo(due);
        read(world, "bob", "desk-note");
        due = world.snapshot().timeMillis() + 1;
        long deadline = due + 4_000_000;
        long held = RoleTradingModel.held(world.snapshot().securities().orElseThrow(), OpenFundUnits.OPERATING, "DIGITAL");
        world.openRoleSession("bob").setTarget("target", "target", due, new WorldRoleSession.TargetDraft("target", 0,
                "cufe", OpenFundUnits.PRODUCT, OpenFundUnits.OPERATING, "DIGITAL", held + 100, price, deadline, "R"));
        world.advanceTo(due);
        world.openRoleSession("carol").reviewTarget("risk", "risk", ++due,
                new WorldRoleSession.ReviewDraft("target", 1, true, 100, 100, price, deadline - 1, "授权内"));
        world.advanceTo(due);
        world.openRoleSession("bob").confirmTarget("confirm", "confirm", ++due, "target", 1, 1);
        world.advanceTo(due);
    }

    private static void read(WorldRuntime world, String person, String doc) throws Exception {
        long at = world.snapshot().timeMillis() + 1;
        world.openRoleSession(person).startReading("read-" + doc, "read-" + doc, at, doc, 1);
        world.advanceTo(at);
        world.advanceTo(world.roleView(person).readings().get(0).dueAt());
        assertTrue(world.canCite(person, doc, 1));
    }

    private static void waitForReview(WorldRuntime world, int index, ObjectNode watch) throws Exception {
        waitForReview(world, index, watch, null);
    }

    private static void waitForReview(WorldRuntime world, int index, ObjectNode watch, String objective) throws Exception {
        String person = HouseholdMarketOpening.personId(index);
        var route = new DecisionModel.Route("trading", "key-3", "deepseek-flash", 1, 25, 1_000_000, 2048, 1);
        world.openDecisions("open-" + index, List.of(new DecisionRun.Request(person, person, "wake", route, null, null, null, GUIDE)));
        var call = world.dispatchLiveDecision("dispatch-" + index, person).call();
        JsonNode input = JSON.readTree(call.inputText());
        var reply = JSON.createObjectNode().put("tool", "role.wait");
        var decision = reply.putObject("decision").put("objective", objective == null
                        ? input.at("/engineering/deliberation/objectives/0/id").asText() : objective)
                .put("basis", "在本人选定的复查时间重新评估。").put("reviewAfterMillis", REVIEW - WAIT_AT);
        if (watch != null) decision.set("marketWatch", watch);
        assertEquals("QUEUED", world.offerDecisionCallback(new DecisionModel.Reply(call.runId(), call.actionId(), call.attemptId(),
                call.attemptNo(), call.recoveryGeneration(), reply.toString(), DecisionModel.Usage.unknownCost(1, 70, 40), "fixture")));
        assertEquals(1, world.drainDecisionCallbacks());
        assertEquals(input.path("time").longValue() + REVIEW - WAIT_AT, world.autonomyNextReviewAt(person, -1));
    }

    private static ObjectNode observation(WorldRuntime world, int index) throws Exception {
        var input = (ObjectNode) world.autonomyRoleObservation(HouseholdMarketOpening.personId(index), null, null, null, GUIDE);
        RoleInputTables.expand(input);
        return input;
    }

    private static boolean wakes(WorldWebHost host, ObjectNode before, ObjectNode after) {
        return host.newFactsRequireWake(after, host.wakeFacts(before), WAIT_AT, REVIEW);
    }

    private static void order(WorldRuntime world, String id, int index, String symbol, Side side, String price) throws Exception {
        long due = Math.max(OPEN, world.snapshot().timeMillis() + 1);
        world.scheduleOrder(id, id, due, HouseholdMarketOpening.personId(index), HouseholdMarketOpening.accountId(index),
                symbol, side, OrderType.LIMIT, new BigDecimal(price), 100L);
        world.advanceTo(due);
        var report = world.snapshot().exchange().orElseThrow().report(id);
        assertTrue(report.accepted(), report.reason());
    }
}
