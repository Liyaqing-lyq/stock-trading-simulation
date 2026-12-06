package edu.cufe.auction.world;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import edu.cufe.auction.model.OrderType;
import edu.cufe.auction.model.Side;
import edu.cufe.auction.world.composed.ComposedIndustryScenario;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.math.BigDecimal;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class HouseholdQuoteOwnershipTest {
    @TempDir Path directory;
    private static final String GUIDE = DecisionRun.HOUSEHOLD_MARKET_GUIDE_V1;

    @Test void frame244OwnAskAndMixedBooksShowOnlyAnonymousRemainingQuantities() throws Exception {
        var journal = directory.resolve("resident.journal");
        try (var world = ComposedIndustryScenario.openHouseholdMarket(journal, 30)) {
            order(world, "original", 17, Side.SELL, "10.00", 300);
            var original = quote(world, 17, GUIDE);
            assertEquals("10.00", original.get("bestAsk").textValue());
            assertEquals("300", original.get("bestAskQuantity").textValue());
            assertDepth(original, "0", "0", "300", "0");
            assertDepth(quote(world, 17, DecisionRun.LABOR_RECRUITMENT_GUIDE_V1), "0", "0", "300", "0");
            assertDepth(quote(world, 17, null), "0", "0", "300", "0");

            order(world, "same-ask", 27, Side.SELL, "10.00", 200);
            order(world, "deeper-ask", 17, Side.SELL, "10.50", 100);
            order(world, "bid", 18, Side.BUY, "9.50", 200);
            order(world, "second-bid", 1, Side.BUY, "9.50", 100);
            var seller = quote(world, 17, GUIDE);
            assertDepth(seller, "0", "300", "300", "200");
            assertDepth(quote(world, 18, GUIDE), "200", "100", "0", "500");
            assertFalse(seller.toString().contains("HOUSEHOLD-027"));
            assertFalse(seller.toString().contains("HOUSEHOLD-018"));

            order(world, "take", 1, Side.BUY, "10.00", 100);
            assertDepth(quote(world, 17, GUIDE), "0", "300", "200", "200");
            long at = world.snapshot().timeMillis()+1;
            long originalId = world.snapshot().exchange().orElseThrow().report("original").orderId();
            world.scheduleCancelOrder("cancel", "cancel", at, HouseholdMarketOpening.personId(17), originalId);
            world.advanceTo(at);
            assertDepth(quote(world, 17, GUIDE), "0", "300", "0", "200");
        }
        try (var reopened = ComposedIndustryScenario.openHouseholdMarket(journal, 30)) {
            assertDepth(quote(reopened, 17, GUIDE), "0", "300", "0", "200");
        }
    }

    @Test void productReaderSeesOnlyWhichTopSideIsWhollyOwnedByTheFund() throws Exception {
        var journal = directory.resolve("fund.journal");
        var path = "/engineering/marketWatchProductTops/fund-a/MV1";
        try (var world = ComposedIndustryScenario.openHouseholdMarket(journal, 30)) {
            order(world, "fund-ask", OpenFundUnits.PRODUCT, OpenFundUnits.OPERATING, Side.SELL, "10.00", 100);
            order(world, "fund-bid", OpenFundUnits.PRODUCT, OpenFundUnits.OPERATING, Side.BUY, "9.50", 100);
            order(world, "outside-deeper", 17, Side.SELL, "10.50", 100);
            var tops = world.autonomyRoleObservation("dave").at(path);
            assertTrue(tops.path("ask").asBoolean());
            assertTrue(tops.path("bid").asBoolean());
            assertEquals(2, tops.size());
            assertTrue(world.autonomyRoleObservation("household-022").at("/engineering/marketWatchProductTops").isMissingNode());
            order(world, "outside-same-price", 17, Side.SELL, "10.00", 100);
            var mixed = world.autonomyRoleObservation("bob").at(path);
            assertTrue(mixed.path("ask").isMissingNode());
            assertTrue(mixed.path("bid").asBoolean());
        }
        try (var restored = ComposedIndustryScenario.openHouseholdMarket(journal, 30)) {
            var mixed = restored.autonomyRoleObservation("dave").at(path);
            assertTrue(mixed.path("ask").isMissingNode());
            assertTrue(mixed.path("bid").asBoolean());
        }
    }

    private static void order(WorldRuntime world, String id, int household, Side side, String price, long quantity) throws Exception {
        order(world, id, HouseholdMarketOpening.personId(household), HouseholdMarketOpening.accountId(household), side, price, quantity);
    }

    private static void order(WorldRuntime world, String id, String actor, String account, Side side, String price, long quantity) throws Exception {
        long at = Math.max(MarketSessions.OPEN,world.snapshot().timeMillis()+1);
        world.scheduleOrder(id,id,at,actor,account,"MV1",side,OrderType.LIMIT,new BigDecimal(price),quantity);
        world.advanceTo(at);
        var report = world.snapshot().exchange().orElseThrow().report(id);
        assertTrue(report.accepted(), report.reason());
    }

    private static JsonNode quote(WorldRuntime world, int household, String guide) throws Exception {
        var input = (ObjectNode) world.autonomyRoleObservation(HouseholdMarketOpening.personId(household),null,null,null,guide);
        RoleInputTables.expand(input);
        for (var row : input.at("/profile/market")) if ("MV1".equals(row.get("symbol").asText())) return row;
        throw new AssertionError("观察缺少MV1");
    }

    private static void assertDepth(JsonNode row, String ownBid, String otherBid, String ownAsk, String otherAsk) {
        assertEquals(ownBid,row.path("ownBestBidQuantity").textValue());
        assertEquals(otherBid,row.path("otherBestBidQuantity").textValue());
        assertEquals(ownAsk,row.path("ownBestAskQuantity").textValue());
        assertEquals(otherAsk,row.path("otherBestAskQuantity").textValue());
    }
}
