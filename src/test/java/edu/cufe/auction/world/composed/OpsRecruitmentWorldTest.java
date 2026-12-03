package edu.cufe.auction.world.composed;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import edu.cufe.auction.world.BranchOrigin;
import edu.cufe.auction.world.LaborRecruitment;
import edu.cufe.auction.world.NamedLabor;
import edu.cufe.auction.world.OpsLaborMandates;
import edu.cufe.auction.world.WorldRuntime;
import java.math.BigDecimal;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class OpsRecruitmentWorldTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String WORKER = "nina", UNREGISTERED = "mfgtech-d5", AGENT = "bob";
    private static final String POST = "tech-job", GRANT = "tech-recruitment", OFFER = "tech-offer";
    @TempDir Path temp;

    private static void act(WorldRuntime world,String person,String id,String tool,ObjectNode args) throws Exception {
        var queued=world.scheduleNamedLabor(world.openRoleSession(person),world.snapshot().timeMillis(),id,tool,args);
        world.advanceTo(Long.parseLong(queued.get("dueTimeMillis")));
    }

    private static JsonNode posting(WorldRuntime world,String person) {
        for (var row : world.namedLaborView(person).path("postings"))
            if (POST.equals(row.path("postingId").asText())) return row;
        throw new AssertionError("缺少本人可见的职位");
    }

    private static void rejectedOrDenied(WorldRuntime world,String person,String id,String tool,ObjectNode args) throws Exception {
        long position=world.snapshot().position();
        try {
            act(world,person,id,tool,args);
        } catch (IllegalArgumentException denied) {
            assertEquals(position,world.snapshot().position());
            return;
        }
        var report=world.snapshot().engineering().orElseThrow().namedLabor().lastResults().get(person);
        assertNotNull(report);assertEquals(id,report.commandId());assertTrue(report.result().startsWith("REJECTED:"),report::result);
    }

    @Test void anUnknownReaderCanApplyAndBePaidOnlyAgainstTheNamedFinishedBatch() throws Exception {
        var tech=OpsSubcontractWorldTest.FACTORIES.get(0);
        var parent=temp.resolve("parent.journal");
        try (var original=ComposedIndustryScenario.openBoardAudienceTenCompanyStudy(parent)) {
            OpsSubcontractWorldTest.finishBatches(original);
            long start=7*OperationsFixture.DAY+9*3_600_000+35*60_000;
            original.advanceTo(start);
            original.registerOpsLaborMandate(original.snapshot().position(),new OpsLaborMandates.Grant(
                    GRANT,tech.opsOwner(),AGENT,start,start+OperationsFixture.DAY,new BigDecimal("2.00"),null));
            var child=original.createBranch("ops-recruitment",original.snapshot().position(),
                    BranchOrigin.Kind.GOD_TAKEOVER,"验收运营户具名公开招聘");
            try (var w=WorldRuntime.openBranch(child.childFile(),id->child.sealedPrefix(),original.profile(),child.profileDigest())) {
                var batch=OpsSubcontractWorldTest.batch(w,tech);
                var doc=LaborRecruitment.docId(POST);
                var publish=JSON.createObjectNode().put("postingId",POST).put("companyPartyId",tech.opsOwner())
                        .put("grantId",GRANT).put("opportunityId",batch.productId()).put("workId",batch.batchId())
                        .put("wage","2.00").put("applyByMillis",start+3_600_000);
                assertFalse(w.namedLaborView(AGENT).path("companies").findValues("contacts").stream()
                        .anyMatch(a->a.toString().contains("\""+WORKER+"\"")));
                rejectedOrDenied(w,"carol","wrong-agent",LaborRecruitment.PUBLISH,publish);
                rejectedOrDenied(w,AGENT,"wrong-owner",LaborRecruitment.PUBLISH,publish.deepCopy().put("companyPartyId","mfg-struct-ops"));
                rejectedOrDenied(w,AGENT,"excess",LaborRecruitment.PUBLISH,publish.deepCopy().put("wage","2.01"));
                long cutoff=w.snapshot().timeMillis()+120_000;
                act(w,AGENT,"announce-short",LaborRecruitment.PUBLISH,publish.deepCopy().put("postingId","short").put("applyByMillis",cutoff));
                NamedLaborFixture.read(w,WORKER,LaborRecruitment.docId("short"));
                w.advanceTo(Math.max(cutoff,w.snapshot().timeMillis()));
                rejectedOrDenied(w,WORKER,"past-deadline",LaborRecruitment.APPLY,JSON.createObjectNode().put("postingId","short"));
                assertTrue(w.snapshot().engineering().orElseThrow().namedLabor().recruitment().get("short").applicants().isEmpty());
                act(w,AGENT,"publish",LaborRecruitment.PUBLISH,publish);
                assertFalse(posting(w,WORKER).path("canApply").asBoolean());
                ObjectNode apply=JSON.createObjectNode().put("postingId",POST);
                rejectedOrDenied(w,WORKER,"before-reading",LaborRecruitment.APPLY,apply);
                NamedLaborFixture.read(w,UNREGISTERED,doc);
                act(w,UNREGISTERED,"apply-unregistered",LaborRecruitment.APPLY,apply);
                assertTrue(posting(w,UNREGISTERED).path("applied").asBoolean());
                assertTrue(posting(w,AGENT).path("applicants").toString().contains(UNREGISTERED));
                assertFalse(posting(w,AGENT).path("eligibleApplicants").toString().contains(UNREGISTERED));
                assertFalse(posting(w,WORKER).has("applicants"));
                NamedLaborFixture.read(w,WORKER,doc);
                act(w,WORKER,"apply",LaborRecruitment.APPLY,apply);
                long firstApplied=w.snapshot().engineering().orElseThrow().namedLabor().recruitment().get(POST).applicants().get(WORKER);
                long reread=w.snapshot().timeMillis()+1;
                w.scheduleStartReading("reread","reread-task",reread,WORKER,doc,1);w.advanceTo(reread);
                var reading=w.roleView(WORKER).readings().stream().filter(r->r.dueAt()>reread).findFirst().orElseThrow();
                w.advanceTo(reading.dueAt());
                rejectedOrDenied(w,WORKER,"apply-again",LaborRecruitment.APPLY,apply);
                assertEquals(firstApplied,w.snapshot().engineering().orElseThrow().namedLabor().recruitment().get(POST).applicants().get(WORKER));
                var receipt=JSON.createObjectNode().put("offerId",OFFER);
                var invitation=receipt.deepCopy().put("postingId",POST).put("workId",batch.batchId()).put("grantId",GRANT)
                        .put("workerPartyId",WORKER).put("wage","2.00").put("acceptByMillis",start+4_000_000)
                        .put("deliverByMillis",start+6_000_000);
                rejectedOrDenied(w,AGENT,"wrong-batch","labor.subcontract",invitation.deepCopy().put("workId","other-batch"));
                rejectedOrDenied(w,AGENT,"wrong-wage","labor.subcontract",invitation.deepCopy().put("wage","1.99"));
                rejectedOrDenied(w,AGENT,"unregistered","labor.subcontract",invitation.deepCopy().put("workerPartyId",UNREGISTERED));
                assertTrue(w.snapshot().engineering().orElseThrow().namedLabor().contracts().isEmpty());
                BigDecimal before=OpsSubcontractWorldTest.cash(w,tech.ops());
                act(w,AGENT,"invite","labor.subcontract",invitation);
                act(w,WORKER,"accept","labor.accept",receipt);
                NamedLaborFixture.read(w,WORKER,"ops-labor-batch:"+OFFER);
                act(w,WORKER,"deliver","labor.perform",receipt.deepCopy().put("unitPrice",tech.unitLabor().toPlainString())
                        .put("totalUnits",batch.quantity()).put("findings","核对已完成生产批次人工费用。"));
                assertEquals(before,OpsSubcontractWorldTest.cash(w,tech.ops()));
                act(w,AGENT,"approve","labor.approve",receipt.deepCopy().put("grantId",GRANT));
                var contract=w.snapshot().engineering().orElseThrow().namedLabor().contracts().get(OFFER);
                assertEquals(NamedLabor.Status.PAID,contract.status());
                assertEquals(before.subtract(contract.wage()),OpsSubcontractWorldTest.cash(w,tech.ops()));
                assertEquals(1,w.capitalFlows(WORKER).stream().filter(f->("labor-capital:"+OFFER).equals(f.flowId())).count());
                var account=w.namedLaborView(AGENT).path("companies").findParents("grantId").stream()
                        .filter(c->GRANT.equals(c.path("grantId").asText())).findFirst().orElseThrow();
                assertEquals(0,BigDecimal.ZERO.compareTo(new BigDecimal(account.path("availableLaborBudget").asText())));
                assertFalse(w.namedLaborView(AGENT).path("companies").findValues("contacts").stream()
                        .anyMatch(a->a.toString().contains("\""+WORKER+"\"")));
            }
            try (var restored=WorldRuntime.openBranch(child.childFile(),id->child.sealedPrefix(),original.profile(),child.profileDigest())) {
                var saved=restored.snapshot().engineering().orElseThrow().namedLabor();
                assertEquals(2,saved.recruitment().get(POST).applicants().size());
                assertEquals(NamedLabor.Status.PAID,saved.contracts().get(OFFER).status());
                assertTrue(original.snapshot().engineering().orElseThrow().namedLabor().recruitment().isEmpty());
            }
        }
    }
}
