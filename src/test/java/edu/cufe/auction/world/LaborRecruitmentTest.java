package edu.cufe.auction.world;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.util.Map;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class LaborRecruitmentTest {
    private static final BigDecimal TWO = new BigDecimal("2.00");
    private static final NamedLabor.Book EMPTY = new NamedLabor.Book(Map.of());
    private static final LaborRecruitment.Publish JOB =
            new LaborRecruitment.Publish("job","eng-a","A1",null,null,TWO,100);
    private static final String OPS = "mfg-tech-ops";
    private static final OpsLaborMandates.Grant GRANT = new OpsLaborMandates.Grant("tech",OPS,"bob",10,110,TWO,null);

    private static NamedLabor.Book publish(NamedLabor.Book book, LaborRecruitment.Publish p) {
        return LaborRecruitment.publish(book,p,"bob",10,true,true,TWO,TWO,100);
    }

    @Test void publishingRequiresLiveAuthorityRealUnclaimedWorkBudgetCashAndValidDeadline() {
        assertThrows(IllegalArgumentException.class,()->LaborRecruitment.publish(EMPTY,JOB,"bob",10,false,true,TWO,TWO,100));
        assertThrows(IllegalArgumentException.class,()->LaborRecruitment.publish(EMPTY,JOB,"bob",10,true,false,TWO,TWO,100));
        assertThrows(IllegalArgumentException.class,()->LaborRecruitment.publish(EMPTY,JOB,"bob",10,true,true,BigDecimal.ZERO,TWO,100));
        assertThrows(IllegalArgumentException.class,()->LaborRecruitment.publish(EMPTY,JOB,"bob",10,true,true,TWO,BigDecimal.ONE,100));
        assertThrows(IllegalArgumentException.class,()->LaborRecruitment.publish(EMPTY,JOB,"bob",10,true,true,TWO,TWO,99));
        assertThrows(IllegalArgumentException.class,()->LaborRecruitment.publish(EMPTY,JOB,"bob",100,true,true,TWO,TWO,100));
        var book=publish(EMPTY,JOB);
        assertThrows(IllegalArgumentException.class,()->publish(book,JOB));
        var duplicate=new LaborRecruitment.Publish("new-id","eng-a","A1",null,null,TWO,80);
        assertThrows(IllegalArgumentException.class,()->publish(book,duplicate));
        assertTrue(book.contracts().isEmpty());
        assertTrue(book.recruitment().get("job").applicants().isEmpty());
    }

    @Test void applicationIsPersonalReadAndConfersOnlyAnExactMatchingOffer() {
        var book=publish(EMPTY,JOB);
        var args=new LaborRecruitment.Apply("job");
        assertThrows(IllegalArgumentException.class,()->LaborRecruitment.apply(book,args,"new-reader",11,false));
        assertThrows(IllegalArgumentException.class,()->LaborRecruitment.apply(book,args,"bob",11,true));
        assertThrows(IllegalArgumentException.class,()->LaborRecruitment.apply(book,args,"reader",100,true));
        var applied=LaborRecruitment.apply(book,args,"new-reader",11,true);
        assertEquals(Map.of("new-reader",11L),applied.recruitment().get("job").applicants());
        assertThrows(IllegalArgumentException.class,()->LaborRecruitment.apply(applied,args,"new-reader",12,true));
        assertThrows(UnsupportedOperationException.class,()->applied.recruitment().get("job").applicants().clear());
        assertTrue(applied.contracts().isEmpty());
        assertTrue(LaborRecruitment.invitable(applied,"job","eng-a","A1",null,null,"new-reader",TWO,99));
        assertFalse(LaborRecruitment.invitable(applied,"job","eng-a","A1",null,null,"new-reader",TWO,10));
        assertFalse(LaborRecruitment.invitable(applied,"job","eng-a","A1",null,null,"new-reader",TWO,100));
        assertFalse(LaborRecruitment.invitable(applied,"job","eng-b","A1",null,null,"new-reader",TWO,12));
        assertFalse(LaborRecruitment.invitable(applied,"job","eng-a","A2",null,null,"new-reader",TWO,12));
        assertFalse(LaborRecruitment.invitable(applied,"job","eng-a","A1","work",null,"new-reader",TWO,12));
        assertFalse(LaborRecruitment.invitable(applied,"job","eng-a","A1",null,"tech","new-reader",TWO,12));
        assertFalse(LaborRecruitment.invitable(applied,"job","eng-a","A1",null,null,"another-reader",TWO,12));
        assertFalse(LaborRecruitment.invitable(applied,"job","eng-a","A1",null,null,"new-reader",BigDecimal.ONE,12));
    }

    @Test void opsGrantBelongsToItsNamedPersonOwnerBudgetAndPeriod() {
        var book=EMPTY.withOpsMandate(GRANT);
        var terms=new LaborRecruitment.Publish("post",OPS,"P1","batch","tech",TWO,100);
        assertThrows(IllegalArgumentException.class,()->publish(EMPTY,terms));
        assertThrows(IllegalArgumentException.class,()->new LaborRecruitment.Publish("post",OPS,"P1","batch",null,TWO,100));
        assertThrows(IllegalArgumentException.class,()->publish(book,new LaborRecruitment.Publish("post","mfg-struct-ops","P1","batch","tech",TWO,100)));
        assertThrows(IllegalArgumentException.class,()->LaborRecruitment.publish(book,terms,"alice",10,true,true,TWO,TWO,100));
        assertThrows(IllegalArgumentException.class,()->LaborRecruitment.publish(book,terms,"bob",9,true,true,TWO,TWO,100));
        assertThrows(IllegalArgumentException.class,()->LaborRecruitment.publish(book,new LaborRecruitment.Publish("post",OPS,"P1","batch","tech",TWO,111),"bob",10,true,true,TWO,TWO,111));
        var cash=new BigDecimal("5.00");
        assertThrows(IllegalArgumentException.class,()->LaborRecruitment.publish(book,new LaborRecruitment.Publish("post",OPS,"P1","batch","tech",cash,100),"bob",10,true,true,cash,cash,100));
        var previous=new NamedLabor.Contract("previous",OPS,"bob","worker","worker",null,"P2","prior-doc",1,
                TWO,11,50,10,NamedLabor.Status.OFFERED,null,null,"previous-batch","tech",null);
        var committed=book.with(previous);
        assertEquals("INSUFFICIENT_AUTHORIZED_BUDGET",assertThrows(IllegalArgumentException.class,
                ()->LaborRecruitment.publish(committed,terms,"bob",11,true,true,cash,cash,100)).getMessage());
        var posted=publish(book,terms);
        var applied=LaborRecruitment.apply(posted,new LaborRecruitment.Apply("post"),"stranger",11,true);
        var revoked=applied.withOpsMandate(OpsLaborMandates.revoke(applied.opsMandates(),OPS,"tech",13));
        assertTrue(LaborRecruitment.invitable(revoked,"post",OPS,"P1","batch","tech","stranger",TWO,12));
        assertFalse(LaborRecruitment.invitable(revoked,"post",OPS,"P1","batch","tech","stranger",TWO,13));
        assertThrows(IllegalArgumentException.class,()->LaborRecruitment.apply(revoked,new LaborRecruitment.Apply("post"),"another",13,true));
        assertEquals(applied.recruitment(),revoked.recruitment());
    }

    @Test void emptyRecruitmentIsAbsentFromOldStateAndLegacyTasksRoundTrip() throws Exception {
        var json=new ObjectMapper();
        String empty="{\"contracts\":{},\"lastResults\":{}}";
        assertEquals(empty,json.writeValueAsString(json.readValue(empty,NamedLabor.Book.class)));
        var p=new NamedLabor.Proposal("eng-a","offer","worker","A1",TWO,20,40,null);
        var sub=new NamedLabor.Subcontract("tech","offer","worker","batch",TWO,20,40);
        assertFalse(json.valueToTree(p).has("postingId"));
        assertFalse(json.valueToTree(sub).has("postingId"));
        var applied=LaborRecruitment.apply(publish(EMPTY,JOB),new LaborRecruitment.Apply("job"),"worker",11,true);
        var updated=applied.withResult("worker",new NamedLabor.Result("labor.apply","apply-1",11,"APPLIED"));
        assertEquals(updated,json.readValue(json.writeValueAsBytes(updated),NamedLabor.Book.class));
        assertEquals("labor-posting:job",LaborRecruitment.docId("job"));
    }
}
