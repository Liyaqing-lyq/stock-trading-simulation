package edu.cufe.auction.world;

import com.fasterxml.jackson.databind.JsonNode;
import edu.cufe.auction.model.OrderType;
import edu.cufe.auction.model.Side;
import edu.cufe.auction.world.composed.ComposedIndustryScenario;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

class MarketDecisionFactsTest {
    private static final long OPEN = 34_200_000L;

    @Test
    void matchingAtOneInstantUsesPassivePricesAndFrozenLedgerWithoutLookingAhead(@TempDir Path dir) throws Exception {
        try (var world = ComposedIndustryScenario.openBoardAudienceTenCompanyStudy(dir.resolve("world.journal"))) {
            world.advanceTo(OPEN);
            order(world, "ask-a", OPEN + 1, "nina", "HOUSE-NINA", Side.SELL, "9.00", 2);
            order(world, "ask-b", OPEN + 2, "nina", "HOUSE-NINA", Side.SELL, "9.07", 3);
            world.advanceTo(OPEN + 2);
            var before = world.snapshot();
            var viewBefore = world.openRoleSession("investor").view();
            var beforeFacts = MarketDecisionFacts.project(before, viewBefore);
            var opening = symbol(beforeFacts, "holdingCosts", "CUFE-A");
            var oldCost = new BigDecimal(opening.required("bookCost").asText());
            long oldQuantity = viewBefore.profile().holdings().stream()
                    .filter(h -> h.symbol().equals("CUFE-A") && h.accountId().equals("INV"))
                    .findFirst().orElseThrow().quantity();
            assertEquals(0, symbol(beforeFacts, "market", "CUFE-A").required("tradeCount").asLong());
            assertTrue(symbol(beforeFacts, "market", "CUFE-A").required("minutes").isEmpty());

            order(world, "take-both", OPEN + 3, "investor", "INV", Side.BUY, "9.10", 5);
            world.advanceTo(OPEN + 3);
            var settled = world.snapshot();
            var view = world.openRoleSession("investor").view();
            assertEquals(2, settled.exchange().orElseThrow().trades().size());
            var facts = MarketDecisionFacts.project(settled, view);
            var quote = symbol(facts, "market", "CUFE-A");
            assertEquals(2, quote.required("tradeCount").asLong());
            assertEquals(5, quote.required("volume").asLong());
            assertEquals(1, quote.required("minutes").size());
            var minute = quote.required("minutes").get(0);
            assertEquals(OPEN, minute.required("startMillis").longValue());
            assertFalse(minute.required("complete").booleanValue());
            assertEquals("9.00", minute.required("open").asText());
            assertEquals("9.00", minute.required("low").asText());
            assertEquals("9.07", minute.required("high").asText());
            assertEquals("9.07", minute.required("close").asText());
            assertEquals("45.21", minute.required("amount").asText());
            assertEquals(2, minute.required("tradeCount").asLong());
            assertEquals(5, minute.required("volume").asLong());
            var costs = symbol(facts, "holdingCosts", "CUFE-A");
            var expected = oldCost.add(new BigDecimal("45.21"));
            assertEquals(expected.toPlainString(), costs.required("bookCost").asText());
            assertEquals(expected.divide(BigDecimal.valueOf(oldQuantity + 5), 4, RoundingMode.HALF_UP).toPlainString(),
                    costs.required("averageCost").asText());
            for (String hidden : List.of("HOUSE-NINA", "nina", "orderId", "tradeId", "position"))
                assertFalse(facts.toString().contains(hidden), hidden);
            assertEquals(beforeFacts, MarketDecisionFacts.project(before, viewBefore));
            assertNull(MarketDecisionFacts.project(settled, viewBefore));
            assertNull(MarketDecisionFacts.project(before, view));
            assertTrue(symbol(facts, "market", "AGED").required("minutes").isEmpty());
        }
    }

    @Test
    void onlyActiveProductSeatsAndOwnedAccountsCanSeeVisibleSymbolsAndCost(@TempDir Path dir) throws Exception {
        try (var world = ComposedIndustryScenario.openBoardAudienceTenCompanyStudy(dir.resolve("world.journal"))) {
            world.advanceTo(OPEN);
            var snapshot = world.snapshot();
            for (String person : List.of("alice", "bob", "carol", "dave")) {
                var view = world.openRoleSession(person).view();
                var facts = MarketDecisionFacts.project(snapshot, view);
                assertNotNull(facts, person);
                assertFalse(facts.required("holdingCosts").isEmpty(), person);
                for (var cost : facts.required("holdingCosts"))
                    assertTrue(view.profile().accounts().stream().anyMatch(a -> a.kind() == RoleView.AccountKind.PRODUCT
                            && a.accountId().equals(cost.required("accountId").asText())));
            }
            assertNull(MarketDecisionFacts.project(snapshot, world.openRoleSession("mfgtech-mgr").view()));
            var owner = world.openRoleSession("investor").view();
            var other = world.openRoleSession("nina").view();
            var profile = owner.profile();
            var permitted = profile.market().stream().filter(m -> m.symbol().equals("CUFE-A")).toList();
            var holdings = Stream.concat(Stream.of(new RoleView.Holding("INV", "CUFE-A", Long.MAX_VALUE, 0, 0)),
                    other.profile().holdings().stream()).toList();
            var accounts = Stream.concat(profile.accounts().stream(), other.profile().accounts().stream()).toList();
            var narrow = new RoleView(OPEN, "investor", profile.appointments(), accounts, holdings, permitted,
                    List.of(), List.of(), List.of(), List.of(), List.of());
            var facts = MarketDecisionFacts.project(snapshot, withProfile(owner, narrow));
            assertEquals(1, facts.required("market").size());
            assertEquals("CUFE-A", facts.required("market").get(0).required("symbol").asText());
            assertEquals(1, facts.required("holdingCosts").size());
            var unverifiable = facts.required("holdingCosts").get(0);
            assertEquals("INV", unverifiable.required("accountId").asText());
            assertTrue(unverifiable.required("bookCost").isNull());
            assertTrue(unverifiable.required("averageCost").isNull());
            assertNull(MarketDecisionFacts.project(snapshot, withProfile(owner, other.profile())));
        }
    }

    @Test
    void exactHourIncludesBoundaryFillsAndCapsOnlyDisplayedMinutes(@TempDir Path dir) throws Exception {
        try (var world = ComposedIndustryScenario.openBoardAudienceTenCompanyStudy(dir.resolve("world.journal"))) {
            world.advanceTo(OPEN);
            order(world, "seller", OPEN + 1, "nina", "HOUSE-NINA", Side.SELL, "9.00", 1);
            order(world, "buyer", OPEN + 2, "investor", "INV", Side.BUY, "9.00", 1);
            world.advanceTo(OPEN + 2);
            var snapshot = world.snapshot();
            var view = world.openRoleSession("investor").view();
            var exchange = snapshot.exchange().orElseThrow();
            var nativeFill = exchange.trades().get(0);
            long now = snapshot.timeMillis(), from = now - 3_600_000;
            var fills = new java.util.ArrayList<WorldExchange.Trade>();
            fills.add(fillAt(nativeFill, 1, from - 1, 100));
            for (int i = 0; i < 14; i++) fills.add(fillAt(nativeFill, i + 2, from + i * 60_000L, 1));
            fills.add(fillAt(nativeFill, 16, now + 1, 100));
            var quote = symbol(MarketDecisionFacts.project(withFills(snapshot, fills), view), "market", "CUFE-A");
            assertEquals(14, quote.required("tradeCount").asLong());
            assertEquals(14, quote.required("volume").asLong());
            assertEquals(14, quote.required("tradedMinutes").asLong());
            var minutes = quote.required("minutes");
            assertEquals(12, minutes.size());
            assertEquals((from / 60_000 + 2) * 60_000, minutes.get(0).required("startMillis").asLong());
            assertTrue(minutes.get(0).required("complete").booleanValue());
            var tooMany = List.of(fillAt(nativeFill, 1, now, Long.MAX_VALUE), fillAt(nativeFill, 2, now, 1));
            var overflow = symbol(MarketDecisionFacts.project(withFills(snapshot, tooMany), view), "market", "CUFE-A");
            for (var row : List.of(overflow, overflow.required("minutes").get(0))) {
                assertTrue(row.required("volume").isNull());
                assertEquals("OVERFLOW", row.required("volumeStatus").asText());
            }
            assertEquals("83010348331692982272.00", overflow.required("minutes").get(0).required("amount").asText());
        }
    }

    private static WorldRuntime.Snapshot withFills(WorldRuntime.Snapshot snapshot, List<WorldExchange.Trade> fills) {
        var exchange = snapshot.exchange().orElseThrow();
        var cut = new WorldExchange.State(exchange.orders(), fills, exchange.nextOrderId(), exchange.nextSequence(),
                fills.size() + 1L, exchange.closed(), exchange.reports());
        return new WorldRuntime.Snapshot(snapshot.position(), snapshot.timeMillis(), snapshot.lastPhase(),
                snapshot.accounts(), snapshot.securities(), Optional.of(cut), snapshot.manufacturing(),
                snapshot.governance(), snapshot.roles(), snapshot.information(), snapshot.trading(),
                snapshot.decisions(), snapshot.pending(), snapshot.delivered(), snapshot.usedTaskIds(),
                snapshot.dividends(), snapshot.media());
    }

    private static RoleTradingView withProfile(RoleTradingView source, RoleView profile) {
        return new RoleTradingView(source.observedAtMillis(), source.timeMillis(), source.personPartyId(), profile,
                source.appointments(), source.research(), source.targets(), source.children(), source.notices(), source.tools());
    }

    private static WorldExchange.Trade fillAt(WorldExchange.Trade fill, long id, long at, long quantity) {
        return new WorldExchange.Trade(id, fill.symbol(), fill.price(), quantity, fill.buyOrderId(),
                fill.sellOrderId(), fill.buyAccountId(), fill.sellAccountId(), at);
    }

    private static JsonNode symbol(JsonNode facts, String field, String symbol) {
        for (var row : facts.required(field))
            if (symbol.equals(row.required("symbol").asText())) return row;
        throw new AssertionError("缺少 " + symbol + "/" + field);
    }

    private static void order(WorldRuntime world, String id, long due, String person, String account,
                              Side side, String price, long quantity) throws Exception {
        world.scheduleOrder(id, id + "-task", due, person, account, "CUFE-A", side,
                OrderType.LIMIT, new BigDecimal(price), quantity);
    }
}
