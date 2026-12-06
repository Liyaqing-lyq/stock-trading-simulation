package edu.cufe.auction.web;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import edu.cufe.auction.world.WorldCommit;
import edu.cufe.auction.world.WorldJournalScanner;
import edu.cufe.auction.world.composed.ComposedIndustryScenario;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 本地封存卷专项。执行 mvnw.cmd -Dtest=HouseholdWaitJournalReplayIT test。
 * 只读原始卷，两个临时宿主均不配置提供方。可以用 household.projectRoot 指向证据所在的仓库。
 */
class HouseholdWaitJournalReplayIT {
    private static final ObjectMapper JSON = new ObjectMapper();

    @Test void replayActualWaitsUnderLegacyAndNewDefault(@TempDir Path scratch) throws Exception {
        Path root = Path.of(System.getProperty("household.projectRoot", "."));
        JsonNode report = JSON.readTree(root.resolve("docs/experiments/20261204-household-market-wakes.json").toFile());
        JsonNode arm = report.at("/arms/100");
        Path journal = root.resolve(arm.required("journal").asText());
        assertEquals(arm.required("bytes").asLong(), Files.size(journal));
        assertEquals(arm.required("sha256").asText(), WorldJournalScanner.sha256Prefix(journal, Files.size(journal)));
        JsonNode event = report.at("/examples/pureVisibleSizeBroadcast");
        JsonNode people = event.required("recipientsBeforeOwnReviewThatWaitedAgain");
        assertEquals(11, people.size());
        long lastFrame = 0;
        for (var person : people) lastFrame = Math.max(lastFrame, person.required("receiptFrame").asLong());
        var commits = WorldJournalScanner.scanTo(journal, lastFrame).commits();
        var orderFrame = commits.get(event.required("exchangeFrame").asInt() - 1);
        var order = payload(orderFrame, "TASK_COMPLETED_V1");
        assertEquals("omar", order.required("actorOwnerId").asText());
        assertEquals("AGED", order.required("symbol").asText());
        assertEquals("SELL", order.required("side").asText());
        assertEquals(0, new java.math.BigDecimal("9.00").compareTo(order.required("price").decimalValue()));
        assertEquals(200, order.required("quantity").asInt());
        var receipt = payload(orderFrame, "EXCHANGE_ORDER_REPORT_V1");
        assertTrue(receipt.required("accepted").asBoolean());
        assertTrue(receipt.required("tradeIds").isEmpty());
        assertEquals(74, receipt.required("orderId").asInt());

        var dispatchByAction = new HashMap<String, Integer>();
        for (var commit : commits) {
            for (var e : commit.events()) {
                if (e.type().equals("DECISION_DISPATCH_V1")) {
                    dispatchByAction.put(JSON.readTree(e.payload()).required("actionId").asText(), (int) commit.position());
                }
            }
        }
        Path old = scratch.resolve("original-opening.journal");
        try (var out = Files.newOutputStream(old)) {
            WorldJournalScanner.readPrefix(journal, 1, out);
        }
        try (var legacy = host(old); var current = host(scratch.resolve("new-opening.journal"))) {
            assertEquals("ten-company-households-100-v1", legacy.liveStatus().runId());
            assertEquals("ten-company-households-100-v2", current.liveStatus().runId());
            var seen = new java.util.HashSet<String>();
            for (var person : people) {
                String id = person.required("person").asText();
                assertTrue(seen.add(id));
                int frame = person.required("dispatchFrame").asInt();
                assertEquals(frame + 1, person.required("receiptFrame").asInt());
                var now = waitAt(commits, frame, id);
                JsonNode previousDecision = now.input().at("/engineering/deliberation/recentDecisions/0");
                var prior = waitAt(commits, dispatchByAction.get(previousDecision.required("actionId").asText()), id);
                assertEquals(prior.statement(), previousDecision.required("ownStatement"));
                assertEquals("WAIT", previousDecision.required("outcome").asText());
                long last = prior.input().required("time").asLong();
                long review = last + prior.statement().required("reviewAfterMillis").asLong();
                assertEquals(review, previousDecision.required("derivedReviewAt").asLong());
                assertEquals(last, previousDecision.required("observedAt").asLong());
                assertEquals(34601600, now.input().required("time").asLong());
                assertTrue(last < 34601600 && 34601600 < review);
                assertFalse(prior.statement().has("marketWatch"));
                assertTrue(legacy.call(() -> {
                    var before = legacy.wakeFacts(prior.input());
                    var after = legacy.wakeFacts(now.input());
                    var first = aged(before);
                    var second = aged(after);
                    assertEquals("9.00", first.required("bestAsk").asText());
                    assertEquals(2700, first.required("bestAskQuantity").asInt());
                    assertEquals(2900, second.required("bestAskQuantity").asInt());
                    for (String key : List.of("bestAskQuantity", "otherBestAskQuantity")) {
                        assertEquals(200, second.required(key).asInt() - first.required(key).asInt());
                        second.set(key, first.required(key));
                    }
                    assertEquals(before, after, id);
                    return legacy.newFactsRequireWake(now.input(), before, last, review);
                }), id);
                // 反事实只声明新的关注合同；保留原始等待自述，绝不替本人填写关注股票。
                assertFalse(current.call(() -> current.newFactsRequireWake(
                        underNewPolicy(now.input()), current.wakeFacts(underNewPolicy(prior.input())), last, review)), id);
            }
        }
    }

    private record Wait(ObjectNode input, JsonNode statement) {}

    private static Wait waitAt(List<WorldCommit> commits, int frame, String person) throws Exception {
        WorldCommit open = commits.get(frame - 2);
        var dispatch = payload(commits.get(frame - 1), "DECISION_DISPATCH_V1");
        var reply = commits.get(frame);
        var audit = payload(reply, "DECISION_AUDIT_V1");
        String action = dispatch.required("actionId").asText();
        assertEquals(action, audit.required("actionId").asText());
        assertEquals(dispatch.required("attemptId"), audit.required("attemptId"));
        assertEquals("DEEPSEEK_HTTP", audit.required("usageSource").asText());
        String body = JSON.readTree(reply.commandContent()).required("body").asText();
        assertEquals(audit.required("bodySha256").asText(), HexFormat.of().formatHex(
                MessageDigest.getInstance("SHA-256").digest(body.getBytes(StandardCharsets.UTF_8))));
        var modelReply = JSON.readTree(body);
        assertEquals("role.wait", modelReply.required("tool").asText());
        var changes = payload(open, "STATE_DELTA_V1").requiredAt("/patch/changes/decisions/changes/state/changes/decisions/changes");
        for (var change : changes) {
            var value = change.path("value");
            if (!action.equals(value.path("actionId").asText())) continue;
            assertEquals(person, value.required("personPartyId").asText());
            assertEquals(dispatch.required("inputDigest"), value.required("inputDigest"));
            return new Wait((ObjectNode) JSON.readTree(value.required("inputText").asText()), modelReply.required("decision"));
        }
        throw new AssertionError("找不到原始冻结输入 " + action);
    }

    private static JsonNode payload(WorldCommit frame, String type) throws Exception {
        var events = frame.events().stream().filter(e -> type.equals(e.type())).toList();
        assertEquals(1, events.size(), "frame " + frame.position() + " " + type);
        return JSON.readTree(events.get(0).payload());
    }

    private static ObjectNode aged(JsonNode facts) {
        for (var quote : facts.requiredAt("/profile/market")) {
            if ("AGED".equals(quote.required("symbol").asText())) return (ObjectNode) quote;
        }
        throw new AssertionError("缺少 AGED 行情");
    }

    private static ObjectNode underNewPolicy(ObjectNode frozen) {
        var input = frozen.deepCopy();
        var engineering = (ObjectNode) input.required("engineering");
        assertFalse(engineering.has("marketAttentionPolicy"));
        engineering.put("marketAttentionPolicy", "personal-quote-watch-v1");
        return input;
    }

    private static WorldWebHost host(Path journal) {
        return new WorldWebHost(() -> {
            var world = ComposedIndustryScenario.openHouseholdMarket(journal, 100);
            return new WorldWebHost.Opened(world, world.profile().manifest().runId());
        });
    }
}
