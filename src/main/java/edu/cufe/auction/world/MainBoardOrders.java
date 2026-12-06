package edu.cufe.auction.world;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import edu.cufe.auction.model.Side;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** 家庭市场的主板竞价申报。九户创始股东的首发前股份与其后来竞价买入的股份分别核算。 */
final class MainBoardOrders {
    static final String LOT = "MAIN_BOARD_LOT_SIZE";
    static final String DISCLOSURE = "FOUNDER_DISCLOSURE_REQUIRED";
    static final String LIMIT = "FOUNDER_REDUCTION_LIMIT";
    static final String TITLE = "首发前股份集中竞价减持计划";
    static final String GUIDE = "主板竞价买入须100股整数倍。卖出可报整手，或一次报出全部可卖零股尾数并可附整手。";
    static final String PLAN_GUIDE = "受托首发前股份的集中竞价减持须公开预告。用platform.post发第一版正式公告，标题为“"
            + TITLE + "”，正文为JSON对象，字段grantId为本人授权号、quantity为拟减持股数、"
            + "firstDay与lastDay为起止世界日整数（开局日为0）、reason为真实原因。计划按市场价格竞价，"
            + "公开发布后的15个完整交易日经过后可开始，单次计划起止日最多跨90个模拟日。"
            + "每个连续90自然日最多减持总股本1%，活动卖单预占额度。";
    private static final ObjectMapper JSON = new ObjectMapper()
            .enable(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .enable(com.fasterxml.jackson.databind.DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY);
    record Check(String rejection, WorldExchange.FounderSale sale) { }
    private static final Check OK = new Check(null, null);
    private record Plan(String id, long quantity) { }

    private MainBoardOrders() { }

    static Check check(OpeningRegistry registry, SecuritiesLedger.State securities, WorldExchange.State exchange,
                       RoleAccess.State access, InformationModel.State information, PlatformPostModel.State platform,
                       String account, String symbol, Side side, long quantity, long now) {
        long day = SecuritiesLedger.day(now);
        if (side == Side.BUY) return quantity % 100 == 0 ? OK : new Check(LOT, null);
        long available = SecuritiesLedger.available(securities, account, symbol, day);
        long odd = quantity % 100;
        if (odd != 0 && odd != available % 100) return new Check(LOT, null);
        if (quantity > available) return OK; // 原结算器给出持仓不足回执。
        var seat = FounderTradingMandates.SEATS.stream()
                .filter(s -> s.accountId().equals(account) && s.symbol().equals(symbol)).findFirst();
        if (seat.isEmpty()) return OK;
        long opening = registry.allocations().stream().filter(a -> a.accountId().equals(account)
                && a.symbol().equals(symbol) && a.classification() == OpeningRegistry.ShareClass.FLOAT)
                .mapToLong(OpeningRegistry.ShareAllocation::quantity).sum();
        long consumed = 0, frozen = 0, recent = 0;
        Map<String, Long> byPlan = new HashMap<>();
        Map<Long, Long> attributed = new HashMap<>();
        for (var order : exchange.orders()) {
            var sale = order.founderSale();
            if (sale == null || !order.accountId().equals(account) || !order.symbol().equals(symbol)) continue;
            long filled = Math.min(order.filled(), sale.quantity());
            long reserved = order.live() ? sale.quantity() - filled : 0;
            consumed += filled;
            frozen += reserved;
            byPlan.merge(sale.planId(), filled + reserved, Math::addExact);
            if (filled > 0) attributed.put(order.orderId(), filled);
        }
        for (var trade : exchange.trades()) {
            long regulated = Math.min(trade.quantity(), attributed.getOrDefault(trade.sellOrderId(), 0L));
            if (regulated == 0) continue;
            attributed.compute(trade.sellOrderId(), (key, remaining) -> remaining - regulated);
            if (day - SecuritiesLedger.day(trade.timeMillis()) < 90) recent += regulated;
        }
        long freeFounder = opening - consumed - frozen;
        if (freeFounder < 0 || freeFounder > available)
            throw new IllegalStateException("首发前股份与可卖持仓无法核对：" + account);
        if (freeFounder == 0) return OK;
        long ceiling = registry.security(symbol).issuedShares() / 100;
        long quota = Math.max(0, ceiling - recent - frozen);
        long unregulated = available - freeFounder;
        long required = Math.max(0, quantity - unregulated);
        if (required > quota) return new Check(LIMIT, null);
        var plans = platform.posts().stream()
                .filter(p -> p.version() == 1 && p.status() == PlatformPostModel.PostStatus.PUBLISHED)
                .map(p -> plan(p, information, access, seat.get(), day))
                .filter(java.util.Objects::nonNull).toList();
        for (var plan : plans) {
            long remaining = plan.quantity() - byPlan.getOrDefault(plan.id(), 0L);
            long regulated = Math.min(Math.min(quantity, freeFounder), Math.min(quota, remaining));
            if (regulated > 0 && regulated >= required)
                return new Check(null, new WorldExchange.FounderSale(plan.id(), regulated));
        }
        if (required == 0) return OK;
        return new Check(plans.isEmpty() ? DISCLOSURE : LIMIT, null);
    }

    private static Plan plan(PlatformPostModel.Post post, InformationModel.State info, RoleAccess.State access,
                             FounderTradingMandates.Seat seat, long day) {
        var authority = FounderTradingMandates.activeFor(access, post.author(), post.publishedAt())
                .filter(g -> g.accountId().equals(seat.accountId()) && g.symbol().equals(seat.symbol())
                        && g.permissions().contains(FounderTradingMandates.Permission.LIMIT_SELL));
        if (authority.isEmpty()) return null;
        var doc = info.documents().stream().filter(d -> d.docId().equals(post.docId())).findFirst().orElseThrow();
        var version = doc.at(1);
        if (!TITLE.equals(version.title()) || doc.audience().kind() != InformationModel.AudienceKind.PUBLIC
                || !doc.publisherPartyId().equals(post.author()) || version.publishedAt() != post.publishedAt()) return null;
        JsonNode body;
        try { body = JSON.readTree(version.body()); }
        catch (java.io.IOException malformed) { return null; }
        if (body == null || !body.isObject() || body.size() != 5 || !body.path("reason").isTextual()
                || body.path("reason").textValue().isBlank() || !body.path("grantId").isTextual()) return null;
        for (String field : List.of("quantity", "firstDay", "lastDay"))
            if (!body.path(field).isIntegralNumber() || !body.path(field).canConvertToLong()) return null;
        long first = body.get("firstDay").longValue(), last = body.get("lastDay").longValue();
        long quantity = body.get("quantity").longValue();
        if (first < 0 || first > day || day > last || last - first >= 90 || quantity <= 0) return null;
        if (first < firstSaleDay(SecuritiesLedger.day(post.publishedAt()))) return null;
        return authority.get().grantId().equals(body.get("grantId").textValue())
                ? new Plan(post.docId(), quantity) : null;
    }

    static long firstSaleDay(long disclosureDay) {
        long day = disclosureDay;
        for (int sessions = 0; sessions < 16;) {
            day++;
            if (day % 7 < 5) sessions++;
        }
        return day;
    }
}
