package edu.cufe.auction.world;

import com.fasterxml.jackson.databind.ObjectMapper;
import edu.cufe.auction.world.composed.ComposedIndustryScenario;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class NamedLaborAccountingTest {
    @TempDir Path temp;
    private static final BigDecimal WAGE = new BigDecimal("75.00");

    @Test void independentReportCompetesWithProductionBudgetAndPaysTheRegisteredPersonOnlyOnce() throws Exception {
        try (var world = ComposedIndustryScenario.openBoardAudienceTenCompanyStudy(temp.resolve("labor-budget.journal"))) {
            var snap = world.snapshot();
            var engineering = snap.engineering().orElseThrow();
            var company = engineering.config().specOf("eng-a");
            var original = engineering.boardOf("eng-a").board();
            assertFalse(NamedLaborAccounting.reserve(original, 0, "A1-review", 0, WAGE).accepted());
            var board = new BoardModel.State(original.charter(), original.meetings(),
                    List.of(new BoardModel.Budget(0, BoardModel.BudgetCategory.PRODUCTION_LABOR, new BigDecimal("100.00"))),
                    original.commitments(), original.reviews());
            var reservation = NamedLaborAccounting.reserve(board, 0, "A1-review", 0, WAGE);
            assertTrue(reservation.accepted());
            var reserved = reservation.state();
            assertFalse(BoardModel.reserveBudget(reserved, 1, "production", 0,
                    BoardModel.BudgetCategory.PRODUCTION_LABOR, new BigDecimal("26.00")).accepted());
            assertFalse(NamedLaborAccounting.reserve(reserved, 0, "A1-review", 0, WAGE).accepted());
            assertEquals(new BigDecimal("100.00"), BoardModel.availableBudget(
                    NamedLaborAccounting.release(reserved, 1, "A1-review", WAGE).state(),0,BoardModel.BudgetCategory.PRODUCTION_LABOR));
            var accounts = snap.accounts();
            var access = snap.roles().orElseThrow().access();
            var shortCash = NamedLaborAccounting.pay(reserved, accounts, new BigDecimal("74.99"), company, access,
                    "A1-review", "nina", "HOUSE-NINA", WAGE, 2, "finish", "finish-cmd", 3, "review-report");
            var wrongPayee = NamedLaborAccounting.pay(reserved, accounts, WAGE, company, access,
                    "A1-review", "nina", "HOUSE-OMAR", WAGE, 2, "finish", "finish-cmd", 3, "review-report");
            for (var denied : List.of(shortCash, wrongPayee)) {
                assertFalse(denied.paid()); assertSame(reserved, denied.board());
                assertSame(accounts, denied.accounts()); assertNull(denied.flow());
            }
            var paid = NamedLaborAccounting.pay(reserved, accounts, WAGE, company, access, "A1-review",
                    "nina", "HOUSE-NINA", WAGE, 3, "retry-task", "pay-cmd", 4, "review-report");
            assertTrue(paid.paid());
            assertEquals(accounts.get(company.companyAccountId()).cash().subtract(WAGE), paid.accounts().get(company.companyAccountId()).cash());
            assertEquals(accounts.get("HOUSE-NINA").cash().add(WAGE), paid.accounts().get("HOUSE-NINA").cash());
            assertEquals(accounts.get(company.opsAccountId()), paid.accounts().get(company.opsAccountId()));
            assertEquals(WAGE, paid.board().commitments().get(0).spent());
            assertEquals("labor-capital:A1-review",paid.flow().flowId());
            assertEquals("nina",paid.flow().toOwnerId()); assertEquals("review-report",paid.flow().evidenceRef());
            var duplicate = NamedLaborAccounting.pay(paid.board(), paid.accounts(), WAGE, company, access,
                    "A1-review", "nina", "HOUSE-NINA", WAGE, 4, "new-task", "new-command", 5, "review-report");
            assertFalse(duplicate.paid()); assertSame(paid.accounts(),duplicate.accounts()); assertNull(duplicate.flow());
            var ledger = engineering.stateOf("eng-a");
            var baseContext = world.engineeringContext("eng-a").orElseThrow();
            var before = EngineeringModel.report(ledger, accounts, baseContext);
            var unpaid = EngineeringModel.report(ledger, accounts, withExpense(baseContext,WAGE));
            var settled = EngineeringModel.report(ledger, paid.accounts(), withExpense(baseContext,new BigDecimal("0.00")));
            assertTrue(before.balanced()); assertTrue(unpaid.balanced()); assertTrue(settled.balanced());
            assertEquals(before.profit().subtract(WAGE),unpaid.profit()); assertEquals(unpaid.profit(),settled.profit());
            assertEquals(unpaid.equity(),settled.equity()); assertEquals(WAGE,unpaid.namedLabor().payable());
            assertEquals(new BigDecimal("0.00"),settled.namedLabor().payable());
            assertEquals(before.cogs(),settled.cogs()); assertEquals(before.contractCost(),settled.contractCost());
            assertEquals(before.worldCash(),settled.worldCash());
            var mapper = new ObjectMapper();
            assertFalse(mapper.valueToTree(before).has("namedLabor")); assertFalse(mapper.valueToTree(baseContext).has("namedLabor"));
            assertTrue(mapper.valueToTree(unpaid).has("namedLabor"));
        }
    }

    private static EngineeringModel.ReportContext withExpense(EngineeringModel.ReportContext base, BigDecimal payable) {
        return new EngineeringModel.ReportContext(base.netExternalCapital(),base.declaredDividends(),base.unpaidDividends(),
                base.externalAssets(),base.externalLiabilities(),base.externalEquity(),new EngineeringModel.LaborExpense(WAGE,payable));
    }
}
