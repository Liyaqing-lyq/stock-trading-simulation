package edu.cufe.auction.world.composed;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import edu.cufe.auction.world.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** 以原十公司人物入口提交受控回执，在会议原账验证主动回避和表决。 */
class BoardSelfRecusalDecisionTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String COMPANY = "eng-a";
    private static final String MEETING = "appointment-trial";
    private static final String POLICY = DecisionRun.BOARD_ATTENDANCE_V1;
    @TempDir Path dir;

    private static long prepare(WorldRuntime w) throws Exception {
        var voters = List.of("alice","bob","carol","dave","erin");
        OperationsFixture.publishAndRead(w,"trial-source",voters,"trial");
        long t=w.snapshot().timeMillis()+100;
        w.scheduleEngineeringAppointmentConvene("convene","convene-task",t,COMPANY,"alice",MEETING,
                t+180_000,t+240_000,t+420_000);
        int n=0;
        for (String voter : List.of("alice","bob","carol","dave")) {
            w.scheduleEngineeringAttend("attend-"+voter,"attendance-"+voter,t+10+n++,COMPANY,voter,MEETING,false);
        }
        w.scheduleEngineeringMaterial("material","material-task",t+30,COMPANY,"alice",MEETING,"trial","trial-source",1);
        w.advanceTo(t+40);
        assertEquals(4,meeting(w).attendeeSeatIds().size());
        assertEquals(1,meeting(w).materials().size());
        return t;
    }

    private static BoardModel.Meeting meeting(WorldRuntime w) {
        return w.boardOfCompany(COMPANY).orElseThrow().board().meeting(MEETING);
    }

    private static JsonNode meetingView(JsonNode observation) {
        for (var board : observation.at("/engineering/directorships")) {
            if (COMPANY.equals(board.path("companyPartyId").asText()))
                for (var m : board.path("meetings")) if (MEETING.equals(m.path("meetingId").asText())) return m;
        }
        throw new AssertionError("本人输入缺少目标会议");
    }

    private static ObjectNode args() {
        return JSON.createObjectNode().put("companyPartyId",COMPANY).put("meetingId",MEETING);
    }

    private static String candidateStatus(JsonNode view, String person) {
        for (var row : meetingView(view).required("appointmentCandidateAttendance")) {
            if (person.equals(row.required("personPartyId").asText())) return row.required("status").asText();
        }
        throw new AssertionError("会议观察缺少候选人 " + person);
    }

    private static ObjectNode nominate(String person, long t) {
        return args().put("personPartyId",person).put("appointmentId","trial-manager").put("action","APPOINT")
                .put("effectiveAt",t+500_000).put("endsAt",t+50_000_000);
    }

    private static String decide(WorldRuntime w,String person,String id,String tool,ObjectNode args,String policy) throws Exception {
        long now = w.snapshot().timeMillis();
        w.beginDecisionSession("session-"+id);
        var route = new DecisionModel.Route("governance","key-1","deepseek-flash",1L,25,1_000_000,2048,1);
        var request = policy==null ? new DecisionRun.Request(person,id,"wake",route)
                : new DecisionRun.Request(person,id,"wake",route,null,policy);
        w.openDecisions("open-"+id,List.of(request));
        var call = w.dispatchLiveDecision("dispatch-"+id,id).call();
        assertNotNull(call,id);
        var input=JSON.readTree(call.inputText());
        var reply=JSON.createObjectNode().put("tool",tool);
        reply.set("args",args);
        reply.putObject("decision").put("objective",input.at("/engineering/deliberation/objectives/0/id").asText())
                .put("basis","核对该会的本人权限与实际候选席位").put("reviewAfterMillis",60_000L);
        var receipt=new DecisionModel.Reply(call.runId(),id,call.attemptId(),call.attemptNo(),call.recoveryGeneration(),
                reply.toString(),DecisionModel.Usage.unknownCost(1,100,30),"fixture:scripted");
        assertEquals(WorldRuntime.CompletionOffer.QUEUED,w.offerLiveDecisionCompletion(LiveCompletionInbox.Completion.business(receipt)));
        w.drainDecisionCallbacks();
        w.advanceTo(now+5_000);
        return call.inputText();
    }

    @Test void attendingCandidateMayRecuseHimselfThenOtherDirectorsVoteOnHisAppointment() throws Exception {
        Path path=dir.resolve("recusal.journal");
        WorldRuntime.Snapshot finalCut;
        try (var w=ComposedIndustryScenario.openBoardAudienceTenCompanyStudy(path)) {
            long t=prepare(w);
            String input=decide(w,"alice","conflicted","board.proposeAppointment",nominate("bob",t),POLICY);
            var chairView=JSON.readTree(input);
            assertEquals("ATTENDED_NEEDS_SELF_RECUSAL",candidateStatus(chairView,"bob"));
            assertTrue(meetingView(chairView).at("/planningPrerequisites/board.proposeAppointment/unknown")
                    .toString().contains("NOMINEE_ATTENDANCE_DEPENDS_ON_SELECTED_PERSON"));
            var outsideSeatView=w.autonomyRoleObservation("erin",null,POLICY);
            assertEquals("UNKNOWN_TO_THIS_SEAT",candidateStatus(outsideSeatView,"bob"));
            assertEquals("NOT_ATTENDED",candidateStatus(outsideSeatView,"erin"));
            assertNull(meeting(w).appointmentProposal(),"已到会未回避的 Bob 不得被提名");
            assertTrue(meeting(w).recusedSeatIds().isEmpty());
            decide(w,"bob","self","board.attend",args().put("recused",true),POLICY);
            assertEquals(List.of("ea2"),meeting(w).recusedSeatIds(),"须只登记 Bob 自己的席位");
            decide(w,"bob","keep-recusal","board.attend",args().put("recused",false),POLICY);
            assertEquals(List.of("ea2"),meeting(w).recusedSeatIds());
            String lawful=decide(w,"alice","lawful","board.proposeAppointment",nominate("bob",t),POLICY);
            assertEquals("RECUSED",candidateStatus(JSON.readTree(lawful),"bob"));
            assertEquals("bob",meeting(w).appointmentProposal().request().personPartyId());
            decide(w,"erin","join","board.attend",args(),POLICY);
            w.advanceTo(meeting(w).opensAt());
            decide(w,"bob","self-vote","board.vote",args().put("vote","YES"),POLICY);
            assertFalse(meeting(w).ballots().containsKey("ea2"));
            for (String voter : List.of("alice","carol","dave","erin"))
                decide(w,voter,"vote-"+voter,"board.vote",args().put("vote","YES"),POLICY);
            assertEquals(4,meeting(w).ballots().size());
            w.advanceTo(meeting(w).closesAt());
            assertEquals(BoardModel.MeetingStatus.ADOPTED,meeting(w).status());
            finalCut=w.snapshot();
        }
        try (var reopened=ComposedIndustryScenario.openBoardAudienceTenCompanyStudy(path)) {
            assertEquals(finalCut,reopened.snapshot());
        }
    }

    @Test void otherCompanyCannotRecuseBobAndAbsentCandidateDoesNotNeedSelfRecusal() throws Exception {
        try (var w=ComposedIndustryScenario.openBoardAudienceTenCompanyStudy(dir.resolve("scope.journal"))) {
            long t=prepare(w);
            decide(w,"mfgtech-d5","foreign","board.attend",args().put("recused",true),POLICY);
            assertTrue(meeting(w).recusedSeatIds().isEmpty());
            decide(w,"carol","spoof-seat","board.attend",args().put("recused",true).put("seatId","ea2"),POLICY);
            assertTrue(meeting(w).recusedSeatIds().isEmpty());
            decide(w,"alice","absent-candidate","board.proposeAppointment",nominate("erin",t),POLICY);
            assertEquals("erin",meeting(w).appointmentProposal().request().personPartyId());
            w.advanceTo(meeting(w).opensAt());
            decide(w,"carol","late","board.attend",args().put("recused",true),POLICY);
            assertTrue(meeting(w).recusedSeatIds().isEmpty());
        }
    }

    @Test void ordinaryRecordedRequestAndObservationReopenWithoutNewAuthority() throws Exception {
        Path path=dir.resolve("legacy.journal");
        String frozen;
        WorldRuntime.Snapshot cut;
        try (var w=ComposedIndustryScenario.openBoardAudienceTenCompanyStudy(path)) {
            prepare(w);
            frozen=decide(w,"bob","ordinary","board.attend",args(),null);
            assertFalse(meetingView(JSON.readTree(frozen)).has("appointmentCandidateAttendance"));
            assertFalse(JSON.readTree(frozen).path("engineering").has("boardAttendancePolicy"));
            decide(w,"bob","old-extra","board.attend",args().put("recused",true),null);
            assertTrue(meeting(w).recusedSeatIds().isEmpty());
            cut=w.snapshot();
        }
        try (var w=ComposedIndustryScenario.openBoardAudienceTenCompanyStudy(path)) {
            assertEquals(cut,w.snapshot());
            var original=w.snapshot().decisions().orElseThrow().state().decisions().stream()
                    .filter(d->d.actionId().equals("ordinary")).findFirst().orElseThrow();
            assertEquals(frozen,original.inputText());
            assertFalse(meetingView(w.autonomyRoleObservation("bob")).has("appointmentCandidateAttendance"));
        }
    }
}
