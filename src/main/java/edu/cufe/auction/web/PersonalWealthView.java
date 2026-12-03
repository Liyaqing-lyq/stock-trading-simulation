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
        var owners = new HashSet<String>();
        cut.roles().ifPresent(roles -> roles.personalProperties().values().forEach(r -> owners.add(r.ownerId())));
        if (book != null) for (var contract : book.contracts().values()) if (contract.report() != null) owners.add(contract.workerOwnerId());
        return owners;
    }

    static PersonalWealthView forPerson(WorldRuntime world, String person, long position) throws IOException {
        var cut=world.snapshot();
        boolean registered=cut.roles().map(r->r.personalProperties().get(person)).filter(r->r.position()<=position).isPresent();
        var book = cut.engineering().map(run -> run.labor()).orElse(null);
        if (!registered && (book == null || book.contracts().values().stream().noneMatch(c -> person.equals(c.workerPartyId()) && c.report() != null))) return null;
        return world.openRoleSession(person).personalWealthAt(position).filter(v -> registered || v.hasEarnedLabor()).map(PersonalWealthView::from).orElse(null);
    }

    static PersonalWealthView forOwner(WorldRuntime world, String owner, long position) throws IOException {
        boolean registered=world.snapshot().roles().stream().flatMap(r->r.personalProperties().values().stream())
                .anyMatch(r->r.ownerId().equals(owner) && r.position()<=position);
        return world.personalWealthAt(owner,position).filter(v->registered || v.hasEarnedLabor()).map(PersonalWealthView::from).orElse(null);
    }

    private static PersonalWealthView from(ValuationModel.PersonalWealth amount) {
        return new PersonalWealthView(Long.toString(amount.timeMillis()),amount.status().name(),decimal(amount.investmentNetWorth()),
                decimal(amount.laborReceivable()),decimal(amount.totalNetWorth()));
    }

    private static String decimal(BigDecimal amount) {
        return amount == null ? null : amount.toPlainString();
    }
}
