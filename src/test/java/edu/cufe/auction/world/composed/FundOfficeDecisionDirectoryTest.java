package edu.cufe.auction.world.composed;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import edu.cufe.auction.world.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class FundOfficeDecisionDirectoryTest {
    @TempDir Path temp;
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String POLICY = DecisionRun.FUND_OFFICE_CONTEXT_V1;
    private static final String MANDATE = "fund-mandate:cufe:fund-a";

    private static Map<String,JsonNode> entries(JsonNode input) {
        var result = new LinkedHashMap<String,JsonNode>();
        for (var c : input.path("social").path("contacts")) {
            if (c.path("channel").asText().startsWith("基金工作/")) result.put(c.required("targetPartyId").asText(), c);
            else assertFalse(c.has("description"), "普通联系人没有基金岗位说明");
        }
        return result;
    }

    private static JsonNode observe(WorldRuntime w,String person) throws Exception {
        return w.autonomyRoleObservation(person, null, null, POLICY);
    }

    private static String freezeWait(WorldRuntime w, String action, String policy) throws Exception {
        var route = new DecisionModel.Route("governance","key-1","deepseek-flash",1,20,1_000_000,2048,1);
        w.openDecisions("open-" + action, List.of(new DecisionRun.Request("bob", action, "wake", route, null, null, policy)));
        var call = w.dispatchLiveDecision("dispatch-" + action,action).call();
        assertNotNull(call);
        var body = JSON.createObjectNode().put("tool","role.wait");
        body.putObject("decision").put("objective","appointment:A-2").put("basis","确认本产品联系途径，等待本人复查。")
                .put("reviewAfterMillis",60_000);
        var reply = new DecisionModel.Reply(call.runId(),action,call.attemptId(),call.attemptNo(),call.recoveryGeneration(),
                body.toString(),DecisionModel.Usage.unknownCost(1,10,10),"fixture:local");
        assertEquals(WorldRuntime.CompletionOffer.QUEUED,w.offerLiveDecisionCompletion(LiveCompletionInbox.Completion.business(reply)));
        w.drainDecisionCallbacks();
        return call.inputText();
    }

    @Test void mandateReadingRevealsRolesInFrozenCallsUntilTheRelevantAppointmentEnds() throws Exception {
        Path path = temp.resolve("fund-directory.journal");
        String earlier, revised;
        WorldRuntime.Snapshot end;
        try (var w = ComposedIndustryScenario.openBoardAudienceTenCompanyStudy(path)) {
            assertTrue(entries(observe(w,"bob")).isEmpty());
            assertFalse(observe(w,"nina").path("engineering").has("fundOfficeContextPolicy"));
            assertTrue(entries(observe(w,"nina")).isEmpty());
            long start = w.snapshot().timeMillis() + 1;
            w.openRoleSession("bob").startReading("read-direct","reading",start,MANDATE,1);
            w.advanceTo(start);
            assertTrue(entries(observe(w,"bob")).isEmpty());
            w.advanceTo(w.roleView("bob").readings().get(0).dueAt());
            w.beginDecisionSession("directory-session");
            earlier=freezeWait(w,"old-directory",null);
            revised=freezeWait(w,"new-directory",POLICY);
            var old=entries(JSON.readTree(earlier)); var active=entries(JSON.readTree(revised));
            assertEquals(old.keySet(),active.keySet());
            assertEquals(Map.of("alice","RESEARCHER","carol","RISK_OFFICER","dave","EXECUTION_TRADER").keySet(),active.keySet());
            for (var entry : Map.of("alice","RESEARCHER","carol","RISK_OFFICER","dave","EXECUTION_TRADER").entrySet()) {
                assertFalse(old.get(entry.getKey()).has("description"));
                var address=active.get(entry.getKey());
                assertTrue(address.required("description").asText().contains(entry.getValue()));
                assertEquals(MANDATE,address.required("docId").asText());
                assertEquals(old.get(entry.getKey()).required("channel"),address.required("channel"));
            }
            assertTrue(entries(observe(w,"alice")).isEmpty(),"Alice 尚未读委托书");
            long revoke=w.snapshot().timeMillis()+1;
            w.scheduleRevokeAppointment("revoke-researcher","revoke-researcher-task",revoke,"A-1");
            w.advanceTo(revoke);
            assertFalse(entries(observe(w,"bob")).containsKey("alice"));
            assertFalse(observe(w,"alice").path("engineering").has("fundOfficeContextPolicy"));
            end=w.snapshot();
        }
        try(var w=ComposedIndustryScenario.openBoardAudienceTenCompanyStudy(path)) {
            assertEquals(end,w.snapshot());
            var decisions=w.snapshot().decisions().orElseThrow().state().decisions();
            assertEquals(earlier,decisions.stream().filter(d->d.actionId().equals("old-directory")).findFirst().orElseThrow().inputText());
            assertEquals(revised,decisions.stream().filter(d->d.actionId().equals("new-directory")).findFirst().orElseThrow().inputText());
            assertFalse(entries(observe(w,"bob")).containsKey("alice"));
        }
    }
}
