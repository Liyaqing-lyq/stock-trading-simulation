package edu.cufe.auction.world.composed;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import edu.cufe.auction.world.DecisionModel;
import edu.cufe.auction.world.DecisionRun;
import edu.cufe.auction.world.LiveCompletionInbox;
import edu.cufe.auction.world.OpsLaborMandates;
import edu.cufe.auction.world.WorldRuntime;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;

class LaborRecruitmentDecisionProtocolTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final DecisionModel.Route ROUTE =
            new DecisionModel.Route("governance", "key-1", "deepseek-flash", 1, 25, 1_000_000, 2048, 1);
    private static final String ACTION = "recruitment-decision";
    @TempDir Path directory;

    private static DecisionRun.Call dispatch(WorldRuntime world, String guide) throws Exception {
        world.beginDecisionSession("recruitment-protocol");
        world.openDecisions("open", List.of(new DecisionRun.Request("bob", ACTION, "wake", ROUTE, null, null, null, guide)));
        return world.dispatchLiveDecision("dispatch", ACTION).call();
    }

    private static void reply(WorldRuntime world, DecisionRun.Call call, String tool, ObjectNode args) throws Exception {
        assertTrue(call.allowedTools().contains(tool));
        var body = JSON.createObjectNode().put("tool", tool);
        body.set("args", args);
        String objective = JSON.readTree(call.inputText()).at("/engineering/deliberation/objectives/0/id").asText();
        body.putObject("decision").put("objective", objective).put("basis", "按本人已见的资料办理").put("reviewAfterMillis", 60_000);
        var response = new DecisionModel.Reply(call.runId(), ACTION, call.attemptId(), call.attemptNo(), call.recoveryGeneration(),
                body.toString(), DecisionModel.Usage.unknownCost(1, 100, 30), "fixture:scripted");
        assertEquals(WorldRuntime.CompletionOffer.QUEUED, world.offerLiveDecisionCompletion(LiveCompletionInbox.Completion.business(response)));
        world.drainDecisionCallbacks();
    }

    private static Set<String> fields(DecisionRun.Call call, String name) throws Exception {
        for (JsonNode tool : JSON.readTree(call.inputText()).path("tools")) {
            if (name.equals(tool.path("name").asText())) {
                var result = new TreeSet<String>();
                tool.path("parameters").forEach(p -> result.add(p.path("name").asText()));
                return result;
            }
        }
        throw new AssertionError("本人未获工具 " + name);
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void unknownInvitationFieldRetainsTheExactObservedProtocolAcrossReopen(boolean recruitment) throws Exception {
        var fixture = NamedLaborFixture.prepare(directory);
        String unknown = recruitment ? "cites" : "postingId";
        var expected = new TreeSet<>(Set.of("acceptByMillis","companyPartyId","deliverByMillis","offerId",
                "opportunityId","wage","workId","workerPartyId"));
        if (recruitment) expected.add("postingId");
        String reason = "TOOL_ARGS_INVALID:未声明字段 " + unknown + "，可用字段为 " + String.join("、", expected);
        try (var world = ComposedIndustryScenario.openBoardAudienceTenCompanyStudy(fixture.parent())) {
            world.advanceTo(9 * 3_600_000L + 30 * 60_000L);
            var call = dispatch(world, recruitment ? DecisionRun.LABOR_RECRUITMENT_GUIDE_V1 : DecisionRun.MEDIA_SUBSCRIPTION_TARGET_GUIDE_V1);
            assertEquals(expected, fields(call, "labor.propose"));
            long now = world.snapshot().timeMillis();
            reply(world, call, "labor.propose", JSON.createObjectNode().put("companyPartyId","eng-a").put("offerId","invalid")
                    .put("workerPartyId","nina").put("opportunityId","A1").put("wage","2.00").put("acceptByMillis",now+600_000)
                    .put("deliverByMillis",now+3_600_000).put(unknown,"other"));
            var run = world.snapshot().decisions().orElseThrow();
            assertNull(run.actionRef(ACTION));
            assertEquals(reason, DecisionModel.decision(run.state(),ACTION).orElseThrow().lastAttempt().reason());
        }
        try (var restored = ComposedIndustryScenario.openBoardAudienceTenCompanyStudy(fixture.parent())) {
            assertEquals(reason, DecisionModel.decision(restored.snapshot().decisions().orElseThrow().state(),ACTION).orElseThrow().lastAttempt().reason());
            assertTrue(restored.snapshot().engineering().orElseThrow().namedLabor().contracts().isEmpty());
        }
    }

    @Test void registrationDeadlineCanPassDuringPublicationWork() throws Exception {
        var fixture = NamedLaborFixture.prepare(directory);
        try (var world = ComposedIndustryScenario.openBoardAudienceTenCompanyStudy(fixture.parent())) {
            world.advanceTo(9 * 3_600_000L + 30 * 60_000L);
            var call = dispatch(world, DecisionRun.LABOR_RECRUITMENT_GUIDE_V1);
            assertEquals(Set.of("postingId","companyPartyId","opportunityId","workId","grantId","wage","applyByMillis"), fields(call,"labor.publish"));
            reply(world, call, "labor.publish", JSON.createObjectNode().put("postingId","late").put("companyPartyId","eng-a")
                    .put("opportunityId","A1").put("wage","2.00").put("applyByMillis",world.snapshot().timeMillis()+1));
            verifyRefusal(world, "INVALID_DEADLINE");
        }
        verifyRestoredRefusal(fixture.parent(), "INVALID_DEADLINE");
    }

    @Test void revokedOpsMandateCannotPublishAnAlreadyScheduledAnnouncement() throws Exception {
        var tech = OpsSubcontractWorldTest.FACTORIES.get(0);
        Path file = directory.resolve("manufacturing.journal");
        try (var world = ComposedIndustryScenario.openBoardAudienceTenCompanyStudy(file)) {
            OpsSubcontractWorldTest.finishBatches(world);
            long now = 7 * OperationsFixture.DAY + 9 * 3_600_000 + 35 * 60_000;
            world.advanceTo(now);
            world.registerOpsLaborMandate(world.snapshot().position(), new OpsLaborMandates.Grant(
                    "revocable", tech.opsOwner(), "bob", now, now + OperationsFixture.DAY, new BigDecimal("2.00"), null));
            var call = dispatch(world, DecisionRun.LABOR_RECRUITMENT_GUIDE_V1);
            var batch = OpsSubcontractWorldTest.batch(world,tech);
            reply(world, call, "labor.publish", JSON.createObjectNode().put("postingId","revoked").put("companyPartyId",tech.opsOwner())
                    .put("grantId","revocable").put("opportunityId",batch.productId()).put("workId",batch.batchId())
                    .put("wage","2.00").put("applyByMillis",now+3_600_000));
            world.revokeOpsLaborMandate(world.snapshot().position(),tech.opsOwner(),"revocable");
            verifyRefusal(world, "NOT_AUTHORIZED");
        }
        verifyRestoredRefusal(file, "NOT_AUTHORIZED");
    }

    private static void verifyRefusal(WorldRuntime world, String reason) throws Exception {
        var task = world.snapshot().decisions().orElseThrow().actionRef(ACTION);
        assertNotNull(task);
        world.advanceTo(task.dueMillis());
        assertEquals("REJECTED:" + reason, world.taskCommitResult(task.taskId()));
    }

    private static void verifyRestoredRefusal(Path file, String reason) throws Exception {
        try (var world = ComposedIndustryScenario.openBoardAudienceTenCompanyStudy(file)) {
            assertEquals("REJECTED:" + reason, world.namedLaborView("bob").at("/lastResult/result").asText());
            assertTrue(world.snapshot().engineering().orElseThrow().namedLabor().recruitment().isEmpty());
        }
    }
}
