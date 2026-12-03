package edu.cufe.auction.world;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** 三家制造运营户单独登记的具名分包授权。各户资金仍属于原财产主体。 */
public final class OpsLaborMandates {
    private OpsLaborMandates() { }

    /** 本授权唯一允许的业务。 */
    public static final String PERMISSION = "SUBCONTRACT_LABOR";
    /** 已有制造运营户与自己的现金账户，按网页顺序展示。 */
    public static final List<String> OWNERS = List.of("mfg-tech-ops", "mfg-struct-ops", "mfg-versa-ops");

    /** @param ownerId 申请作为分包委托方的财产主体
     * @return 是否属于三家原运营户 */
    public static boolean authorizedOwner(String ownerId) { return ownerId != null && OWNERS.contains(ownerId); }

    /** @param ownerId 原运营户标识
     * @return 开局冻结的现金账户标识 */
    public static String accountId(String ownerId) {
        if (!authorizedOwner(ownerId)) throw new IllegalArgumentException("未知制造运营户");
        return ownerId.toUpperCase(java.util.Locale.ROOT);
    }

    /** 一户授予一人的分包权限及全期预算，生效含起点、到期和撤销不含终点。
     * @param grantId 本次授权标识
     * @param ownerId 委托运营户
     * @param personPartyId 实际代表人
     * @param startsAt 生效世界毫秒
     * @param endsAt 截止世界毫秒
     * @param budget 全期自有资金支出上限
     * @param revokedAt 撤权时点，尚未撤销时为空 */
    public record Grant(String grantId, String ownerId, String personPartyId, long startsAt,
                        long endsAt, BigDecimal budget, Long revokedAt) {
        /** 核实逐户登记身份、金额和时段。 */
        public Grant {
            if (grantId == null || grantId.isBlank() || !authorizedOwner(ownerId) || personPartyId == null
                    || personPartyId.isBlank() || "research-system".equals(personPartyId))
                throw new IllegalArgumentException("运营户、受托人或授权编号无效");
            if (startsAt < 0 || endsAt <= startsAt || revokedAt != null && (revokedAt < 0 || revokedAt >= endsAt))
                throw new IllegalArgumentException("运营户授权期限无效");
            if (budget == null || budget.signum() <= 0) throw new IllegalArgumentException("分包额度须为正");
            try { budget = budget.setScale(2, RoundingMode.UNNECESSARY); }
            catch (ArithmeticException invalid) { throw new IllegalArgumentException("分包额度最多两位小数", invalid); }
        }

        long until() { return revokedAt == null ? endsAt : revokedAt; }

        /** @param now 查询时点
         * @return 此人此时是否能以这份授权新作承诺 */
        public boolean activeAt(long now) { return startsAt <= now && now < until(); }
    }

    /** @param mandates 当前确认的逐户授权
     * @param ownerId 所查运营户
     * @param now 世界毫秒
     * @return 在该时点有效的授权 */
    public static Optional<Grant> active(Map<String, Grant> mandates, String ownerId, long now) {
        return mandates.values().stream().filter(g -> g.ownerId().equals(ownerId) && g.activeAt(now)).findFirst();
    }

    static Grant register(OpeningRegistry registry, Map<String, CashLedger.CashAccount> accounts,
                          Map<String, Grant> previous, Grant grant, long now) {
        var account = accounts.get(accountId(grant.ownerId()));
        if (registry.owner(grant.ownerId()) == null || account == null || !grant.ownerId().equals(account.ownerId())
                || registry.parties().stream().noneMatch(p -> p.kind() == OpeningRegistry.PartyKind.PERSON
                    && p.partyId().equals(grant.personPartyId())))
            throw new IllegalArgumentException("原运营户现金账户或具名自然人不存在");
        if (grant.startsAt() < now || grant.revokedAt() != null)
            throw new IllegalArgumentException("不能倒签或登记已撤销的授权");
        if (previous.containsKey(grant.grantId()) || previous.values().stream().anyMatch(g -> g.ownerId().equals(grant.ownerId())
                && Math.max(g.startsAt(), grant.startsAt()) < Math.min(g.until(), grant.endsAt())))
            throw new IllegalStateException("该运营户已有重叠期限或该编号已经登记");
        return grant;
    }

    static Grant revoke(Map<String, Grant> previous, String ownerId, String grantId, long now) {
        var grant = previous.get(grantId);
        if (grant == null || !grant.ownerId().equals(ownerId)) throw new IllegalArgumentException("该运营户无此授权");
        if (grant.revokedAt() != null || now >= grant.endsAt()) throw new IllegalStateException("授权已撤销或届满");
        return new Grant(grantId, ownerId, grant.personPartyId(), grant.startsAt(), grant.endsAt(), grant.budget(), now);
    }
}
