package edu.cufe.auction.web;

import edu.cufe.auction.model.OrderType;
import edu.cufe.auction.model.Side;
import edu.cufe.auction.world.PendingTask;
import edu.cufe.auction.world.WorldExchange;
import edu.cufe.auction.world.WorldRuntime;
import edu.cufe.auction.world.composed.ComposedIndustryScenario;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class MarketQuoteHistoryTest {
    private static final long OPEN = 34_200_000L;
    private static final long CLOSE = 54_000_000L;
    private WorldRuntime world;

    @Test void confirmedBookChangesUseRealOrderReportsAndDailyExpiry(@TempDir Path directory) throws Exception {
        try (var host = new WorldWebHost(() -> {
            world = ComposedIndustryScenario.openBoardAudienceTenCompanyStudy(directory.resolve("world.journal"));
            return new WorldWebHost.Opened(world, world.profile().manifest().runId());
        })) {
            host.marketHistory("CUFE-A", "minute");
            host.call(() -> {
                world.advanceTo(OPEN);
                order("ask-one", 1, "nina", "HOUSE-NINA", Side.SELL, "10.50", 3);
                order("ask-two", 2, "omar", "HOUSE-OMAR", Side.SELL, "10.50", 4);
                order("partial", 3, "investor", "INV", Side.BUY, "10.50", 4);
                order("bid", 4, "investor", "INV", Side.BUY, "9.00", 2);
                order("out-of-band", 5, "investor", "INV", Side.BUY, "8.99", 1);
                order("self-cross", 6, "investor", "INV", Side.SELL, "9.00", 1);
                order("better-ask", 7, "nina", "HOUSE-NINA", Side.SELL, "10.00", 2);
                order("take-best", 8, "investor", "INV", Side.BUY, "10.00", 2);
                var reports = world.snapshot().exchange().orElseThrow().reports();
                assertFalse(reports.get("out-of-band").accepted());
                assertEquals(WorldExchange.REASON_SELF_TRADE_PREVENTED, reports.get("self-cross").reason());
                world.scheduleCancelOrder("cancel-ask", "cancel-ask", OPEN + 9, "omar", reports.get("ask-two").orderId());
                world.advanceTo(CLOSE);
                return null;
            });
            var cut = host.marketHistory("CUFE-A", "minute");
            assertTrue(cut.quoteHistoryComplete());
            assertFalse(cut.quoteHistoryTruncated());
            var changes = cut.quoteChanges();
            assertEquals(List.of(OPEN+1, OPEN+4, OPEN+7, OPEN+8, OPEN+9, CLOSE),
                    changes.stream().map(q -> Long.parseLong(q.timeMillis())).toList());
            assertEquals(java.util.Arrays.asList(null, "9.00", "9.00", "9.00", "9.00", null),
                    changes.stream().map(MarketHistory.QuoteChange::bid).toList());
            assertEquals(java.util.Arrays.asList("10.50", "10.50", "10.00", "10.50", null, null),
                    changes.stream().map(MarketHistory.QuoteChange::ask).toList());
            var exchange = host.call(() -> world.snapshot().exchange().orElseThrow());
            for (var point : changes) assertTrue(exchange.reports().values().stream().anyMatch(report ->
                    report.position() == Long.parseLong(point.position()) && report.timeMillis() == Long.parseLong(point.timeMillis())));
            assertTrue(cut.orderBook().isEmpty());
            assertEquals("3", cut.totalTrades());
            assertEquals(changes, host.marketHistory("CUFE-A", "day").quoteChanges());
        }
    }

    private void order(String id, long offset, String owner, String account, Side side, String price, long qty) throws Exception {
        world.scheduleOrder(id, id, OPEN + offset, owner, account, "CUFE-A", side, OrderType.LIMIT, new BigDecimal(price), qty);
        world.advanceTo(OPEN + offset);
    }

    @Test void changesOnOneConfirmedFrameAreAtomicAndEqualClocksKeepDifferentPositions() {
        var orders = new ArrayList<WorldExchange.Order>();
        var reports = new HashMap<String, WorldExchange.OrderReport>();
        Fixture.add(orders, reports, 1, "X", Side.BUY, "9.00", 1, 10, false);
        Fixture.add(orders, reports, 2, "X", Side.SELL, "10.50", 1, 10, false);
        Fixture.add(orders, reports, 3, "X", Side.SELL, "10.00", 2, 10, false);
        var changes = MarketHistory.quoteHistory(Fixture.state(orders, reports), "X").changes();
        assertEquals(List.of(new MarketHistory.QuoteChange("1","10","9.00","10.50"),
                new MarketHistory.QuoteChange("2","10","9.00","10.00")), changes);
    }

    @Test void missingTerminalReportClearsOnlyAffectedSecurityAndRecentLimitKeepsExactPrices() {
        var orders = new ArrayList<WorldExchange.Order>();
        var reports = new HashMap<String, WorldExchange.OrderReport>();
        Fixture.add(orders, reports, 1, "HALTED", Side.SELL, "10.00", 1, 1, true);
        for (int i = 2; i <= 502; i++)
            Fixture.add(orders, reports, i, "OTHER", Side.BUY, BigDecimal.valueOf(i,2).toPlainString(), i, i, false);
        var state = Fixture.state(orders, reports);
        var missing = MarketHistory.quoteHistory(state, "HALTED");
        assertFalse(missing.complete());
        assertFalse(missing.truncated());
        assertTrue(missing.changes().isEmpty());
        var good = MarketHistory.quoteHistory(state, "OTHER");
        assertTrue(good.complete());
        assertTrue(good.truncated());
        assertEquals(500, good.changes().size());
        assertEquals(new MarketHistory.QuoteChange("3","3","0.03",null), good.changes().get(0));
        assertEquals(new MarketHistory.QuoteChange("502","502","5.02",null), good.changes().get(499));
    }

    private static final class Fixture {
        static void add(List<WorldExchange.Order> orders, java.util.Map<String, WorldExchange.OrderReport> reports,
                        long id, String symbol, Side side, String price, long position, long time, boolean cancelled) {
            String task = "quote-" + id;
            orders.add(new WorldExchange.Order(id, task, task, "account-"+id, symbol, side, OrderType.LIMIT,
                    new BigDecimal(price), 1, 0, id, side == Side.SELL ? "reserve-"+id : null,
                    cancelled ? WorldExchange.OrderStatus.CANCELLED : WorldExchange.OrderStatus.ACTIVE, time));
            reports.put(task, new WorldExchange.OrderReport(task, task, PendingTask.EXCHANGE_ORDER_V1,
                    true, WorldExchange.REASON_ACCEPTED, id, List.of(), List.of(), time, position));
        }
        static WorldExchange.State state(List<WorldExchange.Order> orders, java.util.Map<String, WorldExchange.OrderReport> reports) {
            return new WorldExchange.State(orders, List.of(), orders.size()+1L, orders.size()+1L, 1L, false, reports);
        }
    }
}
