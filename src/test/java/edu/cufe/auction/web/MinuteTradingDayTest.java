package edu.cufe.auction.web;

import edu.cufe.auction.world.IssuerResolution;
import edu.cufe.auction.world.PendingTask;
import edu.cufe.auction.world.WorldExchange;
import edu.cufe.auction.world.composed.ComposedIndustryScenario;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class MinuteTradingDayTest {
    private static final long MIN = 60_000;
    private static final WorldExchange.State EXCHANGE = new WorldExchange.State(List.of(), List.of(), 1, 1, 1, false, Map.of());

    private MarketHistory.Result minute(String symbol, long t) {
        return MarketHistory.aggregate(List.of(), symbol, MarketHistory.Period.MINUTE, t, 1);
    }

    @Test void workingDayOnlyIncludesTheObservedPortionOfHaltAndLunch() {
        var result = minute("HY1", 640*MIN);
        var window = MinuteTradingDay.project(result, true, null, EXCHANGE).get("0");
        assertEquals("34200000", window.startMillis());
        assertEquals("38400000", window.endMillis());
        assertEquals(List.of(new MinuteTradingDay.Interruption("37800000","38400000","SECURITY_HALTED")), window.interruptions());
        var lunch = MinuteTradingDay.project(minute("HY1", 720*MIN),true,null,EXCHANGE).get("0");
        assertEquals(List.of(new MinuteTradingDay.Interruption("37800000","39600000","SECURITY_HALTED"),
                new MinuteTradingDay.Interruption("41400000","43200000","LUNCH_BREAK")),lunch.interruptions());
        var nextDay = MinuteTradingDay.project(minute("HY1", (1440+950)*MIN),true,null,EXCHANGE).get("1");
        assertEquals(Long.toString((1440+900)*MIN),nextDay.endMillis());
        assertEquals(List.of("LUNCH_BREAK"),nextDay.interruptions().stream().map(MinuteTradingDay.Interruption::status).toList());
    }

    @Test void preopenWeekendAndOtherPeriodsKeepTheirBoundaries() {
        for(long t:List.of(569*MIN, (5*1440+720)*MIN, (6*1440+720)*MIN))
            assertTrue(MinuteTradingDay.project(minute("HY1",t),true,null,EXCHANGE).isEmpty());
        for(var period: List.of(MarketHistory.Period.DAY,MarketHistory.Period.WEEK))
            assertTrue(MinuteTradingDay.project(MarketHistory.aggregate(List.of(),"HY1",period,720*MIN,1),true,null,EXCHANGE).isEmpty());
        assertTrue(MinuteTradingDay.project(minute("HY1",720*MIN),false,null,EXCHANGE).isEmpty());
        assertTrue(MinuteTradingDay.project(minute("HY1",720*MIN),true,null,null).isEmpty());
    }

    @Test void permanentCloseAndIssuerHaltStartAtRecordedTimes() {
        var issuer = new IssuerResolution.Status("bank","REGISTERED",IssuerResolution.HALTED,"","",600*MIN,"rule");
        var cut = minute("BNK1", 650*MIN);
        var halted = MinuteTradingDay.project(cut,true,issuer,EXCHANGE).get("0");
        assertEquals(List.of(new MinuteTradingDay.Interruption("36000000","39000000",IssuerResolution.HALTED)),halted.interruptions());
        var report = new WorldExchange.OrderReport("close","close",PendingTask.EXCHANGE_CLOSE_V1,true,
                "CLOSED",null,List.of(),List.of(),610*MIN,2);
        var closed = new WorldExchange.State(List.of(),List.of(),1,1,1,true,Map.of("close",report));
        assertEquals(List.of(new MinuteTradingDay.Interruption("36600000","39000000","PERMANENTLY_CLOSED")),
                MinuteTradingDay.project(cut,true,null,closed).get("0").interruptions());
        assertEquals(halted.interruptions(),MinuteTradingDay.project(cut,true,issuer,closed).get("0").interruptions(),
                "The public issuer-resolution status shown in the header also takes precedence in the elapsed chart");
    }

    @Test void aCutOffFirstDayIsNotAdvertisedAsACompleteDay() {
        var trades = new java.util.ArrayList<WorldExchange.Trade>();
        for (int i=0; i<501; i++) {
            long day = i / 180, minute = i % 180;
            long t = (day * 1440 + 570 + minute + (minute >= 120 ? 90 : 0)) * MIN;
            trades.add(new WorldExchange.Trade(i + 1, "A", BigDecimal.ONE, 1, 2L*i + 1,
                    2L*i + 2, "BUYER", "SELLER", t));
        }
        var result = MarketHistory.aggregate(trades, "A", MarketHistory.Period.MINUTE, 3*1440*MIN, 501);
        assertTrue(result.truncated());
        assertEquals(java.util.Set.of("1","2"), MinuteTradingDay.project(result,true,null,EXCHANGE).keySet());
    }

    @Test void personalAndAdministratorChartsUseTheSamePublicElapsedHalt(@TempDir Path dir) throws Exception {
        try(var world=ComposedIndustryScenario.openBoardAudienceTenCompanyStudy(dir.resolve("world.journal"));
            var host=new WorldWebHost(()->new WorldWebHost.Opened(world,world.profile().manifest().runId()))) {
            world.advanceTo(640*MIN);
            var admin=host.marketHistory("HY1","minute");
            var person=host.personPage("nina","HY1","minute");
            assertEquals(admin.minuteTradingDays(),person.publicMarketBars().get("minuteTradingDays"));
            assertTrue(admin.bars().isEmpty());
            assertEquals("38400000",admin.minuteTradingDays().get("0").endMillis());
        }
    }
}
