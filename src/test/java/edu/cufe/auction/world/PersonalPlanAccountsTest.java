package edu.cufe.auction.world;

import com.fasterxml.jackson.databind.JsonNode;
import edu.cufe.auction.world.composed.ComposedIndustryScenario;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class PersonalPlanAccountsTest {
    @TempDir Path dir;

    @Test void newPlanTracksOnlyOwnConfirmedAccountThroughOpeningAndReceipt() throws Exception {
        Path file = dir.resolve("personal-plan.journal");
        String frozen;
        try (var world = ComposedIndustryScenario.openBoardAudienceTenCompanyStudy(file)) {
            var old = DecisionRun.NAMED_LABOR_GUIDE_V4;
            var current = DecisionRun.NAMED_LABOR_GUIDE_V5;
            assertEquals(plan(world, "nina", old), plan(world, "nina", current));
            assertFalse(plan(world, "alice", current).has("ownedAccounts"));
            world.openRoleSession("alice").openPersonalSecuritiesAccount();
            assertFalse(plan(world, "alice", current).has("ownedAccounts"));
            world.advanceTo(world.pendingPersonalAccountOpening("alice"));
            assertAccount(plan(world, "alice", current), "0.00");
            assertTrue(plan(world, "alice", old).required("ownedAccounts").isEmpty());
            long due = world.snapshot().timeMillis() + 1;
            world.scheduleCapitalFlow("transfer", "pay", due, "nina", "HOUSE-NINA", "PERSON-SEC-alice",
                    new BigDecimal("10.00"), 0, "控制组中具名的本人资本转入");
            world.advanceTo(due);
            assertEquals(new BigDecimal("10.00"), world.snapshot().accounts().get("PERSON-SEC-alice").cash());
            assertEquals("0.00", plan(world, "alice", old).required("tradingAvailableCash").asText());
            assertAccount(plan(world, "alice", current), "10.00");
            assertFalse(plan(world, "bob", current).toString().contains("PERSON-SEC-alice"));
            var route = new DecisionModel.Route("research", "key-1", "deepseek-flash", 1, 20, 1_000_000, 2048, 1);
            world.beginDecisionSession("plan");
            world.openDecisions("open", List.of(new DecisionRun.Request("alice", "alice-plan", "wake", route,
                    DecisionRun.MARKET_OBSERVATION_V1, null, null, current)));
            frozen = world.dispatchLiveDecision("dispatch", "alice-plan").call().inputText();
            JsonNode input = new com.fasterxml.jackson.databind.ObjectMapper().readTree(frozen);
            assertAccount(personalPlan(input, "alice"), "10.00");
            assertTrue(input.at("/profile/accounts").toString().contains("ACC-FUND"));
            assertEquals("10.00", input.at("/engineering/marketDecisionFacts/personalSaleSettlement/0/withdrawableNow").asText());
        }
        try (var restored = ComposedIndustryScenario.openBoardAudienceTenCompanyStudy(file)) {
            assertEquals(frozen, DecisionModel.decision(restored.snapshot().decisions().orElseThrow().state(), "alice-plan")
                    .orElseThrow().inputText());
        }
    }

    private static JsonNode plan(WorldRuntime world, String person, String guide) throws Exception {
        return personalPlan(world.autonomyRoleObservation(person, null, null, null, guide), person);
    }

    private static JsonNode personalPlan(JsonNode input, String person) {
        for (var goal : input.at("/engineering/deliberation/objectives")) {
            if (("person:" + person).equals(goal.path("id").asText())) return goal.required("personalPlan");
        }
        throw new AssertionError(person);
    }

    private static void assertAccount(JsonNode plan, String amount) {
        var accounts = plan.required("ownedAccounts");
        assertEquals(1, accounts.size());
        assertEquals("PERSON-SEC-alice", accounts.get(0).required("accountId").asText());
        assertEquals("0.00", accounts.get(0).required("openingCash").asText());
        assertEquals(PersonalAccountOpening.SOURCE, accounts.get(0).required("openingSource").asText());
        assertEquals(amount, plan.required("tradingAvailableCash").asText());
        assertEquals(amount, plan.required("availableCash").asText());
    }
}
