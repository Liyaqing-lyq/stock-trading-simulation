package edu.cufe.auction.world;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import edu.cufe.auction.model.Side;
import java.util.List;
import java.util.Map;

/** 授权股东的资产观察和已有交易工具的账户路由。授权登记与到期处分由原生账本判断。 */
final class FounderAgentTrading {
    static final String DENIED = "FOUNDER_MANDATE_DENIED";
    private static final String FIELD = "founderTradingMandate";

    private FounderAgentTrading() { }

    static void checkMetadata(String grantId, String representative) {
        if (grantId == null && representative == null) return;
        if (grantId == null || grantId.isBlank() || representative == null || representative.isBlank())
            throw new IllegalArgumentException("受托订单须同时保留有效授权号与本人标识");
    }

    static void addTools(List<String> tools, FounderTradingMandates.Grant grant, WorldExchange.State exchange) {
        if ((grant.permissions().contains(FounderTradingMandates.Permission.LIMIT_BUY)
                || grant.permissions().contains(FounderTradingMandates.Permission.LIMIT_SELL))
                && !tools.contains(PersonalMarket.SUBMIT)) tools.add(PersonalMarket.SUBMIT);
        if (grant.permissions().contains(FounderTradingMandates.Permission.CANCEL)
                && !tools.contains(PersonalMarket.CANCEL) && exchange.liveOrders().stream().anyMatch(order ->
                        order.accountId().equals(grant.accountId()) && order.symbol().equals(grant.symbol())))
            tools.add(PersonalMarket.CANCEL);
    }

    static void append(ObjectNode root, FounderTradingMandates.Grant grant, Map<String, CashLedger.CashAccount> accounts,
                       SecuritiesLedger.State ledger, WorldExchange.State exchange, long now,
                       DecisionRun run, long position) {
        String accountId = grant.accountId();
        String symbol = grant.symbol();
        var cash = accounts.get(accountId);
        if (cash == null || !cash.ownerId().equals(grant.ownerId())) return;
        var scope = root.putObject(FIELD).put("grantId", grant.grantId()).put("representativePerson", grant.personPartyId())
                .put("ownerId", grant.ownerId()).put("accountId", accountId).put("symbol", symbol)
                .put("startsAt", grant.startsAt()).put("endsAtExclusive", grant.endsAt())
                .put("contract", "这个账户属于委托机构。只按列出的证券、方向、期限代表机构决策。用 personal.order.limit 选该账户和自定价格、数量，用 personal.order.cancel 选该账户和活动委托引用；也可保持委托或等待。只使用委托机构账上的钱和可卖股份，成交遵守相同时段、价格带、本人重大未公开信息限制及撮合规则。");
        var permissions = scope.putArray("permissions");
        grant.permissions().stream().sorted().forEach(p -> permissions.add(p.name()));
        var balance = scope.putObject("balance");
        balance.put("cash", cash.cash().toPlainString()).put("availableCash", WorldExchange.freeCash(exchange, accounts, accountId).toPlainString())
                .put("frozenCash", WorldExchange.frozenCash(exchange, accountId).toPlainString());
        long quantity = 0;
        for (var lot : ledger.lots()) if (accountId.equals(lot.accountId()) && symbol.equals(lot.symbol())) {
            quantity = Math.addExact(quantity, lot.remaining());
        }
        long frozen = 0;
        for (var reservation : ledger.reservations()) if (accountId.equals(reservation.accountId()) && symbol.equals(reservation.symbol()))
            frozen = Math.addExact(frozen, reservation.quantity());
        balance.put("quantity", quantity).put("frozen", frozen)
                .put("available", SecuritiesLedger.available(ledger, accountId, symbol, SecuritiesLedger.day(now)));
        var open = scope.putArray("openOrders");
        PersonalMarket.ownOrders(exchange, accountId).forEach((ref, order) -> {
            if (order.live() && symbol.equals(order.symbol()))
                open.addObject().put("orderRef", ref).put("side", order.side().name())
                        .put("limitPrice", order.limitPrice().toPlainString()).put("remaining", order.remaining());
        });
        var deliberation = root.path("deliberation");
        if (deliberation.get("objectives") instanceof com.fasterxml.jackson.databind.node.ArrayNode objectives)
            objectives.addObject().put("id", "founder-agent:" + grant.ownerId()).put("grantId", grant.grantId())
                    .put("ownerId", grant.ownerId()).put("accountId", accountId).put("symbol", symbol)
                    .put("purpose", "依委托机构账面持股、现金需要、可见行情与已读材料，独立评估继续持有、限价报价、撤销委托或等待。")
                    .put("source", "本人的在任创始股东证券代理登记");
        for (var row : deliberation.path("recentDecisions"))
            PersonalMarket.feedback((ObjectNode) row, List.of(accountId), run, grant.personPartyId(), exchange, position);
        if (deliberation.path("lastActionResult") instanceof ObjectNode last)
            PersonalMarket.feedback(last, List.of(accountId), run, grant.personPartyId(), exchange, position);
    }

    static String observed(JsonNode observation, String person, String accountId, OpeningRegistry.PropertyOwner owner) {
        var grant = observation.path("engineering").path(FIELD);
        if (owner == null || owner.kind() != OpeningRegistry.OwnerKind.ORGANIZATION
                || !owner.ownerId().equals(grant.path("ownerId").textValue())
                || !person.equals(grant.path("representativePerson").textValue())
                || !accountId.equals(grant.path("accountId").textValue())) return null;
        return grant.path("grantId").textValue();
    }

    static boolean permitsLimit(JsonNode observation, String symbol, Side side) {
        var grant = observation.path("engineering").path(FIELD);
        return symbol.equals(grant.path("symbol").textValue()) && permission(grant, side == Side.BUY
                ? FounderTradingMandates.Permission.LIMIT_BUY : FounderTradingMandates.Permission.LIMIT_SELL);
    }

    static boolean observedCancel(JsonNode observation, String ref) {
        var grant = observation.path("engineering").path(FIELD);
        if (!permission(grant, FounderTradingMandates.Permission.CANCEL)) return false;
        for (var row : grant.path("openOrders")) if (ref.equals(row.path("orderRef").textValue())) return true;
        return false;
    }

    private static boolean permission(JsonNode grant, FounderTradingMandates.Permission permission) {
        for (var row : grant.path("permissions")) if (permission.name().equals(row.textValue())) return true;
        return false;
    }
}
