package edu.cufe.auction.world;

import com.fasterxml.jackson.databind.ObjectMapper;
import edu.cufe.auction.world.composed.ComposedIndustryScenario;
import edu.cufe.auction.world.composed.NamedLaborFixture;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

/** 用同一人物的登记前后切面核对产权、现金和证券，不把开户当作登记。 */
class PersonalPropertyRegistrationTest {
    @TempDir Path dir;
    static final String PERSON="aged-company-director-1", OWNER="person-property:"+PERSON;
    static final ObjectMapper JSON=new ObjectMapper();

    @Test void modelCanChooseRegistrationAndOnlyThenOpenAnEmptyAccount() throws Exception {
        var file=dir.resolve("property.journal");
        long birth,opening;
        try(var w=ComposedIndustryScenario.openBoardAudienceTenCompanyStudy(file)) {
            opening=w.snapshot().position();
            assertEquals(49,w.propertyIdentitiesAt(opening).stream().filter(r->"ELIGIBLE".equals(r.get("status"))).count());
            assertEquals(12,w.propertyIdentitiesAt(opening).stream().filter(r->"OPENING".equals(r.get("status"))).count());
            assertFalse(w.mayOpenPersonalSecuritiesAccount(PERSON));
            assertFalse(w.autonomyRoleObservation(PERSON,null,null,null,DecisionRun.NAMED_LABOR_GUIDE_V4)
                    .at("/engineering").has("personalPropertyApplication"));
            var cash=w.snapshot().accounts();var shares=w.snapshot().securities();
            w.beginDecisionSession("self-registration");
            act(w,"register",PersonalProperty.TOOL);
            birth=w.snapshot().position();
            assertEquals(cash,w.snapshot().accounts());assertEquals(shares,w.snapshot().securities());
            assertEquals("REGISTERED",w.personalPropertyIdentity(PERSON,birth).get("status"));
            assertEquals("ELIGIBLE",w.personalPropertyIdentity(PERSON,opening).get("status"));
            assertTrue(w.propertyOwnersAt(opening).stream().noneMatch(a->a.ownerId().equals(OWNER)));
            assertTrue(w.propertyOwnersAt(birth).stream().anyMatch(a->a.ownerId().equals(OWNER)&&a.partyId().equals(PERSON)));
            assertTrue(w.personalWealthAt(OWNER,opening).isEmpty());
            assertEquals(0,w.personalWealthAt(OWNER,birth).orElseThrow().totalNetWorth().signum());
            assertTrue(w.capitalFlows(OWNER).isEmpty());
            assertTrue(w.mayOpenPersonalSecuritiesAccount(PERSON));
            assertFalse(w.autonomyRoleObservation(PERSON,null,null,null,DecisionRun.NAMED_LABOR_GUIDE_V5)
                    .at("/engineering").has("personalPropertyApplication"));
            act(w,"account","personal.account.open");
            assertEquals(cash.size()+1,w.snapshot().accounts().size());
            var account=w.snapshot().accounts().get("PERSON-SEC-"+PERSON);
            assertEquals(OWNER,account.ownerId());assertEquals(new BigDecimal("0.00"),account.cash());
            assertEquals(shares,w.snapshot().securities());assertFalse(w.mayOpenPersonalSecuritiesAccount(PERSON));
            var goals=w.autonomyRoleObservation(PERSON,null,null,null,DecisionRun.NAMED_LABOR_GUIDE_V5).at("/engineering/deliberation/objectives");
            var own=java.util.stream.StreamSupport.stream(goals.spliterator(),false)
                    .filter(g->("person:"+PERSON).equals(g.path("id").asText())).findFirst().orElseThrow().path("personalPlan");
            assertEquals("PERSON-SEC-"+PERSON,own.at("/ownedAccounts/0/accountId").asText());
            assertEquals("0.00",own.path("availableCash").asText());
            assertTrue(w.openingReturns().containsKey(OWNER));
            assertNull(w.openingReturns().get(OWNER).error());
        }
        try(var w=ComposedIndustryScenario.openBoardAudienceTenCompanyStudy(file)) {
            assertEquals("ELIGIBLE",w.personalPropertyIdentity(PERSON,opening).get("status"));
            assertEquals(Long.toString(birth),w.personalPropertyIdentity(PERSON,w.snapshot().position()).get("registeredPosition"));
            assertEquals(0,w.valuation(OWNER).netWorth().signum());assertTrue(w.capitalFlows(OWNER).isEmpty());
        }
    }

    static void act(WorldRuntime w,String id,String tool) throws Exception {
        var route=new DecisionModel.Route("governance","key-1","deepseek-flash",1,20,1_000_000,2048,1);
        w.openDecisions("open-"+id,List.of(new DecisionRun.Request(PERSON,id,"wake",route,null,null,null,DecisionRun.NAMED_LABOR_GUIDE_V5)));
        var call=w.dispatchLiveDecision("dispatch-"+id,id).call();
        assertTrue(call.allowedTools().contains(tool),call.allowedTools().toString());
        assertTrue(call.allowedTools().contains("role.wait"));
        var reply=JSON.createObjectNode().put("tool",tool);
        reply.putObject("args");reply.putObject("decision").put("objective",JSON.readTree(call.inputText()).at("/engineering/deliberation/objectives/0/id").asText())
                .put("basis","本人申请独立产权或账户").put("reviewAfterMillis",60_000);
        var answer=new DecisionModel.Reply(call.runId(),id,call.attemptId(),call.attemptNo(),call.recoveryGeneration(),
                reply.toString(),DecisionModel.Usage.unknownCost(1,15,10),"controlled-property-choice");
        w.offerLiveDecisionCompletion(LiveCompletionInbox.Completion.business(answer));w.drainDecisionCallbacks();
        var ref=w.snapshot().decisions().orElseThrow().actionRef(id);
        assertNotNull(ref);w.advanceTo(ref.dueMillis());
    }

    @Test void retriesOnlyReturnTheSamePersonalScheduleAndNoOneIsEnrolledByDefault() throws Exception {
        var fixture=NamedLaborFixture.prepare(dir);
        try(var w=fixture.open()) {
            long t=w.snapshot().timeMillis();
            var one=w.schedulePersonalPropertyIdentity(w.openRoleSession(PERSON),t,"same-id");
            assertEquals(one,w.schedulePersonalPropertyIdentity(w.openRoleSession(PERSON),t,"same-id"));
            assertEquals("PENDING",w.personalPropertyIdentity(PERSON,w.snapshot().position()).get("status"));
            assertThrows(IllegalArgumentException.class,()->w.schedulePersonalPropertyIdentity(w.openRoleSession(PERSON),t,"second"));
            assertThrows(IllegalArgumentException.class,()->w.schedulePersonalPropertyIdentity(w.openRoleSession("alice"),t,"already-owned"));
            w.advanceTo(Long.parseLong(one.get("dueTimeMillis")));
            assertEquals(one,w.schedulePersonalPropertyIdentity(w.openRoleSession(PERSON),t,"same-id"));
            assertEquals(48,w.propertyIdentitiesAt(w.snapshot().position()).stream().filter(r->"ELIGIBLE".equals(r.get("status"))).count());
            assertFalse(w.snapshot().accounts().containsKey("PERSON-SEC-"+PERSON));
        }
        try(var reopened=fixture.open()) {assertEquals("REGISTERED",reopened.personalPropertyIdentity(PERSON,reopened.snapshot().position()).get("status"));}
    }

    @Test void allFortyNineIndependentApplicationsPreserveTheOpeningCashAndShareLedgers() throws Exception {
        Path original=dir.resolve("ordinary.journal");
        BranchProfile profile; WorldRuntime.BranchReceipt branch;
        try(var parent=ComposedIndustryScenario.openBoardAudienceTenCompanyStudy(original)) {
            profile=parent.profile();
            branch=parent.createBranch("all-persons",parent.snapshot().position(),BranchOrigin.Kind.GOD_TAKEOVER,"独立产权登记的并行分测");
        }
        try(var w=WorldRuntime.openBranch(branch.childFile(),id->branch.sealedPrefix(),profile,branch.profileDigest())) {
            var before=w.snapshot();
            var eligible=w.propertyIdentitiesAt(before.position()).stream().filter(r->"ELIGIBLE".equals(r.get("status"))).toList();
            assertEquals(49,eligible.size());
            long due=0;
            for(var row:eligible) {
                String person=(String)row.get("personPartyId");
                var receipt=w.schedulePersonalPropertyIdentity(w.openRoleSession(person),before.timeMillis(),"my-choice");
                due=Long.parseLong(receipt.get("dueTimeMillis"));
            }
            w.advanceTo(due);
            assertEquals(49,w.propertyIdentitiesAt(w.snapshot().position()).stream().filter(r->"REGISTERED".equals(r.get("status"))).count());
            assertEquals(before.accounts(),w.snapshot().accounts());
            assertEquals(before.securities(),w.snapshot().securities());
            assertEquals(49+w.propertyOwnersAt(before.position()).size(),w.propertyOwnersAt(w.snapshot().position()).size());
        }
        try(var parent=ComposedIndustryScenario.openBoardAudienceTenCompanyStudy(original)) {
            assertTrue(parent.snapshot().roles().orElseThrow().personalProperties().isEmpty());
        }
    }

    @Test void aReencodedReceiptCannotAssignTheApplicantsIdentityToAnotherOwner() throws Exception {
        var file=dir.resolve("valid.journal");
        try(var w=ComposedIndustryScenario.openBoardAudienceTenCompanyStudy(file)) {
            w.beginDecisionSession("property-proof");act(w,"my-registration",PersonalProperty.TOOL);
        }
        var forged=dir.resolve("forged.journal");boolean substituted=false;
        try(var source=new WorldJournal(file,RunManifest.BOARD_AUDIENCE_RUN_ID);
            var target=new WorldJournal(forged,RunManifest.BOARD_AUDIENCE_RUN_ID)) {
            for(var frame:source.commits()) {
                var events=new java.util.ArrayList<WorldEvent>();
                for(var e:frame.events()) {
                    if(PersonalProperty.EVENT.equals(e.type())) {
                        var fields=(com.fasterxml.jackson.databind.node.ObjectNode)JSON.readTree(e.payload());
                        fields.put("ownerId","fund-a");substituted=true;
                        events.add(new WorldEvent(e.eventId(),e.type(),fields.toString()));
                    } else events.add(e);
                }
                target.commit(frame.commandId(),frame.commandContent(),frame.result(),events);
            }
        }
        assertTrue(substituted);
        assertThrows(java.io.IOException.class,()->ComposedIndustryScenario.openBoardAudienceTenCompanyStudy(forged));
    }
}
