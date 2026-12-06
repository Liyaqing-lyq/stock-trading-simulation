package edu.cufe.auction.web;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.math.BigDecimal;
import java.util.List;

/** 仅在本人有效等待期间，将未订阅的普通行情变化留到本人下次复查。 */
final class ResidentQuoteWatch {
    private static final List<String> QUOTE_FIELDS = List.of(
            "bestBid", "bestAsk", "bestBidQuantity", "bestAskQuantity",
            "ownBestBidQuantity", "ownBestAskQuantity", "otherBestBidQuantity", "otherBestAskQuantity",
            "lastPrice", "lastTradeQuantity", "lastTradeAtMillis");
    private static final List<String> REFERENCE_FIELDS = List.of("referencePrice", "referenceSource", "referenceAtMillis");

    private ResidentQuoteWatch() { }

    static void deferUnwatched(JsonNode input, JsonNode previous, JsonNode facts, long last, long review) {
        long now = input.path("time").asLong();
        JsonNode wait = input.at("/engineering/deliberation/recentDecisions/0");
        if (previous == null || now < last || now >= review || !"WAIT".equals(wait.path("outcome").asText())
                || !"role.wait".equals(wait.path("tool").asText()) || wait.path("observedAt").asLong(-1) != last
                || wait.path("derivedReviewAt").asLong(-1) != review) return;
        JsonNode oldRows = previous.at("/profile/market");
        JsonNode rows = facts.at("/profile/market");
        if (!oldRows.isArray() || !rows.isArray() || oldRows.size() != rows.size()) return;
        JsonNode oldTops = previous.at("/engineering/marketWatchProductTops");
        JsonNode tops = facts.at("/engineering/marketWatchProductTops");
        if (oldRows.equals(rows) && oldTops.equals(tops)) return;

        JsonNode watch = wait.at("/ownStatement/marketWatch");
        JsonNode products = null;
        for (JsonNode objective : previous.at("/engineering/deliberation/objectives")) {
            if (objective.path("id").equals(wait.at("/ownStatement/objective"))) {
                products = objective.get("productOwnerIds");
                break;
            }
        }
        for (int i = 0; i < rows.size(); i++) {
            JsonNode before = oldRows.get(i);
            if (!(rows.get(i) instanceof ObjectNode after) || !before.path("symbol").equals(after.path("symbol"))) return;
            if (now < watch.path("untilMillis").asLong() && after.path("symbol").equals(watch.path("symbol"))
                    && matches(watch, before, after, products, oldTops, tops)) return;
        }
        // 只折叠价格、挂量、最近成交。停牌、发行人变化、本人现金、订单与持仓仍与原观察逐项比较。
        for (int i = 0; i < rows.size(); i++) {
            ObjectNode after = (ObjectNode) rows.get(i);
            JsonNode before = oldRows.get(i);
            if (after.equals(before)) continue;
            restoreFields(after, before, QUOTE_FIELDS);
            // 新形成的除息参考价是公司事件；成交生成的参考价只是同一笔公开行情的另一种表达。
            if (!"EX_DIVIDEND_REFERENCE".equals(after.path("referenceSource").asText()))
                restoreFields(after, before, REFERENCE_FIELDS);
        }
        if (facts.get("engineering") instanceof ObjectNode engineering)
            restoreFields(engineering, previous.path("engineering"), List.of("marketWatchProductTops"));
    }

    private static void restoreFields(ObjectNode after, JsonNode before, List<String> fields) {
        for (String field : fields) {
            if (before.has(field)) after.set(field, before.get(field));
            else after.remove(field);
        }
    }

    private static boolean matches(JsonNode watch, JsonNode before, JsonNode after, JsonNode products,
                                   JsonNode oldTops, JsonNode tops) {
        if (products == null || products.isEmpty()) return matchesTop(watch, before, after, null, null);
        String symbol = watch.path("symbol").asText();
        for (JsonNode product : products) {
            JsonNode oldOwn = oldTops.path(product.asText()).path(symbol);
            JsonNode own = tops.path(product.asText()).path(symbol);
            if (matchesTop(watch, before, after, oldOwn, own)) return true;
        }
        return false;
    }

    private static boolean matchesTop(JsonNode watch, JsonNode before, JsonNode after, JsonNode oldOwn, JsonNode own) {
        boolean anyPrice = !watch.has("bidAtLeast") && !watch.has("askAtMost");
        return sideMatches(before, after, oldOwn, own, watch.get("bidAtLeast"), anyPrice, true)
                || sideMatches(before, after, oldOwn, own, watch.get("askAtMost"), anyPrice, false);
    }

    private static boolean sideMatches(JsonNode before, JsonNode after, JsonNode oldProductTop, JsonNode productTop,
                                       JsonNode threshold, boolean anyPrice, boolean bid) {
        if (!anyPrice && threshold == null) return false;
        BigDecimal oldPrice = quotedPrice(before, oldProductTop, bid);
        BigDecimal newPrice = quotedPrice(after, productTop, bid);
        if (anyPrice) return oldPrice == null ? newPrice != null : newPrice == null || oldPrice.compareTo(newPrice) != 0;
        if (newPrice == null) return false;
        BigDecimal limit = new BigDecimal(threshold.asText());
        if (bid) return newPrice.compareTo(limit) >= 0 && (oldPrice == null || oldPrice.compareTo(limit) < 0);
        return newPrice.compareTo(limit) <= 0 && (oldPrice == null || oldPrice.compareTo(limit) > 0);
    }

    private static BigDecimal quotedPrice(JsonNode row, JsonNode productTop, boolean bid) {
        JsonNode price = row.get(bid ? "bestBid" : "bestAsk");
        boolean owned = productTop == null ? "0".equals(row.path(bid ? "otherBestBidQuantity" : "otherBestAskQuantity").asText())
                : productTop.path(bid ? "bid" : "ask").asBoolean();
        if (price == null || price.isNull() || owned) return null;
        return new BigDecimal(price.asText());
    }
}
