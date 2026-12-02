package edu.cufe.auction.world;

import edu.cufe.auction.model.OrderType;
import edu.cufe.auction.model.Side;
import edu.cufe.auction.world.composed.CompanyOpeningDocuments;
import edu.cufe.auction.world.composed.ComposedIndustryScenario;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.List;

import static edu.cufe.auction.world.PersonalPropertyRegistrationTest.*;
import static org.junit.jupiter.api.Assertions.*;

class PersonalPropertyMarketTest {
    @TempDir Path dir;

    @Test void existingSellerAndNewShareholderCanTradeAndReadOnlyTheirOwnDividend() throws Exception {
        var file=dir.resolve("registered-shareholder.journal");
        String account="PERSON-SEC-"+PERSON;
        long first, paid;
        try(var w=ComposedIndustryScenario.openBoardAudienceTenCompanyStudy(file)) {
            first=w.snapshot().position();
            w.beginDecisionSession("new-shareholder");
            act(w,"register",PersonalProperty.TOOL);
            act(w,"account",PersonalAccountOpening.TOOL);
            long due=w.snapshot().timeMillis()+1;
            w.scheduleCapitalFlow("transfer","transfer",due,"nina","HOUSE-NINA",account,new BigDecimal("11.00"),1,"具名资本转入");
            w.advanceTo(34_200_000L);
            var issuer=w.openingRegistry().orElseThrow().securities().stream().filter(s->"eng-a".equals(s.issuerOrganizationId())).findFirst().orElseThrow();
            var before=w.roleView("nina");
            assertTrue(before.portfolios().stream().anyMatch(a->"nina".equals(a.ownerId())));
            assertTrue(w.roleView(PERSON).portfolios().stream().anyMatch(a->OWNER.equals(a.ownerId())));
            assertFalse(before.portfolios().stream().anyMatch(a->OWNER.equals(a.ownerId())));
            for (var side:List.of(Side.SELL,Side.BUY)) {
                long at=w.snapshot().timeMillis()+1;
                String id=side.name();
                w.scheduleOrder(id,id,at,side==Side.SELL?"nina":OWNER,side==Side.SELL?"HOUSE-NINA":account,
                        issuer.symbol(),side,OrderType.LIMIT,issuer.initialReferencePrice(),1);
                w.advanceTo(at);
                var report=w.snapshot().exchange().orElseThrow().reports().get(id);
                assertTrue(report.accepted(),report.toString());
            }
            assertEquals(1,w.snapshot().exchange().orElseThrow().trades().size());
            assertTrue(w.openingReturns().values().stream().allMatch(v->v.error()==null));
            var voters=List.of("alice","bob","carol","dave","erin");
            String doc=CompanyOpeningDocuments.documentId("eng-a");
            long t=w.snapshot().timeMillis();
            for (String who:voters) w.scheduleStartReading("read"+who,"r"+who,t+1,who,doc,1);
            w.advanceTo(t+1);
            w.advanceTo(w.roleView("alice").readings().get(0).dueAt());
            t=w.snapshot().timeMillis();
            var chair=w.openRoleSession("alice");
            var terms=new DividendModel.SchemeRequest("div",issuer.symbol(),"eng-a","ENG-A",new BigDecimal("0.01"),
                    t+20_000,MarketSessions.DAY+1,MarketSessions.DAY+1001);
            chair.issuerDividend("meet","meet",t+3000,"CONVENE","distribution",t+6000,t+7000,t+10500,null);
            for(String who:voters) w.scheduleEngineeringAttend("join"+who,"join"+who,t+4000,"eng-a",who,"distribution",false);
            w.scheduleEngineeringMaterial("doc","doc",t+4500,"eng-a","alice","distribution","charter",doc,1);
            chair.issuerDividend("terms","terms",t+5000,"PROPOSE","distribution",0,0,0,terms);
            for(String who:voters) w.scheduleEngineeringVote("vote"+who,"vote"+who,t+9000,"eng-a",who,"distribution",BoardModel.Vote.YES,1000);
            chair.issuerDividend("authorize","authorize",t+11000,"AUTHORIZE","distribution",0,0,0,null);
            w.advanceTo(terms.exAtMillis());
            assertEquals(new BigDecimal("0.01"),w.valuation(OWNER).dividendReceivable(),w.dividendReports().toString());
            var own=w.autonomyRoleObservation(PERSON).at("/engineering/dividendClaims/ownClaims");
            assertEquals(1,own.size());assertEquals(account,own.get(0).required("accountId").asText());
            assertFalse(w.autonomyRoleObservation("nina").at("/engineering/dividendClaims/ownClaims").toString().contains(account));
            var cash=w.snapshot().accounts().get(account).cash();
            var worth=w.valuation(OWNER).netWorth();
            w.advanceTo(terms.payAtMillis());
            assertEquals(cash.add(new BigDecimal("0.01")),w.snapshot().accounts().get(account).cash());
            assertEquals(worth,w.valuation(OWNER).netWorth());
            assertEquals(0,w.valuation(OWNER).dividendReceivable().signum());
            paid=w.snapshot().position();
        }
        try(var reopened=ComposedIndustryScenario.openBoardAudienceTenCompanyStudy(file)) {
            assertTrue(reopened.personalWealthAt(OWNER,first).isEmpty());
            assertTrue(reopened.personalWealthAt(OWNER,paid).isPresent());
            var roles=reopened.snapshot().roles().orElseThrow();
            long birth=roles.personalProperties().get(PERSON).position();
            var opening=reopened.openingRegistry().orElseThrow();
            assertSame(opening,PersonalProperty.at(opening,roles,birth-1));
            assertEquals(PERSON,PersonalProperty.at(opening,roles,birth).owner(OWNER).partyId());
            assertTrue(reopened.openingReturns().values().stream().allMatch(v->v.error()==null));
            assertEquals(1,reopened.snapshot().exchange().orElseThrow().trades().size());
        }
    }
}
