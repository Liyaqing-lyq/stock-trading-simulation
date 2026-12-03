package edu.cufe.auction.world;

import edu.cufe.auction.model.Side;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;

/** 十公司开局中九个外部创始股东的具名证券代理登记与权限判定。 */
public final class FounderTradingMandates {
    private FounderTradingMandates() { }

    /**
     * 从开局股东、证券账户和标的核对的席位，以及本轮指定的登记人选。
     * @param ownerId 原财产主体
     * @param accountId 该主体的证券账户
     * @param symbol 原分配的流通股标的
     * @param personPartyId 本轮拟登记的既有人物
     */
    public record Seat(String ownerId, String accountId, String symbol, String personPartyId) { }

    /** 九份各自独立的委托候选；登记前均没有执行权限。 */
    public static final List<Seat> SEATS = List.of(
            new Seat("aged-founder", "AGED-FOUNDER", "AGED", "digital-company-director-5"),
            new Seat("digital-founder", "DIGITAL-FOUNDER", "DIGITAL", "hydro-director-5"),
            new Seat("hydro-founder", "HY-FOUNDER", "HY1", "mfgstruct-d5"),
            new Seat("mfg-struct-founder", "MFG-STRUCT-FOUNDER-SEC", "MS1", "mfgtech-d5"),
            new Seat("mfg-tech-founder", "MFG-TECH-FOUNDER-SEC", "MT1", "mfgversa-d5"),
            new Seat("mfg-versa-founder", "MFG-VERSA-FOUNDER-SEC", "MV1", "judy"),
            new Seat("pharma-founder", "PHARMA-FOUNDER-SEC", "PH1", "resource-director-5"),
            new Seat("resource-founder", "RES-FOUNDER", "RESOURCE", "aged-company-director-5"),
            new Seat("bank-founder", "BANK-FOUNDER-SEC", "BNK1", "mfgstruct-d4"));

    /** 授予具名人物的单户、单证券操作。 */
    public enum Permission {
        /** 提交限价买单。 */ LIMIT_BUY,
        /** 提交限价卖单。 */ LIMIT_SELL,
        /** 撤销该户该证券的有效委托。 */ CANCEL
    }

    /**
     * 一笔授权原件，时段包含 startsAt 且排除 endsAt，撤权时刻起立即失效。
     * @param grantId 整个运行中唯一的授权标识
     * @param ownerId 委托方财产主体
     * @param accountId 唯一可操作的账户
     * @param symbol 唯一可操作的证券
     * @param personPartyId 实际受托的自然人
     * @param permissions 逐项授予的动作
     * @param startsAt 生效世界毫秒
     * @param endsAt 届满世界毫秒
     * @param revokedAt 实际撤权世界毫秒，未撤权时为空
     */
    public record Grant(String grantId, String ownerId, String accountId, String symbol, String personPartyId,
                        List<Permission> permissions, long startsAt, long endsAt, Long revokedAt) {
        /** 核实标识、单一账户证券范围、动作类型与时段。 */
        public Grant {
            if (grantId == null || grantId.isBlank() || personPartyId == null || personPartyId.isBlank()
                    || "research-system".equals(personPartyId))
                throw new IllegalArgumentException("代理须有唯一登记标识和具名自然人");
            if (SEATS.stream().noneMatch(s -> s.ownerId().equals(ownerId) && s.accountId().equals(accountId)
                    && s.symbol().equals(symbol)))
                throw new IllegalArgumentException("该股东、证券账户与标的不在外部创始户范围");
            if (startsAt < 0 || endsAt <= startsAt || revokedAt != null && (revokedAt < 0 || revokedAt >= endsAt))
                throw new IllegalArgumentException("创始股东代理期限无效");
            if (permissions == null || permissions.isEmpty() || permissions.stream().anyMatch(p -> p == null)
                    || new HashSet<>(permissions).size() != permissions.size())
                throw new IllegalArgumentException("代理须逐项登记不重复的权限");
            permissions = permissions.stream().sorted().toList();
        }

        /**
         * 判断该笔授权在指定世界时刻是否有效。
         * @param now 世界毫秒
         * @return 有效时为真
         */
        public boolean activeAt(long now) {
            return now >= startsAt && now < effectiveEnd();
        }

        private long effectiveEnd() {
            return revokedAt == null ? endsAt : revokedAt;
        }
    }

    static List<Grant> checkedLedger(List<Grant> grants, List<RoleAccess.AccountBinding> accounts) {
        if (grants == null || grants.isEmpty()) return List.of();
        List<Grant> checked = List.copyOf(grants);
        var ids = new HashSet<String>();
        for (int i = 0; i < checked.size(); i++) {
            Grant grant = checked.get(i);
            if (!ids.add(grant.grantId())) throw new IllegalArgumentException("代理登记标识已使用");
            if (accounts.stream().noneMatch(a -> a.accountId().equals(grant.accountId())
                    && a.ownerId().equals(grant.ownerId())))
                throw new IllegalArgumentException("创始证券账户属主与原登记不符");
            for (int j = 0; j < i; j++) {
                Grant other = checked.get(j);
                if ((grant.ownerId().equals(other.ownerId()) || grant.personPartyId().equals(other.personPartyId()))
                        && Math.max(grant.startsAt(), other.startsAt()) < Math.min(grant.effectiveEnd(), other.effectiveEnd()))
                    throw new IllegalArgumentException("同一创始户或代理人的授权时段重叠");
            }
        }
        return checked.stream().sorted(Comparator.comparing(Grant::grantId)).toList();
    }

    /**
     * 在已确认的开局与权限账上登记一份尚未生效或立即生效的委托。
     * @param registry 本世界的开局原登记
     * @param before 上一确认权限账
     * @param grant 逐户新授权
     * @param now 登记世界毫秒
     * @return 含新授权的权限账
     */
    public static RoleAccess.State register(OpeningRegistry registry, RoleAccess.State before, Grant grant, long now) {
        if (now < 0 || grant.startsAt() < now || grant.revokedAt() != null)
            throw new IllegalArgumentException("新授权不能回填或携带撤权记录");
        var owner = registry.owner(grant.ownerId());
        var security = registry.security(grant.symbol());
        if (owner == null || owner.kind() != OpeningRegistry.OwnerKind.ORGANIZATION
                || !grant.ownerId().equals(owner.partyId())
                || security == null || owner.partyId().equals(security.issuerOrganizationId())
                || registry.parties().stream().noneMatch(p -> p.partyId().equals(grant.personPartyId())
                        && p.kind() == OpeningRegistry.PartyKind.PERSON)
                || registry.allocations().stream().noneMatch(a -> a.accountId().equals(grant.accountId())
                        && a.symbol().equals(grant.symbol()) && a.classification() == OpeningRegistry.ShareClass.FLOAT))
            throw new IllegalArgumentException("开局未登记该外部股东、真实代理人或账户流通股份");
        List<Grant> updated = new ArrayList<>(before.founderGrants());
        updated.add(grant);
        return withGrants(before, updated);
    }

    /**
     * 在当前时点撤销一笔尚未届满的授权，原授权条款留账。
     * @param before 上一确认权限账
     * @param grantId 要撤销的授权标识
     * @param now 实际撤权世界毫秒
     * @return 含撤权时点的权限账
     */
    public static RoleAccess.State revoke(RoleAccess.State before, String grantId, long now) {
        List<Grant> updated = new ArrayList<>(before.founderGrants());
        for (int i = 0; i < updated.size(); i++) {
            Grant g = updated.get(i);
            if (!g.grantId().equals(grantId)) continue;
            if (g.revokedAt() != null || now < 0 || now >= g.endsAt())
                throw new IllegalArgumentException("授权已撤销、已到期或撤权时刻无效");
            updated.set(i, new Grant(g.grantId(), g.ownerId(), g.accountId(), g.symbol(), g.personPartyId(),
                    g.permissions(), g.startsAt(), g.endsAt(), now));
            return withGrants(before, updated);
        }
        throw new IllegalArgumentException("找不到要撤销的创始股东授权");
    }

    private static RoleAccess.State withGrants(RoleAccess.State state, List<Grant> grants) {
        return new RoleAccess.State(state.accounts(), state.personAccounts(), state.mandates(), state.appointments(), grants);
    }

    /**
     * 只返回该人物在当前时刻有效的一笔授权。
     * @param state 确认权限账
     * @param personPartyId 请求者的具名身份
     * @param now 查询世界毫秒
     * @return 有效授权或空值
     */
    public static Optional<Grant> activeFor(RoleAccess.State state, String personPartyId, long now) {
        return state.founderGrants().stream().filter(g -> g.personPartyId().equals(personPartyId)
                && g.activeAt(now)).findFirst();
    }

    /**
     * 核验限价单方向、委托人、代理人、账户、证券与授权期。
     * @param state 确认权限账
     * @param grantId 发起人引用的授权标识
     * @param personPartyId 当前会话的自然人
     * @param ownerId 实际动用的财产主体
     * @param accountId 实际动用的账户
     * @param symbol 委托证券
     * @param side 限价买卖方向
     * @param now 检查世界毫秒
     * @return 该代理可发此限价单时为真
     */
    public static boolean canOrder(RoleAccess.State state, String grantId, String personPartyId, String ownerId,
                                   String accountId, String symbol, Side side, long now) {
        return side != null && activeFor(state, personPartyId, now).filter(g -> g.grantId().equals(grantId)
                && g.ownerId().equals(ownerId) && g.accountId().equals(accountId) && g.symbol().equals(symbol)
                && g.permissions().contains(side == Side.BUY ? Permission.LIMIT_BUY : Permission.LIMIT_SELL)).isPresent();
    }

    /**
     * 仅允许在授权期内撤销原生订单簿中属于授权账户与证券的有效委托。
     * @param state 确认权限账
     * @param grantId 发起人引用的授权标识
     * @param personPartyId 当前会话的自然人
     * @param order 从交易所原簿取得的订单
     * @param now 检查世界毫秒
     * @return 该代理可撤此单时为真
     */
    public static boolean canCancel(RoleAccess.State state, String grantId, String personPartyId,
                                    WorldExchange.Order order, long now) {
        return order != null && order.status() == WorldExchange.OrderStatus.ACTIVE
                && activeFor(state, personPartyId, now).filter(g -> g.grantId().equals(grantId)
                && g.accountId().equals(order.accountId()) && g.symbol().equals(order.symbol())
                && g.permissions().contains(Permission.CANCEL)).isPresent();
    }
}
