package edu.cufe.auction.web;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

import edu.cufe.auction.model.Side;

import edu.cufe.auction.world.RoleView;
import edu.cufe.auction.world.WorldExchange;
import edu.cufe.auction.world.WorldRuntime;

/**
 * 真实成交 OHLC 聚合（只读、纯函数）。
 *
 * <p>输入是当前已确认 {@link WorldExchange.Trade} 链与同一快照的截止时点；输出只包含真正有成交的桶。
 * 桶边界从模拟时点 0 起算，不是现实交易日历。金额使用 {@link BigDecimal} 精确累加，数量使用
 * {@code long} 并检测溢出；不补价、不枚举空桶、不把参考估值当成交。</p>
 *
 * <p>同一桶内按 {@code timeMillis}、再按 {@code tradeId} 升序确定 open/close；同刻成交号顺序即成交链顺序。
 * 不修改调用方传入的列表。</p>
 */
public final class MarketHistory {

    /** 将已授权证券的同帧成交聚合为公开行情，内部成交编号及交易账户不出现在响应中。 */
    static Map<String,Object> personalBars(WorldRuntime.Snapshot snapshot, RoleView view, String symbol, String periodText,
                                           boolean sessions) {
        var quote = view.market().stream().filter(m -> m.symbol().equals(symbol)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("当前个人行情中没有该证券"));
        Period period = Period.fromId(periodText);
        var result = aggregate(snapshot.exchange().map(WorldExchange.State::trades).orElse(List.of()),
                symbol, period, view.timeMillis(), snapshot.position());
        var bars = new ArrayList<Map<String,Object>>();
        for (var bar : result.bars()) {
            var row = new LinkedHashMap<String,Object>();
            row.put("startMillis", Long.toString(bar.startMillis()));
            row.put("endMillis", bar.endMillis() == null ? null : Long.toString(bar.endMillis()));
            row.put("complete", bar.complete());
            row.put("open", bar.open().toPlainString());
            row.put("high", bar.high().toPlainString());
            row.put("low", bar.low().toPlainString());
            row.put("close", bar.close().toPlainString());
            row.put("volume", bar.volume() == null ? null : Long.toString(bar.volume()));
            row.put("volumeStatus", bar.volumeStatus());
            row.put("amount", bar.amount().toPlainString());
            bars.add(row);
        }
        Map<String,Object> response = new LinkedHashMap<>(Map.of("selectedSymbol", symbol, "period", period.id(),
                "timeMillis", Long.toString(view.timeMillis()), "available", snapshot.exchange().isPresent(),
                "totalBars", Long.toString(result.totalBars()), "bars", bars, "orderBook", publicDepth(snapshot, symbol)));
        var days = MinuteTradingDay.project(result, sessions, quote.issuerResolution(), snapshot.exchange().orElse(null));
        if (!days.isEmpty()) response.put("minuteTradingDays", days);
        return response;
    }

    static List<Map<String,String>> publicDepth(WorldRuntime.Snapshot snapshot, String symbol) {
        var bids = new TreeMap<BigDecimal,BigInteger>(Comparator.reverseOrder());
        var asks = new TreeMap<BigDecimal,BigInteger>();
        var orders = snapshot.exchange().map(WorldExchange.State::orders).orElse(List.of());
        for (var order : orders) {
            if (order.live() && order.limitPrice() != null && order.symbol().equals(symbol)) {
                var levels = order.side() == Side.BUY ? bids : asks;
                levels.merge(order.limitPrice(), BigInteger.valueOf(order.remaining()), BigInteger::add);
            }
        }
        var book = new ArrayList<Map<String,String>>();
        for (var side : List.of(Side.BUY, Side.SELL)) {
            var levels = side == Side.BUY ? bids : asks;
            levels.entrySet().stream().limit(5).forEach(e -> book.add(Map.of(
                    "side",side.name(),"price",e.getKey().toPlainString(),"quantity",e.getValue().toString())));
        }
        return book;
    }

    /**
     * 确认帧最终有效的最优报价。空侧为 null。
     * @param position 确认帧号
     * @param timeMillis 执行世界毫秒
     * @param bid 最高买价（元），或 null
     * @param ask 最低卖价（元），或 null
     */
    public record QuoteChange(String position, String timeMillis, String bid, String ask) {}

    record QuoteHistory(List<QuoteChange> changes, boolean complete, boolean truncated) {}
    private record LevelChange(WorldExchange.OrderReport report, WorldExchange.Order order, int difference) {}

    /** 从本证券实际入簿和退出的回执还原报价；部分成交或同价换单只在最优价变动时可见。 */
    static QuoteHistory quoteHistory(WorldExchange.State exchange, String symbol) {
        if (exchange == null || symbol == null) return new QuoteHistory(List.of(), true, false);
        // 成交链按成交号排序。被动方最终全部成交时，最后一笔成交所在的帧为离簿时刻。
        var lastFill = new HashMap<Long, Long>();
        for (var trade : exchange.trades()) {
            if (symbol.equals(trade.symbol())) {
                lastFill.put(trade.buyOrderId(), trade.tradeId());
                lastFill.put(trade.sellOrderId(), trade.tradeId());
            }
        }
        var fills = new HashMap<Long, WorldExchange.OrderReport>();
        var cancels = new HashMap<Long, WorldExchange.OrderReport>();
        for (var report : exchange.reports().values()) {
            if (!report.accepted()) continue;
            for (long tradeId : report.tradeIds()) fills.put(tradeId, report);
            for (long orderId : report.cancelledOrderIds()) cancels.put(orderId, report);
        }
        var levels = new ArrayList<LevelChange>();
        for (var order : exchange.orders()) {
            if (!symbol.equals(order.symbol()) || order.limitPrice() == null) continue;
            var start = exchange.reports().get(order.taskId());
            if (start == null || !Objects.equals(start.orderId(), order.orderId())) {
                return new QuoteHistory(List.of(), false, false);
            }
            if (!WorldExchange.REASON_ACCEPTED.equals(start.reason())
                    && !WorldExchange.REASON_PARTIALLY_FILLED.equals(start.reason())) continue;
            levels.add(new LevelChange(start, order, 1));
            if (order.live()) continue;
            var end = order.status() == WorldExchange.OrderStatus.FILLED
                    ? fills.get(lastFill.get(order.orderId())) : cancels.get(order.orderId());
            // 旧任期结束、银行处置、除息超带等专用事件可能只记在原卷，并未记入订单回执。
            if (end == null) return new QuoteHistory(List.of(), false, false);
            levels.add(new LevelChange(end, order, -1));
        }
        levels.sort(Comparator.comparingLong(c -> c.report().position()));
        var bids = new TreeMap<BigDecimal, Integer>(Comparator.reverseOrder());
        var asks = new TreeMap<BigDecimal, Integer>();
        var result = new ArrayDeque<QuoteChange>();
        boolean truncated = false;
        String previousBid = null, previousAsk = null;
        for (int i = 0; i < levels.size();) {
            var frame = levels.get(i).report();
            do {
                var level = levels.get(i++);
                var book = level.order().side() == Side.BUY ? bids : asks;
                BigDecimal price = level.order().limitPrice();
                if (book.merge(price, level.difference(), Integer::sum) == 0) book.remove(price);
            } while (i < levels.size() && levels.get(i).report().position() == frame.position());
            String bid = bids.isEmpty() ? null : bids.firstKey().toPlainString();
            String ask = asks.isEmpty() ? null : asks.firstKey().toPlainString();
            if (!Objects.equals(previousBid, bid) || !Objects.equals(previousAsk, ask)) {
                if (result.size() == MAX_BARS) {
                    result.removeFirst();
                    truncated = true;
                }
                result.addLast(new QuoteChange(Long.toString(frame.position()), Long.toString(frame.timeMillis()), bid, ask));
                previousBid = bid;
                previousAsk = ask;
            }
        }
        return new QuoteHistory(List.copyOf(result), true, truncated);
    }

    /** 单次响应最多保留的 bar 数。 */
    public static final int MAX_BARS = 500;

    private MarketHistory() {
    }

    /** 聚合周期；毫秒值从模拟时点 0 起算。 */
    public enum Period {
        /** 一分钟。 */
        MINUTE("minute", 60_000L),
        /** 一个模拟日（86400000ms，不是现实交易日历）。 */
        DAY("day", 86_400_000L),
        /** 一个模拟周（604800000ms，不是现实交易周历）。 */
        WEEK("week", 604_800_000L);

        private final String id;
        private final long millis;

        Period(String id, long millis) {
            this.id = id;
            this.millis = millis;
        }

        /** @return 协议标识 */
        public String id() {
            return id;
        }

        /** @return 周期毫秒 */
        public long millis() {
            return millis;
        }

        /**
         * 解析协议标识。
         *
         * @param text 协议标识
         * @return 周期
         * @throws IllegalArgumentException 不是 minute/day/week
         */
        public static Period fromId(String text) {
            for (Period period : values()) {
                if (period.id.equals(text)) {
                    return period;
                }
            }
            throw new IllegalArgumentException("周期必须是 minute/day/week");
        }
    }

    /**
     * 一根有成交的 OHLC 柱。
     *
     * @param startMillis       桶起点（含）
     * @param endMillis         桶终点（不含）；溢出 long 时为 null
     * @param complete          是否在截止前已结束
     * @param firstTradeId      桶内首笔成交号（按时间、成交号排序）
     * @param lastTradeId       桶内末笔成交号
     * @param count             成交笔数
     * @param open              首笔成交价
     * @param high              最高成交价
     * @param low               最低成交价
     * @param close             末笔成交价
     * @param volume            数量合计；溢出时为 null
     * @param volumeStatus      OK / OVERFLOW
     * @param amount            金额合计（价格×数量，精确到分累加）
     */
    public record Bar(long startMillis, Long endMillis, boolean complete, long firstTradeId,
                      long lastTradeId, long count, BigDecimal open, BigDecimal high,
                      BigDecimal low, BigDecimal close, Long volume, String volumeStatus,
                      BigDecimal amount) {

        /** 冻结并校验柱。 */
        public Bar {
            if (startMillis < 0) {
                throw new IllegalArgumentException("桶起点不能为负");
            }
            if (endMillis != null && endMillis <= startMillis) {
                throw new IllegalArgumentException("桶终点必须晚于起点");
            }
            if (count <= 0) {
                throw new IllegalArgumentException("桶内成交数必须为正");
            }
            Objects.requireNonNull(open, "open");
            Objects.requireNonNull(high, "high");
            Objects.requireNonNull(low, "low");
            Objects.requireNonNull(close, "close");
            Objects.requireNonNull(volumeStatus, "volumeStatus");
            Objects.requireNonNull(amount, "amount");
            if (!"OK".equals(volumeStatus) && !"OVERFLOW".equals(volumeStatus)) {
                throw new IllegalArgumentException("成交量状态非法");
            }
            if ("OVERFLOW".equals(volumeStatus) != (volume == null)) {
                throw new IllegalArgumentException("成交量与状态不一致");
            }
        }
    }

    /**
     * 相邻保留柱之间的空桶区间。
     *
     * @param fromMillis   前一根柱的 endExclusive
     * @param toMillis     后一根柱的 start
     * @param missingBars  中间缺失的桶数
     */
    public record Gap(long fromMillis, long toMillis, long missingBars) {
        /** 校验区间。 */
        public Gap {
            if (fromMillis < 0 || toMillis <= fromMillis || missingBars <= 0) {
                throw new IllegalArgumentException("空档区间非法");
            }
        }
    }

    /**
     * 聚合结果。
     *
     * @param symbol        证券
     * @param period        周期
     * @param cutTimeMillis 截止时点
     * @param cutPosition   截止确认位置
     * @param bars          最近最多 500 根有成交柱（升序）
     * @param gaps          相邻保留柱之间的空档
     * @param truncated     是否因 500 上限裁剪
     * @param totalBars     裁剪前有成交桶总数
     */
    public record Result(String symbol, Period period, long cutTimeMillis, long cutPosition,
                         List<Bar> bars, List<Gap> gaps, boolean truncated, long totalBars) {

        /** 冻结集合。 */
        public Result {
            Objects.requireNonNull(symbol, "symbol");
            Objects.requireNonNull(period, "period");
            bars = List.copyOf(bars);
            gaps = List.copyOf(gaps);
            if (totalBars < bars.size()) {
                throw new IllegalArgumentException("桶总数不能小于返回数");
            }
        }
    }

    /**
     * 按证券、周期、截止时点聚合真实成交。
     *
     * @param trades        真实成交链（不要求有序，不会被修改）
     * @param symbol        证券代码
     * @param period        聚合周期
     * @param cutTimeMillis 截止模拟毫秒（含）；晚于它的成交不进入结果
     * @param cutPosition   截止确认位置（仅回填结果）
     * @return 聚合结果
     */
    public static Result aggregate(List<WorldExchange.Trade> trades, String symbol, Period period,
                                   long cutTimeMillis, long cutPosition) {
        Objects.requireNonNull(trades, "trades");
        Objects.requireNonNull(symbol, "symbol");
        Objects.requireNonNull(period, "period");
        if (symbol.isBlank()) {
            throw new IllegalArgumentException("证券代码不能为空");
        }
        if (cutTimeMillis < 0 || cutPosition < 0) {
            throw new IllegalArgumentException("截止时点或位置不能为负");
        }
        List<WorldExchange.Trade> selected = new ArrayList<>();
        for (WorldExchange.Trade trade : trades) {
            Objects.requireNonNull(trade, "trade");
            if (symbol.equals(trade.symbol()) && trade.timeMillis() <= cutTimeMillis) {
                selected.add(trade);
            }
        }
        selected.sort(Comparator.comparingLong(WorldExchange.Trade::timeMillis)
                .thenComparingLong(WorldExchange.Trade::tradeId));

        List<Bar> all = new ArrayList<>();
        Bucket bucket = null;
        for (WorldExchange.Trade trade : selected) {
            long start = Math.floorDiv(trade.timeMillis(), period.millis()) * period.millis();
            if (bucket == null || bucket.start != start) {
                if (bucket != null) {
                    all.add(bucket.toBar(period, cutTimeMillis));
                }
                bucket = new Bucket(start, trade);
            } else {
                bucket.add(trade);
            }
        }
        if (bucket != null) {
            all.add(bucket.toBar(period, cutTimeMillis));
        }

        long total = all.size();
        int from = Math.max(0, all.size() - MAX_BARS);
        List<Bar> bars = List.copyOf(all.subList(from, all.size()));
        List<Gap> gaps = new ArrayList<>();
        for (int index = 1; index < bars.size(); index++) {
            Bar previous = bars.get(index - 1);
            Bar next = bars.get(index);
            if (previous.endMillis() == null) {
                continue;
            }
            long missing = (next.startMillis() - previous.endMillis()) / period.millis();
            if (missing > 0) {
                gaps.add(new Gap(previous.endMillis(), next.startMillis(), missing));
            }
        }
        return new Result(symbol, period, cutTimeMillis, cutPosition, bars, gaps,
                total > MAX_BARS, total);
    }

    /** 聚合中的可变桶；只在方法内使用。 */
    private static final class Bucket {
        private final long start;
        private final long firstTradeId;
        private final BigDecimal open;
        private BigDecimal high;
        private BigDecimal low;
        private BigDecimal close;
        private long lastTradeId;
        private long count;
        private Long volume;
        private String volumeStatus = "OK";
        private BigDecimal amount = BigDecimal.ZERO.setScale(2);

        Bucket(long start, WorldExchange.Trade first) {
            this.start = start;
            this.firstTradeId = first.tradeId();
            this.lastTradeId = first.tradeId();
            this.open = first.price();
            this.high = first.price();
            this.low = first.price();
            this.close = first.price();
            this.count = 1L;
            this.volume = first.quantity();
            this.amount = first.amount();
        }

        void add(WorldExchange.Trade trade) {
            close = trade.price();
            lastTradeId = trade.tradeId();
            count += 1L;
            if (trade.price().compareTo(high) > 0) {
                high = trade.price();
            }
            if (trade.price().compareTo(low) < 0) {
                low = trade.price();
            }
            if (volume != null) {
                try {
                    volume = Math.addExact(volume, trade.quantity());
                } catch (ArithmeticException overflow) {
                    volume = null;
                    volumeStatus = "OVERFLOW";
                }
            }
            amount = amount.add(trade.amount());
        }

        Bar toBar(Period period, long cutTimeMillis) {
            Long end = start > Long.MAX_VALUE - period.millis()
                    ? null : start + period.millis();
            boolean complete = end != null && end <= cutTimeMillis;
            return new Bar(start, end, complete, firstTradeId, lastTradeId, count, open,
                    high, low, close, volume, volumeStatus, amount);
        }
    }
}
