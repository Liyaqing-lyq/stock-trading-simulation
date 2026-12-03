package edu.cufe.auction.world.composed;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import edu.cufe.auction.world.DecisionRun;
import edu.cufe.auction.world.NamedLabor;
import edu.cufe.auction.world.PersonalOrderDesk;
import edu.cufe.auction.world.WorldRuntime;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

/** 同一档里核对一个与雇主不相识的人从读招聘公告到实领工程报酬。 */
class PublicLaborRecruitmentLifecycleTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String APPLICANT = "aged-company-director-1";
    private static final String POST = "audit-A1";
    @TempDir Path directory;

    private static void finish(WorldRuntime world, Map<String,String> receipt) throws Exception {
        world.advanceTo(Long.parseLong(receipt.get("dueTimeMillis")));
    }

    private static void act(WorldRuntime world, String person, String tool, String command, ObjectNode args) throws Exception {
        long start = world.snapshot().position();
        var receipt = world.scheduleNamedLabor(world.openRoleSession(person), world.snapshot().timeMillis(), command, tool, args);
        finish(world, receipt);
        if (tool.equals("labor.publish") || tool.equals("labor.apply")) {
            String task = "task:" + receipt.get("receipt").substring("SCHEDULED:".length());
            long position = world.historyIndex(start, 200).stream().filter(f -> f.commandId().equals(task))
                    .findFirst().orElseThrow().position();
            var before = world.historyFrame(position - 1).snapshot();
            var after = world.historyFrame(position).snapshot();
            assertEquals(before.accounts(), after.accounts());
            assertEquals(before.securities(), after.securities());
        }
    }

    @Test void strangerReadsAppliesRegistersAndSignsBeforeBeingPaid() throws Exception {
        var fixture = NamedLaborFixture.prepare(directory);
        var reference = JSON.createObjectNode().put("postingId", POST);
        try (var world = fixture.open()) {
            var previous = world.autonomyRoleObservation("bob", null, null, null, DecisionRun.MEDIA_SUBSCRIPTION_TARGET_GUIDE_V1);
            assertFalse(previous.path("tools").toString().contains("labor.publish"));
            assertFalse(previous.at("/engineering/namedLabor").has("postings"));
            assertFalse(world.namedLaborView("bob").at("/companies/0/contacts").toString().contains(APPLICANT));
            assertFalse(world.socialView(APPLICANT).contacts().stream().anyMatch(c -> c.targetPartyId().equals("bob")));
            act(world, "bob", "labor.publish", "post-job", reference.deepCopy().put("companyPartyId","eng-a")
                    .put("opportunityId","A1").put("wage","75.00").put("applyByMillis",world.snapshot().timeMillis()+3_600_000));
            assertEquals("POSTED",world.namedLaborView("bob").at("/lastResult/result").asText());
            assertFalse(world.mayOpenPersonalSecuritiesAccount(APPLICANT));
            NamedLaborFixture.read(world, APPLICANT, "labor-posting:" + POST);
            act(world, APPLICANT, "labor.apply", "apply-for-job", reference);
            assertEquals("APPLIED",world.namedLaborView(APPLICANT).at("/lastResult/result").asText());
            assertFalse(world.socialView(APPLICANT).contacts().stream().anyMatch(c -> c.targetPartyId().equals("bob")));
            assertFalse(world.socialView("bob").contacts().stream().anyMatch(c -> c.targetPartyId().equals(APPLICANT)));
            assertFalse(world.mayOpenPersonalSecuritiesAccount(APPLICANT));
            assertTrue(world.snapshot().engineering().orElseThrow().namedLabor().contracts().isEmpty());
        }
        try (var world = fixture.open()) {
            finish(world, world.schedulePersonalPropertyIdentity(world.openRoleSession(APPLICANT),world.snapshot().timeMillis(),"register-me"));
            assertTrue(world.mayOpenPersonalSecuritiesAccount(APPLICANT));
            var proposal = reference.deepCopy().put("companyPartyId","eng-a").put("workerPartyId",APPLICANT)
                    .put("offerId","first-offer").put("opportunityId","A1").put("wage","75.00")
                    .put("acceptByMillis",world.snapshot().timeMillis()+600_000)
                    .put("deliverByMillis",world.snapshot().timeMillis()+3_600_000);
            act(world,"bob","labor.propose","invite-applicant",proposal);
            assertEquals(NamedLabor.Status.OFFERED,world.snapshot().engineering().orElseThrow().namedLabor().contracts().get("first-offer").status());
            assertFalse(world.namedLaborView("bob").at("/companies/0/contacts").toString().contains(APPLICANT));
            var offer = JSON.createObjectNode().put("offerId","first-offer");
            act(world,APPLICANT,"labor.accept","worker-sign",offer);
            finish(world,PersonalOrderDesk.openAccount(world,APPLICANT,world.snapshot().timeMillis(),"own-payee-account"));
            NamedLaborFixture.read(world,APPLICANT,"engineering-opportunity:A1");
            var opportunity=world.snapshot().engineering().orElseThrow().config().specOf("eng-a").contracts().stream()
                    .filter(c -> c.contractId().equals("A1")).findFirst().orElseThrow();
            var payerBefore = world.snapshot().accounts().get("ENG-A").cash();
            act(world,APPLICANT,"labor.perform","submit-report",offer.deepCopy().put("unitPrice",opportunity.unitPrice().toPlainString())
                    .put("totalUnits",opportunity.trancheUnits().stream().mapToLong(Long::longValue).sum()).put("findings","已核对各阶段数量与单价"));
            assertEquals(NamedLabor.Status.PAID,world.snapshot().engineering().orElseThrow().namedLabor().contracts().get("first-offer").status());
            assertEquals(new BigDecimal("75.00"),world.snapshot().accounts().get("PERSON-SEC-"+APPLICANT).cash());
            assertEquals(payerBefore.subtract(new BigDecimal("75.00")),world.snapshot().accounts().get("ENG-A").cash());
            assertTrue(ComposedCompanyReport.of(world,"eng-a").balanced());
        }
    }
}
