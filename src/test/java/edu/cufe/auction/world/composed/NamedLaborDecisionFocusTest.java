package edu.cufe.auction.world.composed;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import edu.cufe.auction.world.DecisionModel;
import edu.cufe.auction.world.DecisionRun;
import edu.cufe.auction.world.FounderTradingMandates;
import edu.cufe.auction.world.LiveCompletionInbox;
import edu.cufe.auction.world.PersonalMarket;
import edu.cufe.auction.world.WorldRuntime;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class NamedLaborDecisionFocusTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final DecisionModel.Route ROUTE =
            new DecisionModel.Route("trading", "key-1", "deepseek-flash", 1, 25, 1_000_000, 2048, 1);
    @TempDir Path dir;

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void acceptedLaborOccupiesTheWorkersTimeBeforeHerLimitOrder(boolean delegated) throws Exception {
        checkOverlappingDecisions("labor.accept", PersonalMarket.SUBMIT, delegated);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void acceptedLimitOrderOccupiesTheWorkersTimeBeforeHerLaborAcceptance(boolean delegated) throws Exception {
        checkOverlappingDecisions(PersonalMarket.SUBMIT, "labor.accept", delegated);
    }

    private void checkOverlappingDecisions(String first, String second, boolean delegated) throws Exception {
        var fixture = NamedLaborFixture.prepare(dir);
        String rejectedAttempt;
        try (var world = ComposedIndustryScenario.openBoardAudienceTenCompanyStudy(fixture.parent())) {
            world.advanceTo(9 * 3_600_000L + 30 * 60_000L);
            long now = world.snapshot().timeMillis();
            if (delegated) {
                var grant = new FounderTradingMandates.Grant("focus-agent", "aged-founder", "AGED-FOUNDER",
                        "AGED", "nina", List.of(FounderTradingMandates.Permission.LIMIT_SELL), now, now + 3_600_000, null);
                world.registerFounderMandate(world.snapshot().position(), grant);
            }
            var offer = JSON.createObjectNode().put("companyPartyId", "eng-a").put("offerId", "focus")
                    .put("workerPartyId", "nina").put("opportunityId", "A1").put("wage", "75.00")
                    .put("acceptByMillis", now + 900_000).put("deliverByMillis", now + 3_600_000);
            world.beginDecisionSession("labor-orders");
            var proposed = decide(world, "bob", "offer", "labor.propose", offer);
            world.advanceTo(world.snapshot().decisions().orElseThrow().actionRef(proposed.actionId()).dueMillis());
            var order = JSON.createObjectNode().put("accountId", delegated ? "AGED-FOUNDER" : "HOUSE-NINA")
                    .put("symbol", "AGED").put("side", delegated ? "SELL" : "BUY").put("limitPrice", "9.50").put("quantity", 1);
            var acceptance = JSON.createObjectNode().put("offerId", "focus");

            var winner = decide(world, "nina", "first", first, PersonalMarket.SUBMIT.equals(first) ? order : acceptance);
            var accepted = world.snapshot().decisions().orElseThrow().actionRef(winner.actionId());
            assertNotNull(accepted);
            var secondArgs = PersonalMarket.SUBMIT.equals(second) ? order : acceptance;
            var loser = decide(world, "nina", "second", second, secondArgs);
            rejectedAttempt = loser.attemptId();
            var run = world.snapshot().decisions().orElseThrow();
            assertNull(run.actionRef(loser.actionId()));
            assertEquals("FOCUS_CONFLICT", run.dispatch(rejectedAttempt).businessReject());
            assertTrue(world.snapshot().exchange().orElseThrow().orders().isEmpty());
            assertEquals("OFFERED", world.namedLaborView("nina").at("/contracts/0/status").asText());

            world.advanceTo(accepted.dueMillis());
            assertEquals("ACCEPTED", world.taskCommitResult(accepted.taskId()));
            assertEquals(PersonalMarket.SUBMIT.equals(first) ? 1 : 0, world.snapshot().exchange().orElseThrow().orders().size());
            assertEquals("labor.accept".equals(first) ? "ACCEPTED" : "OFFERED",
                    world.namedLaborView("nina").at("/contracts/0/status").asText());

            var retry = decide(world, "nina", "after", second, secondArgs);
            var next = world.snapshot().decisions().orElseThrow().actionRef(retry.actionId());
            assertNotNull(next);
            world.advanceTo(next.dueMillis());
            assertEquals("ACCEPTED", world.taskCommitResult(next.taskId()));
        }
        try (var reopened = ComposedIndustryScenario.openBoardAudienceTenCompanyStudy(fixture.parent())) {
            var run = reopened.snapshot().decisions().orElseThrow();
            assertEquals("FOCUS_CONFLICT", run.dispatch(rejectedAttempt).businessReject());
            assertNull(run.actionRef("second"));
            assertEquals("ACCEPTED", reopened.namedLaborView("nina").at("/contracts/0/status").asText());
            assertEquals(1, reopened.snapshot().exchange().orElseThrow().orders().size());
            assertEquals(delegated ? "AGED-FOUNDER" : "HOUSE-NINA",
                    reopened.snapshot().exchange().orElseThrow().liveOrders().get(0).accountId());
        }
    }

    private static DecisionRun.Call decide(WorldRuntime world, String person, String id, String tool, ObjectNode args) throws Exception {
        world.openDecisions("open-" + id, List.of(new DecisionRun.Request(person, id, "wake", ROUTE,
                null, null, null, DecisionRun.NAMED_LABOR_GUIDE_V2)));
        var call = world.dispatchLiveDecision("dispatch-" + id, id).call();
        assertNotNull(call);
        assertTrue(call.allowedTools().contains(tool), call.allowedTools().toString());
        var reply = JSON.createObjectNode().put("tool", tool);
        reply.set("args", args);
        var input = JSON.readTree(call.inputText());
        var objective = input.at("/engineering/deliberation/objectives/0/id").asText();
        reply.putObject("decision").put("objective", objective).put("basis", "本人根据可见委托选择行动")
                .put("reviewAfterMillis", 60_000);
        var completion = new DecisionModel.Reply(call.runId(), id, call.attemptId(), call.attemptNo(),
                call.recoveryGeneration(), reply.toString(), DecisionModel.Usage.unknownCost(1, 100, 30), "fixture:scripted");
        assertEquals(WorldRuntime.CompletionOffer.QUEUED,
                world.offerLiveDecisionCompletion(LiveCompletionInbox.Completion.business(completion)));
        world.drainDecisionCallbacks();
        return call;
    }
}
