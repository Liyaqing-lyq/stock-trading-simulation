package edu.cufe.auction.web;

import edu.cufe.auction.world.IssuerResolution;
import edu.cufe.auction.world.MarketSessions;
import edu.cufe.auction.world.PendingTask;
import edu.cufe.auction.world.WorldExchange;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

/**
 * 同一证券在一个已观察交易日的分钟轴，只含已发生的日历区间。
 * @param startMillis 当天开市的世界毫秒
 * @param endMillis 当天最近已观察到的时刻，至多为当天收市时刻
 * @param interruptions 该范围内已发生的休市及停牌
 */
public record MinuteTradingDay(String startMillis, String endMillis, List<Interruption> interruptions) {
    /**
     * 已经观察到的休市或停牌区间。
     * @param startMillis 开始的世界毫秒
     * @param endMillis 截至本次观察的末端世界毫秒
     * @param status 交易日历或发行人处置的公开状态
     */
    public record Interruption(String startMillis, String endMillis, String status) { }

    /** 保留按时间升序的只读区间。 */
    public MinuteTradingDay {
        interruptions = List.copyOf(interruptions);
    }

    static Map<String,MinuteTradingDay> project(MarketHistory.Result result, boolean sessions,
                                                IssuerResolution.Status issuer, WorldExchange.State exchange) {
        if (!sessions || result.period() != MarketHistory.Period.MINUTE || exchange == null) return Map.of();
        long dayLength = MarketHistory.Period.DAY.millis();
        var days = new TreeSet<Long>();
        days.add(result.cutTimeMillis() / dayLength);
        for (var bar : result.bars()) days.add(bar.startMillis() / dayLength);
        // 被上限截断的首日可能有未返回的成交，不能将遗漏的柱表示为开市后的空白。
        if (result.truncated() && !result.bars().isEmpty()) days.remove(result.bars().get(0).startMillis() / dayLength);
        Long closedAt = exchange.closed() ? exchange.reports().values().stream()
                .filter(r -> r.accepted() && PendingTask.EXCHANGE_CLOSE_V1.equals(r.kind()))
                .map(WorldExchange.OrderReport::timeMillis).min(Long::compareTo).orElse(null) : null;
        var windows = new LinkedHashMap<String,MinuteTradingDay>();
        for (long day : days) {
            long start = day * dayLength;
            long limit = start + Math.min(dayLength - 1, result.cutTimeMillis() - start);
            var window = observed(result.symbol(), start, limit, issuer == null ? null : issuer.openedAtMillis(), closedAt);
            if (window != null) windows.put(Long.toString(day), window);
        }
        return Map.copyOf(windows);
    }

    private static MinuteTradingDay observed(String symbol, long dayStart, long limit, Long issuerAt, Long closedAt) {
        long first = -1, last = -1;
        var breaks = new ArrayList<Interruption>();
        for (long at = dayStart; ; ) {
            long next = MarketSessions.nextBoundary(at, limit);
            if (issuerAt != null && issuerAt > at) next = Math.min(next, issuerAt);
            if (closedAt != null && closedAt > at) next = Math.min(next, closedAt);
            String market = MarketSessions.status("", at, false);
            if ("OPEN".equals(market) || "LUNCH_BREAK".equals(market)) {
                if (first < 0) first = at;
                last = next;
                String status = issuerAt != null && at >= issuerAt ? IssuerResolution.HALTED
                        : closedAt != null && at >= closedAt ? "PERMANENTLY_CLOSED"
                        : MarketSessions.status(symbol, at, false);
                if (!"OPEN".equals(status) && at < next) {
                    String from = Long.toString(at);
                    if (!breaks.isEmpty()) {
                        var prior = breaks.get(breaks.size() - 1);
                        if (prior.status().equals(status) && prior.endMillis().equals(from)) {
                            from = breaks.remove(breaks.size() - 1).startMillis();
                        }
                    }
                    breaks.add(new Interruption(from, Long.toString(next), status));
                }
            }
            if (at == limit) break;
            at = next;
        }
        return first < 0 ? null : new MinuteTradingDay(Long.toString(first), Long.toString(last), breaks);
    }
}
