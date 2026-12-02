package edu.cufe.auction.world.composed;

import com.fasterxml.jackson.databind.JsonNode;
import edu.cufe.auction.world.BoardModel;
import edu.cufe.auction.world.DecisionModel;
import edu.cufe.auction.world.DecisionRun;
import edu.cufe.auction.world.RoleAccess;
import edu.cufe.auction.world.WorldRuntime;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class NamedLaborContactEligibilityTest {
    private static final String COMPANY = "aged-company";
    private static final String CHAIR = "aged-company-director-1";
    @TempDir Path dir;

    @Test void offerListCombinesRecallableAddressesAndWorkerOwnershipAtTheFrozenCut() throws Exception {
        var fixture = NamedLaborFixture.prepare(dir);
        try (var world = fixture.open()) {
            giveManagerAccessToASecondCompanyDirectory(world);
            NamedLaborFixture.read(world, "bob", "role-evidence:aged-company:1");
            var previous = observation(world, DecisionRun.NAMED_LABOR_GUIDE_V1);
            var previousWithFocus = observation(world, DecisionRun.NAMED_LABOR_GUIDE_V2);
            var current = observation(world, DecisionRun.NAMED_LABOR_GUIDE_V3);
            var web = world.namedLaborView("bob");
            assertEquals(List.of(CHAIR, "alice", "nina", "omar"), contacts(previous));
            assertEquals(contacts(previous), contacts(previousWithFocus));
            assertEquals(List.of("alice", "nina", "omar"), contacts(current));
            assertEquals(contacts(current), contacts(web));
            assertEquals(previousWithFocus.get("focusRule"), current.required("focusRule"));
            assertFalse(previous.has("focusRule"));
            assertFalse(world.mayOpenPersonalSecuritiesAccount(CHAIR));
            assertTrue(world.mayOpenPersonalSecuritiesAccount("alice"));
            assertTrue(web.path("tools").toString().contains("labor.propose"));

            for (String person : contacts(web)) {
                long due = world.snapshot().timeMillis() + world.profile().socialBlockMillis();
                world.openRoleSession("bob").blockPerson("block-" + person,"block-task-" + person,due,person);
                world.advanceTo(due);
            }
            assertEquals(List.of(CHAIR), contacts(observation(world, DecisionRun.NAMED_LABOR_GUIDE_V2)));
            assertTrue(contacts(world.namedLaborView("bob")).isEmpty());
            assertTrue(contacts(observation(world, DecisionRun.NAMED_LABOR_GUIDE_V3)).isEmpty());
            assertFalse(world.namedLaborView("bob").path("tools").toString().contains("labor.propose"));
            world.beginDecisionSession("worker-qualification");
            world.openDecisions("no-worker", List.of(new DecisionRun.Request("bob","inspect-menu","wake",
                    new DecisionModel.Route("governance","key-1","deepseek-flash",1,20,1_000_000,2048,1),
                    null,null,null,DecisionRun.NAMED_LABOR_GUIDE_V3)));
            var call = world.dispatchLiveDecision("dispatch","inspect-menu").call();
            assertNotNull(call);
            assertFalse(call.allowedTools().contains("labor.propose"));
            assertTrue(call.allowedTools().contains("role.wait"));
        }
        try (var reopened = fixture.open()) {
            assertTrue(contacts(reopened.namedLaborView("bob")).isEmpty());
        }
    }

    private static List<String> contacts(JsonNode labor) {
        var result = new java.util.ArrayList<String>();
        labor.at("/companies/0/contacts").forEach(p -> result.add(p.asText()));
        return result;
    }

    private static JsonNode observation(WorldRuntime world,String policy) throws Exception {
        return world.autonomyRoleObservation("bob",null,null,null,policy).at("/engineering/namedLabor");
    }

    private static void giveManagerAccessToASecondCompanyDirectory(WorldRuntime world) throws Exception {
        var voters = List.of(CHAIR, "aged-company-director-2", "aged-company-director-3", "aged-company-director-4");
        String document = "second-duty-dossier", meeting = "second-duty";
        OperationsFixture.publishAndRead(world, document, voters, "chair-contact");
        long t = world.snapshot().timeMillis()+10, starts = t+7000;
        world.scheduleCompanyBoardConvene("co","co-t",t,COMPANY,CHAIR,meeting,t+50,t+100,t+3000,true);
        for (int i=0; i<voters.size(); i++)
            world.scheduleCompanyBoardAttend("att"+i,"at"+i,t+10+i,COMPANY,voters.get(i),meeting);
        world.scheduleCompanyBoardMaterial("mat","ma-t",t+30,COMPANY,CHAIR,meeting,"dossier",document,1);
        world.scheduleCompanyBoardAppointmentProposal("ap","ap-t",t+40,COMPANY,CHAIR,meeting,
                new BoardModel.AppointmentRequest("aged-bob","bob",COMPANY,RoleAccess.Role.COMPANY_MANAGER,
                        BoardModel.AppointmentAction.APPOINT,starts,starts+7*86_400_000L));
        for (int i=0; i<voters.size(); i++)
            world.scheduleCompanyBoardVote("vote"+i,"vt"+i,t+2000+i,COMPANY,voters.get(i),meeting,BoardModel.Vote.YES,1000);
        world.scheduleCompanyBoardImplement("enact","enact-t",t+4000,COMPANY,CHAIR,meeting);
        world.advanceTo(starts);
        assertTrue(world.snapshot().roles().orElseThrow().access().appointments().stream()
                .anyMatch(a -> a.id().equals("aged-bob") && a.activeAt(starts)));
    }
}
