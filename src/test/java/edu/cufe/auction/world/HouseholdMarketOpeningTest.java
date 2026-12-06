package edu.cufe.auction.world;

import edu.cufe.auction.world.composed.ComposedIndustryScenario;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class HouseholdMarketOpeningTest {
    @TempDir Path dir;

    @Test void bothPopulationsHaveTheSameMoneyAndCapitalOnTheirRealLedger() throws Exception {
        BigDecimal total = null;
        for (int count : new int[]{30, 100}) {
            try (var world = ComposedIndustryScenario.openHouseholdMarket(dir.resolve("opening-" + count), count)) {
                var profile = world.profile();
                assertEquals(count, RunManifest.householdCount(profile.manifest().policyRunId()));
                var accounts = world.snapshot().accounts();
                BigDecimal cash = accounts.values().stream().map(CashLedger.CashAccount::cash).reduce(BigDecimal.ZERO, BigDecimal::add);
                if (total == null) total = cash;
                else assertEquals(total, cash);
                Set<String> householdAccounts = new HashSet<>();
                Set<String> names = new HashSet<>();
                BigDecimal residentCash = BigDecimal.ZERO;
                var prices = profile.registry().securities().stream()
                        .map(s -> s.initialReferencePrice().multiply(BigDecimal.valueOf(100))).sorted().toList();
                int tooLittleForOneLot = 0, canBuyAll = 0, needsToOpen = 0;
                var horizons = new HashSet<Integer>();
                var preferences = new HashSet<String>();
                for (int i = 1; i <= count; i++) {
                    String person = HouseholdMarketOpening.personId(i);
                    assertEquals(i, HouseholdMarketOpening.indexOf(person, count));
                    String account = HouseholdMarketOpening.accountId(i);
                    assertTrue(householdAccounts.add(account));
                    var party = profile.registry().parties().stream().filter(p -> p.partyId().equals(person)).findFirst().orElseThrow();
                    assertTrue(names.add(party.name()));
                    assertEquals(HouseholdMarketOpening.displayName(i), party.name());
                    assertEquals(person, accounts.get(account).ownerId());
                    var cashOnHand = accounts.get(account).cash();
                    if (cashOnHand.compareTo(prices.get(0)) < 0) {
                        tooLittleForOneLot++;
                        assertEquals(5, profile.registry().allocations().stream().filter(a -> account.equals(a.accountId())).count());
                    }
                    if (cashOnHand.compareTo(prices.get(prices.size()-1)) >= 0) {
                        canBuyAll++;
                        if (world.mayOpenPersonalSecuritiesAccount(person)) needsToOpen++;
                    }
                    var life = world.autonomyRoleObservation(person).at("/engineering/householdLife");
                    assertEquals(person, life.required("person").asText());
                    var savings = life.required("savingsPlan");
                    assertEquals(new BigDecimal(life.required("weeklyEssentialBill").asText())
                                    .multiply(BigDecimal.valueOf(savings.required("basicReserveWeeks").asInt())),
                            new BigDecimal(savings.required("targetCashReserve").asText()));
                    horizons.add(savings.required("investmentHorizonMonths").asInt());
                    preferences.add(savings.required("riskPreference").asText());
                    residentCash = residentCash.add(cashOnHand);
                }
                assertEquals(new BigDecimal("1000.00"), prices.get(0));
                assertEquals(new BigDecimal("1500.00"), prices.get(prices.size()-1));
                assertEquals(count/5, tooLittleForOneLot);
                assertEquals(4*count/5, canBuyAll);
                assertEquals(count/10, needsToOpen);
                assertTrue(horizons.containsAll(Set.of(6,12,18,24,36,48)));
                assertEquals(8, preferences.size());
                assertEquals(new BigDecimal("1200000.00"), residentCash);
                assertEquals(new BigDecimal("300000.00"), accounts.get("ACC-FUND").cash());
                assertEquals(new BigDecimal("300000.00"), accounts.get("RESIDENT-SERVICES").cash());
                assertEquals(10, profile.registry().securities().size());
                for (var s : profile.registry().securities()) {
                    assertEquals(100_000, s.issuedShares());
                    var allocations = profile.registry().allocations().stream().filter(a -> s.symbol().equals(a.symbol())).toList();
                    assertEquals(s.issuedShares(), allocations.stream().mapToLong(OpeningRegistry.ShareAllocation::quantity).sum());
                    var households = allocations.stream().filter(a -> householdAccounts.contains(a.accountId())).toList();
                    assertTrue(households.size() >= 11);
                    assertTrue(households.stream().allMatch(a -> a.quantity() < s.issuedShares() / 20));
                    assertEquals("historical-secondary-auction-v1", profile.manifest().dataVersions().get("fund-opening-share-source"));
                    assertEquals(50_000, households.stream().mapToLong(OpeningRegistry.ShareAllocation::quantity).sum());
                    assertTrue(households.stream().allMatch(a -> a.quantity() % 100 == 0 && a.classification() == OpeningRegistry.ShareClass.FLOAT));
                }
            }
        }
        assertEquals(RunManifest.BOARD_AUDIENCE_RUN_ID, RunManifest.standardTenCompanyRuns().get(0));
    }

    @Test void voluntaryOpeningRetainsCashAndStrictlyReplays() throws Exception {
        Path journal = dir.resolve("voluntary");
        String person = HouseholdMarketOpening.personId(20), account = HouseholdMarketOpening.accountId(20);
        BigDecimal cash;
        long position;
        try (var world = ComposedIndustryScenario.openHouseholdMarket(journal, 30)) {
            cash = world.snapshot().accounts().get(account).cash();
            assertTrue(world.mayOpenPersonalSecuritiesAccount(person));
            assertTrue(world.autonomyRoleObservation(person, null, null, null, DecisionRun.PERSONAL_ACCOUNT_GUIDE_V1)
                    .at("/tools").toString().contains("personal.account.open"));
            world.openRoleSession(person).openPersonalSecuritiesAccount();
            world.advanceTo(world.pendingPersonalAccountOpening(person));
            assertFalse(world.mayOpenPersonalSecuritiesAccount(person));
            assertEquals(cash, world.snapshot().accounts().get(account).cash());
            assertTrue(world.roleView(person).accounts().stream().anyMatch(a -> account.equals(a.accountId())));
            position = world.snapshot().position();
        }
        assertThrows(java.io.IOException.class, () -> ComposedIndustryScenario.openHouseholdMarket(journal, 100));
        try (var world = ComposedIndustryScenario.openHouseholdMarket(journal, 30)) {
            assertEquals(position, world.snapshot().position());
            assertEquals(cash, world.snapshot().accounts().get(account).cash());
            assertFalse(world.mayOpenPersonalSecuritiesAccount(person));
        }
    }
}
