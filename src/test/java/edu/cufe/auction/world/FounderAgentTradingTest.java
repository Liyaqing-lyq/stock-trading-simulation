package edu.cufe.auction.world;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import edu.cufe.auction.model.Side;
import edu.cufe.auction.world.composed.ComposedIndustryScenario;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class FounderAgentTradingTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String PERSON = "digital-company-director-5";
    private static final String ACCOUNT = "AGED-FOUNDER";
    private static final long OPEN = MarketSessions.OPEN;

    @Test void persistedDelegationMustCarryBothIdentitiesAndLegacyBytesRemainStable() throws Exception {
        var order = JSON.createObjectNode().put("commandId", "o").put("actorOwnerId", "aged-founder")
                .put("accountId", ACCOUNT).put("symbol", "AGED").put("side", "SELL").put("type", "LIMIT")
                .put("price", new BigDecimal("9.00")).put("quantity", 1L);
        var cancel = JSON.createObjectNode().put("commandId", "c").put("actorOwnerId", "aged-founder").put("orderId", 1L);
        for (var payload : List.of(order, cancel)) {
            var type = Class.forName(WorldRuntime.class.getName() + (payload == order ? "$OrderPayload" : "$CancelOrderPayload"));
            assertEquals(payload.toString(), JSON.writeValueAsString(JSON.treeToValue(payload, type)));
            var valid = payload.deepCopy().put("founderGrantId", "grant").put("representativePerson", PERSON);
            assertEquals(valid.toString(), JSON.writeValueAsString(JSON.treeToValue(valid, type)));
            for (var invalid : List.of(payload.deepCopy().put("representativePerson", PERSON),
                    payload.deepCopy().put("founderGrantId", "grant"), valid.deepCopy().put("representativePerson", " "))) {
                assertThrows(com.fasterxml.jackson.databind.JsonMappingException.class, () -> JSON.treeToValue(invalid, type));
            }
        }
    }

    @Test void agentSeesOnlyMandatedInventoryAndTradesAtPassivePrice(@TempDir Path dir) throws Exception {
        Path journal = dir.resolve("market.journal");
        WorldRuntime.Snapshot settled;
        try (var w = ComposedIndustryScenario.openBoardAudienceTenCompanyStudy(journal)) {
            w.advanceTo(OPEN);
            assertFalse(w.autonomyRoleObservation(PERSON).path("engineering").has("founderTradingMandate"));
            var otherBefore = w.autonomyRoleObservation("nina");
            long original = w.snapshot().securities().orElseThrow().lots().stream().filter(l -> ACCOUNT.equals(l.accountId()) &&
                    "AGED".equals(l.symbol())).mapToLong(SecuritiesLedger.Lot::remaining).sum();
            register(w, "active", OPEN + 3_600_000, FounderTradingMandates.Permission.LIMIT_SELL, FounderTradingMandates.Permission.CANCEL);
            var view = w.autonomyRoleObservation(PERSON);
            var mandate = view.at("/engineering/founderTradingMandate");
            var objective = java.util.stream.StreamSupport.stream(view.at("/engineering/deliberation/objectives").spliterator(), false)
                    .filter(row -> "founder-agent:aged-founder".equals(row.path("id").asText())).findFirst().orElseThrow();
            assertEquals("active", objective.required("grantId").asText());
            assertEquals(ACCOUNT, objective.required("accountId").asText());
            assertEquals("AGED", objective.required("symbol").asText());
            assertEquals(otherBefore, w.autonomyRoleObservation("nina"));
            assertEquals("aged-founder", mandate.required("ownerId").asText());
            assertEquals(original, mandate.at("/balance/available").longValue());
            assertEquals("0.00", mandate.at("/balance/availableCash").asText());
            assertTrue(view.path("profile").path("accounts").isEmpty());
            assertFalse(w.autonomyRoleObservation("nina").path("engineering").has("founderTradingMandate"));
            assertTrue(w.openRoleSession(PERSON).view().tools().contains(PersonalMarket.SUBMIT));
            assertFalse(w.openRoleSession(PERSON).view().tools().contains(PersonalMarket.MARKET));
            assertNull(decide(w, "no-buy", PersonalMarket.SUBMIT, limit(Side.BUY, "AGED", "9.12", 1)));
            assertNull(decide(w, "wrong-symbol", PersonalMarket.SUBMIT, limit(Side.SELL, "CUFE-A", "9.12", 1)));
            assertNull(decide(w, "no-personal", PersonalMarket.SUBMIT, limit(Side.SELL, "AGED", "9.12", 1).put("accountId", "HOUSE-NINA")));
            w.beginDecisionSession("session-sell");
            w.openDecisions("open-sell", List.of(new DecisionRun.Request(PERSON, "sell", "wake",
                    new DecisionModel.Route("trading", "key-1", "deepseek-flash", 1L, 25, 1_000_000, 2_048, 1))));
            var call = w.dispatchLiveDecision("dispatch-sell", "sell").call();
            var reply = JSON.createObjectNode().put("tool", PersonalMarket.SUBMIT);
            reply.set("args", limit(Side.SELL, "AGED", "9.12", 3));
            reply.putObject("decision").put("objective", "founder-agent:aged-founder").put("basis", "受控检验机构代理职责")
                    .put("reviewAfterMillis", 60000L);
            assertEquals(WorldRuntime.CompletionOffer.QUEUED, w.offerLiveDecisionCompletion(LiveCompletionInbox.Completion.business(
                    new DecisionModel.Reply(call.runId(), call.actionId(), call.attemptId(), call.attemptNo(), call.recoveryGeneration(),
                            reply.toString(), DecisionModel.Usage.unknownCost(1,100,30), "fixture:scripted"))));
            w.drainDecisionCallbacks();
            var sell = w.snapshot().decisions().orElseThrow().actionRef("sell");
            var payload = JSON.readTree(w.snapshot().pending().stream().filter(t -> sell.taskId().equals(t.taskId())).findFirst().orElseThrow().payload());
            assertEquals("active", payload.required("founderGrantId").asText());
            assertEquals(PERSON, payload.required("representativePerson").asText());
            w.advanceTo(sell.dueMillis());
            assertEquals(3, w.autonomyRoleObservation(PERSON).at("/engineering/founderTradingMandate/balance/frozen").asLong());
            var buy = PersonalMarketTest.decide(w, "investor", "cross", PersonalMarket.SUBMIT,
                    limit(Side.BUY, "AGED", "9.23", 2).put("accountId", "INV"));
            w.advanceTo(buy.dueMillis());
            var fill = w.snapshot().exchange().orElseThrow().trades().get(0);
            assertEquals(ACCOUNT, fill.sellAccountId());
            assertEquals("INV", fill.buyAccountId());
            assertEquals(new BigDecimal("9.12"), fill.price());
            assertEquals(2, fill.quantity());
            assertEquals(new BigDecimal("18.24"), w.snapshot().accounts().get(ACCOUNT).cash());
            var open = w.autonomyRoleObservation(PERSON).at("/engineering/founderTradingMandate/openOrders").get(0);
            var cancel = decide(w, "cancel", PersonalMarket.CANCEL, JSON.createObjectNode()
                    .put("accountId", ACCOUNT).put("orderRef", open.required("orderRef").textValue()));
            w.advanceTo(cancel.dueMillis());
            assertTrue(w.autonomyRoleObservation(PERSON).at("/engineering/founderTradingMandate/openOrders").isEmpty());
            assertEquals(original - 2, w.autonomyRoleObservation(PERSON).at("/engineering/founderTradingMandate/balance/available").longValue());
            settled = w.snapshot();
        }
        try (var w = ComposedIndustryScenario.openBoardAudienceTenCompanyStudy(journal)) {
            assertEquals(settled, w.snapshot());
        }
    }

    @Test void expiredOrRevokedAuthorityIsCheckedAgainAtExecutionAndPriorOrdersRemain(@TempDir Path dir) throws Exception {
        Path journal = dir.resolve("expired.journal");
        WorldRuntime.Snapshot finalCut;
        try (var w = ComposedIndustryScenario.openBoardAudienceTenCompanyStudy(journal)) {
            w.advanceTo(OPEN);
            register(w, "expires", OPEN + 1, FounderTradingMandates.Permission.LIMIT_SELL);
            var expired = decide(w, "expired", PersonalMarket.SUBMIT, limit(Side.SELL, "AGED", "9.35", 1));
            w.advanceTo(expired.dueMillis());
            assertEquals(FounderAgentTrading.DENIED, w.snapshot().exchange().orElseThrow().reports().get(expired.taskId()).reason());
            assertTrue(w.snapshot().exchange().orElseThrow().orders().isEmpty());
            assertFalse(w.autonomyRoleObservation(PERSON).path("engineering").has("founderTradingMandate"));
            register(w, "renew", OPEN + 3_600_000, FounderTradingMandates.Permission.LIMIT_SELL, FounderTradingMandates.Permission.CANCEL);
            var sell = decide(w, "rest", PersonalMarket.SUBMIT, limit(Side.SELL, "AGED", "9.35", 2));
            w.advanceTo(sell.dueMillis());
            var ref = w.autonomyRoleObservation(PERSON).at("/engineering/founderTradingMandate/openOrders/0/orderRef").textValue();
            var cancel = decide(w, "cancel-too-late", PersonalMarket.CANCEL, JSON.createObjectNode().put("accountId", ACCOUNT).put("orderRef", ref));
            w.revokeFounderMandate(w.snapshot().position(), "renew");
            w.advanceTo(cancel.dueMillis());
            assertEquals(FounderAgentTrading.DENIED, w.snapshot().exchange().orElseThrow().reports().get(cancel.taskId()).reason());
            assertEquals(1, w.snapshot().exchange().orElseThrow().liveOrders().size());
            register(w, "successor", OPEN + 4_000_000, FounderTradingMandates.Permission.CANCEL);
            assertFalse(w.openRoleSession(PERSON).view().tools().contains(PersonalMarket.SUBMIT));
            assertTrue(w.openRoleSession(PERSON).view().tools().contains(PersonalMarket.CANCEL));
            var successor = decide(w, "successor-cancel", PersonalMarket.CANCEL, JSON.createObjectNode().put("accountId", ACCOUNT).put("orderRef", ref));
            w.advanceTo(successor.dueMillis());
            assertTrue(w.snapshot().exchange().orElseThrow().reports().get(successor.taskId()).accepted());
            assertTrue(w.snapshot().exchange().orElseThrow().liveOrders().isEmpty());
            finalCut = w.snapshot();
        }
        try (var w = ComposedIndustryScenario.openBoardAudienceTenCompanyStudy(journal)) {
            assertEquals(finalCut, w.snapshot());
        }
    }

    private static void register(WorldRuntime w, String id, long ends, FounderTradingMandates.Permission... rights) throws Exception {
        var snap = w.snapshot();
        w.registerFounderMandate(snap.position(), new FounderTradingMandates.Grant(id, "aged-founder", ACCOUNT,
                "AGED", PERSON, List.of(rights), snap.timeMillis(), ends, null));
    }

    private static ObjectNode limit(Side side, String symbol, String price, long quantity) {
        return JSON.createObjectNode().put("accountId", ACCOUNT).put("symbol", symbol).put("side", side.name())
                .put("limitPrice", price).put("quantity", quantity);
    }

    private static DecisionRun.ActionRef decide(WorldRuntime w, String id, String tool, ObjectNode args) throws Exception {
        return PersonalMarketTest.decide(w, PERSON, id, tool, args);
    }
}
