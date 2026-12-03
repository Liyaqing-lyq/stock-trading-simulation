package edu.cufe.auction.world;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Collections;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/** 本公司采购具名工程机会资料核验报告的合同及交付记录。 */
public final class NamedLabor {
    static final String PROPOSE = "labor.propose", ACCEPT = "labor.accept", DECLINE = "labor.decline",
            PERFORM = "labor.perform", PAY = "labor.pay", SUBCONTRACT = "labor.subcontract",
            APPROVE = "labor.approve", OPS_PAY = "labor.opsPay",
            PUBLISH = LaborRecruitment.PUBLISH, APPLY = LaborRecruitment.APPLY;
    static final Set<String> TOOLS = Set.of(PROPOSE, ACCEPT, DECLINE, PERFORM, PAY, SUBCONTRACT, APPROVE, OPS_PAY, PUBLISH, APPLY);
    static final String TASK = "NAMED_LABOR_APPLICATION_V1", DEADLINE = "NAMED_LABOR_DEADLINE_V1";

    private NamedLabor() { }

    /** 使用本档真实通信工时及已登记的研究撰写工时。 */
    static Long duration(DecisionModel.Config config, String tool) {
        return TOOLS.contains(tool) ? config.actionMillisByTool().get(PERFORM.equals(tool) ? "role.research.submit" : "social.send") : null;
    }

    record Proposal(String companyPartyId, String offerId, String workerPartyId, String opportunityId,
                    BigDecimal wage, long acceptByMillis, long deliverByMillis,
                    @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) String workId) {
        Proposal {
            text(companyPartyId); text(offerId); text(workerPartyId); text(opportunityId);
            wage = amount(wage);
            if (workId != null) text(workId);
            if (acceptByMillis < 0 || deliverByMillis <= acceptByMillis) throw new IllegalArgumentException("劳务期限次序无效");
        }
    }
    record Reference(String offerId) { Reference { text(offerId); } }
    record Subcontract(String grantId, String offerId, String workerPartyId, String workId, BigDecimal wage,
                       long acceptByMillis, long deliverByMillis) {
        Subcontract {
            text(grantId); text(offerId); text(workerPartyId); text(workId); wage = amount(wage);
            if (acceptByMillis < 0 || deliverByMillis <= acceptByMillis) throw new IllegalArgumentException("分包期限次序无效");
        }
    }
    record MandateRef(String offerId, String grantId) { MandateRef { text(offerId); text(grantId); } }
    record Delivery(String offerId, BigDecimal unitPrice, long totalUnits, String findings) {
        Delivery { text(offerId); unitPrice = amount(unitPrice); if (totalUnits <= 0) throw new IllegalArgumentException("分段工作量必须为正"); text(findings); }
    }
    record Task(String person, String tool, String clientId, long observedMillis, Long observedPosition,
                String decisionId, String args,
                @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) String focusPolicy) {
        static String manualCommand(String person, String clientId) { return "web-labor:" + person.length() + ":" + person + ":" + clientId; }
        String manualCommand() { return manualCommand(person,clientId); }
    }
    record Deadline(String offerId, boolean acceptance) {}

    /** 合同进度。已交付未付的工资仍是公司应付。 */
    public enum Status { OFFERED, ACCEPTED, DECLINED, EXPIRED, SUBMITTED, COMPLETED, PAID }
    /** 运营户对指定承包人交付的具名验收。 */
    public record OpsAcceptance(String offerId, String grantId, String personPartyId, long atMillis) {}
    /** 本人交付的署名报告与当时实际读完的机会版本。 */
    public record Report(String reportId, String authorPartyId, String docId, long version, long completedAtMillis,
                         BigDecimal unitPrice, long totalUnits, String findings) {}
    /** 已经确认的委托、有限期限与本金来源。 */
    public record Contract(String offerId, String companyPartyId, String managerPartyId, String workerPartyId,
                           String workerOwnerId, String workerAccountId, String opportunityId, String docId, long version,
                           BigDecimal wage, long acceptByMillis, long deliverByMillis, long confirmedAtMillis,
                           Status status, Report report, Long paidAtMillis,
                           @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) String workId,
                           @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) String opsMandateId,
                           @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_NULL) OpsAcceptance opsAcceptance) {
        /** 原工程资料核验合同。 */
        public Contract(String offerId, String companyPartyId, String managerPartyId, String workerPartyId,
                        String workerOwnerId, String workerAccountId, String opportunityId, String docId, long version,
                        BigDecimal wage, long acceptByMillis, long deliverByMillis, long confirmedAtMillis,
                        Status status, Report report, Long paidAtMillis, String workId) {
            this(offerId,companyPartyId,managerPartyId,workerPartyId,workerOwnerId,workerAccountId,opportunityId,docId,
                    version,wage,acceptByMillis,deliverByMillis,confirmedAtMillis,status,report,paidAtMillis,workId,null,null);
        }
        Contract transition(Status next, Report delivery, Long paidAt) {
            return new Contract(offerId, companyPartyId, managerPartyId, workerPartyId, workerOwnerId, workerAccountId,
                    opportunityId, docId, version, wage, acceptByMillis, deliverByMillis, confirmedAtMillis, next, delivery, paidAt, workId, opsMandateId, opsAcceptance);
        }
        Contract withPayee(String account) {
            return new Contract(offerId, companyPartyId, managerPartyId, workerPartyId, workerOwnerId, account,
                    opportunityId, docId, version, wage, acceptByMillis, deliverByMillis, confirmedAtMillis, status, report, paidAtMillis, workId, opsMandateId, opsAcceptance);
        }
        Contract approve(OpsAcceptance signature) {
            return new Contract(offerId,companyPartyId,managerPartyId,workerPartyId,workerOwnerId,workerAccountId,
                    opportunityId,docId,version,wage,acceptByMillis,deliverByMillis,confirmedAtMillis,Status.COMPLETED,report,null,workId,opsMandateId,signature);
        }
        boolean reservesScope() { return status != Status.EXPIRED && status != Status.DECLINED; }
    }
    /** 上一笔本人劳务任务已经确认的业务回报。 */
    public record Result(String tool, String commandId, long timeMillis, String result) {}
    /** 随工程子账持久化的具名劳务记录。
     * @param contracts 按要约号保存的合同
     * @param lastResults 各人最近一次办理结果
     * @param opsMandates 按授权号登记的制造运营户委托，旧存档为空
     * @param recruitment 按编号保存的职位及其本人报名记录，旧存档为空 */
    public record Book(Map<String,Contract> contracts, Map<String,Result> lastResults,
                       @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_EMPTY)
                       Map<String,OpsLaborMandates.Grant> opsMandates,
                       @com.fasterxml.jackson.annotation.JsonInclude(com.fasterxml.jackson.annotation.JsonInclude.Include.NON_EMPTY)
                       Map<String,LaborRecruitment.Posting> recruitment) {
        /** 固定索引顺序，并将旧档缺失的授权字段投影为空表。 */
        public Book {
            contracts = Collections.unmodifiableMap(new TreeMap<>(contracts));
            lastResults = Collections.unmodifiableMap(new TreeMap<>(lastResults));
            opsMandates = opsMandates == null ? Map.of() : Collections.unmodifiableMap(new TreeMap<>(opsMandates));
            recruitment = recruitment == null ? Map.of() : Collections.unmodifiableMap(new TreeMap<>(recruitment));
        }
        /** 兼容只有具名合同与运营授权的原账。
         * @param contracts 已登记合同
         * @param lastResults 最近办理结果
         * @param opsMandates 运营授权 */
        public Book(Map<String,Contract> contracts,Map<String,Result> lastResults,Map<String,OpsLaborMandates.Grant> opsMandates) {
            this(contracts,lastResults,opsMandates,Map.of());
        }
        /** 读取尚无运营户授权的原具名劳务账。
         * @param contracts 已登记的合同
         * @param lastResults 已登记的办理结果 */
        public Book(Map<String,Contract> contracts, Map<String,Result> lastResults) { this(contracts,lastResults,Map.of()); }
        Book(Map<String,Contract> contracts) { this(contracts,Map.of()); }
        Book with(Contract c) { var next = new TreeMap<>(contracts); next.put(c.offerId(), c); return new Book(next,lastResults,opsMandates,recruitment); }
        Book withOpsMandate(OpsLaborMandates.Grant grant) {
            var next = new TreeMap<>(opsMandates); next.put(grant.grantId(), grant); return new Book(contracts,lastResults,next,recruitment);
        }
        Book withPosting(LaborRecruitment.Posting posting) {
            var next = new TreeMap<>(recruitment); next.put(posting.postingId(), posting); return new Book(contracts,lastResults,opsMandates,next);
        }
        Book withResult(String person, Result result) {
            var next = new TreeMap<>(lastResults); next.put(person,result); return new Book(contracts,next,opsMandates,recruitment);
        }
    }
    static BigDecimal amount(BigDecimal value) {
        if (value == null || value.signum() <= 0) throw new IllegalArgumentException("金额须为正");
        try { return value.setScale(2, RoundingMode.UNNECESSARY); }
        catch (ArithmeticException invalid) { throw new IllegalArgumentException("金额最多两位小数", invalid); }
    }
    private static void text(String source) {
        if (source == null || source.isBlank()) throw new IllegalArgumentException("劳务标识或报告正文不能为空");
    }
}
