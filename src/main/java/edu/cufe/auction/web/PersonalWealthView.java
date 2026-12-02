package edu.cufe.auction.web;

import edu.cufe.auction.world.ValuationModel;
import edu.cufe.auction.world.WorldRuntime;
import java.io.IOException;
import java.math.BigDecimal;
import java.util.HashSet;
import java.util.Set;

/**
 * 自然人财产的网页读表。金额保留精确十进制。
 * @param timeMillis 模拟截止时点
 * @param status 估值完整性
 * @param investmentNetWorth 投资账户净资产
 * @param laborReceivable 已交付且未实付的具名劳务报酬
 * @param totalNetWorth 截止时点个人总财产，缺价时为空
 */
public record PersonalWealthView(String timeMillis, String status, String investmentNetWorth,
                                 String laborReceivable, String totalNetWorth) {
    static Set<String> owners(WorldRuntime.Snapshot cut) {
        var book = cut.engineering().map(run -> run.labor()).orElse(null);
        if (book == null) return Set.of();
        var owners = new HashSet<String>();
        for (var contract : book.contracts().values()) if (contract.report() != null) owners.add(contract.workerOwnerId());
        return owners;
    }

    static PersonalWealthView forPerson(WorldRuntime world, String person, long position) throws IOException {
        var book = world.snapshot().engineering().map(run -> run.labor()).orElse(null);
        if (book == null || book.contracts().values().stream().noneMatch(c -> person.equals(c.workerPartyId()) && c.report() != null)) return null;
        return world.openRoleSession(person).personalWealthAt(position).filter(ValuationModel.PersonalWealth::hasEarnedLabor).map(PersonalWealthView::from).orElse(null);
    }

    static PersonalWealthView forOwner(WorldRuntime world, String owner, long position) throws IOException {
        return world.personalWealthAt(owner,position).filter(ValuationModel.PersonalWealth::hasEarnedLabor).map(PersonalWealthView::from).orElse(null);
    }

    private static PersonalWealthView from(ValuationModel.PersonalWealth amount) {
        return new PersonalWealthView(Long.toString(amount.timeMillis()),amount.status().name(),decimal(amount.investmentNetWorth()),
                decimal(amount.laborReceivable()),decimal(amount.totalNetWorth()));
    }

    private static String decimal(BigDecimal amount) {
        return amount == null ? null : amount.toPlainString();
    }
}
