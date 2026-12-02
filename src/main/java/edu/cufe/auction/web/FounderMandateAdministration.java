package edu.cufe.auction.web;

import edu.cufe.auction.world.FounderTradingMandates;
import edu.cufe.auction.world.RunManifest;
import edu.cufe.auction.world.WorldRuntime;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 原十公司工作台管理员的组织代理登记与撤销。账户、人物和证券取自开局的对应表。 */
final class FounderMandateAdministration {
    private static final long DAY = 86_400_000L;
    private static final long CLOSE = 54_000_000L;
    private static final List<FounderTradingMandates.Permission> PERMISSIONS = List.of(
            FounderTradingMandates.Permission.LIMIT_BUY, FounderTradingMandates.Permission.LIMIT_SELL,
            FounderTradingMandates.Permission.CANCEL);

    private FounderMandateAdministration() { }

    static Map<String,Object> view(WorldRuntime world) throws IOException {
        var cut = world.snapshot();
        boolean available = RunManifest.BOARD_AUDIENCE_RUN_ID.equals(world.profile().manifest().runId());
        var result = new LinkedHashMap<String,Object>();
        result.put("available", available);
        result.put("position", Long.toString(cut.position()));
        result.put("timeMillis", Long.toString(cut.timeMillis()));
        if (!available) return result;
        var access = cut.roles().orElseThrow().access();
        var names = new java.util.HashMap<String,String>();
        world.openingRegistry().orElseThrow().parties().forEach(p ->
                names.put(p.partyId(), WorldOverviewView.displayName(p.partyId(), p.name())));
        var seats = new ArrayList<Map<String,Object>>();
        for (var seat : FounderTradingMandates.SEATS) {
            var row = new LinkedHashMap<String,Object>();
            row.put("ownerId", seat.ownerId());
            row.put("ownerName", names.get(seat.ownerId()));
            row.put("accountId", seat.accountId());
            row.put("symbol", seat.symbol());
            var active = access.founderGrants().stream()
                    .filter(g -> g.ownerId().equals(seat.ownerId()) && g.activeAt(cut.timeMillis())).findFirst();
            var history = access.founderGrants().stream().filter(g -> g.ownerId().equals(seat.ownerId()))
                    .sorted(Comparator.comparingLong(FounderTradingMandates.Grant::startsAt)).toList();
            var display = active.orElseGet(() -> history.stream()
                    .filter(g -> g.revokedAt() == null && g.startsAt() > cut.timeMillis()).findFirst()
                    .orElseGet(() -> history.isEmpty() ? null : history.get(history.size() - 1)));
            String person = active.map(FounderTradingMandates.Grant::personPartyId).orElse(seat.personPartyId());
            row.put("personPartyId", person);
            row.put("personName", names.get(person));
            row.put("activeGrant", active.orElse(null));
            row.put("candidateName", names.get(seat.personPartyId()));
            row.put("candidatePersonPartyId", seat.personPartyId());
            row.put("displayGrant", display);
            row.put("grantPersonName", display == null ? null : names.get(display.personPartyId()));
            row.put("canRegister", canRegister(seat, access.founderGrants(), cut.timeMillis()));
            seats.add(row);
        }
        result.put("seats", seats);
        result.put("grants", access.founderGrants());
        return result;
    }

    private static long expiry(long now) {
        return Math.addExact(Math.multiplyExact(Math.addExact(now / DAY, 89L), DAY), CLOSE);
    }

    private static boolean canRegister(FounderTradingMandates.Seat seat, List<FounderTradingMandates.Grant> grants, long now) {
        long end = expiry(now);
        return grants.stream().noneMatch(grant ->
                (grant.ownerId().equals(seat.ownerId()) || grant.personPartyId().equals(seat.personPartyId()))
                && Math.max(now, grant.startsAt()) < Math.min(end, grant.revokedAt() == null ? grant.endsAt() : grant.revokedAt()));
    }

    static Map<String,Object> change(WorldRuntime world, long expected, String action, String owner, String id)
            throws Exception {
        if (!RunManifest.BOARD_AUDIENCE_RUN_ID.equals(world.profile().manifest().runId())) {
            throw new IllegalArgumentException("此档案未启用创始股东代理");
        }
        var cut = world.snapshot();
        var seat = FounderTradingMandates.SEATS.stream().filter(s -> s.ownerId().equals(owner)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("找不到对应股东"));
        var access = cut.roles().orElseThrow().access();
        if ("register".equals(action)) {
            if (id != null) throw new IllegalArgumentException("登记的编号由账本产生");
            String grantId = "founder:" + seat.ownerId() + ":" + expected;
            if (access.founderGrants().stream().anyMatch(g -> g.grantId().equals(grantId))) return view(world);
            if (expected != cut.position()) throw new WorldWebHost.PositionMismatch(cut.position());
            if (!canRegister(seat, access.founderGrants(), cut.timeMillis()))
                throw new IllegalStateException("本季度与该股东或候选人已登记的代理期限重叠");
            var grant = new FounderTradingMandates.Grant(grantId, seat.ownerId(), seat.accountId(), seat.symbol(),
                    seat.personPartyId(), PERMISSIONS, cut.timeMillis(), expiry(cut.timeMillis()), null);
            world.registerFounderMandate(expected, grant);
        } else if ("revoke".equals(action)) {
            var grant = access.founderGrants().stream().filter(g -> g.grantId().equals(id) && g.ownerId().equals(owner))
                    .findFirst().orElseThrow(() -> new IllegalArgumentException("该股东没有对应的代理登记"));
            if (grant.revokedAt() != null) return view(world);
            if (expected != cut.position()) throw new WorldWebHost.PositionMismatch(cut.position());
            world.revokeFounderMandate(expected, grant.grantId());
        } else throw new IllegalArgumentException("未知操作");
        return view(world);
    }
}
