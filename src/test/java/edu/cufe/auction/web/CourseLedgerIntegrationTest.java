package edu.cufe.auction.web;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import edu.cufe.auction.model.OrderType;
import edu.cufe.auction.model.Side;
import edu.cufe.auction.world.*;
import edu.cufe.auction.world.composed.ComposedIndustryScenario;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** 从实际世界成交、回执与受控回环 HTTP 提供方核查竞赛归属。 */
class CourseLedgerIntegrationTest {
    @TempDir Path dir;
    private static final ObjectMapper JSON = new ObjectMapper();

    @Test void voluntaryAccountUsesItsOwnCashAndFillsAndPreservesZeroInitialEquity() throws Exception {
        Path journal = dir.resolve("personal-registration.journal");
        String account = "PERSON-SEC-alice";
        CourseCompetition.View ranks;
        try (var world = ComposedIndustryScenario.openBoardAudienceTenCompanyStudy(journal)) {
            assertTrue(CourseCompetition.read(world).rows().stream().noneMatch(r -> r.owner().equals("alice")));
            world.openRoleSession("alice", world.snapshot().position()).openPersonalSecuritiesAccount();
            assertFalse(world.snapshot().accounts().containsKey(account));
            long due = PersonalOrderDesk.view(world, "alice").required("pendingAccountOpeningDueMillis").asLong();
            world.advanceTo(due);
            assertEquals(new BigDecimal("0.00"), world.snapshot().accounts().get(account).cash());
            assertTrue(world.roleView("alice").accounts().stream().anyMatch(a -> a.accountId().equals(account)));
            assertTrue(world.roleView("bob").accounts().stream().noneMatch(a -> a.accountId().equals(account)));
            long open = 34_200_000L;
            world.scheduleCapitalFlow("fund-alice", "cash-task", world.snapshot().timeMillis()+1, "investor", "INV", account,
                    new BigDecimal("30.00"), 0, "逐户审计受控测试");
            world.advanceTo(open);
            assertEquals(new BigDecimal("30.00"), world.snapshot().accounts().get(account).cash());
            var price = new BigDecimal("10.50");
            world.scheduleOrder("ask", "ask-task", open+1, "nina", "HOUSE-NINA", "AGED", Side.SELL, OrderType.LIMIT, price, 1);
            world.scheduleOrder("bid", "bid-task", open+2, "alice", account, "AGED", Side.BUY, OrderType.LIMIT, price, 1);
            world.advanceTo(open+2);
            assertEquals(new BigDecimal("19.50"), world.snapshot().accounts().get(account).cash());
            assertEquals(account, CourseCompetition.export(world, "trades").rows().get(0).get(7));
            ranks = CourseCompetition.read(world);
            var personal = ranks.rows().stream().filter(row -> row.owner().equals("alice")).toList();
            assertEquals("1", personal.stream().filter(row -> row.category().equals("成交股数")).findFirst().orElseThrow().value());
            assertNull(personal.stream().filter(row -> row.category().equals("收益率")).findFirst().orElseThrow().value());
            assertFalse(personal.stream().anyMatch(row -> row.category().equals("AI 个人收益率")));
        }
        try (var world = ComposedIndustryScenario.openBoardAudienceTenCompanyStudy(journal)) {
            assertEquals(ranks, CourseCompetition.read(world));
        }
    }

    @Test void partialFillRejectAndCancelSurviveBothCsvAndColdRead() throws Exception {
        Path journal = dir.resolve("trading.journal");
        CourseCompetition.View ranks;
        CourseCompetition.Export orders, trades, receipts;
        try (var world = ComposedIndustryScenario.openBoardAudienceTenCompanyStudy(journal)) {
            long open = 34_200_000L;
            world.advanceTo(open);
            var price = new BigDecimal("10.50");
            world.scheduleOrder("ask", "ask-task", open+1, "nina", "HOUSE-NINA", "AGED", Side.SELL, OrderType.LIMIT, price, 5);
            world.scheduleOrder("bid", "bid-task", open+2, "investor", "INV", "AGED", Side.BUY, OrderType.LIMIT, price, 2);
            world.scheduleOrder("overdraw", "overdraw-task", open+3, "nina", "HOUSE-NINA", "AGED", Side.SELL, OrderType.LIMIT, price, 1_000_000);
            world.advanceTo(open+3);
            long ask = world.snapshot().exchange().orElseThrow().reports().get("ask-task").orderId();
            world.scheduleCancelOrder("withdraw", "withdraw-task", open+4, "nina", ask);
            world.advanceTo(open+4);

            ranks = CourseCompetition.read(world);
            var volumes = ranks.rows().stream().filter(row -> row.category().equals("成交股数")).toList();
            assertEquals(List.of("investor", "nina"), volumes.stream().filter(row -> row.rank() == 1)
                    .map(CourseCompetition.Row::owner).toList());
            assertTrue(volumes.stream().allMatch(row -> row.value().equals(row.rank() == 1 ? "2" : "0")));
            orders = CourseCompetition.export(world, "orders");
            trades = CourseCompetition.export(world, "trades");
            receipts = CourseCompetition.export(world, "receipts");
            assertEquals(2, orders.rows().size());
            assertEquals(List.of("5","2","CANCELLED"), orders.rows().get(0).subList(7,10));
            assertEquals(List.of("2","2","FILLED"), orders.rows().get(1).subList(7,10));
            assertEquals(List.of(List.of("1","AGED","10.50","2","21.00","2","1","INV","HOUSE-NINA",Long.toString(open+2))),
                    trades.rows());
            assertEquals(4, receipts.rows().size());
            var refused = receipts.rows().stream().filter(row -> row.get(0).equals("overdraw-task")).findFirst().orElseThrow();
            assertEquals(List.of("false","INSUFFICIENT_SHARES",""), refused.subList(3,6));
            var cancel = receipts.rows().stream().filter(row -> row.get(0).equals("withdraw-task")).findFirst().orElseThrow();
            assertEquals("true", cancel.get(3));
            assertEquals("[1]", cancel.get(7));
            assertEquals(ranks.position(), receipts.position());
        }
        try (var world = ComposedIndustryScenario.openBoardAudienceTenCompanyStudy(journal)) {
            assertEquals(ranks, CourseCompetition.read(world));
            assertEquals(orders, CourseCompetition.export(world, "orders"));
            assertEquals(trades, CourseCompetition.export(world, "trades"));
            assertEquals(receipts, CourseCompetition.export(world, "receipts"));
        }
    }

    @Test void onlyAnAcceptedProviderDecisionQualifiesAnOwnerInTheOriginalWorld() throws Exception {
        Path journal = dir.resolve("decisions.journal");
        try (var world = ComposedIndustryScenario.openBoardAudienceTenCompanyStudy(journal)) {
            assertTrue(aiOwners(world).isEmpty());
            world.beginDecisionSession("begin");
            var scripted = dispatch(world,"nina","scripted");
            var reply = new DecisionModel.Reply(scripted.runId(),scripted.actionId(),scripted.attemptId(),scripted.attemptNo(),
                    scripted.recoveryGeneration(),waitBody(scripted),DecisionModel.Usage.unknownCost(1,10,5),"test-scripted");
            assertEquals("QUEUED",world.offerDecisionCallback(reply));
            assertEquals(1,world.drainDecisionCallbacks());
            assertEquals(DecisionModel.Outcome.WAIT, DecisionModel.decision(world.snapshot().decisions().orElseThrow().state(),"scripted").orElseThrow().outcome());
            assertTrue(aiOwners(world).isEmpty());
            var call = dispatch(world,"investor","provider");
            byte[] response = JSON.writeValueAsBytes(Map.of("id","req-local","model","deepseek-flash",
                    "choices",List.of(Map.of("index",0,"message",Map.of("role","assistant","content",waitBody(call)),"finish_reason","stop")),
                    "usage",Map.of("prompt_tokens",10,"completion_tokens",5,"total_tokens",15)));
            var server = HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
            server.createContext("/chat/completions", exchange -> {
                try (exchange) {
                    exchange.getRequestBody().readAllBytes();
                    exchange.sendResponseHeaders(200,response.length);
                    exchange.getResponseBody().write(response);
                }
            });
            server.start();
            try {
                var endpoint = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/chat/completions");
                var provider = new LiveDecisionProvider(slot -> new DeepSeekClient(() -> "sk-loopback-course-fixture", endpoint));
                var completion = provider.evaluate(call, 5_000);
                assertTrue(completion.businessReply());
                assertEquals(WorldRuntime.CompletionOffer.QUEUED,world.offerLiveDecisionCompletion(completion));
                assertEquals(1,world.drainDecisionCallbacks());
            } finally {
                server.stop(0);
            }
            assertEquals(List.of("investor"),aiOwners(world));
            for (var kind : BranchOrigin.Kind.values()) {
                String id = kind.name().toLowerCase(java.util.Locale.ROOT).replace('_','-') + "-course";
                world.createBranch(id, world.snapshot().position(), kind, "竞赛资格核查");
                try (var branch = new BranchRepository(dir.resolve("runs")).open(id,world.profile())) {
                    assertEquals(DecisionModel.Outcome.WAIT,DecisionModel.decision(branch.snapshot().decisions().orElseThrow().state(),"provider").orElseThrow().outcome());
                    assertTrue(aiOwners(branch).isEmpty());
                    long inherited = branch.branchOrigin().orElseThrow().parentPosition();
                    assertThrows(IllegalArgumentException.class, () -> CourseCompetition.export(branch, "orders", inherited));
                    assertEquals(CourseCompetition.export(branch, "orders"),
                            CourseCompetition.export(branch, "orders", branch.snapshot().position()));
                }
            }
        }
        try (var world = ComposedIndustryScenario.openBoardAudienceTenCompanyStudy(journal)) {
            assertEquals(List.of("investor"),aiOwners(world));
        }
    }

    private static List<String> aiOwners(WorldRuntime world) {
        return CourseCompetition.read(world).rows().stream().filter(row -> row.category().equals("AI 个人收益率"))
                .map(CourseCompetition.Row::owner).toList();
    }

    private static DecisionRun.Call dispatch(WorldRuntime world, String person, String action) throws Exception {
        var route = new DecisionModel.Route("trading","key-1","deepseek-flash",1,20,1_000_000,1024,2);
        world.openDecisions("open-" + action,List.of(new DecisionRun.Request(person,action,"wake",route)));
        var call = world.dispatchLiveDecision("dispatch-" + action,action).call();
        assertNotNull(call);
        return call;
    }

    private static String waitBody(DecisionRun.Call call) throws Exception {
        String objective = JSON.readTree(call.inputText()).at("/engineering/deliberation/objectives/0/id").asText();
        return JSON.writeValueAsString(Map.of("tool","role.wait","decision",Map.of("objective",objective,
                "basis","当前持仓尚无新的执行依据。","reviewAfterMillis",60_000)));
    }
}
