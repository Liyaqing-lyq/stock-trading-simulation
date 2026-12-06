package edu.cufe.auction.world.composed;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import edu.cufe.auction.world.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class HouseholdAttentionContractTest {
    @TempDir Path directory;
    private static final ObjectMapper JSON = new ObjectMapper();

    private static ObjectNode reply(String objective, ObjectNode watch) {
        var reply = JSON.createObjectNode().put("tool", "role.wait");
        var decision = reply.putObject("decision").put("objective", objective)
                .put("basis", "等工作结束再核对报价").put("reviewAfterMillis", 60_000);
        if (watch != null) decision.set("marketWatch", watch);
        return reply;
    }

    private static ObjectNode watch(String symbol, long until) {
        return JSON.createObjectNode().put("symbol", symbol).put("untilMillis", until);
    }

    @Test void validatesOnlyTheFrozenSymbolsInMixedTablesAndOnlyBeforeOwnReview() {
        var input = JSON.createObjectNode().put("time", 1000);
        var eng = input.putObject("engineering").put("roleContextVersion", RoleDeliberation.CONTEXTUAL_VERSION)
                .put("marketAttentionPolicy", RunManifest.PERSONAL_QUOTE_WATCH);
        eng.putObject("deliberation").putArray("objectives").addObject().put("id", "household");
        var table = input.putObject("profile").putObject("market");
        table.putArray("columns").add("symbol").add("bestBid");
        var rows = table.putArray("rows");
        rows.addArray().add("AGED").add("10.00");
        rows.addObject().put("symbol", "CUFE-A").putNull("bestBid").put("otherBestAskQuantity", "100");
        String snapshot = input.toString();
        for (var plan : List.of(watch("AGED", 61000), watch("CUFE-A", 1001).put("bidAtLeast","9.50").put("askAtMost","10"))) {
            assertEquals("{\"tool\":\"role.wait\"}", RoleDeliberation.validatedAction(snapshot, reply("household", plan)).toString());
        }
        for (var plan : List.of(watch("OTHER", 60000), watch("AGED",1000), watch("AGED",61001),
                watch("AGED",2000).put("untilMillis","2000"), watch("AGED",2000).put("askAtMost","0.00"),
                watch("AGED",2000).put("bidAtLeast","9.123"), watch("AGED",2000).put("askAtMost",9),
                watch("AGED",2000).put("symbol2","CUFE-A"), watch("AGED",2000).put("bidAtLeast","1e3"))) {
            assertThrows(IllegalArgumentException.class, () -> RoleDeliberation.validatedAction(snapshot, reply("household", plan)));
        }
        var valid = reply("household", watch("AGED",2000));
        assertThrows(IllegalArgumentException.class, () -> RoleDeliberation.validatedAction(snapshot, valid.deepCopy().put("tool","personal.order.limit")));
        eng.remove("marketAttentionPolicy");
        assertThrows(IllegalArgumentException.class, () -> RoleDeliberation.validatedAction(input.toString(), valid));
        assertEquals("role.wait", RoleDeliberation.validatedAction(input.toString(), reply("household",null)).path("tool").asText());
    }

    @Test void originalWaitPlanAndVoluntaryReviewSurviveReopening() throws Exception {
        var path = directory.resolve("market.journal");
        String person = "household-022";
        long now = 34_200_000L;
        var plan = watch("CUFE-A", now+10000).put("askAtMost","9.50");
        try (var world = ComposedIndustryScenario.openHouseholdMarket(path, 30)) {
            assertEquals(RunManifest.ATTENTION_30_RUN_ID, world.profile().manifest().runId());
            world.advanceTo(now);
            var call = PharmaDecisionToolTest.open(world, person, "wait-for-quote");
            var frozen = JSON.readTree(call.inputText());
            assertEquals(RunManifest.PERSONAL_QUOTE_WATCH, frozen.at("/engineering/marketAttentionPolicy").asText());
            var body = reply(frozen.at("/engineering/deliberation/objectives/0/id").asText(), plan);
            assertEquals("QUEUED",world.offerDecisionCallback(new DecisionModel.Reply(call.runId(), call.actionId(),
                    call.attemptId(), call.attemptNo(), call.recoveryGeneration(), body.toString(), DecisionModel.Usage.unknownCost(1,30,25), "fixture")));
            assertEquals(1,world.drainDecisionCallbacks());
            assertEquals(now+60000,world.autonomyNextReviewAt(person,-1));
        }
        try (var restored=ComposedIndustryScenario.openHouseholdMarket(path,30)) {
            var input=restored.autonomyRoleObservation(person);
            var row=input.at("/engineering/deliberation/recentDecisions/0");
            assertEquals("WAIT",row.path("outcome").asText());
            assertEquals(JSON.readTree(plan.toString()),row.at("/ownStatement/marketWatch"));
            assertEquals(now+60000,restored.autonomyNextReviewAt(person,-1));
        }
    }

    @Test void habitsFollowVisibleWorkHoldingsCashAndCurrentOrders() throws Exception {
        try (var world=ComposedIndustryScenario.openHouseholdMarket(directory.resolve("habits.journal"),30)) {
            var config=world.snapshot().decisions().orElseThrow().state().config();
            var original=(ObjectNode)world.autonomyRoleObservation("household-022",null,null,null, DecisionRun.HOUSEHOLD_MARKET_GUIDE_V1);
            RoleInputTables.expand(original);
            var eng=(ObjectNode)original.path("engineering");
            var life=(ObjectNode)eng.path("householdLife");
            var savings=(ObjectNode)life.path("savingsPlan");
            life.put("essentialCashShortfall","0.00");
            savings.put("investmentHorizonMonths",36);
            assertTrue(routine(original,config).contains("两年"));
            eng.withObject("/personalMarket").withArray("openOrders").addObject().put("leaves",100);
            assertTrue(routine(original,config).contains("在簿委托"));
            eng.withObject("/personalMarket").withArray("openOrders").removeAll();
            assertTrue(routine(original,config).contains("两年"));
            life.put("essentialCashShortfall","20.00");
            assertTrue(routine(original,config).contains("收支"));
            life.put("essentialCashShortfall","0.00");
            savings.put("investmentHorizonMonths",6);
            assertTrue(routine(original,config).contains("交班"));
            original.withArray("appointments").addObject().put("role","EXECUTION_TRADER").put("organizationPartyId","fund");
            eng.withArray("authorizedProducts").addObject().put("organizationPartyId","fund").put("productOwnerId","fund-product");
            assertTrue(routine(original,config).contains("产品授权"));
            var target=original.withArray("targets").addObject().put("organizationPartyId","fund").put("productOwnerId","fund-product")
                    .put("status","ACTIVE").put("remaining",100).put("leaves",0).put("deadlineMillis",original.path("time").asLong()+3000);
            assertTrue(routine(original,config).contains("受托任务尚有余量"));
            target.put("remaining",0).put("leaves",100);
            assertTrue(routine(original,config).contains("受托任务尚有余量"));
            target.put("leaves",0);
            assertTrue(routine(original,config).contains("产品授权"));
            target.put("remaining",200).put("status","CANCELLED");
            assertTrue(routine(original,config).contains("产品授权"));
            target.put("status","ACTIVE").put("deadlineMillis",original.path("time").asLong());
            assertTrue(routine(original,config).contains("产品授权"));
        }
    }

    private static String routine(ObjectNode input, DecisionModel.Config config) {
        var observation=input.deepCopy();
        RolePlanningContext.append(observation,"wake",config);
        return observation.at("/engineering/marketAttentionRoutine").asText();
    }
}
