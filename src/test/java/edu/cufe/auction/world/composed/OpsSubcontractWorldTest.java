package edu.cufe.auction.world.composed;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import edu.cufe.auction.world.BoardModel;
import edu.cufe.auction.world.BranchOrigin;
import edu.cufe.auction.world.CompanyOperationsRun;
import edu.cufe.auction.world.DecisionModel;
import edu.cufe.auction.world.DecisionRun;
import edu.cufe.auction.world.LiveCompletionInbox;
import edu.cufe.auction.world.NamedLabor;
import edu.cufe.auction.world.OpsLaborMandates;
import edu.cufe.auction.world.ManufacturingTemplateModel;
import edu.cufe.auction.world.RoleAccess;
import edu.cufe.auction.world.WorldRuntime;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static edu.cufe.auction.world.composed.ComposedManufacturingThreeScenario.*;
import static org.junit.jupiter.api.Assertions.*;

/** 用三种实际制造模板的实付人工、完工库存和原生董事会账验证运营户分包。 */
class OpsSubcontractWorldTest {
    record Factory(String company, String account, String ops, String opsOwner, List<String> directors,
                   String manager, String agent, String material, long perUnit, String product, BigDecimal unitLabor) {}
    static final List<Factory> FACTORIES = List.of(
            new Factory(TECH, TECH_CASH, TECH_OPS, TECH_OPS_OWNER, TECH_DIRECTORS, TECH_MANAGER,
                    "bob", "MAT-A", 2, "P1", new BigDecimal("4.00")),
            new Factory(STRUCT, STRUCT_CASH, STRUCT_OPS, STRUCT_OPS_OWNER, STRUCT_DIRECTORS, STRUCT_MANAGER,
                    "alice", "MAT-C", 2, "P1", new BigDecimal("6.00")),
            new Factory(VERSA, VERSA_CASH, VERSA_OPS, VERSA_OPS_OWNER, VERSA_DIRECTORS, VERSA_MANAGER,
                    "carol", "MAT-E", 1, "MAT-P", new BigDecimal("3.00")));
    @TempDir Path folder;

    private static CompanyOperationsRun.ReportEntry operate(WorldRuntime world, Factory factory,
                                                            String action, CompanyOperationsRun.Fields fields) throws Exception {
        String id=factory.company()+"-"+action;
        long due=world.snapshot().timeMillis()+2_000;
        world.scheduleOperationsAction(id,id+"-task",due,factory.company(),factory.manager(),action,fields,1_000);
        world.advanceTo(due);
        var report=world.operationsRun().orElseThrow().report(id+"-task:finish");
        assertNotNull(report,() -> id+" "+world.taskCommitResult(id+"-task"));
        assertTrue(report.accepted(),report::reason);
        return report;
    }

    static BigDecimal cash(WorldRuntime world, String account) { return world.snapshot().accounts().get(account).cash(); }

    static ManufacturingTemplateModel.Batch batch(WorldRuntime world, Factory factory) {
        var batches=world.operationsRun().orElseThrow().company(factory.company()).ledger().batches();
        assertEquals(1,batches.size());
        return batches.values().iterator().next();
    }

    private static void authorizeFactory(WorldRuntime world, Factory f) throws Exception {
        String company=f.company(), chair=f.directors().get(0), doc="operations-budget-and-manager-"+company;
        List<String> voters=f.directors().subList(0,4);
        OperationsFixture.publishAndRead(world,doc,voters,"source-"+company);
        for (boolean appoint:List.of(false,true)) {
            long t=world.snapshot().timeMillis()+2_000;
            String id=company+(appoint?"-manager":"-budget");
            world.scheduleCompanyBoardConvene(id+"-convene",id+"-convene",t,company,chair,id,
                    t+45_000,t+60_000,t+90_000,appoint);
            for (String voter:voters)
                world.scheduleCompanyBoardAttend(id+"-attend-"+voter,id+"-attend-"+voter,t+5_000,company,voter,id);
            world.scheduleCompanyBoardMaterial(id+"-material",id+"-material",t+10_000,company,chair,id,"record",doc,1);
            if (appoint) {
                world.scheduleCompanyBoardAppointmentProposal(id+"-propose",id+"-propose",t+15_000,company,chair,id,
                        new BoardModel.AppointmentRequest(id,f.manager(),company,RoleAccess.Role.COMPANY_MANAGER,
                                BoardModel.AppointmentAction.APPOINT,t+110_000,t+90*OperationsFixture.DAY));
            } else {
                world.scheduleCompanyBoardBudgetProposal(id+"-propose",id+"-propose",t+15_000,company,chair,id,List.of(
                        new BoardModel.BudgetLine(0,BoardModel.BudgetCategory.PROCUREMENT,new BigDecimal("100.00")),
                        new BoardModel.BudgetLine(0,BoardModel.BudgetCategory.PRODUCTION_LABOR,new BigDecimal("30.00"))));
            }
            for (String voter:voters)
                world.scheduleCompanyBoardVote(id+"-vote-"+voter,id+"-vote-"+voter,t+65_000,company,voter,id,BoardModel.Vote.YES,1_000);
            world.scheduleCompanyBoardImplement(id+"-implement",id+"-implement",t+100_000,company,chair,id);
            world.advanceTo(t+110_000);
            assertEquals("ACCEPTED",world.taskCommitResult(id+"-implement:finish"),id);
        }
    }

    /** 在普通V25上真实召开各公司的预算与任免会议、采购到货、投产并等待完工。 */
    static void finishBatches(WorldRuntime world) throws Exception {
        for (Factory f:FACTORIES) {
            authorizeFactory(world,f);
            assertNotNull(world.boardOfCompany(f.company()).orElseThrow().board().budget(0,BoardModel.BudgetCategory.PRODUCTION_LABOR),f.company());
        }
        long arrivals=world.snapshot().timeMillis();
        for (Factory f:FACTORIES) {
            operate(world,f,"ORDER_MATERIAL",OperationsFixture.op().material(f.material(),f.perUnit()*2).build());
            var po=world.operationsRun().orElseThrow().company(f.company()).ledger().purchases().values().iterator().next();
            arrivals=Math.max(arrivals,po.arrivalAt());
        }
        world.advanceTo(arrivals);
        long finished=arrivals;
        for (Factory f:FACTORIES) {
            BigDecimal factoryBefore=cash(world,f.account()), opsBefore=cash(world,f.ops()), expected=f.unitLabor().multiply(BigDecimal.valueOf(2));
            var report=operate(world,f,"START_BATCH",OperationsFixture.op().product(f.product(),1,2).build());
            var batch=batch(world,f);
            assertEquals(batch.batchId(),report.businessId());
            assertEquals(ManufacturingTemplateModel.BatchStatus.IN_PROGRESS,batch.status());
            assertEquals(expected,batch.laborCost());
            assertEquals(factoryBefore.subtract(expected),cash(world,f.account()));
            assertEquals(opsBefore.add(expected),cash(world,f.ops()));
            var labor=world.boardOfCompany(f.company()).orElseThrow().board().commitments().stream()
                    .filter(c->c.category()==BoardModel.BudgetCategory.PRODUCTION_LABOR).toList();
            assertEquals(1,labor.size());assertEquals(expected,labor.get(0).spent());
            finished=Math.max(finished,batch.completesAt());
        }
        world.advanceTo(finished);
        for (Factory f:FACTORIES) assertEquals(ManufacturingTemplateModel.BatchStatus.FINISHED,batch(world,f).status());
    }

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final BigDecimal WAGE = new BigDecimal("2.00");
    private static final List<String> WORKERS = List.of("nina","omar","alice");

    private static void grant(WorldRuntime world, Factory factory, String id, String person) throws Exception {
        long now=world.snapshot().timeMillis();
        world.registerOpsLaborMandate(world.snapshot().position(),new OpsLaborMandates.Grant(id,factory.opsOwner(),
                person,now,now+OperationsFixture.DAY,new BigDecimal("3.00"),null));
    }

    private static void decide(WorldRuntime world,String person,String id,String tool,ObjectNode args) throws Exception {
        decide(world,person,id,tool,args,null);
    }

    private static void decide(WorldRuntime world,String person,String id,String tool,ObjectNode args,String expectedRejection) throws Exception {
        var route=new DecisionModel.Route("governance","key-1","deepseek-flash",1,20,1_000_000,2048,1);
        world.openDecisions(id+"-open",List.of(new DecisionRun.Request(person,id,"wake",route,null,null,null,DecisionRun.NAMED_LABOR_GUIDE_V4)));
        var call=world.dispatchLiveDecision(id+"-dispatch",id).call();
        assertTrue(call.allowedTools().contains(tool),()->person+" "+tool+" "+call.allowedTools());
        var input=JSON.readTree(call.inputText());var reply=JSON.createObjectNode().put("tool",tool);reply.set("args",args);
        reply.putObject("decision").put("objective",input.at("/engineering/deliberation/objectives/0/id").asText())
                .put("basis","按本人有权看到的批次、委托与报告核对。").put("reviewAfterMillis",60_000);
        var response=new DecisionModel.Reply(call.runId(),id,call.attemptId(),call.attemptNo(),call.recoveryGeneration(),
                reply.toString(),DecisionModel.Usage.unknownCost(1,100,30),"fixture:scripted");
        world.offerLiveDecisionCompletion(LiveCompletionInbox.Completion.business(response));world.drainDecisionCallbacks();
        var run=world.snapshot().decisions().orElseThrow();var ref=run.actionRef(id);
        if (expectedRejection!=null) {
            assertNull(ref);
            assertEquals(expectedRejection,run.dispatch(call.attemptId()).businessReject());
            return;
        }
        assertNotNull(ref,()->id+" "+run.state().decisions().stream().filter(d->id.equals(d.actionId())).findFirst().orElseThrow().lastAttempt().reason());
        world.advanceTo(ref.dueMillis());
    }

    private static NamedLabor.Contract contract(WorldRuntime world,String id) {
        return world.snapshot().engineering().orElseThrow().namedLabor().contracts().get(id);
    }
    private static ObjectNode offer(String id) {return JSON.createObjectNode().put("offerId",id);}

    static long subcontract(Path file) throws Exception {
        try(var world=ComposedIndustryScenario.openBoardAudienceTenCompanyStudy(file)) {
            world.advanceTo(7*OperationsFixture.DAY+9*3_600_000+35*60_000);
            for(Factory f:FACTORIES) NamedLaborFixture.read(world,f.agent(),"social:contact-intro");
            NamedLaborFixture.read(world,"carol","role-evidence:eng-a:1");
            world.beginDecisionSession("subcontracts");
            for(int i=0;i<FACTORIES.size();i++) {
                var f=FACTORIES.get(i);String worker=WORKERS.get(i), id="offer-"+f.company(), gid="mandate-"+f.company();
                grant(world,f,gid,f.agent());
                var companies=world.namedLaborView(f.agent()).path("companies");
                assertTrue(companies.findValues("contacts").stream().anyMatch(row->row.toString().contains("\""+worker+"\"")),companies::toString);
                long now=world.snapshot().timeMillis();var batch=batch(world,f);
                ObjectNode draft=offer(id).put("grantId",gid).put("workerPartyId",worker).put("workId",batch.batchId())
                        .put("wage",WAGE.toPlainString()).put("acceptByMillis",now+3_600_000).put("deliverByMillis",now+5*3_600_000);
                if(i==0) {
                    decide(world,f.agent(),id+"-unseen-work","labor.subcontract",draft.deepCopy().put("workId","absent-batch"),"CONTRACT_OR_GRANT_NOT_OBSERVED");
                    decide(world,f.agent(),id+"-unseen-grant","labor.subcontract",draft.deepCopy().put("grantId","absent-grant"),"CONTRACT_OR_GRANT_NOT_OBSERVED");
                    var excess=draft.deepCopy().put("wage","4.00");
                    decide(world,f.agent(),id+"-excess","labor.subcontract",excess);
                    assertNull(contract(world,id));assertEquals("REJECTED:INSUFFICIENT_AUTHORIZED_BUDGET",world.namedLaborView(f.agent()).at("/lastResult/result").asText());
                }
                BigDecimal opsBefore=cash(world,f.ops());
                decide(world,f.agent(),id+"-propose","labor.subcontract",draft);
                var c=contract(world,id);assertNotNull(c,()->world.namedLaborView(f.agent()).toString());
                assertEquals(NamedLabor.Status.OFFERED,c.status());assertEquals(batch.batchId(),c.workId());
                decide(world,worker,id+"-accept","labor.accept",offer(id));
                NamedLaborFixture.read(world,worker,c.docId());
                var report=offer(id).put("totalUnits",batch.quantity()).put("unitPrice",f.unitLabor().toPlainString())
                        .put("findings","已核对该批实际完成两件，核实每件生产人工与工厂原付款。");
                decide(world,worker,id+"-submit","labor.perform",report);
                c=contract(world,id);
                assertEquals(NamedLabor.Status.SUBMITTED,c.status());assertNull(c.paidAtMillis());assertNull(c.opsAcceptance());
                assertEquals(opsBefore,cash(world,f.ops()));
                assertTrue(world.capitalFlows(worker).stream().noneMatch(flow->flow.flowId().equals("labor-capital:"+id)));
                String approver=f.agent();
                if(i==1) {
                    world.revokeOpsLaborMandate(world.snapshot().position(),f.opsOwner(),gid);
                    String ownGrant=gid+"-worker";
                    grant(world,f,ownGrant,worker);
                    assertFalse(world.namedLaborView(worker).at("/tools").toString().contains("labor.approve"));
                    assertFalse(world.namedLaborView(f.agent()).at("/tools").toString().contains("labor.approve"));
                    world.revokeOpsLaborMandate(world.snapshot().position(),f.opsOwner(),ownGrant);
                    gid=gid+"-successor";approver="bob";grant(world,f,gid,approver);
                }
                ObjectNode acceptance=offer(id).put("grantId",gid);
                decide(world,approver,id+"-approve","labor.approve",acceptance);
                if(i==2) {
                    assertEquals(NamedLabor.Status.COMPLETED,contract(world,id).status());
                    assertEquals(opsBefore,cash(world,f.ops()));
                    assertEquals(WAGE,world.personalWealthAt(worker,world.snapshot().position()).orElseThrow().laborReceivable());
                    decide(world,worker,id+"-open-account","personal.account.open",JSON.createObjectNode());
                    decide(world,approver,id+"-pay","labor.opsPay",acceptance);
                }
                c=contract(world,id);assertEquals(NamedLabor.Status.PAID,c.status());
                assertEquals(approver,c.opsAcceptance().personPartyId());assertEquals(gid,c.opsAcceptance().grantId());
                assertEquals(opsBefore.subtract(WAGE),cash(world,f.ops()));
                var flows=world.capitalFlows(worker).stream().filter(flow->flow.flowId().equals("labor-capital:"+id)).toList();
                assertEquals(1,flows.size());assertEquals(f.ops(),flows.get(0).fromAccountId());
                assertEquals(worker,flows.get(0).toOwnerId());assertEquals(WAGE,flows.get(0).amount());
                assertFalse(world.namedLaborView(approver).at("/tools").toString().contains("labor.opsPay"));
                assertFalse(world.namedLaborView(approver).at("/companies").toString().contains(batch.batchId()));
            }
            return world.snapshot().timeMillis();
        }
    }

    @Test void allThreeFactoriesPayOriginalLaborOnceAndSubcontractOnlyFromOps() throws Exception {
        Path baseline=folder.resolve("baseline.journal"),paid=folder.resolve("paid.journal");
        try(var w=ComposedIndustryScenario.openBoardAudienceTenCompanyStudy(baseline)) {finishBatches(w);}
        Files.copy(baseline,paid);
        long cutoff=subcontract(paid);
        try(var control=ComposedIndustryScenario.openBoardAudienceTenCompanyStudy(baseline);
            var experiment=ComposedIndustryScenario.openBoardAudienceTenCompanyStudy(paid)) {
            control.advanceTo(cutoff);
            for(int i=0;i<FACTORIES.size();i++) {
                var f=FACTORIES.get(i);String id="offer-"+f.company();
                assertEquals(control.operationsRun().orElseThrow().company(f.company()).ledger(),
                        experiment.operationsRun().orElseThrow().company(f.company()).ledger());
                assertEquals(control.boardOfCompany(f.company()).orElseThrow().board().commitments(),
                        experiment.boardOfCompany(f.company()).orElseThrow().board().commitments());
                assertEquals(cash(control,f.account()),cash(experiment,f.account()));
                assertEquals(cash(control,f.ops()).subtract(WAGE),cash(experiment,f.ops()));
                var c=contract(experiment,id);var controlPayee=control.snapshot().accounts().get(c.workerAccountId());
                BigDecimal opening=controlPayee==null?new BigDecimal("0.00"):controlPayee.cash();
                assertEquals(opening.add(WAGE),cash(experiment,c.workerAccountId()));
                assertNull(contract(control,id));
            }
            var branch=experiment.createBranch("verify-repeat-payment",experiment.snapshot().position(),BranchOrigin.Kind.GOD_TAKEOVER,
                    "同一受控分包不得重复兑付");
            try(var child=WorldRuntime.openBranch(branch.childFile(),id->branch.sealedPrefix(),experiment.profile(),branch.profileDigest())) {
                var f=FACTORIES.get(2);
                var confirmation=offer("offer-"+f.company()).put("grantId","mandate-"+f.company());
                long position=child.snapshot().position();
                assertThrows(IllegalArgumentException.class,()->child.scheduleNamedLabor(child.openRoleSession(f.agent()),
                        child.snapshot().timeMillis(),"duplicate-same-wage","labor.opsPay",confirmation));
                assertEquals(position,child.snapshot().position());
                assertEquals(cash(experiment,f.ops()),cash(child,f.ops()));
            }
        }
    }
}
