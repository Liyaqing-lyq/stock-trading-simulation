package edu.cufe.auction.world;

import java.math.BigDecimal;
import java.util.Map;

/** 具名工程资料核验使用本期董事人工预算，实付只动公司经营现金和本人账户。 */
final class NamedLaborAccounting {
    static final String FLOW_EVENT = "LABOR_PERSONAL_CAPITAL_FLOW_V1";

    private NamedLaborAccounting() { }

    static EngineeringModel.LaborExpense accrued(EngineeringRun run, String companyPartyId) {
        if (run == null || run.labor() == null) return null;
        BigDecimal expense = BigDecimal.ZERO, payable = BigDecimal.ZERO;
        for (var contract : run.labor().contracts().values()) {
            if (!contract.companyPartyId().equals(companyPartyId) || contract.report() == null) continue;
            if (contract.status() == NamedLabor.Status.COMPLETED || contract.status() == NamedLabor.Status.PAID) {
                expense = expense.add(contract.wage());
                if (contract.status() == NamedLabor.Status.COMPLETED) payable = payable.add(contract.wage());
            }
        }
        return expense.signum() == 0 ? null : new EngineeringModel.LaborExpense(expense, payable);
    }

    static String commitmentId(String contractId) {
        if (contractId == null || contractId.isBlank()) throw new IllegalArgumentException("缺少劳务合同标识");
        return "named-labor:" + contractId;
    }

    static BoardModel.Outcome reserve(BoardModel.State board, long now, String contractId,
                                      long period, BigDecimal wage) {
        return BoardModel.reserveBudget(board, now, commitmentId(contractId), period,
                BoardModel.BudgetCategory.PRODUCTION_LABOR, wage);
    }

    static BoardModel.Outcome release(BoardModel.State board, long now, String contractId, BigDecimal wage) {
        return BoardModel.releaseBudget(board, now, commitmentId(contractId), wage);
    }

    record Payment(boolean paid, String reason, BoardModel.State board, Map<String, CashLedger.CashAccount> accounts,
                   WorldRuntime.CapitalFlowReport flow) { }

    static Payment pay(BoardModel.State board, Map<String, CashLedger.CashAccount> accounts, BigDecimal transferableCash,
                       EngineeringRun.CompanySpec company, RoleAccess.State access, String contractId,
                       String workerPartyId, String workerAccountId, BigDecimal wage, long now,
                       String taskId, String commandId, long position, String reportId) {
        String commitment = commitmentId(contractId);
        if (!board.charter().companyPartyId().equals(company.companyPartyId()))
            return new Payment(false, "LABOR_BUDGET_WRONG_COMPANY", board, accounts, null);
        var reserved = board.commitments().stream().filter(c -> c.commitmentId().equals(commitment)).findFirst().orElse(null);
        if (reserved == null || reserved.category() != BoardModel.BudgetCategory.PRODUCTION_LABOR
                || reserved.status() != BoardModel.CommitmentStatus.ACTIVE || reserved.reserved().compareTo(wage) != 0
                || reserved.spent().signum() != 0 || reserved.released().signum() != 0)
            return new Payment(false, "LABOR_BUDGET_NOT_RESERVED", board, accounts, null);
        var worker = accounts.get(workerAccountId);
        if (worker == null || RoleAccess.canReadPersonalAccount(access, workerPartyId, workerAccountId) != RoleAccess.Decision.ALLOW
                || access.accounts().stream().noneMatch(a -> a.accountId().equals(workerAccountId) && a.ownerId().equals(worker.ownerId())))
            return new Payment(false, "LABOR_PAYEE_NOT_AUTHORIZED", board, accounts, null);
        if (transferableCash.compareTo(wage) < 0)
            return new Payment(false, "INSUFFICIENT_TRANSFERABLE_CASH", board, accounts, null);
        var leg = CashLedger.computeTransfer(accounts, company.companyOwnerId(), company.companyAccountId(), workerAccountId, wage);
        if (!leg.accepted()) return new Payment(false, leg.reason(), board, accounts, null);
        var spent = BoardModel.spendBudget(board, now, commitment, wage);
        if (!spent.accepted()) return new Payment(false, spent.reason(), board, accounts, null);
        var flow = new WorldRuntime.CapitalFlowReport("labor-capital:" + contractId, taskId, commandId, position, now,
                company.companyOwnerId(), company.companyAccountId(), workerAccountId, company.companyOwnerId(),
                worker.ownerId(), wage, reportId);
        return new Payment(true, "TRANSFERRED", spent.state(), leg.accounts(), flow);
    }
}
