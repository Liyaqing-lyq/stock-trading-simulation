package edu.cufe.auction.world.composed;

import edu.cufe.auction.world.*;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

/** 由原生董事会、投票、阅读和分支登记建立的具名劳务分项夹具。 */
public final class NamedLaborFixture {
    private NamedLaborFixture() {}
    private static final String COMPANY="eng-a";
    private static final List<String> VOTERS=List.of("alice","carol","dave","erin");
    public record Fixture(BranchProfile profile, WorldRuntime.BranchReceipt branch, Path parent) {
        public WorldRuntime open() throws Exception {return WorldRuntime.openBranch(branch.childFile(),id->branch.sealedPrefix(),profile,branch.profileDigest());}
    }
    public static Fixture prepare(Path dir) throws Exception {
        Path path=dir.resolve("parent.journal");
        try(var w=ComposedIndustryScenario.openBoardAudienceTenCompanyStudy(path)) {
            w.advanceTo(9*3_600_000L);
            OperationsFixture.publishAndRead(w,"labor-source",VOTERS,"labor");
            for(boolean appoint:List.of(false,true)) {
                long t=w.snapshot().timeMillis()+10;
                String id=appoint?"staff":"budget";
                if(appoint)w.scheduleEngineeringAppointmentConvene(id+"-call",id+"-meeting",t,COMPANY,"alice",id,t+500,t+1000,t+8000);
                else w.scheduleEngineeringConvene(id+"-call",id+"-meeting",t,COMPANY,"alice",id,t+500,t+1000,t+8000);
                int n=1;
                for(String person:VOTERS)w.scheduleEngineeringAttend(id+"-a-"+person,id+"-attend-"+person,t+n++,COMPANY,person,id,false);
                w.scheduleEngineeringMaterial(id+"-mat",id+"-material",t+20,COMPANY,"alice",id,"labor","labor-source",1);
                if(appoint)w.scheduleEngineeringAppointmentProposal("nominate","nomination",t+40,COMPANY,"alice",id,List.of(),
                        new BoardModel.AppointmentRequest("labor-bob","bob",COMPANY,RoleAccess.Role.COMPANY_MANAGER,BoardModel.AppointmentAction.APPOINT,t+12_000,t+7*86_400_000L));
                else w.scheduleEngineeringBudgetProposal("budget-propose","budget-proposal",t+40,COMPANY,"alice",id,
                        List.of(new BoardModel.BudgetLine(0,BoardModel.BudgetCategory.PRODUCTION_LABOR,new BigDecimal("1200.00")),
                                new BoardModel.BudgetLine(0,BoardModel.BudgetCategory.PROCUREMENT,new BigDecimal("800.00"))));
                w.advanceTo(t+1000);
                for(String person:VOTERS)w.scheduleEngineeringVote(id+"-v-"+person,id+"-vote-"+person,t+3000,COMPANY,person,id,BoardModel.Vote.YES,1000);
                w.advanceTo(t+8000);
                w.scheduleEngineeringImplement(id+"-enact",id+"-enact-task",t+9000,COMPANY,"alice",id);
                w.advanceTo(t+12_000);
            }
            assertNotNull(w.boardOfCompany(COMPANY).orElseThrow().board().budget(0,BoardModel.BudgetCategory.PRODUCTION_LABOR));
            read(w,"bob","social:contact-intro");
            read(w,"bob","role-evidence:eng-a:1");
            var company=w.namedLaborView("bob").path("companies");
            assertFalse(company.isEmpty(),w.taskCommitResult("nomination")+" / "+w.taskCommitResult("staff-enact-task")+" / "+w.boardOfCompany(COMPANY).orElseThrow().board().meeting("staff"));
            assertEquals(COMPANY,company.get(0).path("companyPartyId").asText());
            assertTrue(company.get(0).path("contacts").toString().contains("nina"),company.toString());
            assertTrue(company.get(0).path("contacts").toString().contains("alice"),company.toString());
            var branch=w.createBranch("labor-branch",w.snapshot().position(),BranchOrigin.Kind.GOD_TAKEOVER,"具名劳务定向验收");
            return new Fixture(w.profile(),branch,path);
        }
    }
    public static void read(WorldRuntime w,String person,String doc) throws Exception {
        long start=w.snapshot().timeMillis()+1;
        String id="read:"+person+":"+doc;
        w.scheduleStartReading(id,id+":task",start,person,doc,1);
        w.advanceTo(start);
        w.advanceTo(w.roleView(person).readings().get(0).dueAt());
    }
}
