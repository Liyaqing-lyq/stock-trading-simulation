package edu.cufe.auction.web;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import edu.cufe.auction.model.OrderType;
import edu.cufe.auction.model.Side;
import edu.cufe.auction.world.WorldRuntime;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/** 用真实撮合、HTTP及原日志重开检验市场图表数据。 */
class WorldWebMarketHistoryTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private final HttpClient http = HttpClient.newHttpClient();
    private WorldWebHost host;
    private WorldWebServer server;
    private SceneRoutes routes;
    private WorldRuntime world;
    private Path directory;
    private String base;
    private String cookie;

    @AfterEach
    void close() {
        if (server != null) server.close();
        if (host != null) host.close();
        if (routes != null) routes.close();
    }

    @Test
    void automaticSymbolAndOrderBookFollowActualQuotesAndTrades(@org.junit.jupiter.api.io.TempDir Path dir) throws Exception {
        host = new WorldWebHost(() -> {
            world = edu.cufe.auction.world.composed.ComposedIndustryScenario.openBoardAudienceTenCompanyStudy(dir.resolve("world.journal"));
            return new WorldWebHost.Opened(world, world.profile().manifest().runId());
        });
        long open = 34_200_000L;
        assertEquals("AGED", host.marketHistory("", "minute").selectedSymbol());
        host.call(() -> {
            world.advanceTo(open);
            world.scheduleOrder("desk-ask", "desk-ask-task", open + 1, "nina", "HOUSE-NINA", "CUFE-A",
                    Side.SELL, OrderType.LIMIT, new BigDecimal("9.00"), 5);
            world.advanceTo(open + 1);
            return null;
        });
        var quote = host.marketHistory("", "minute");
        assertEquals("CUFE-A", quote.selectedSymbol());
        assertTrue(quote.bars().isEmpty());
        assertEquals(List.of(Map.of("side","SELL","price","9.00","quantity","5")), quote.orderBook());
        host.call(() -> {
            world.scheduleOrder("desk-buy", "desk-buy-task", open + 2, "investor", "INV", "CUFE-A",
                    Side.BUY, OrderType.LIMIT, new BigDecimal("9.00"), 2);
            world.advanceTo(open + 2);
            return null;
        });
        var trade = host.marketHistory("", "minute");
        assertEquals("CUFE-A", trade.selectedSymbol());
        assertEquals("2", trade.bars().get(0).volume());
        assertEquals("2", trade.totalTradeVolume());
        assertEquals("1", trade.totalTrades());
        assertEquals("9.00", trade.bars().get(0).close());
        assertEquals("3", trade.orderBook().get(0).get("quantity"));
        assertTrue(host.marketHistory("AGED", "minute").bars().isEmpty());
    }

    @Test
    void actualTradesAndGapRemainExactAfterJournalRecovery() throws Exception {
        start(); login();
        host.call(() -> {
            order("sell1", 1000, "investor", "INV", Side.SELL, "10.00", 10);
            order("buy1", 2000, "fund-a", "ACC-FUND", Side.BUY, "10.00", 10);
            order("sell2", 181000, "investor", "INV", Side.SELL, "11.00", 5);
            order("buy2", 182000, "fund-a", "ACC-FUND", Side.BUY, "11.00", 5);
            world.advanceTo(182000);
            return null;
        });
        var before = host.adminSnapshot();
        assertEquals(2, host.call(() -> world.snapshot().exchange().orElseThrow().trades().size()));
        var response = request("{\"symbol\":\"CUFE1\",\"period\":\"minute\"}", base, true);
        assertEquals(200, response.statusCode(), response.body());
        assertEquals("no-store", response.headers().firstValue("cache-control").orElseThrow());
        var minute = JSON.readTree(response.body());
        assertEquals(Long.toString(before.position()), minute.path("position").asText());
        assertEquals("182000", minute.path("timeMillis").asText());
        var bars = minute.path("bars");
        assertEquals(2, bars.size());
        assertEquals("10.00", bars.get(0).path("open").asText());
        assertEquals("10", bars.get(0).path("volume").asText());
        assertEquals("100.00", bars.get(0).path("amount").asText());
        assertTrue(bars.get(0).path("complete").asBoolean());
        assertEquals("11.00", bars.get(1).path("close").asText());
        assertEquals("55.00", bars.get(1).path("amount").asText());
        assertFalse(bars.get(1).path("complete").asBoolean());
        assertEquals("60000", minute.path("gaps").get(0).path("fromMillis").asText());
        assertEquals("180000", minute.path("gaps").get(0).path("toMillis").asText());
        var day = query("day");
        assertEquals(1, day.path("bars").size());
        assertEquals("15", day.path("bars").get(0).path("volume").asText());
        assertEquals("155.00", day.path("bars").get(0).path("amount").asText());
        assertEquals(before, host.adminSnapshot(), "图表请求不得推进或产生交易");
        close(); cookie = null;
        openServer(); login();
        assertEquals(minute, query("minute"), "重开同一日志不能重复开局或丢失成交");
    }

    @Test
    void marketQueriesEnforceIdentityOriginAndStrictFields() throws Exception {
        start();
        String valid = "{\"symbol\":\"\",\"period\":\"minute\"}";
        assertEquals(401, request(valid, base, true).statusCode());
        login();
        assertEquals(403, request(valid, "http://example.invalid", true).statusCode());
        assertEquals(403, request(valid, base, false).statusCode());
        for (String body : List.of("{}", "null", "[]", "{\"symbol\":null,\"period\":\"minute\"}",
                "{\"symbol\":\"\",\"period\":4}", "{\"symbol\":\"missing\",\"period\":\"minute\"}",
                "{\"symbol\":\"\",\"period\":\"year\"}", "{\"symbol\":\"\",\"period\":\"day\",\"cut\":1}",
                "{\"symbol\":\"\",\"period\":\"day\",\"period\":\"week\"}", valid + "{}")) {
            assertEquals(400, request(body, base, true).statusCode(), body);
        }
        var switched = post("/api/session/person", "{\"personId\":\"alice\"}", base, true);
        assertEquals(200, switched.statusCode());
        cookie = switched.headers().firstValue("set-cookie").orElseThrow().split(";", 2)[0];
        assertEquals(403, request(valid, base, true).statusCode());
    }

    @Test
    void aPersonCanReadPublicBarsAtTheCutOfTheirOwnPage() throws Exception {
        start();
        String query = JSON.writeValueAsString(java.util.Map.of("symbol", "CUFE1", "period", "day"));
        assertEquals(401, post("/api/me/view", query, base, true).statusCode());
        login();
        assertEquals(403, post("/api/me/view", query, base, true).statusCode());
        var switched = post("/api/session/person", "{\"personId\":\"alice\"}", base, true);
        cookie = switched.headers().firstValue("set-cookie").orElseThrow().split(";", 2)[0];
        var empty = JSON.readTree(post("/api/me/view", query, base, true).body()).required("publicMarketBars");
        assertEquals(0, empty.required("bars").size());
        host.call(() -> {
            order("sell-public", 1000, "investor", "INV", Side.SELL, "10.20", 5);
            order("buy-public", 2000, "fund-a", "ACC-FUND", Side.BUY, "10.30", 5);
            world.advanceTo(2000);
            return null;
        });
        var before = host.adminSnapshot();
        var reply = post("/api/me/view", query, base, true);
        assertEquals(200, reply.statusCode(), reply.body());
        var page = JSON.readTree(reply.body());
        var chart = page.required("publicMarketBars");
        assertEquals(page.required("timeMillis"), chart.required("timeMillis"));
        assertEquals("CUFE1", chart.required("selectedSymbol").asText());
        assertEquals("day", chart.required("period").asText());
        var bar = chart.required("bars").get(0);
        assertEquals("5", bar.required("volume").asText());
        assertEquals("51.00", bar.required("amount").asText());
        assertEquals("10.20", bar.required("close").asText());
        assertEquals(java.util.Set.of("startMillis","endMillis","complete","open","high","low","close","volume","volumeStatus","amount"),
                bar.properties().stream().map(java.util.Map.Entry::getKey).collect(java.util.stream.Collectors.toSet()));
        assertFalse(chart.has("position"));
        assertEquals(400, post("/api/me/view", query.replace("CUFE1", "UNKNOWN"), base, true).statusCode());
        assertEquals(400, post("/api/me/view", query.replace("day", "year"), base, true).statusCode());
        assertEquals(400, post("/api/me/view", query.replace("{", "{\"position\":1,"), base, true).statusCode());
        assertEquals(403, request(query, base, true).statusCode());
        assertEquals(before, host.adminSnapshot());
    }

    @Test void personalOrderBookGroupsRemainingOrdersAtFivePublicPricesAndOmitsOwners() throws Exception {
        start();
        login();
        host.call(() -> {
            for (int n = 1; n <= 6; n++) order("level" + n, n * 1000L, "investor", "INV",
                    Side.SELL, Integer.toString(10 + n), 1);
            order("more", 7_000, "investor", "INV", Side.SELL, "11.00", 4);
            order("cross", 8_000, "fund-a", "ACC-FUND", Side.BUY, "11.00", 2);
            order("bid", 9_000, "fund-a", "ACC-FUND", Side.BUY, "9.00", 1);
            world.advanceTo(9_000);
            return null;
        });
        var switched = post("/api/session/person", "{\"personId\":\"alice\"}", base, true);
        cookie = switched.headers().firstValue("set-cookie").orElseThrow().split(";", 2)[0];
        var page = JSON.readTree(post("/api/me/view", "{\"symbol\":\"CUFE1\",\"period\":\"day\"}", base, true).body());
        var book = page.required("publicMarketBars").required("orderBook");
        assertEquals(6, book.size());
        assertEquals(Map.of("side","BUY","price","9.00","quantity","1"), JSON.convertValue(book.get(0), Map.class));
        assertEquals(Map.of("side","SELL","price","11.00","quantity","3"), JSON.convertValue(book.get(1), Map.class));
        assertEquals("15.00",book.get(5).required("price").asText());
    }

    private void order(String id, long due, String owner, String account, Side side, String price, long quantity)
            throws Exception {
        world.scheduleOrder(id, id + "-task", due, owner, account, WorldWebScenario.SYMBOL,
                side, OrderType.LIMIT, new BigDecimal(price), quantity);
    }

    @Test
    void rawCourseExportsRemainAtTheDisplayedRankingPositionAfterAnotherTrade() throws Exception {
        start();
        login();
        host.call(() -> {
            order("resting", 1000, "investor", "INV", Side.SELL, "10.20", 5);
            world.advanceTo(1000);
            return null;
        });
        String displayed = JSON.readTree(courseGet("").body()).required("position").asText();
        host.call(() -> {
            order("crossing", 2000, "fund-a", "ACC-FUND", Side.BUY, "10.30", 5);
            world.advanceTo(2000);
            return null;
        });
        var beforeExport = host.adminSnapshot();
        for (String table : List.of("orders", "trades", "receipts")) {
            var old = courseGet("/" + table + "?position=" + displayed);
            var live = courseGet("/" + table);
            assertEquals(200, old.statusCode(), old.body());
            assertEquals(200, live.statusCode(), live.body());
            var fixed = JSON.readTree(old.body());
            var latest = JSON.readTree(live.body());
            assertEquals(displayed, fixed.required("position").asText());
            assertNotEquals(displayed, latest.required("position").asText());
            assertEquals(fixed.required("rows").size() + 1, latest.required("rows").size(), table);
            if (table.equals("orders")) {
                assertEquals("ACTIVE", fixed.required("rows").get(0).get(9).asText());
                assertEquals("FILLED", latest.required("rows").get(0).get(9).asText());
            }
        }
        for (String query : List.of("?position=0", "?position=99999999", "?position=abc", "?position=1&position=2")) {
            assertEquals(400, courseGet("/orders" + query).statusCode(), query);
        }
        assertEquals(beforeExport, host.adminSnapshot());
        var firstOrders = courseGet("/orders?position=" + displayed).body();
        for (int i = 1; i <= 4; i++) {
            long next = 2000L + i;
            host.call(() -> { world.advanceTo(next); return null; });
            assertEquals(200, courseGet("").statusCode());
        }
        assertEquals(firstOrders, courseGet("/orders?position=" + displayed).body(),
                "较早的展示帧从缓存淘汰后，仍返回相同历史成交状态");
        var person = post("/api/session/person", "{\"personId\":\"alice\"}", base, true);
        cookie = person.headers().firstValue("set-cookie").orElseThrow().split(";", 2)[0];
        assertEquals(403, courseGet("/orders?position=" + displayed).statusCode());
    }

    private HttpResponse<String> courseGet(String suffix) throws Exception {
        var request = HttpRequest.newBuilder(URI.create(base + "/api/admin/course" + suffix))
                .timeout(Duration.ofSeconds(10)).header("Cookie", cookie).GET().build();
        return http.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private JsonNode query(String period) throws Exception {
        var response = request(JSON.writeValueAsString(java.util.Map.of("symbol", "CUFE1", "period", period)), base, true);
        assertEquals(200, response.statusCode(), response.body());
        return JSON.readTree(response.body());
    }

    private void start() throws Exception {
        Path root = Path.of("target", "web-market-history-tests");
        Files.createDirectories(root);
        directory = Files.createTempDirectory(root, "case-");
        Files.writeString(directory.resolve("dummy-keys.txt"),
                "sk-market-fixture-00001\nsk-market-fixture-00002\nsk-market-fixture-00003\nsk-market-fixture-00004\nsk-market-fixture-00005");
        openServer();
    }

    private void openServer() throws Exception {
        routes = SceneRoutes.open(directory);
        host = new WorldWebHost(() -> {
            var opened = WorldWebScenario.open(directory.resolve("world.journal"));
            world = opened.runtime(); return opened;
        });
        host.adminSnapshot();
        server = new WorldWebServer(host, KeySlots.load(directory.resolve("dummy-keys.txt")), routes,
                0, "market-fixture", null, ignored -> { });
        server.start(); base = server.baseUrl();
    }

    private void login() throws Exception {
        var response = post("/api/session", "{\"bootstrap\":\"market-fixture\"}", base, true);
        assertEquals(200, response.statusCode());
        cookie = response.headers().firstValue("set-cookie").orElseThrow().split(";", 2)[0];
    }

    private HttpResponse<String> request(String body, String origin, boolean marker) throws Exception {
        return post("/api/admin/market-history", body, origin, marker);
    }

    private HttpResponse<String> post(String path, String body, String origin, boolean marker) throws Exception {
        var builder = HttpRequest.newBuilder(URI.create(base + path)).timeout(Duration.ofSeconds(10))
                .header("Content-Type", "application/json").header("Origin", origin);
        if (cookie != null) builder.header("Cookie", cookie);
        if (marker) builder.header("X-World-Request", "1");
        return http.send(builder.POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
    }
}
