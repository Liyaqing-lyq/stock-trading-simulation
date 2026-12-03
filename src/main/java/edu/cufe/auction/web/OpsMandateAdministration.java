package edu.cufe.auction.web;

import com.fasterxml.jackson.databind.JsonNode;
import edu.cufe.auction.world.OpeningRegistry;
import edu.cufe.auction.world.OpsLaborMandates;
import edu.cufe.auction.world.RunManifest;
import edu.cufe.auction.world.WorldRuntime;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 受信管理员逐户登记三家制造运营户的分包委托。 */
final class OpsMandateAdministration {
    private OpsMandateAdministration() { }

    static Map<String,Object> visit(WorldRuntime world, JsonNode body, long expected, Long end) throws Exception {
        var cut = world.snapshot();
        var result = new LinkedHashMap<String,Object>();
        boolean available = RunManifest.BOARD_AUDIENCE_RUN_ID.equals(world.profile().manifest().policyRunId());
        result.put("available", available);
        if (!available) {
            if (body != null) throw new IllegalStateException("本存档没有三家制造运营户的分包权限");
            return result;
        }
        var grants = cut.engineering().orElseThrow().namedLabor().opsMandates();
        if (body != null) {
            String owner = text(body,"ownerId"), action = text(body,"action");
            if (!OpsLaborMandates.authorizedOwner(owner)) throw new IllegalArgumentException("未知制造运营户");
            if ("register".equals(action)) {
                if (body.has("grantId") || end == null || !body.path("permissions").isArray()
                        || body.path("permissions").size() != 1
                        || !OpsLaborMandates.PERMISSION.equals(body.path("permissions").path(0).textValue()))
                    throw new IllegalArgumentException("请选择分包权限和有效截止时点");
                String person = text(body,"personPartyId"), money = text(body,"budget");
                if (!money.matches("(?:0|[1-9][0-9]*)(?:\\.[0-9]{1,2})?")) throw new IllegalArgumentException("请输入元及最多两位小数");
                String id = "ops:" + owner + ":" + expected;
                var existing = grants.get(id);
                if (existing == null && expected != cut.position()) throw new WorldWebHost.PositionMismatch(cut.position());
                var grant = new OpsLaborMandates.Grant(id,owner,person,existing == null ? cut.timeMillis() : existing.startsAt(),
                        end,new BigDecimal(money),null);
                world.registerOpsLaborMandate(expected,grant);
            } else if ("revoke".equals(action)) {
                if (body.size() != 4) throw new IllegalArgumentException("撤权只填写运营户、授权编号和确认帧");
                String id = text(body,"grantId");
                var existing = grants.get(id);
                if (existing == null || !existing.ownerId().equals(owner)) throw new IllegalArgumentException("所选运营户无此授权");
                if (existing.revokedAt() == null && expected != cut.position()) throw new WorldWebHost.PositionMismatch(cut.position());
                world.revokeOpsLaborMandate(expected,owner,id);
            } else throw new IllegalArgumentException("未知授权操作");
            cut = world.snapshot();
            grants = cut.engineering().orElseThrow().namedLabor().opsMandates();
        }
        var registry = world.openingRegistry().orElseThrow();
        result.put("position",Long.toString(cut.position()));
        result.put("timeMillis",Long.toString(cut.timeMillis()));
        result.put("permission",OpsLaborMandates.PERMISSION);
        result.put("persons",registry.parties().stream().filter(p -> p.kind()==OpeningRegistry.PartyKind.PERSON
                && !"research-system".equals(p.partyId())).map(p -> Map.of("id",p.partyId(),"name",WorldOverviewView.displayName(p.partyId(),p.name()))).toList());
        List<Map<String,Object>> principals = new ArrayList<>();
        for (String owner : OpsLaborMandates.OWNERS) {
            var item = new LinkedHashMap<String,Object>();
            item.put("ownerId",owner); item.put("accountId",OpsLaborMandates.accountId(owner));
            item.put("grants",grants.values().stream().filter(g -> g.ownerId().equals(owner))
                    .sorted(java.util.Comparator.comparingLong(OpsLaborMandates.Grant::startsAt).reversed()).map(g -> {
                        var row = new LinkedHashMap<String,Object>();
                        row.put("grantId",g.grantId()); row.put("personPartyId",g.personPartyId());
                        row.put("startsAt",Long.toString(g.startsAt())); row.put("endsAt",Long.toString(g.endsAt()));
                        row.put("revokedAt",g.revokedAt()==null ? null : Long.toString(g.revokedAt()));
                        row.put("budget",g.budget().toPlainString()); return row;
                    }).toList());
            principals.add(item);
        }
        result.put("owners",principals);
        return result;
    }

    private static String text(JsonNode body, String key) {
        var node=body.path(key);
        if (!node.isTextual() || node.textValue().isBlank()) throw new IllegalArgumentException("缺少有效的 " + key);
        return node.textValue();
    }
}
