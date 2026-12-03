package edu.cufe.auction.world.composed;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import edu.cufe.auction.world.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;

class NamedLaborLifecycleTest {
    private static final ObjectMapper JSON=new ObjectMapper();
    @TempDir Path dir;
    private static final String COMPANY="eng-a";
    private static ObjectNode offer(WorldRuntime w,String id,String who,String opportunity) {
        long now=w.snapshot().timeMillis();
        return JSON.createObjectNode().put("companyPartyId",COMPANY).put("offerId",id).put("workerPartyId",who)
                .put("opportunityId",opportunity).put("wage","75.00").put("acceptByMillis",now+900_000).put("deliverByMillis",now+3_600_000);
    }
    private static Map<String,String> perform(WorldRuntime w,String person,String id,String tool,ObjectNode args)throws Exception{
        var result=w.scheduleNamedLabor(w.openRoleSession(person),w.snapshot().timeMillis(),id,tool,args);
        w.advanceTo(Long.parseLong(result.get("dueTimeMillis")));
        return result;
    }
    private static ObjectNode ref(String id){return JSON.createObjectNode().put("offerId",id);}
    private static ObjectNode delivery(WorldRuntime w,String id,String opp){
        var plan=w.snapshot().engineering().orElseThrow().config().specOf(COMPANY).contracts().stream().filter(p->p.contractId().equals(opp)).findFirst().orElseThrow();
        return ref(id).put("unitPrice",plan.unitPrice().toPlainString()).put("totalUnits",plan.trancheUnits().stream().mapToLong(Long::longValue).sum())
                .put("findings","已核公开合同机会单价与各阶段单位数；应在相应阶段另取客户验收凭据。");
    }
    @Test void voluntaryReportPaysFromTheCompanyOnceAndRestoresWithoutChangingItsParent()throws Exception{
        var fixture=NamedLaborFixture.prepare(dir);
        try(var w=fixture.open()){
            long now=w.snapshot().timeMillis();
            var old=w.autonomyRoleObservation("bob",null,null,null,DecisionRun.PERSONAL_ACCOUNT_GUIDE_V1);
            assertFalse(old.at("/engineering").has("namedLabor"));
            var modern=w.autonomyRoleObservation("bob",null,null,null,DecisionRun.NAMED_LABOR_GUIDE_V1);
            assertTrue(modern.at("/engineering/namedLabor/tools").toString().contains("labor.propose"));
            var args=offer(w,"audit-a1","nina","A1");
            var received=perform(w,"bob","proposal","labor.propose",args);
            assertEquals(received,w.scheduleNamedLabor(w.openRoleSession("bob"),now,"proposal","labor.propose",args));
            assertEquals("OFFERED",w.namedLaborView("nina").at("/contracts/0/status").asText());
            assertTrue(w.namedLaborView("omar").path("contracts").isEmpty());
            assertThrows(IllegalArgumentException.class,()->w.scheduleNamedLabor(w.openRoleSession("omar"),w.snapshot().timeMillis(),"outsider","labor.accept",ref("audit-a1")));
            perform(w,"nina","agree","labor.accept",ref("audit-a1"));
            assertFalse(w.namedLaborView("nina").path("tools").toString().contains("labor.perform"));
            NamedLaborFixture.read(w,"nina","engineering-opportunity:A1");
            var wrong=delivery(w,"audit-a1","A1").put("totalUnits",99999);
            var rejected=perform(w,"nina","wrong","labor.perform",wrong);
            assertEquals("REJECTED:REPORT_TERMS_MISMATCH",w.taskCommitResult(rejected.get("receipt").substring("SCHEDULED:".length())));
            assertEquals("REJECTED:REPORT_TERMS_MISMATCH", w.namedLaborView("nina").at("/lastResult/result").asText());
            assertFalse(w.namedLaborView("omar").has("lastResult"));
            var pre=w.snapshot().accounts();
            var previousWealth=w.openRoleSession("nina").personalWealthAt(w.snapshot().position()).orElseThrow();
            assertTrue(previousWealth.investmentNetWorth().signum()>0);
            assertEquals(previousWealth.investmentNetWorth(),previousWealth.totalNetWorth());
            perform(w,"nina","write","labor.perform",delivery(w,"audit-a1","A1"));
            var book=w.snapshot().engineering().orElseThrow().namedLabor();
            assertEquals(NamedLabor.Status.PAID,book.contracts().get("audit-a1").status());
            assertEquals(pre.get("HOUSE-NINA").cash().add(new BigDecimal("75.00")),w.snapshot().accounts().get("HOUSE-NINA").cash());
            assertEquals(pre.get("ENG-A").cash().subtract(new BigDecimal("75.00")),w.snapshot().accounts().get("ENG-A").cash());
            assertEquals(pre.get("ENG-A-OPS"),w.snapshot().accounts().get("ENG-A-OPS"));
            var currentWealth=w.openRoleSession("nina").personalWealthAt(w.snapshot().position()).orElseThrow();
            assertEquals(new BigDecimal("0.00"),currentWealth.laborReceivable());
            assertEquals(previousWealth.totalNetWorth().add(new BigDecimal("75.00")),currentWealth.totalNetWorth());
            assertEquals(w.valuation("nina").netWorth(),currentWealth.investmentNetWorth());
            assertTrue(ComposedCompanyReport.of(w,COMPANY).balanced());
            var attempts=perform(w,"bob","duplicate","labor.propose",offer(w,"audit-a1-again","omar","A1"));
            assertEquals("REJECTED:REPORT_ALREADY_COMMISSIONED",w.taskCommitResult(attempts.get("receipt").substring("SCHEDULED:".length())));
        }
        try(var w=fixture.open()){
            assertEquals("PAID",w.namedLaborView("nina").at("/contracts/0/status").asText());
            assertEquals("labor-report:audit-a1",w.namedLaborView("bob").at("/contracts/0/report/reportId").asText());
        }
        try(var w=ComposedIndustryScenario.openBoardAudienceTenCompanyStudy(fixture.parent())){
            assertTrue(w.snapshot().engineering().orElseThrow().namedLabor().contracts().isEmpty());
            assertThrows(IllegalArgumentException.class,()->w.scheduleNamedLabor(w.openRoleSession("bob"),w.snapshot().timeMillis(),"unmarked","labor.propose",offer(w,"x","nina","A1")));
        }
    }

    @Test void workerCanAcceptBeforeOpeningAndOnlyTheManagerCanPayHisConfirmedDebtLater() throws Exception {
        var fixture=NamedLaborFixture.prepare(dir);
        long unpaidPosition;
        try(var w=fixture.open()) {
            var original=w.openRoleSession("alice");
            var initial=original.personalWealthAt(w.snapshot().position()).orElseThrow();
            assertEquals(new BigDecimal("0.00"),initial.totalNetWorth());
            var args=offer(w,"alice-service","alice","A2");
            var receipt=w.scheduleNamedLabor(w.openRoleSession("bob"),w.snapshot().timeMillis(),"propose-a2","labor.propose",args);
            assertEquals("propose-a2",w.namedLaborView("bob").at("/pending/0/commandId").asText());
            assertTrue(w.namedLaborView("alice").path("pending").isEmpty());
            w.advanceTo(Long.parseLong(receipt.get("dueTimeMillis")));
            perform(w,"alice","accept-a2","labor.accept",ref("alice-service"));
            NamedLaborFixture.read(w,"alice","engineering-opportunity:A2");
            var pre=w.snapshot().accounts().get("ENG-A").cash();
            perform(w,"alice","check-a2","labor.perform",delivery(w,"alice-service","A2"));
            assertEquals("COMPLETED",w.namedLaborView("alice").at("/contracts/0/status").asText());
            assertEquals("COMPLETED_UNPAID",w.namedLaborView("alice").at("/lastResult/result").asText());
            assertTrue(ComposedCompanyReport.of(w,COMPANY).balanced());
            assertEquals(pre,w.snapshot().accounts().get("ENG-A").cash());
            assertFalse(w.snapshot().accounts().containsKey("PERSON-SEC-alice"));
            unpaidPosition=w.snapshot().position();
            var unpaid=w.openRoleSession("alice").personalWealthAt(unpaidPosition).orElseThrow();
            assertEquals(new BigDecimal("0.00"),unpaid.investmentNetWorth());
            assertEquals(new BigDecimal("75.00"),unpaid.laborReceivable());
            assertEquals(new BigDecimal("75.00"),unpaid.totalNetWorth());
            assertEquals(unpaid,w.personalWealthAt("alice",unpaidPosition).orElseThrow());
            assertEquals(new BigDecimal("0.00"),w.openRoleSession("bob").personalWealthAt(unpaidPosition).orElseThrow().laborReceivable());
            assertTrue(w.personalWealthAt(COMPANY,unpaidPosition).isEmpty());
            assertTrue(w.openRoleSession("judy").personalWealthAt(unpaidPosition).isEmpty());
            assertThrows(IllegalArgumentException.class,()->original.personalWealthAt(unpaidPosition));
            var due=PersonalOrderDesk.openAccount(w,"alice",w.snapshot().timeMillis(),"voluntary-account");
            w.advanceTo(Long.parseLong(due.get("dueTimeMillis")));
            assertThrows(IllegalArgumentException.class,()->w.scheduleNamedLabor(w.openRoleSession("alice"),w.snapshot().timeMillis(),"self-pay","labor.pay",ref("alice-service")));
            perform(w,"bob","discharge","labor.pay",ref("alice-service"));
            assertEquals(new BigDecimal("75.00"),w.snapshot().accounts().get("PERSON-SEC-alice").cash());
            assertEquals(pre.subtract(new BigDecimal("75.00")),w.snapshot().accounts().get("ENG-A").cash());
            assertEquals("PAID",w.namedLaborView("alice").at("/contracts/0/status").asText());
            var paid=w.openRoleSession("alice").personalWealthAt(w.snapshot().position()).orElseThrow();
            assertEquals(unpaid.totalNetWorth(),paid.totalNetWorth());
            assertEquals(unpaid.laborReceivable(),paid.investmentNetWorth());
            assertEquals(new BigDecimal("0.00"),paid.laborReceivable());
            assertEquals(1,w.capitalFlows("alice").stream().filter(flow->flow.flowId().equals("labor-capital:alice-service")).count());
            assertTrue(ComposedCompanyReport.of(w,COMPANY).balanced());
        }
        try(var w=fixture.open()) {
            var historical=w.openRoleSession("alice").personalWealthAt(unpaidPosition).orElseThrow();
            assertEquals(unpaidPosition,historical.position());
            assertEquals(new BigDecimal("75.00"),historical.laborReceivable());
            assertEquals(new BigDecimal("0.00"),historical.investmentNetWorth());
            assertEquals("labor-report:alice-service",w.namedLaborView("alice").at("/contracts/0/report/reportId").asText());
            assertEquals("PAID",w.namedLaborView("bob").at("/lastResult/result").asText());
        }
    }

    private static String decide(WorldRuntime w,String person,String id,String tool,ObjectNode args) throws Exception {
        var route=new DecisionModel.Route("governance","key-1","deepseek-flash",1,20,1_000_000L,2048,1);
        w.openDecisions("open:"+id,List.of(new DecisionRun.Request(person,id,"wake",route,null,null,null,DecisionRun.NAMED_LABOR_GUIDE_V1)));
        var call=w.dispatchLiveDecision("dispatch:"+id,id).call();
        assertTrue(call.allowedTools().contains(tool),call.allowedTools().toString());
        var input=JSON.readTree(call.inputText());var reply=JSON.createObjectNode().put("tool",tool);reply.set("args",args);
        reply.putObject("decision").put("objective",input.at("/engineering/deliberation/objectives/0/id").asText())
                .put("basis","按本人可见委托和可用工时判断").put("reviewAfterMillis",60_000L);
        var observation=new DecisionModel.Reply(call.runId(),id,call.attemptId(),call.attemptNo(),call.recoveryGeneration(),
                reply.toString(),DecisionModel.Usage.unknownCost(1,100,30),"fixture:scripted");
        w.offerLiveDecisionCompletion(LiveCompletionInbox.Completion.business(observation));w.drainDecisionCallbacks();
        var run=w.snapshot().decisions().orElseThrow();var ref=run.actionRef(id);
        assertNotNull(ref,run.state().decisions().stream().filter(d->id.equals(d.actionId())).findFirst().orElseThrow().lastAttempt().reason());
        w.advanceTo(ref.dueMillis());return call.inputText();
    }

    @Test void aCompletedWorkOrderMustExistAndOnlyItsNamedReviewerCanReadTheCertifiedQuantity() throws Exception {
        var fixture=NamedLaborFixture.prepare(dir);
        try(var w=fixture.open()) {
            var phantom=perform(w,"bob","phantom","labor.propose",offer(w,"never","nina","A1").put("workId","missing"));
            assertEquals("REJECTED:WORK_NOT_COMPLETED",w.taskCommitResult(phantom.get("receipt").substring("SCHEDULED:".length())));
            NamedLaborFixture.read(w,"bob","engineering-opportunity:A1");
            long t=w.snapshot().timeMillis();
            w.scheduleEngineeringAction("sign","sign-task",t+2_000,COMPANY,"bob","SIGN","A1","",0,0,BigDecimal.ZERO,"",0,1000);
            w.advanceTo(t+2_000);
            w.scheduleEngineeringAction("start","start-task",t+4_000,COMPANY,"bob","START_WORK","A1","work-1",0,2,BigDecimal.ZERO,"",0,1000);
            w.advanceTo(t+4_000);
            var order=w.snapshot().engineering().orElseThrow().stateOf(COMPANY).workOrders().get("work-1");
            assertNotNull(order,w.snapshot().engineering().orElseThrow().reports().toString());
            assertTrue(w.namedLaborView("bob").at("/companies/0/completedWorkOrders").isEmpty());
            w.advanceTo(order.completesAt());
            assertEquals("work-1",w.namedLaborView("bob").at("/companies/0/completedWorkOrders/0/workId").asText());
            var ops=w.snapshot().accounts().get("ENG-A-OPS");
            var args=offer(w,"first-work-review","nina","A1").put("workId","work-1");
            w.beginDecisionSession("work-review");
            String offered=decide(w,"bob","work-propose","labor.propose",args);
            assertEquals("work-1",JSON.readTree(offered).at("/engineering/namedLabor/companies/0/completedWorkOrders/0/workId").asText());
            String doc=w.namedLaborView("nina").at("/contracts/0/docId").asText();
            assertEquals("labor-work-order:first-work-review",doc);
            assertTrue(w.roleView("nina").catalog().stream().anyMatch(d -> doc.equals(d.docId())));
            assertFalse(w.roleView("omar").catalog().stream().anyMatch(d -> doc.equals(d.docId())));
            perform(w,"nina","work-accept","labor.accept",ref("first-work-review"));
            NamedLaborFixture.read(w,"nina","engineering-opportunity:A1");
            assertFalse(w.namedLaborView("nina").path("tools").toString().contains("labor.perform"));
            NamedLaborFixture.read(w,"nina",doc);
            var report=delivery(w,"first-work-review","A1").put("totalUnits",2);
            decide(w,"nina","work-report","labor.perform",report);
            assertEquals("PAID",w.namedLaborView("nina").at("/contracts/0/status").asText());
            assertEquals(2,w.namedLaborView("nina").at("/contracts/0/report/totalUnits").asLong());
            assertEquals(ops,w.snapshot().accounts().get("ENG-A-OPS"));
            assertTrue(w.namedLaborView("bob").at("/companies/0/completedWorkOrders").isEmpty());
        }
        try(var w=fixture.open()) {
            assertEquals("work-1",w.namedLaborView("nina").at("/contracts/0/workId").asText());
        }
    }

    @Test void realDecisionPipelineOnTheOrdinaryVolumeAndDeadlinesReleaseUnperformedBudget() throws Exception {
        var fixture=NamedLaborFixture.prepare(dir);
        String original;
        try(var w=ComposedIndustryScenario.openBoardAudienceTenCompanyStudy(fixture.parent())) {
            w.beginDecisionSession("labor-session");
            original=decide(w,"bob","open-offer","labor.propose",offer(w,"first","nina","A1"));
            assertEquals("OFFERED",w.namedLaborView("nina").at("/contracts/0/status").asText());
            decide(w,"nina","decline-first","labor.decline",ref("first"));
            assertEquals("DECLINED",w.namedLaborView("nina").at("/contracts/0/status").asText());
            var expired=offer(w,"second","nina","A1");
            decide(w,"bob","different-offer","labor.propose",expired);
            w.advanceTo(expired.path("acceptByMillis").asLong());
            assertEquals(NamedLabor.Status.EXPIRED,w.snapshot().engineering().orElseThrow().namedLabor().contracts().get("second").status());
            assertEquals(new BigDecimal("1200.00"),BoardModel.availableBudget(w.boardOfCompany(COMPANY).orElseThrow().board(),0,BoardModel.BudgetCategory.PRODUCTION_LABOR));
        }
        try(var w=ComposedIndustryScenario.openBoardAudienceTenCompanyStudy(fixture.parent())) {
            assertEquals(original,w.snapshot().decisions().orElseThrow().state().decisions().stream().filter(d->"open-offer".equals(d.actionId())).findFirst().orElseThrow().inputText());
            assertEquals("DECLINED",w.namedLaborView("nina").at("/lastResult/result").asText());
        }
        Path forged=dir.resolve("changed-payee.journal");
        try(var source=new WorldJournal(fixture.parent(),RunManifest.BOARD_AUDIENCE_RUN_ID);
            var target=new WorldJournal(forged,RunManifest.BOARD_AUDIENCE_RUN_ID)) {
            for(var commit:source.commits()) {
                var events=new java.util.ArrayList<WorldEvent>();
                for(var event:commit.events()) {
                    if("NAMED_LABOR_CONTRACT_V1".equals(event.type())) {
                        var changed=(ObjectNode)JSON.readTree(event.payload());
                        changed.put("workerPartyId","omar");
                        events.add(new WorldEvent(event.eventId(),event.type(),changed.toString()));
                    } else events.add(event);
                }
                target.commit(commit.commandId(),commit.commandContent(),commit.result(),events);
            }
        }
        assertThrows(java.io.IOException.class,()->ComposedIndustryScenario.openBoardAudienceTenCompanyStudy(forged));
    }
}
