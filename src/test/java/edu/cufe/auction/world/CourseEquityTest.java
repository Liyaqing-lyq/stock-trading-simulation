package edu.cufe.auction.world;

import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CourseEquityTest {
    @Test
    void ranksInitialCapitalGainAndOnlyCompletedCalendarDays() {
        var p = new PerformanceModel.OpeningPeriod();
        sample(p, 1, 0, "100", "100");
        sample(p, 2, 5, "110", "110");
        sample(p, 3, 86_400_000, "110", "610");
        assertNull(p.dailySharpe());
        assertEquals(0, new BigDecimal("0.1").compareTo(p.competitionReturn()));
        sample(p, 4, 3 * 86_400_000L, "671", "671");
        // 前三个完整日的收益为 10%、0、0；当前日尚未结束。
        assertEquals(0.57735026919, p.dailySharpe().doubleValue(), 1e-11);
        assertEquals(0, new BigDecimal("0.71").compareTo(p.competitionReturn()));
        assertEquals(0, new BigDecimal("0.21").compareTo(p.at(4).returnRate()));
    }

    @Test
    void missingValuationOrFlatSeriesGivesNoSharpe() {
        var p = new PerformanceModel.OpeningPeriod();
        sample(p, 1, 0, "100", "100");
        sample(p, 2, 3 * 86_400_000L, "100", "100");
        assertNull(p.dailySharpe());
        p.accept(new PerformanceModel.Point("owner",3,4*86_400_000L,ValuationModel.Status.MISSING_PRICE,null,null,List.of()));
        assertNull(p.competitionReturn());
        assertNull(p.dailySharpe());
    }

    private void sample(PerformanceModel.OpeningPeriod p, long pos, long time, String before, String after) {
        var a = new BigDecimal(before).setScale(2);
        var b = new BigDecimal(after).setScale(2);
        var flows = a.equals(b) ? List.<PerformanceModel.Flow>of() : List.of(new PerformanceModel.Flow("in","owner",
                PerformanceModel.FlowKind.CAPITAL_CONTRIBUTION,b.subtract(a),"receipt"));
        p.accept(new PerformanceModel.Point("owner",pos,time,ValuationModel.Status.COMPLETE,a,b,flows));
    }
}
