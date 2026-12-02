package edu.cufe.auction.world;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.math.RoundingMode;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;
import java.util.TreeMap;

/** 同一确认帧上，证券参与者可读的最近成交和本人或授权产品的账面持仓成本。 */
final class MarketDecisionFacts {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final long MINUTE = 60_000L;
    private static final long WINDOW = 60 * MINUTE;
    private static final int MAX_MINUTES = 12;

    private MarketDecisionFacts() { }

    /** 给同帧、具备个人或在任产品账户读权的观察补充资料；其他情况返回 null。 */
    static JsonNode project(WorldRuntime.Snapshot frozen, RoleTradingView roleView) {
        return project(frozen, roleView, false);
    }

    static JsonNode project(WorldRuntime.Snapshot frozen, RoleTradingView roleView, boolean showSaleSettlement) {
        if (frozen == null || roleView == null || frozen.roles().isEmpty() || frozen.exchange().isEmpty())
            return null;
        RoleView profile = roleView.profile();
        String person = roleView.personPartyId();
        long asOf = frozen.timeMillis();
        if (!person.equals(profile.personPartyId()) || profile.timeMillis() != asOf
                || roleView.observedAtMillis() != asOf || roleView.timeMillis() != asOf) return null;
        var access = frozen.roles().orElseThrow().access();
        var accounts = visibleAccounts(profile, access);
        var mandate = FounderTradingMandates.activeFor(access, person, asOf);
        if ((accounts.isEmpty() && mandate.isEmpty()) || profile.market().isEmpty()) return null;

        var market = new TreeMap<String, TreeMap<Long, Minute>>();
        for (var quote : profile.market()) market.put(quote.symbol(), new TreeMap<>());
        long from = Math.max(0, asOf - WINDOW);
        for (var fill : frozen.exchange().orElseThrow().trades()) {
            if (fill.timeMillis() < from || fill.timeMillis() > asOf) continue;
            var symbol = market.get(fill.symbol());
            if (symbol != null) {
                long start = fill.timeMillis() - fill.timeMillis() % MINUTE;
                symbol.computeIfAbsent(start, ignored -> new Minute()).add(fill);
            }
        }
        var result = JSON.createObjectNode();
        result.put("windowFromMillis", from).put("asOfMillis", asOf).put("maxTradedMinutesShown", MAX_MINUTES);
        var rows = result.putArray("market");
        market.forEach((symbol, minutes) -> addSymbol(rows, symbol, minutes, from, asOf));
        var principal = mandate.filter(g -> market.containsKey(g.symbol()))
                .map(g -> new Holding(g.accountId(), g.symbol())).orElse(null);
        addCosts(result.putArray("holdingCosts"), profile.holdings(), accounts, market.keySet(),
                frozen.securities().map(SecuritiesLedger.State::lots).orElse(List.of()), principal);
        if (showSaleSettlement) addPersonalSaleSettlement(result, profile, accounts, asOf);
        return result;
    }

    private static void addPersonalSaleSettlement(ObjectNode result, RoleView profile, Set<String> accounts, long asOf) {
        for (var account : profile.accounts()) {
            var wallet = account.settlement();
            if (wallet == null || account.kind() != RoleView.AccountKind.PERSONAL || !accounts.contains(account.accountId())) continue;
            var row = result.withArray("personalSaleSettlement").addObject();
            row.put("accountId", account.accountId()).put("withdrawableNow", wallet.withdrawableCash().toPlainString())
                    .put("orderFrozen", wallet.orderFrozen().toPlainString())
                    .put("unsettledSaleCash", wallet.unsettledSaleCash().toPlainString())
                    .put("additionalWithdrawableIfUnchanged", wallet.tradingAvailable().subtract(wallet.withdrawableCash()).toPlainString());
            long day = asOf / MarketSessions.DAY, weekday = day % 7;
            long next = day + (weekday < 4 ? 1 : 7 - weekday);
            if (wallet.unsettledSaleCash().signum() > 0 && next <= Long.MAX_VALUE / MarketSessions.DAY)
                row.put("saleRestrictionEndsAtMillis", next * MarketSessions.DAY);
            else row.putNull("saleRestrictionEndsAtMillis");
        }
        if (result.has("personalSaleSettlement"))
            result.put("saleSettlementTerms", "本人现金账户的未交收净卖款已计入余额。交收时点仅解除卖款限制。新增可转出金额按当前余额与买单冻结保持不变计算；后续成交、撤单或支出会改变金额。");
    }

    private static Set<String> visibleAccounts(RoleView profile, RoleAccess.State access) {
        var accounts = new HashSet<String>();
        String person = profile.personPartyId();
        for (var account : profile.accounts()) {
            String id = account.accountId();
            if (account.kind() == RoleView.AccountKind.PERSONAL
                    && RoleAccess.canReadPersonalAccount(access, person, id) == RoleAccess.Decision.ALLOW)
                accounts.add(id);
            if (account.kind() == RoleView.AccountKind.PRODUCT) {
                for (var mandate : access.mandates()) {
                    if (mandate.accountIds().contains(id) && RoleAccess.authorize(access, person,
                            RoleAccess.Action.READ_PRODUCT_ACCOUNT, RoleAccess.Target.account(
                                    mandate.organizationPartyId(), mandate.productOwnerId(), id), profile.timeMillis())
                            == RoleAccess.Decision.ALLOW) accounts.add(id);
                }
            }
        }
        return accounts;
    }

    private static final class Minute {
        WorldExchange.Trade first, last;
        BigDecimal high, low;
        BigInteger volume = BigInteger.ZERO;
        BigDecimal amount = BigDecimal.ZERO;
        long count;

        void add(WorldExchange.Trade fill) {
            if (first == null || earlier(fill, first)) first = fill;
            if (last == null || earlier(last, fill)) last = fill;
            high = high == null ? fill.price() : high.max(fill.price());
            low = low == null ? fill.price() : low.min(fill.price());
            volume = volume.add(BigInteger.valueOf(fill.quantity()));
            amount = amount.add(fill.amount());
            count++;
        }

        private static boolean earlier(WorldExchange.Trade left, WorldExchange.Trade right) {
            return left.timeMillis() < right.timeMillis()
                    || left.timeMillis() == right.timeMillis() && left.tradeId() < right.tradeId();
        }
    }

    private static void addSymbol(ArrayNode rows, String symbol, TreeMap<Long, Minute> minutes, long from, long asOf) {
        var row = rows.addObject().put("symbol", symbol);
        var shown = row.putArray("minutes");
        BigInteger volume = BigInteger.ZERO;
        long count = 0;
        int skip = minutes.size() - MAX_MINUTES;
        for (var entry : minutes.entrySet()) {
            long start = entry.getKey();
            var minute = entry.getValue();
            volume = volume.add(minute.volume);
            count += minute.count;
            if (skip-- > 0) continue;
            var bar = shown.addObject().put("startMillis", start).put("complete", start >= from && asOf - start >= MINUTE)
                    .put("open", minute.first.price().toPlainString()).put("high", minute.high.toPlainString())
                    .put("low", minute.low.toPlainString()).put("close", minute.last.price().toPlainString())
                    .put("tradeCount", minute.count).put("amount", minute.amount.toPlainString());
            putVolume(bar, minute.volume);
        }
        row.put("tradeCount", count).put("tradedMinutes", minutes.size());
        putVolume(row, volume);
    }

    private static void putVolume(ObjectNode row, BigInteger volume) {
        if (volume.bitLength() <= 63) row.put("volume", volume.longValueExact());
        else row.putNull("volume").put("volumeStatus", "OVERFLOW");
    }

    private record Holding(String account, String symbol) { }

    private static void addCosts(ArrayNode output, List<RoleView.Holding> holdings, Set<String> accounts,
                                 Set<String> symbols, List<SecuritiesLedger.Lot> lots, Holding principal) {
        var visible = new LinkedHashMap<Holding, Long>();
        holdings.stream().sorted(java.util.Comparator.comparing(RoleView.Holding::accountId)
                .thenComparing(RoleView.Holding::symbol)).forEach(holding -> {
            if (accounts.contains(holding.accountId()) && symbols.contains(holding.symbol()) && holding.quantity() > 0)
                visible.put(new Holding(holding.accountId(), holding.symbol()), holding.quantity());
        });
        var balances = new HashMap<Holding, BigInteger>();
        var costs = new HashMap<Holding, BigDecimal>();
        for (var lot : lots) {
            var key = new Holding(lot.accountId(), lot.symbol());
            if (!visible.containsKey(key) && !key.equals(principal)) continue;
            balances.merge(key, BigInteger.valueOf(lot.remaining()), BigInteger::add);
            costs.merge(key, lot.costPrice().multiply(BigDecimal.valueOf(lot.remaining())), BigDecimal::add);
        }
        if (principal != null && balances.getOrDefault(principal, BigInteger.ZERO).signum() > 0)
            visible.put(principal, balances.get(principal).longValueExact());
        visible.forEach((holding, quantity) -> {
            var row = output.addObject().put("accountId", holding.account()).put("symbol", holding.symbol());
            if (!BigInteger.valueOf(quantity).equals(balances.get(holding))) {
                row.putNull("averageCost").putNull("bookCost");
            } else {
                var cost = costs.get(holding);
                row.put("averageCost", cost.divide(BigDecimal.valueOf(quantity), 4, RoundingMode.HALF_UP).toPlainString());
                row.put("bookCost", cost.setScale(2, RoundingMode.HALF_UP).toPlainString());
            }
        });
    }
}
