package edu.cufe.auction.world.composed;

import com.fasterxml.jackson.databind.ObjectMapper;
import edu.cufe.auction.world.DecisionModel;
import edu.cufe.auction.world.DecisionRun;
import edu.cufe.auction.world.LiveCompletionInbox;
import edu.cufe.auction.world.OpsLaborMandates;
import edu.cufe.auction.world.WorldRuntime;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** 对照新登记工人实收一分钱和十元时，既有持股人的同一笔真实报价。 */
class VoluntaryPropertyWageMarketTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String PERSON = "resource-director-1", REP = "resource-director-2";
    private static final String OWNER = "person-property:" + PERSON, ACCOUNT = "PERSON-SEC-" + PERSON;
    private static final String OPS = "mfg-struct-ops", GRANT = "batch-review", JOB = "check-batch";
    private static final long MORNING = 7 * OperationsFixture.DAY + 9 * 3_600_000L + 35 * 60_000L;
    @TempDir Path folder;

    private static String choose(WorldRuntime world, String person, String id, String tool, Map<String, ?> args) throws Exception {
        var route = new DecisionModel.Route("trading", "key-1", "deepseek-flash", 1, 20, 1_000_000L, 2048, 1);
        world.openDecisions("open-" + id, List.of(new DecisionRun.Request(person, id, "wake", route, null, null, null, DecisionRun.NAMED_LABOR_GUIDE_V5)));
        var call = world.dispatchLiveDecision("dispatch-" + id, id).call();
        assertTrue(call.allowedTools().contains(tool), () -> person + " " + tool);
        var answer = JSON.createObjectNode().put("tool", tool);
        answer.set("args", JSON.valueToTree(args));
        answer.putObject("decision").put("objective", JSON.readTree(call.inputText()).at("/engineering/deliberation/objectives/0/id").asText())
                .put("basis", "受控分测，本人选择一项当时可用的动作。").put("reviewAfterMillis", 60_000);
        var reply = new DecisionModel.Reply(call.runId(), id, call.attemptId(), call.attemptNo(), call.recoveryGeneration(),
                answer.toString(), DecisionModel.Usage.unknownCost(1, 10, 5), "fixture:scripted");
        assertEquals(WorldRuntime.CompletionOffer.QUEUED, world.offerLiveDecisionCompletion(LiveCompletionInbox.Completion.business(reply)));
        world.drainDecisionCallbacks();
        var action = world.snapshot().decisions().orElseThrow().actionRef(id);
        assertNotNull(action, id);
        world.advanceTo(action.dueMillis());
        return world.taskCommitResult(action.taskId());
    }

    @Test void newOwnerEarnsOnlyAcceptedWagesAndBuysOnlyWithEnoughPersonalCash() throws Exception {
        Path base = folder.resolve("registered.journal");
        long registeredAt;
        BigDecimal factoryCash;
        try (var world = ComposedIndustryScenario.openBoardAudienceTenCompanyStudy(base)) {
            OpsSubcontractWorldTest.finishBatches(world);
            world.advanceTo(MORNING);
            NamedLaborFixture.read(world, REP, "role-evidence:resources:1");
            long now = world.snapshot().timeMillis();
            world.registerOpsLaborMandate(world.snapshot().position(), new OpsLaborMandates.Grant(GRANT, OPS, REP, now,
                    now + OperationsFixture.DAY, new BigDecimal("10.00"), null));
            world.beginDecisionSession("controlled-registration");
            assertEquals("PERSONAL_PROPERTY_REGISTERED", choose(world, PERSON, "register", "personal.property.register", Map.of()));
            registeredAt = world.snapshot().position();
            assertTrue(world.personalWealthAt(OWNER, registeredAt - 1).isEmpty());
            assertEquals("0.00", world.personalWealthAt(OWNER, registeredAt).orElseThrow().totalNetWorth().toPlainString());
            assertFalse(world.snapshot().accounts().containsKey(ACCOUNT));
            assertEquals(0, world.openingReturns().get(OWNER).value().segmentCount());
            factoryCash = world.snapshot().accounts().get("MFG-STRUCT-CASH").cash();
        }
        for (String wage : List.of("0.01", "10.00")) {
            Path trial = Files.copy(base, folder.resolve(wage + ".journal"));
            try (var world = ComposedIndustryScenario.openBoardAudienceTenCompanyStudy(trial)) {
                world.beginDecisionSession("controlled-wage-" + wage);
                long now = world.snapshot().timeMillis();
                var amount = new BigDecimal(wage);
                var approve = Map.of("offerId", JOB, "grantId", GRANT);
                assertEquals("OFFERED", choose(world, REP, "offer", "labor.subcontract", Map.of("grantId", GRANT, "offerId", JOB,
                        "workerPartyId", PERSON, "workId", "mfg-struct-START_BATCH:batch", "wage", wage,
                        "acceptByMillis", now + 3_600_000L, "deliverByMillis", now + 14_400_000L)));
                assertEquals("ACCEPTED", choose(world, PERSON, "agree", "labor.accept", Map.of("offerId", JOB)));
                NamedLaborFixture.read(world, PERSON, "ops-labor-batch:" + JOB);
                assertEquals("SUBMITTED", choose(world, PERSON, "report", "labor.perform", Map.of("offerId", JOB,
                        "unitPrice", "6.00", "totalUnits", 2, "findings", "核对该批两件，每件生产人工6元。")));
                assertEquals(0, world.personalWealthAt(OWNER, world.snapshot().position()).orElseThrow().totalNetWorth().signum());
                assertEquals("COMPLETED_UNPAID", choose(world, REP, "approve", "labor.approve", approve));
                assertEquals(amount, world.personalWealthAt(OWNER, world.snapshot().position()).orElseThrow().laborReceivable());
                assertEquals("PERSONAL_SECURITIES_ACCOUNT_OPENED", choose(world, PERSON, "open", "personal.account.open", Map.of()));
                assertEquals(0, world.snapshot().accounts().get(ACCOUNT).cash().signum());
                assertEquals("PAID", choose(world, REP, "pay", "labor.opsPay", approve));
                assertEquals(amount, world.snapshot().accounts().get(ACCOUNT).cash());
                assertEquals(new BigDecimal("12.00").subtract(amount), world.snapshot().accounts().get("MFG-STRUCT-OPS").cash());
                assertEquals(factoryCash, world.snapshot().accounts().get("MFG-STRUCT-CASH").cash());
                var flows = world.capitalFlows(OWNER);
                assertEquals(1, flows.size());
                assertEquals(OPS, flows.get(0).fromOwnerId());
                assertEquals(OWNER, flows.get(0).toOwnerId());
                assertEquals(amount, flows.get(0).amount());
                world.advanceTo(7 * OperationsFixture.DAY + 10 * 3_600_000L);
                assertEquals("ACCEPTED", choose(world, "nina", "offer-stock", "personal.order.limit", Map.of("accountId", "HOUSE-NINA",
                        "symbol", "AGED", "side", "SELL", "quantity", 1, "limitPrice", "9.50")));
                assertTrue(world.snapshot().exchange().orElseThrow().trades().isEmpty());
                boolean sufficient = amount.compareTo(new BigDecimal("9.50")) >= 0;
                assertEquals(sufficient ? "FILLED" : "INSUFFICIENT_CASH", choose(world, PERSON, "buy", "personal.order.market",
                        Map.of("accountId", ACCOUNT, "symbol", "AGED", "side", "BUY", "quantity", 1)));
            }
            try (var reopened = ComposedIndustryScenario.openBoardAudienceTenCompanyStudy(trial)) {
                var snap = reopened.snapshot();
                var trades = snap.exchange().orElseThrow().trades();
                boolean paidTen = wage.equals("10.00");
                assertEquals(paidTen ? 1 : 0, trades.size());
                if (paidTen) {
                    var fill = trades.get(0);
                    assertEquals("HOUSE-NINA", fill.sellAccountId());
                    assertEquals(ACCOUNT, fill.buyAccountId());
                    assertEquals(new BigDecimal("9.50"), fill.price());
                    assertEquals(1, fill.quantity());
                }
                assertEquals(paidTen ? "0.50" : "0.01", snap.accounts().get(ACCOUNT).cash().toPlainString());
                assertEquals(new BigDecimal(wage), reopened.personalWealthAt(OWNER, snap.position()).orElseThrow().totalNetWorth());
                var returns = reopened.openingReturns().get(OWNER).value();
                assertNull(returns.returnRate());
                assertEquals(snap.position() - registeredAt, returns.segmentCount());
            }
        }
    }
}
