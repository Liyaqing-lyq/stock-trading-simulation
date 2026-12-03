package edu.cufe.auction.web;

import edu.cufe.auction.world.DecisionModel;
import edu.cufe.auction.world.OpeningRegistry;
import edu.cufe.auction.world.PersonalProperty;
import edu.cufe.auction.world.RunManifest;
import edu.cufe.auction.world.WorldExchange;
import edu.cufe.auction.world.WorldRuntime;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/** 从当前世界确认帧生成课程竞赛报表。所有查询在宿主 writer 上完成。 */
final class CourseCompetition {
    private CourseCompetition() {}

    record Entry(String owner, String name, BigDecimal gain, BigDecimal drawdown, BigDecimal sharpe,
                 BigDecimal volume, boolean ai) {}
    record Row(String category, Integer rank, String owner, String name, String value) {}
    record View(String runId, String position, String timeMillis, boolean available, boolean performanceAvailable,
                List<Row> rows) {}

    record Export(String runId, String position, List<String> columns, List<List<String>> rows) {}

    /** 宿主单写线程保留最近展示的四份不可变撮合状态，供三个 CSV 使用。 */
    static final class DisplayedCuts {
        private record Key(String runId, long position) {}
        private final LinkedHashMap<Key, WorldExchange.State> books = new LinkedHashMap<>();

        void remember(String runId, long position, WorldExchange.State exchange) {
            var key = new Key(runId, position);
            books.remove(key);
            books.put(key, exchange);
            if (books.size() > 4) books.remove(books.keySet().iterator().next());
        }

        WorldExchange.State find(String runId, long position) {
            return books.get(new Key(runId, position));
        }
    }

    static Export export(WorldRuntime world, String table) {
        return export(world, table, null);
    }

    static Export export(WorldRuntime world, String table, Long position) {
        var latest = world.snapshot();
        var cut = position == null || position == latest.position() ? latest : world.historyFrame(position).snapshot();
        return export(world.profile().manifest().runId(), cut.position(), cut.exchange().orElseThrow(), table);
    }

    static Export export(String runId, long position, WorldExchange.State exchange, String table) {
        List<List<String>> rows = new ArrayList<>();
        List<String> columns;
        switch (table) {
            case "orders" -> {
                columns = List.of("订单号","委托任务","账户","标的","方向","类型","限价","数量","已成交","状态","受理毫秒");
                for (var o : exchange.orders()) rows.add(List.of(Long.toString(o.orderId()),o.taskId(),o.accountId(),
                        o.symbol(),o.side().name(),o.type().name(),o.limitPrice()==null ? "" : o.limitPrice().toPlainString(),
                        Long.toString(o.quantity()),Long.toString(o.filled()),o.status().name(),Long.toString(o.acceptedAtMillis())));
            }
            case "trades" -> {
                columns = List.of("成交号","标的","成交价","股数","成交额","买方订单","卖方订单","买方账户","卖方账户","成交毫秒");
                for (var t : exchange.trades()) rows.add(List.of(Long.toString(t.tradeId()),t.symbol(),t.price().toPlainString(),
                        Long.toString(t.quantity()), t.price().multiply(BigDecimal.valueOf(t.quantity())).toPlainString(),
                        Long.toString(t.buyOrderId()),Long.toString(t.sellOrderId()),t.buyAccountId(),t.sellAccountId(),Long.toString(t.timeMillis())));
            }
            case "receipts" -> {
                columns = List.of("任务","命令","类别","受理","原因","订单号","成交号","已撤订单","世界毫秒","确认帧");
                for (var r : exchange.reports().values()) rows.add(List.of(r.taskId(), r.commandId(), r.kind(),
                        Boolean.toString(r.accepted()),r.reason()==null ? "" : r.reason(),r.orderId()==null ? "" : r.orderId().toString(),
                        r.tradeIds().toString(),r.cancelledOrderIds().toString(),Long.toString(r.timeMillis()),Long.toString(r.position())));
            }
            default -> throw new IllegalArgumentException("未知课程报表");
        }
        return new Export(runId,Long.toString(position),columns,rows);
    }

    static View read(WorldRuntime world) {
        return read(world, world.snapshot());
    }

    static View read(WorldRuntime world, WorldRuntime.Snapshot snapshot) {
        var manifest = world.profile().manifest();
        boolean available = manifest.hasDividend() && snapshot.exchange().isPresent();
        boolean performanceAvailable = available && (RunManifest.usesCurrentTenCompany(manifest.policyRunId())
                || snapshot.position() <= WorldWebHost.MAX_PERFORMANCE_FRAMES);
        List<Row> rows = new ArrayList<>();
        if (available) {
            var registry = PersonalProperty.at(world.openingRegistry().orElseThrow(), snapshot.roles().orElse(null));
            Map<String, String> names = new HashMap<>();
            registry.parties().forEach(p -> names.put(p.partyId(), WorldOverviewView.displayName(p.partyId(), p.name())));
            var returns = performanceAvailable ? world.openingReturns() : Map.<String, WorldRuntime.OpeningReturn>of();
            Map<String, BigDecimal> volume = new HashMap<>();
            for (var trade : snapshot.exchange().orElseThrow().trades()) {
                for (String account : List.of(trade.buyAccountId(), trade.sellAccountId())) {
                    volume.merge(snapshot.accounts().get(account).ownerId(), BigDecimal.valueOf(trade.quantity()), BigDecimal::add);
                }
            }
            Set<String> holders = new HashSet<>();
            snapshot.accounts().values().forEach(a -> holders.add(a.ownerId()));
            Set<String> ai = new HashSet<>();
            if (world.branchOrigin().isEmpty()) {
                snapshot.decisions().filter(run -> run.state().config().live()).ifPresent(run -> run.state().decisions().forEach(d -> {
                    if (d.attempts().stream().anyMatch(a -> DecisionModel.PROVIDER_DEEPSEEK_HTTP.equals(a.usageSource())
                            && (a.outcome() == DecisionModel.Outcome.WAIT || a.outcome() == DecisionModel.Outcome.INTENT))) {
                        ai.add(d.personPartyId());
                    }
                }));
            }
            List<Entry> entries = new ArrayList<>();
            for (var owner : registry.owners()) {
                if (!holders.contains(owner.ownerId()) || (owner.kind() != OpeningRegistry.OwnerKind.PERSON
                        && owner.kind() != OpeningRegistry.OwnerKind.PRODUCT)) continue;
                var result = returns.get(owner.ownerId());
                var period = result == null ? null : result.value();
                String name = owner.partyId() == null ? owner.ownerId() : names.getOrDefault(owner.partyId(), owner.ownerId());
                entries.add(new Entry(owner.ownerId(), name, result == null ? null : result.competitionReturn(),
                        period == null ? null : period.maxDrawdown(), result == null ? null : result.dailySharpe(),
                        volume.getOrDefault(owner.ownerId(), BigDecimal.ZERO), ai.contains(owner.partyId())));
            }
            rows = standings(entries);
        }
        return new View(manifest.runId(), Long.toString(snapshot.position()), Long.toString(snapshot.timeMillis()),
                available, performanceAvailable, rows);
    }

    static List<Row> standings(List<Entry> entries) {
        List<Row> rows = new ArrayList<>();
        rank(rows, "收益率", entries, Entry::gain, Comparator.reverseOrder());
        rank(rows, "夏普比率", entries, Entry::sharpe, Comparator.reverseOrder());
        rank(rows, "最大回撤", entries, Entry::drawdown, Comparator.naturalOrder());
        rank(rows, "成交股数", entries, Entry::volume, Comparator.reverseOrder());
        rank(rows, "AI 个人收益率", entries.stream().filter(Entry::ai).toList(), Entry::gain, Comparator.reverseOrder());
        return List.copyOf(rows);
    }

    private static void rank(List<Row> out, String category, List<Entry> entries,
                             Function<Entry, BigDecimal> metric, Comparator<BigDecimal> order) {
        var sorted = entries.stream().sorted(Comparator.comparing(metric, Comparator.nullsLast(order))
                .thenComparing(Entry::owner)).toList();
        BigDecimal previous = null;
        int place = 0;
        for (int i = 0; i < sorted.size(); i++) {
            Entry entry = sorted.get(i);
            BigDecimal value = metric.apply(entry);
            if (value != null && (previous == null || value.compareTo(previous) != 0)) place = i + 1;
            out.add(new Row(category, value == null ? null : place, entry.owner(), entry.name(),
                    value == null ? null : value.stripTrailingZeros().toPlainString()));
            previous = value;
        }
    }
}
