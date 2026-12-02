package edu.cufe.auction.world;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import edu.cufe.auction.model.OrderType;
import edu.cufe.auction.model.Side;
import edu.cufe.auction.world.composed.ComposedIndustryScenario;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class PersonalSaleSettlementObservationTest {
    @TempDir Path dir;
    private static final String ROWS = "/engineering/marketDecisionFacts/personalSaleSettlement";

    @Test void actualRequestsFreezeTheirOwnObservationAndReopenWithIdenticalBytes() throws Exception {
        Path file = dir.resolve("requests.journal");
        String legacy;
        String enhanced;
        var route = new DecisionModel.Route("trading", "key-1", "deepseek-flash", 1, 20, 1_000_000, 2048, 4);
        try (var world = ComposedIndustryScenario.openBoardAudienceTenCompanyStudy(file)) {
            world.beginDecisionSession("session");
            world.openDecisions("open-pair", List.of(
                    new DecisionRun.Request("investor", "original", "wake", route, DecisionRun.MARKET_OBSERVATION_V1,
                            null, null, DecisionRun.DECISION_FIELD_GUIDE_V1),
                    new DecisionRun.Request("nina", "workbench", "wake", route, DecisionRun.MARKET_OBSERVATION_V1,
                            null, null, DecisionRun.PERSONAL_ACCOUNT_GUIDE_V1)));
            var state = world.snapshot().decisions().orElseThrow().state();
            legacy = DecisionModel.decision(state, "original").orElseThrow().inputText();
            var decision = DecisionModel.decision(state, "workbench").orElseThrow();
            enhanced = decision.inputText();
            var json = new ObjectMapper();
            assertTrue(json.readTree(legacy).at(ROWS).isMissingNode());
            assertEquals("HOUSE-NINA", json.readTree(enhanced).at(ROWS + "/0/accountId").asText());
            assertEquals(enhanced.getBytes(StandardCharsets.UTF_8).length, decision.plan().inputBytes());
        }
        try (var world = ComposedIndustryScenario.openBoardAudienceTenCompanyStudy(file)) {
            var state = world.snapshot().decisions().orElseThrow().state();
            assertEquals(legacy, DecisionModel.decision(state, "original").orElseThrow().inputText());
            assertEquals(enhanced, DecisionModel.decision(state, "workbench").orElseThrow().inputText());
        }
    }

    @Test void onlyConfirmedSalesUnlockAfterTheWeekendAndSpentOrFrozenAmountsAreSeparate() throws Exception {
        try (var world = ComposedIndustryScenario.openBoardAudienceTenCompanyStudy(dir.resolve("friday.journal"))) {
            world.advanceTo(4 * MarketSessions.DAY + MarketSessions.OPEN);
            order(world, "ask", "nina", "HOUSE-NINA", Side.SELL, "10.00", 5);
            assertWallet(world, "3000.00", "0.00", "0.00", "0.00", null);
            order(world, "buy", "investor", "INV", Side.BUY, "10.00", 5);
            long monday = 7 * MarketSessions.DAY;
            assertWallet(world, "3000.00", "0.00", "50.00", "50.00", monday);
            assertTrue(observe(world, "bob", DecisionRun.PERSONAL_ACCOUNT_GUIDE_V1).at(ROWS).isMissingNode());
            assertTrue(observe(world, "nina", DecisionRun.DECISION_FIELD_GUIDE_V1).at(ROWS).isMissingNode());
            order(world, "reserve", "nina", "HOUSE-NINA", Side.BUY, "9.00", 7);
            assertWallet(world, "2987.00", "63.00", "50.00", "0.00", monday);
            order(world, "offer", "investor", "INV", Side.SELL, "10.00", 2);
            order(world, "spend", "nina", "HOUSE-NINA", Side.BUY, "10.00", 2);
            assertWallet(world, "2967.00", "63.00", "30.00", "0.00", monday);
            world.advanceTo(monday - 1);
            assertWallet(world, "3000.00", "0.00", "30.00", "30.00", monday);
            world.advanceTo(monday);
            assertWallet(world, "3030.00", "0.00", "0.00", "0.00", null);
        }
    }

    private static void order(WorldRuntime world, String id, String person, String account, Side side,
                              String price, long quantity) throws Exception {
        long due = world.snapshot().timeMillis() + 1;
        world.scheduleOrder(id, id, due, person, account, "CUFE-A", side, OrderType.LIMIT, new BigDecimal(price), quantity);
        world.advanceTo(due);
        assertTrue(world.snapshot().exchange().orElseThrow().reports().get(id).accepted());
    }

    private static JsonNode observe(WorldRuntime world, String person, String guide) throws Exception {
        return world.autonomyRoleObservation(person, DecisionRun.MARKET_OBSERVATION_V1, null, null, guide);
    }

    private static void assertWallet(WorldRuntime world, String withdrawable, String frozen, String pending,
                                     String increase, Long endsAt) throws Exception {
        JsonNode rows = observe(world, "nina", DecisionRun.PERSONAL_ACCOUNT_GUIDE_V1).at(ROWS);
        assertEquals(1, rows.size());
        var row = rows.get(0);
        assertEquals("HOUSE-NINA", row.required("accountId").asText());
        assertEquals(withdrawable, row.required("withdrawableNow").asText());
        assertEquals(frozen, row.required("orderFrozen").asText());
        assertEquals(pending, row.required("unsettledSaleCash").asText());
        assertEquals(increase, row.required("additionalWithdrawableIfUnchanged").asText());
        if (endsAt == null) assertTrue(row.required("saleRestrictionEndsAtMillis").isNull());
        else assertEquals(endsAt.longValue(), row.required("saleRestrictionEndsAtMillis").longValue());
    }
}
