package edu.cufe.auction.world;

import edu.cufe.auction.model.OrderType;
import edu.cufe.auction.model.Side;
import edu.cufe.auction.world.composed.ComposedIndustryScenario;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class MainBoardOrdersTest {
    private static final FounderTradingMandates.Seat SEAT = FounderTradingMandates.SEATS.get(0);
    private static final BigDecimal PRICE = new BigDecimal("10.00");
    @TempDir Path dir;

    @Test void oddLotMustBeSoldWholeAloneOrTogetherWithRoundLots() {
        var lot = new SecuritiesLedger.Lot("opening", "resident-test", "AGED", 250, 0, 0,
                1, PRICE, OpeningRegistry.ShareClass.FLOAT);
        var stock = new SecuritiesLedger.State(List.of(lot), List.of(), Set.of(), Map.of());
        for (long quantity : List.of(50L, 100L, 150L, 200L, 250L))
            assertNull(MainBoardOrders.check(null, stock, null, null, null, null,
                    "resident-test", "AGED", Side.SELL, quantity, 0).rejection());
        for (long quantity : List.of(1L, 20L, 110L, 249L))
            assertEquals(MainBoardOrders.LOT, MainBoardOrders.check(null, stock, null, null, null, null,
                    "resident-test", "AGED", Side.SELL, quantity, 0).rejection());
    }

    @Test void eachPopulationEnforcesLotAndDisclosureAtExecutionAndReopen() throws Exception {
        for (int population : List.of(30, 100)) {
            var file = dir.resolve("market-" + population + ".journal");
            try (var world = ComposedIndustryScenario.openHouseholdMarket(file, population)) {
                for (var side : Side.values()) {
                    String id = "odd-" + side;
                    world.scheduleOrder(id, id, MarketSessions.OPEN, SEAT.ownerId(), SEAT.accountId(),
                            SEAT.symbol(), side, OrderType.LIMIT, PRICE, 3);
                }
                world.scheduleOrder("undisclosed", "undisclosed", MarketSessions.OPEN, SEAT.ownerId(), SEAT.accountId(),
                        SEAT.symbol(), Side.SELL, OrderType.LIMIT, PRICE, 100);
                world.advanceTo(MarketSessions.OPEN);
                var exchange = world.snapshot().exchange().orElseThrow();
                assertEquals(MainBoardOrders.LOT, exchange.report("odd-BUY").reason());
                assertEquals(MainBoardOrders.LOT, exchange.report("odd-SELL").reason());
                assertEquals(MainBoardOrders.DISCLOSURE, exchange.report("undisclosed").reason());
                assertTrue(exchange.orders().isEmpty());
            }
            try (var reopened = ComposedIndustryScenario.openHouseholdMarket(file, population)) {
                assertEquals(MainBoardOrders.DISCLOSURE,
                        reopened.snapshot().exchange().orElseThrow().report("undisclosed").reason());
            }
        }
    }

    @Test void currentAuthorizedPublicFilingMaturesAfterFifteenTradingDaysAndReservationsReleaseOnCancel() throws Exception {
        try (var world = ComposedIndustryScenario.openHouseholdMarket(dir.resolve("notice.journal"), 30)) {
            var grant = new FounderTradingMandates.Grant("signed-sale", SEAT.ownerId(), SEAT.accountId(), SEAT.symbol(),
                    SEAT.personPartyId(), List.of(FounderTradingMandates.Permission.LIMIT_SELL), world.snapshot().timeMillis(),
                    365 * MarketSessions.DAY, null);
            world.registerFounderMandate(world.snapshot().position(), grant);
            var platform = world.groupsRun().platformConfig();
            long due = world.snapshot().timeMillis() + platform.postMillis();
            var post = new WorldRoleSession.PlatformPostDraft(MainBoardOrders.TITLE,
                    "{\"grantId\":\"signed-sale\",\"firstDay\":22,\"lastDay\":111,\"quantity\":1500,\"reason\":\"筹备设备款\"}", List.of());
            world.openRoleSession(SEAT.personPartyId()).postToPlatform("notice", "notice", due, post);
            world.advanceTo(due + platform.deliveryMillis());
            due = world.snapshot().timeMillis() + platform.postMillis();
            var later = new WorldRoleSession.PlatformPostDraft(MainBoardOrders.TITLE,
                    "{\"grantId\":\"signed-sale\",\"firstDay\":112,\"lastDay\":120,\"quantity\":100,\"reason\":\"第二期设备款\"}", List.of());
            world.openRoleSession(SEAT.personPartyId()).postToPlatform("later", "later", due, later);
            world.advanceTo(due + platform.deliveryMillis());
            var s = world.snapshot();
            var registry = world.openingRegistry().orElseThrow();
            var access = s.roles().orElseThrow().access();
            var docs = s.information().orElseThrow().information();
            var posts = world.groupsRun().publication().platform();
            assertEquals(PlatformPostModel.PostStatus.PUBLISHED, posts.posts().get(0).status());
            var exchange = s.exchange().orElseThrow();
            var stock = s.securities().orElseThrow();
            long time = 22 * MarketSessions.DAY + MarketSessions.OPEN;
            assertEquals(22, MainBoardOrders.firstSaleDay(0));
            assertEquals(MainBoardOrders.DISCLOSURE, MainBoardOrders.check(registry, stock, exchange, access, docs, posts,
                    SEAT.accountId(), SEAT.symbol(), Side.SELL, 100, time - MarketSessions.DAY).rejection());
            var authorized = MainBoardOrders.check(registry, stock, exchange, access, docs, posts, SEAT.accountId(),
                    SEAT.symbol(), Side.SELL, 1000, time);
            assertNull(authorized.rejection());
            assertEquals(1000, authorized.sale().quantity());
            var pending = WorldExchange.submit(exchange, s.accounts(), stock, null, null, "o", "o", SEAT.ownerId(),
                    SEAT.accountId(), SEAT.symbol(), Side.SELL, OrderType.LIMIT, PRICE, 1000, null, time, authorized.sale());
            assertTrue(pending.accepted(), pending.reason());
            var full = MainBoardOrders.check(registry, pending.securities(), pending.exchange(), access, docs, posts,
                    SEAT.accountId(), SEAT.symbol(), Side.SELL, 100, time);
            assertEquals(MainBoardOrders.LIMIT, full.rejection());
            var cancelled = WorldExchange.cancel(pending.exchange(), pending.accounts(), pending.securities(), SEAT.ownerId(),
                    pending.orderId(), time + 1);
            assertTrue(cancelled.accepted());
            assertNull(MainBoardOrders.check(registry, cancelled.securities(), cancelled.exchange(), access, docs, posts,
                    SEAT.accountId(), SEAT.symbol(), Side.SELL, 1000, time + 2).rejection());
            String buyer = HouseholdMarketOpening.accountId(1);
            var part = WorldExchange.submit(pending.exchange(), pending.accounts(), pending.securities(), "part", "part",
                    HouseholdMarketOpening.personId(1), buyer, SEAT.symbol(), Side.BUY, OrderType.LIMIT, PRICE, 400, time + 1);
            assertEquals(400, part.exchange().order(pending.orderId()).filled());
            assertEquals(MainBoardOrders.LIMIT, MainBoardOrders.check(registry, part.securities(), part.exchange(), access, docs, posts,
                    SEAT.accountId(), SEAT.symbol(), Side.SELL, 100, time + 1).rejection());
            var remainder = WorldExchange.cancel(part.exchange(), part.accounts(), part.securities(),
                    SEAT.ownerId(), pending.orderId(), time + 2);
            assertNull(MainBoardOrders.check(registry, remainder.securities(), remainder.exchange(), access, docs, posts,
                    SEAT.accountId(), SEAT.symbol(), Side.SELL, 600, time + 2).rejection());
            assertEquals(MainBoardOrders.LIMIT, MainBoardOrders.check(registry, remainder.securities(), remainder.exchange(), access, docs, posts,
                    SEAT.accountId(), SEAT.symbol(), Side.SELL, 700, time + 2).rejection());
            var filled = WorldExchange.submit(pending.exchange(), pending.accounts(), pending.securities(),
                    "buy", "buy", HouseholdMarketOpening.personId(1), buyer,
                    SEAT.symbol(), Side.BUY, OrderType.LIMIT, PRICE, 1000, time + 1);
            assertTrue(filled.accepted(), filled.reason());
            assertEquals(1000, filled.exchange().order(pending.orderId()).filled());
            assertEquals(1000, filled.exchange().order(pending.orderId()).founderSale().quantity());
            assertEquals(MainBoardOrders.LIMIT, MainBoardOrders.check(registry, filled.securities(), filled.exchange(), access, docs, posts,
                    SEAT.accountId(), SEAT.symbol(), Side.SELL, 100, time + 89 * MarketSessions.DAY).rejection());
            assertNull(MainBoardOrders.check(registry, filled.securities(), filled.exchange(), access, docs, posts,
                    SEAT.accountId(), SEAT.symbol(), Side.SELL, 100, time + 90 * MarketSessions.DAY).rejection());
            assertEquals(MainBoardOrders.LIMIT, MainBoardOrders.check(registry, filled.securities(), filled.exchange(), access, docs, posts,
                    SEAT.accountId(), SEAT.symbol(), Side.SELL, 200, time + 90 * MarketSessions.DAY).rejection());
            long following = time + MarketSessions.DAY;
            var resale = WorldExchange.submit(filled.exchange(), filled.accounts(), filled.securities(),
                    "resale", "resale", HouseholdMarketOpening.personId(1), buyer, SEAT.symbol(),
                    Side.SELL, OrderType.LIMIT, PRICE, 100, following);
            var purchased = WorldExchange.submit(resale.exchange(), resale.accounts(), resale.securities(),
                    "repurchase", "repurchase", SEAT.ownerId(), SEAT.accountId(), SEAT.symbol(),
                    Side.BUY, OrderType.LIMIT, PRICE, 100, following + 1);
            assertEquals(1, purchased.tradeIds().size());
            var secondary = MainBoardOrders.check(registry, purchased.securities(), purchased.exchange(), access, docs, posts,
                    SEAT.accountId(), SEAT.symbol(), Side.SELL, 100, following + MarketSessions.DAY);
            assertNull(secondary.rejection());
            assertNull(secondary.sale(), "已用满首发前份额的额度，后来竞价买入的100股仍可卖");
            world.scheduleOrder("mature-disclosure", "mature-disclosure", time, SEAT.ownerId(), SEAT.accountId(),
                    SEAT.symbol(), Side.SELL, OrderType.LIMIT, PRICE, 100);
            world.advanceTo(time);
            var original = world.snapshot().exchange().orElseThrow();
            assertTrue(original.report("mature-disclosure").accepted(), original.report("mature-disclosure").reason());
        }
        try (var reopened = ComposedIndustryScenario.openHouseholdMarket(dir.resolve("notice.journal"), 30)) {
            var recovered = reopened.snapshot().exchange().orElseThrow();
            var order = recovered.order(recovered.report("mature-disclosure").orderId());
            assertEquals(100, order.founderSale().quantity());
            assertTrue(order.live());
        }
    }
}
