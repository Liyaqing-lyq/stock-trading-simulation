package edu.cufe.auction.world;

import java.math.BigDecimal;
import java.math.RoundingMode;

/** 核对运营户收到生产人工的批次及其自有分包预算。 */
final class OpsSubcontracts {
    private OpsSubcontracts() {}

    static CompanyOperationsRun.Company factory(CompanyOperationsRun run, java.util.Map<String,CashLedger.CashAccount> accounts, String owner) {
        if (run == null || !OpsLaborMandates.authorizedOwner(owner)) return null;
        String id = OpsLaborMandates.accountId(owner);
        if (accounts.get(id) == null || !owner.equals(accounts.get(id).ownerId())) return null;
        return run.companies().stream().filter(c -> id.equals(c.ledger().accounts().opsAccountId()))
                .findFirst().orElse(null);
    }

    static boolean completed(ManufacturingTemplateModel.Batch batch, long now) {
        return batch != null && batch.status() == ManufacturingTemplateModel.BatchStatus.FINISHED
                && batch.completesAt() <= now && batch.laborCost().signum() > 0;
    }

    static BigDecimal unitLabor(ManufacturingTemplateModel.Batch batch) {
        return batch.laborCost().divide(BigDecimal.valueOf(batch.quantity()), 2, RoundingMode.UNNECESSARY);
    }

    static BigDecimal remainingBudget(NamedLabor.Book book, OpsLaborMandates.Grant grant) {
        var used = book.contracts().values().stream().filter(c -> grant.grantId().equals(c.opsMandateId()) && c.reservesScope())
                .map(NamedLabor.Contract::wage).reduce(BigDecimal.ZERO, BigDecimal::add);
        return grant.budget().subtract(used);
    }

    static BigDecimal outstanding(NamedLabor.Book book, String owner) {
        return book.contracts().values().stream().filter(c -> c.opsMandateId() != null && owner.equals(c.companyPartyId())
                        && c.reservesScope() && c.status() != NamedLabor.Status.PAID)
                .map(NamedLabor.Contract::wage).reduce(BigDecimal.ZERO, BigDecimal::add);
    }
}
