package edu.cufe.auction.world;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import edu.cufe.auction.world.composed.ComposedIndustryScenario;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class ContactReferenceGuideTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    @TempDir Path temp;

    @Test void futureWorkbenchCallsGetThePreciseGuideAndMixedHistoryReopens() throws Exception {
        Path journal = temp.resolve("contacts.journal");
        var route = new DecisionModel.Route("research", "key-1", "deepseek-flash", 1, 20, 1_000_000, 2048, 1);
        String original, revised;
        try (var world = ComposedIndustryScenario.openBoardAudienceTenCompanyStudy(journal)) {
            world.beginDecisionSession("contacts");
            original = request(world, route, "legacy", null);
            revised = request(world, route, "future", DecisionRun.DECISION_FIELD_GUIDE_V1);
            var oldGuide = JSON.readTree(original).at("/engineering/contactHistory/contract").asText();
            var guide = JSON.readTree(revised).at("/engineering/contactHistory/contract").asText();
            assertTrue(oldGuide.contains("私信或采访此人可在顶层附"));
            assertFalse(oldGuide.contains("interview.invite"));
            assertTrue(guide.contains("social.send") && guide.contains("interview.invite"));
            assertTrue(guide.contains("接受采访、采访中发言及其他工具均省略此字段"));
            assertTrue(guide.contains("args.toPartyId"));
            assertTrue(world.autonomyInputLimitViolation("nina", null, null, null, DecisionRun.DECISION_FIELD_GUIDE_V1).isEmpty());
        }
        try (var reopened = ComposedIndustryScenario.openBoardAudienceTenCompanyStudy(journal)) {
            var decisions = reopened.snapshot().decisions().orElseThrow().state().decisions();
            assertEquals(original, decisions.stream().filter(d -> d.actionId().equals("legacy")).findFirst().orElseThrow().inputText());
            assertEquals(revised, decisions.stream().filter(d -> d.actionId().equals("future")).findFirst().orElseThrow().inputText());
        }
    }

    private String request(WorldRuntime world, DecisionModel.Route route, String id, String guide) throws Exception {
        world.openDecisions("open-" + id, List.of(new DecisionRun.Request("nina", id, "wake", route, null, null, null, guide)));
        var call = world.dispatchLiveDecision("dispatch-" + id, id).call();
        var reply = JSON.createObjectNode().put("tool", "role.wait");
        String objective = JSON.readTree(call.inputText()).at("/engineering/deliberation/objectives/0/id").asText();
        reply.putObject("decision").put("objective", objective).put("basis", "等待本人可见材料").put("reviewAfterMillis", 60_000);
        var completion = new DecisionModel.Reply(call.runId(), id, call.attemptId(), call.attemptNo(), call.recoveryGeneration(),
                reply.toString(), DecisionModel.Usage.unknownCost(1, 10, 5), "fixture");
        assertEquals(WorldRuntime.CompletionOffer.QUEUED, world.offerLiveDecisionCompletion(LiveCompletionInbox.Completion.business(completion)));
        world.drainDecisionCallbacks();
        return call.inputText();
    }

    @Test void onlyOwnerOfRejectedNonWaitGetsTheVisibleFieldConflict() throws Exception {
        Path journal = temp.resolve("rejected-order.journal");
        var route = new DecisionModel.Route("trading", "key-1", "deepseek-flash", 1, 20, 1_000_000, 2048, 1);
        try (var world = ComposedIndustryScenario.openBoardAudienceTenCompanyStudy(journal)) {
            world.beginDecisionSession("rejected-order-session");
            world.openDecisions("open-order", List.of(new DecisionRun.Request("investor", "order", "wake", route)));
            var call = world.dispatchLiveDecision("dispatch-order", "order").call();
            ObjectNode order = JSON.createObjectNode().put("tool", "personal.order.limit");
            order.putObject("args").put("accountId", "investor").put("symbol", "CUFE-A").put("side", "BUY")
                    .put("limitPrice", "9.00").put("quantity", 1);
            String objective = JSON.readTree(call.inputText()).at("/engineering/deliberation/objectives/0/id").asText();
            order.putObject("decision").put("objective", objective).put("basis", "尝试买入").put("reviewAfterMillis", 60_000)
                    .put("marketSessionWake", "IMMEDIATE");
            var offered = new DecisionModel.Reply(call.runId(), "order", call.attemptId(), call.attemptNo(), call.recoveryGeneration(),
                    order.toString(), DecisionModel.Usage.unknownCost(1, 10, 5), "fixture");
            world.offerLiveDecisionCompletion(LiveCompletionInbox.Completion.business(offered));
            world.drainDecisionCallbacks();
            var original = world.autonomyRoleObservation("investor").at("/engineering/deliberation/lastActionResult");
            assertEquals("TECHNICAL_FAILED", original.path("outcome").asText());
            assertEquals("BAD_DELIBERATION", original.path("protocolReason").asText());
            assertEquals("IMMEDIATE", original.at("/ownStatement/marketSessionWake").asText());
            assertFalse(original.has("fieldConflict"));
            var clarified = world.autonomyRoleObservation("investor", null, null, null, DecisionRun.DECISION_FIELD_GUIDE_V1)
                    .at("/engineering/deliberation");
            for (var row : List.of(clarified.path("lastActionResult"), clarified.at("/recentDecisions/0"))) {
                assertTrue(row.required("fieldConflict").asText().contains("marketSessionWake"));
                var same = (ObjectNode) row.deepCopy();
                same.remove("fieldConflict");
                assertEquals(original, same);
            }
            assertTrue(world.autonomyRoleObservation("nina", null, null, null, DecisionRun.DECISION_FIELD_GUIDE_V1)
                    .findValues("fieldConflict").isEmpty());
            var rows = JSON.createObjectNode();
            var records = rows.putArray("recentDecisions");
            records.add(((ObjectNode) original.deepCopy()).put("tool", "role.wait"));
            var otherCause = (ObjectNode) original.deepCopy();
            ((ObjectNode) otherCause.path("ownStatement")).remove("marketSessionWake");
            records.add(otherCause);
            records.add(((ObjectNode) original.deepCopy()).put("protocolReason", "TOOL_ARGS_INVALID"));
            RoleDeliberation.describeRejectedWaitField(rows, false);
            assertTrue(rows.findValues("fieldConflict").isEmpty());
            var cancel = ((ObjectNode) original.deepCopy()).put("tool", PersonalMarket.CANCEL);
            records.add(cancel);
            RoleDeliberation.describeRejectedWaitField(rows, true);
            assertFalse(cancel.has("fieldConflict"));
            ((ObjectNode) cancel.path("ownStatement")).put("marketSessionWake", "ON_REVIEW");
            RoleDeliberation.describeRejectedWaitField(rows, true);
            assertTrue(cancel.has("fieldConflict"));
        }
    }

    @Test void aReferenceIsAcceptedOnlyForAnInvitationOrMessageToThatAssessedPerson() {
        ObjectNode input = JSON.createObjectNode();
        var section = input.putObject("engineering").putObject("contactHistory").put("version", PersonalContactHistory.VERSION);
        section.putArray("assessments").addObject().put("actionId", "my-assessment").putObject("assessment").put("personPartyId", "omar");
        for (String tool : List.of("social.send", "interview.invite", "interview.respond", "interview.speak")) {
            var reply = JSON.createObjectNode().put("tool", tool).put("basedOnContactAssessment", "my-assessment");
            var args = reply.putObject("args");
            if (tool.equals("social.send") || tool.equals("interview.invite")) {
                args.put("toPartyId", "sam");
                assertThrows(IllegalArgumentException.class, () -> PersonalContactHistory.validateAndRemove(reply.deepCopy(), input.toString()));
                args.put("toPartyId", "omar");
                PersonalContactHistory.validateAndRemove(reply, input.toString());
                assertFalse(reply.has("basedOnContactAssessment"));
            } else {
                args.put("requestId", "invitation");
                assertThrows(IllegalArgumentException.class, () -> PersonalContactHistory.validateAndRemove(reply.deepCopy(), input.toString()));
                reply.remove("basedOnContactAssessment");
                assertDoesNotThrow(() -> PersonalContactHistory.validateAndRemove(reply, input.toString()));
            }
        }
    }
}
