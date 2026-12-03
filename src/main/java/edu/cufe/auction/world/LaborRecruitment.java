package edu.cufe.auction.world;

import java.math.BigDecimal;
import java.util.Collections;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/** 真实劳务范围的公开招聘。申请只提供该职位另发要约所需的身份联系。 */
public final class LaborRecruitment {
    /** 发布一份公开职位。 */
    public static final String PUBLISH = "labor.publish";
    /** 本人读完职位后具名报名。 */
    public static final String APPLY = "labor.apply";

    private LaborRecruitment() { }

    /** 由当前经办人提交的职位条款。
     * @param postingId 职位唯一编号
     * @param companyPartyId 用工公司或独立运营户
     * @param opportunityId 工程机会或已完成批次的产品
     * @param workId 具体完工单或批次，工程机会可为空
     * @param grantId 独立运营户的具名授权，工程经理为空
     * @param wage 该职位的工资
     * @param applyByMillis 报名与另发要约的排他截止时点 */
    public record Publish(String postingId, String companyPartyId, String opportunityId, String workId,
                          String grantId, BigDecimal wage, long applyByMillis) {
        /** 校验发布字段。 */
        public Publish {
            checkText(postingId); checkText(companyPartyId); checkText(opportunityId);
            if (workId != null) checkText(workId);
            if (grantId != null) checkText(grantId);
            require(OpsLaborMandates.authorizedOwner(companyPartyId) == (grantId != null), "NOT_AUTHORIZED");
            require(grantId == null || workId != null, "WORK_NOT_COMPLETED");
            wage = NamedLabor.amount(wage);
            require(applyByMillis > 0, "INVALID_DEADLINE");
        }
    }

    /** 本人申请。
     * @param postingId 已实际读过的职位 */
    public record Apply(String postingId) {
        /** 校验职位编号。 */
        public Apply { checkText(postingId); }
    }

    /** 已发布的条款和向本岗位具名报名的人员。
     * @param postingId 职位唯一编号
     * @param companyPartyId 用工主体
     * @param opportunityId 工程机会或产品
     * @param workId 完工单或生产批次
     * @param grantId 独立运营户授权
     * @param publisherPartyId 具名发布人
     * @param wage 明示工资
     * @param publishedAtMillis 发布确认时点
     * @param applyByMillis 报名和另发邀请的排他截止时点
     * @param applicants 申请人及其实际报名确认时点 */
    public record Posting(String postingId, String companyPartyId, String opportunityId, String workId, String grantId,
                          String publisherPartyId, BigDecimal wage, long publishedAtMillis, long applyByMillis,
                          Map<String,Long> applicants) {
        /** 固定报名记录顺序并核对时点。 */
        public Posting {
            var terms = new Publish(postingId,companyPartyId,opportunityId,workId,grantId,wage,applyByMillis);
            wage = terms.wage();
            checkText(publisherPartyId);
            require(publishedAtMillis >= 0 && publishedAtMillis < applyByMillis, "INVALID_DEADLINE");
            var sorted = new TreeMap<>(applicants);
            sorted.forEach((person,at) -> {
                checkText(person);
                require(!publisherPartyId.equals(person) && at != null && at >= publishedAtMillis && at < applyByMillis,
                        "INVALID_APPLICATION");
            });
            applicants = Collections.unmodifiableMap(sorted);
        }
    }

    /** @param postingId 这份职位的编号
     * @return 招聘公开原件编号，首版固定为一 */
    public static String docId(String postingId) { checkText(postingId); return "labor-posting:" + postingId; }

    static NamedLabor.Book publish(NamedLabor.Book book, Publish draft, String person, long now,
                                   boolean authorized, boolean availableWork, BigDecimal budget,
                                   BigDecimal cash, long authorityEndsAt) {
        checkText(person);
        require(authorized && activeGrant(book,draft.grantId(),draft.companyPartyId(),person,now), "NOT_AUTHORIZED");
        require(availableWork, "WORK_NOT_AVAILABLE");
        require(now >= 0 && now < draft.applyByMillis() && draft.applyByMillis() <= authorityEndsAt, "INVALID_DEADLINE");
        if (draft.grantId() != null) {
            var grant = book.opsMandates().get(draft.grantId());
            require(draft.applyByMillis() <= grant.until(), "INVALID_DEADLINE");
            require(OpsSubcontracts.remainingBudget(book,grant).compareTo(draft.wage()) >= 0, "INSUFFICIENT_AUTHORIZED_BUDGET");
        }
        require(budget.compareTo(draft.wage()) >= 0, "INSUFFICIENT_AUTHORIZED_BUDGET");
        require(cash.compareTo(draft.wage()) >= 0, "INSUFFICIENT_TRANSFERABLE_CASH");
        require(!book.recruitment().containsKey(draft.postingId()), "POSTING_ID_ALREADY_USED");
        require(!alreadyPosted(book,person,draft.companyPartyId(),draft.opportunityId(),draft.workId(),now), "WORK_ALREADY_POSTED");
        return book.withPosting(new Posting(draft.postingId(),draft.companyPartyId(),draft.opportunityId(),draft.workId(),
                draft.grantId(),person,draft.wage(),now,draft.applyByMillis(),Map.of()));
    }

    static boolean alreadyPosted(NamedLabor.Book book, String person, String company, String opportunity, String work, long now) {
        return book.recruitment().values().stream().anyMatch(p -> p.publisherPartyId().equals(person)
                && p.companyPartyId().equals(company) && p.opportunityId().equals(opportunity)
                && Objects.equals(p.workId(),work) && open(book,p,now));
    }

    static NamedLabor.Book apply(NamedLabor.Book book, Apply draft, String person, long now, boolean read) {
        checkText(person);
        var p = book.recruitment().get(draft.postingId());
        require(open(book,p,now), "POSTING_NOT_OPEN");
        require(!person.equals(p.publisherPartyId()), "SELF_APPLICATION");
        require(read, "POSTING_NOT_READ");
        var applicants = new TreeMap<>(p.applicants());
        require(applicants.putIfAbsent(person,now) == null, "ALREADY_APPLIED");
        return book.withPosting(new Posting(p.postingId(),p.companyPartyId(),p.opportunityId(),p.workId(),p.grantId(),
                p.publisherPartyId(),p.wage(),p.publishedAtMillis(),p.applyByMillis(),applicants));
    }

    static boolean invitable(NamedLabor.Book book, String postingId, String companyPartyId, String opportunityId,
                             String workId, String grantId, String worker, BigDecimal wage, long now) {
        if (postingId == null || worker == null || wage == null) return false;
        var p = book.recruitment().get(postingId);
        return open(book,p,now) && p.companyPartyId().equals(companyPartyId) && p.opportunityId().equals(opportunityId)
                && Objects.equals(p.workId(),workId) && Objects.equals(p.grantId(),grantId)
                && p.wage().compareTo(wage) == 0 && p.applicants().getOrDefault(worker,Long.MAX_VALUE) <= now;
    }

    static boolean open(NamedLabor.Book book, Posting posting, long now) {
        return posting != null && posting.publishedAtMillis() <= now && now < posting.applyByMillis()
                && activeGrant(book,posting.grantId(),posting.companyPartyId(),posting.publisherPartyId(),now);
    }

    private static boolean activeGrant(NamedLabor.Book book, String grantId, String owner, String person, long now) {
        if (grantId == null) return true;
        var grant = book.opsMandates().get(grantId);
        return grant != null && grant.ownerId().equals(owner) && grant.personPartyId().equals(person) && grant.activeAt(now);
    }

    private static void checkText(String value) { require(value != null && !value.isBlank(),"INVALID_RECRUITMENT_ID"); }
    private static void require(boolean valid, String reason) { if (!valid) throw new IllegalArgumentException(reason); }
}
