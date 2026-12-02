package edu.cufe.auction.world;

import java.util.ArrayList;

/** 本人自愿登记的个人财产主体，以及该次办理的凭据。 */
public final class PersonalProperty {
    static final String TOOL="personal.property.register", TASK="PERSONAL_PROPERTY_APPLICATION_V1",
            EVENT="PERSONAL_PROPERTY_REGISTERED_V1", PREFIX="person-property:";
    private PersonalProperty() {}

    /** 实际办理时确认的个人产权身份。
     * @param personPartyId 自愿登记的人物
     * @param ownerId 登记形成的财产主体
     * @param position 办结的确认帧
     * @param timeMillis 办结的世界毫秒 */
    public record Registration(String personPartyId,String ownerId,long position,long timeMillis) {
        /** 只接受与本人身份一一对应的登记号。 */
        public Registration {
            if (personPartyId==null || personPartyId.isBlank() || !PersonalProperty.ownerId(personPartyId).equals(ownerId)
                    || position<=0 || timeMillis<0) throw new IllegalArgumentException("个人产权登记身份或时点无效");
        }
        OpeningRegistry.PropertyOwner owner() {
            return new OpeningRegistry.PropertyOwner(ownerId,OpeningRegistry.OwnerKind.PERSON,personPartyId);
        }
    }

    record Application(String personPartyId,String clientId,long observedMillis,String decisionId) {
        String command() { return "web-property-register:"+personPartyId.length()+":"+personPartyId+":"+clientId; }
    }
    static String ownerId(String person) {return PREFIX+person;}

    /**
     * 将该帧已生效的个人产权登记加入开局登记，供同帧持仓、股息和本人权限查询。
     * @param opening 世界的开局登记簿
     * @param roles 查询帧的角色状态
     * @return 该帧的只读登记簿；没有开局登记时返回空值
     */
    public static OpeningRegistry at(OpeningRegistry opening,RoleRun roles) {
        return at(opening,roles,Long.MAX_VALUE);
    }

    static OpeningRegistry at(OpeningRegistry opening,RoleRun roles,long position) {
        if (opening==null || roles==null || roles.personalProperties().isEmpty()) return opening;
        var owners=new ArrayList<>(opening.owners());
        roles.personalProperties().values().stream().filter(r -> r.position()<=position).forEach(r -> owners.add(r.owner()));
        if (owners.size()==opening.owners().size()) return opening;
        return new OpeningRegistry(opening.parties(),owners,opening.securities(),opening.allocations());
    }
}
