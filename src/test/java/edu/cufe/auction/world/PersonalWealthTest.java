package edu.cufe.auction.world;

import org.junit.jupiter.api.Test;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Set;
import static org.junit.jupiter.api.Assertions.*;

class PersonalWealthTest {
    private static final BigDecimal ZERO = new BigDecimal("0.00");

    @Test void includesOnlyDeliveredUnpaidRightsOfThisOwnerAndPreservesMissingPrices() {
        var first = labor("review-one","nina","30.00",NamedLabor.Status.COMPLETED);
        var second = labor("review-two","nina","45.00",NamedLabor.Status.COMPLETED);
        var paid = labor("old","nina","90.00",NamedLabor.Status.PAID);
        var other = labor("unrelated","omar","90.00",NamedLabor.Status.COMPLETED);
        var offered = labor("new","nina","20.00",NamedLabor.Status.OFFERED);
        var book = new NamedLabor.Book(Map.of("one",first,"two",second,"paid",paid,"other",other,"pending",offered));
        var value = new ValuationModel.Value("nina",19,1000,ValuationModel.Status.COMPLETE,
                new BigDecimal("140.00"),new BigDecimal("60.00"),ZERO,ZERO,new BigDecimal("200.00"),Set.of(),List.of());
        var full = ValuationModel.PersonalWealth.of(value,book);
        assertEquals(new BigDecimal("200.00"),full.investmentNetWorth());
        assertEquals(new BigDecimal("75.00"),full.laborReceivable());
        assertEquals(new BigDecimal("275.00"),full.totalNetWorth());
        var missing = new ValuationModel.Value("nina",19,1000,ValuationModel.Status.MISSING_PRICE,
                new BigDecimal("140.00"),null,ZERO,ZERO,null,Set.of("UNPRICED"),List.of());
        var incomplete = ValuationModel.PersonalWealth.of(missing,book);
        assertEquals(ValuationModel.Status.MISSING_PRICE,incomplete.status());
        assertNull(incomplete.investmentNetWorth());
        assertNull(incomplete.totalNetWorth());
        assertEquals(new BigDecimal("75.00"),incomplete.laborReceivable());
    }

    private static NamedLabor.Contract labor(String id,String owner,String wage,NamedLabor.Status status) {
        String doc="engineering-opportunity:A1";
        var report=status==NamedLabor.Status.OFFERED ? null :
                new NamedLabor.Report("report:"+id,owner,doc,1,100L,new BigDecimal("100.00"),60L,"核对工程单价与数量");
        return new NamedLabor.Contract(id,"eng-a","bob",owner,owner,null,"A1",doc,1,
                new BigDecimal(wage),50,200,1,status,report,status==NamedLabor.Status.PAID ? 120L : null,null);
    }
}
