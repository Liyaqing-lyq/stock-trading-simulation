package edu.cufe.auction.world.composed;

import edu.cufe.auction.world.WorldRoleSession;
import edu.cufe.auction.world.WorldRuntime;
import edu.cufe.auction.world.bank.*;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static edu.cufe.auction.world.bank.BankActions.Kind.*;
import static org.junit.jupiter.api.Assertions.*;

/** 托管份额与应计存款利息在处置中的实际归属与跨版本重开。 */
class BankResolutionPayoutTest {
    @TempDir Path dir;
    static final long DAY = 86_400_000L;

    private static String act(WorldRuntime w, String actor, BankActions.Kind kind, String org,
                              String amount, String line, String source, String target) throws Exception {
        String id = "payout-" + w.snapshot().position();
        long due = w.snapshot().timeMillis() + 3;
        boolean loan = kind.name().startsWith("LOAN_");
        var draft = new WorldRoleSession.BankActionDraft(id, kind, "north", org, new BigDecimal(amount),
                loan ? 20000 : 0, loan ? 30 * DAY : 0, loan ? "采购" : "", source, target, line);
        w.openRoleSession(actor).bankAction(id, id, due, 1, draft);
        w.advanceTo(due);
        return w.taskCommitResult(WorldRuntime.roleTaskId(actor, id) + ":finish");
    }

    private static BankRun.Decoded ledger(WorldRuntime w) {
        return w.bankOf().orElseThrow().decode(w.snapshot().accounts());
    }

    @Test void oldVersionKeepsItsRefusalAndNewVersionPaysOnlyBeneficiaries() throws Exception {
        for (boolean current : List.of(false, true)) {
            var file = dir.resolve("resolution-" + current + ".journal");
            long position;
            BigDecimal remaining;
            try (var w = current ? ComposedIndustryScenario.openBoardAudienceTenCompanyStudy(file)
                    : ComposedIndustryScenario.openEditorialSourceTenCompanyStudy(file)) {
                var company = IssuerCreditDecisionTest.BORROWER;
                CrisisOfficeObjectivesTest.appoint(w,"north","erin");
                CrisisOfficeObjectivesTest.appoint(w,"mfg-tech",company);
                for (var kind : List.of(LOAN_REQUEST, LOAN_ACCEPT, LOAN_APPROVE, LOAN_DRAW))
                    assertEquals("OK", act(w,kind == LOAN_APPROVE ? "erin" : company,kind,"mfg-tech","4000","working","",""));
                assertEquals("OK", act(w,"aged-manager",FACILITY_AUTHORIZE,BankCrisis.PROVIDER,"200","bridge","",""));
                assertEquals("OK", act(w,"erin",FACILITY_DRAW,"north","200","bridge","",""));
                assertEquals("OK", act(w,"investor",DEPOSIT,"","500","","",""));
                assertEquals("OK", act(w,"investor",PAY,"","250","","DEPOSIT|north|investor","CUSTODY|cst|investor"));
                assertEquals("OK", act(w,"bob",DEPOSIT,"fund-a","75","","",""));
                assertEquals("OK", act(w,"bob",PAY,"fund-a","75","","DEPOSIT|north|fund-a","CUSTODY|cst|fund-a"));
                var bank = ledger(w).state();
                String reserve = bank.chart().reserveAccountOf("north");
                var excess = w.snapshot().accounts().get(reserve).cash().subtract(new BigDecimal("100.01"));
                assertEquals("OK", act(w, company, WITHDRAW,"mfg-tech",excess.toPlainString(),"","",""));
                w.advanceTo(bank.facilityAccount("north","bridge").facilityMaturityMs());
                // 在利息已入账时真实取出一分。剩余 100 元分于第一顺位，设施债务 200 元未清。
                assertEquals("OK", act(w,"investor",WITHDRAW,"","0.01","","",""));
                assertEquals("OK", act(w,"kate",RESOLUTION_OPEN,BankCrisis.AUTHORITY,"0","","",""));
                var before = ledger(w);
                var oldInterest = before.state().depositAccount("north","investor").interestPayable();
                assertTrue(oldInterest.signum() > 0);
                var investorCash = w.snapshot().accounts().get("INV").cash();
                var custodyCash = w.snapshot().accounts().get("CST-CASH").cash();
                var fundCash = w.snapshot().accounts().get("ACC-FUND").cash();
                if (current) {
                    var ctx = new BankContext(before.state().runId(), before.config().fingerprint(),
                            w.snapshot().position()+1, w.snapshot().timeMillis());
                    var request = new BankActions.Request("held-pool",RESOLUTION_DISTRIBUTE,"north",BankCrisis.AUTHORITY,
                            "", "", BigDecimal.ZERO, 0, 0, "", "", 0);
                    var desk = new BankActions.Actor(BankCrisis.AUTHORITY,BankCrisis.AUTHORITY,false,"");
                    var frozen = new CashFreeze(java.util.Map.of("CUSTODY|cst|investor", new BigDecimal("0.01")));
                    var blocked = BankActions.apply(before.state(), w.snapshot().accounts(), before.book(), w.bankBook(),
                            before.config(),ctx,request,desk,frozen,true,true,true);
                    assertEquals("WAIT_FROZEN_CUSTODY",blocked.reason());
                    assertEquals(before.book(), blocked.book());
                    assertEquals(w.snapshot().accounts(), blocked.accounts());
                }
                var result = act(w,"kate",RESOLUTION_DISTRIBUTE,BankCrisis.AUTHORITY,"0","","","");
                var after = ledger(w);
                remaining = after.book().detailOf("cst","investor");
                if (current) {
                    assertEquals("OK", result);
                    assertEquals(0,w.snapshot().accounts().get(reserve).cash().signum());
                    BigDecimal custodyPaid = before.book().detailOf("cst","investor").subtract(remaining);
                    BigDecimal interestPaid = oldInterest.subtract(after.state().depositAccount("north","investor").interestPayable());
                    BigDecimal depositPaid = before.state().depositOf("north","investor").subtract(after.state().depositOf("north","investor"));
                    assertTrue(custodyPaid.signum() > 0 && interestPaid.signum() > 0 && depositPaid.signum() > 0);
                    assertEquals(custodyPaid.add(interestPaid).add(depositPaid), w.snapshot().accounts().get("INV").cash().subtract(investorCash));
                    assertEquals(custodyCash,w.snapshot().accounts().get("CST-CASH").cash());
                    var fundRemaining=after.book().detailOf("cst","fund-a");
                    assertTrue(fundRemaining.signum() > 0 && fundRemaining.compareTo(new BigDecimal("75.00")) < 0);
                    assertEquals(new BigDecimal("75.00").subtract(fundRemaining), w.snapshot().accounts().get("ACC-FUND").cash().subtract(fundCash));
                    assertEquals(remaining.add(fundRemaining), after.book().poolAssetOf(after.state(),"cst"));
                    assertEquals(new BigDecimal("200.00"), after.state().facilityAccount("north","bridge").nominal());
                } else {
                    assertEquals("INTEREST_OUTSTANDING:deposit", result);
                    assertEquals(new BigDecimal("100.00"),w.snapshot().accounts().get(reserve).cash());
                    assertEquals(new BigDecimal("250.00"),remaining);
                }
                position=w.snapshot().position();
            }
            try (var w=ComposedIndustryScenario.openBoardAudienceTenCompanyStudy(file)) {
                assertEquals(position,w.snapshot().position());
                assertEquals(remaining,ledger(w).book().detailOf("cst","investor"));
            }
        }
    }
}
