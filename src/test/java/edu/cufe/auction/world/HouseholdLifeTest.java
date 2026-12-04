package edu.cufe.auction.world;

import com.fasterxml.jackson.databind.ObjectMapper;
import edu.cufe.auction.world.composed.ComposedIndustryScenario;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;
import static org.junit.jupiter.api.Assertions.*;

class HouseholdLifeTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    @TempDir Path temp;

    @Test void bothSizesAllocateTheSameContractTotalsAndIgnoreLegacyRuns() {
        for (int count : new int[]{30,100}) {
            var used = new HashSet<String>();
            BigDecimal income = BigDecimal.ZERO, cost = BigDecimal.ZERO;
            int emergencies=0;
            long after = 0;
            for (HouseholdLife.Obligation bill; (bill=HouseholdLife.nextObligation(count,after,7*HouseholdLife.DAY,used))!=null;) {
                assertTrue(used.add(bill.id()));
                assertTrue(bill.due()>after);
                after=bill.due();
                if (bill.id().contains(":emergency:")) emergencies++;
                else if (HouseholdLife.SERVICES.equals(bill.from())) income=income.add(bill.amount());
                else cost=cost.add(bill.amount());
            }
            assertTrue(emergencies>0);
            assertEquals(2*count+emergencies, used.size());
            assertEquals(new BigDecimal("68000.00"),income);
            assertEquals(new BigDecimal("63000.00"),cost);
        }
        assertNull(HouseholdLife.nextObligation(0,0,7*HouseholdLife.DAY,Set.of()));
    }

    @Test void leakingPipeUsesContractPartsAndLaborOnlyForResidentResponsibleForRepairs() throws Exception {
        Path file=temp.resolve("repair.journal");
        String person=HouseholdMarketOpening.personId(28), account=HouseholdMarketOpening.accountId(28);
        long at=12*3_600_000L+28_000;
        WorldRuntime.Snapshot end;
        try (var world=ComposedIndustryScenario.openHouseholdMarket(file,30)) {
            assertTrue(world.autonomyRoleObservation(person).at("/engineering/householdLife/dwelling").asText().contains("旧管网"));
            assertEquals("household-liquidity-and-living-costs-v3",world.profile().manifest().dataVersions().get("resident-opening"));
            assertTrue(world.autonomyRoleObservation("nina").at("/engineering/householdLife/emergencyContract").asText().contains("房东承担"));
            world.advanceTo(at-1);
            var payer=world.snapshot().accounts().get(account).cash();
            var provider=world.snapshot().accounts().get(HouseholdLife.SERVICES).cash();
            assertFalse(world.snapshot().delivered().stream().anyMatch(n->n.taskId().contains(":emergency:")));
            world.advanceTo(at+1);
            var receipt=world.snapshot().delivered().stream().filter(n->n.taskId().equals("resident-life:28:emergency:0")).findFirst().orElseThrow();
            assertTrue(receipt.accepted());
            assertEquals(new BigDecimal("1290.00"),receipt.amount());
            assertEquals(payer.subtract(receipt.amount()),world.snapshot().accounts().get(account).cash());
            assertEquals(provider.add(receipt.amount()),world.snapshot().accounts().get(HouseholdLife.SERVICES).cash());
            assertTrue(world.snapshot().exchange().orElseThrow().trades().isEmpty());
            end=world.snapshot();
        }
        try(var restored=ComposedIndustryScenario.openHouseholdMarket(file,30)) { assertEquals(end,restored.snapshot()); }
    }

    @Test void voluntaryPaymentAndPaydayMoveActualCashAndRestoreExactlyOnce() throws Exception {
        Path file=temp.resolve("residents.journal");
        WorldRuntime.Snapshot end;
        try (var world=ComposedIndustryScenario.openHouseholdMarket(file,30)) {
            long now=world.snapshot().timeMillis();
            var first=HouseholdLife.nextObligation(30,now,HouseholdLife.DAY,Set.of());
            assertNotNull(first);
            BigDecimal payer=world.snapshot().accounts().get(first.from()).cash();
            BigDecimal recipient=world.snapshot().accounts().get(first.to()).cash();
            world.advanceTo(first.due()+1);
            assertEquals(payer.subtract(first.amount()),world.snapshot().accounts().get(first.from()).cash());
            assertEquals(recipient.add(first.amount()),world.snapshot().accounts().get(first.to()).cash());
            var before=world.snapshot().accounts().get("HOUSE-NINA").cash();
            var counterparty=world.snapshot().accounts().get(HouseholdLife.SERVICES).cash();
            var offer=world.autonomyRoleObservation("nina").at("/engineering/householdLife/serviceOffer");
            assertEquals("3400.00",offer.path("amount").asText());
            String id=offer.required("id").asText();
            assertEquals("nina",world.autonomyRoleObservation("nina").at("/engineering/householdLife/person").textValue());
            var cashInstruction=PersonalMarketTest.decide(world,"nina","purchase",HouseholdLife.PAY,
                    JSON.createObjectNode().put("offerId",id));
            assertNotNull(cashInstruction);
            world.advanceTo(cashInstruction.dueMillis()+1);
            assertEquals(before.subtract(new BigDecimal("3400.00")),world.snapshot().accounts().get("HOUSE-NINA").cash());
            assertEquals(counterparty.add(new BigDecimal("3400.00")),world.snapshot().accounts().get(HouseholdLife.SERVICES).cash());
            var life=world.autonomyRoleObservation("nina").at("/engineering/householdLife");
            assertFalse(life.has("serviceOffer"));
            assertTrue(life.path("recentReceipts").findValuesAsText("id").contains(cashInstruction.taskId()));
            assertTrue(world.snapshot().exchange().orElseThrow().orders().isEmpty());
            end=world.snapshot();
        }
        try (var restored=ComposedIndustryScenario.openHouseholdMarket(file,30)) {
            assertEquals(end,restored.snapshot());
            restored.advanceTo(end.timeMillis());
            assertEquals(end,restored.snapshot());
        }
    }

    @Test void failedLivingBillCanBeDeferredThenPaidWithoutSellingAnyShares() throws Exception {
        Path file=temp.resolve("cash-shortfall.journal");
        WorldRuntime.Snapshot end;
        try (var world=ComposedIndustryScenario.openHouseholdMarket(file,100)) {
            String account=HouseholdMarketOpening.accountId(3);
            var old=world.snapshot().accounts().get(account).cash();
            assertEquals(new BigDecimal("129.09"),old);
            assertEquals(5800,world.profile().registry().allocations().stream()
                    .filter(a->a.accountId().equals(account)).mapToLong(OpeningRegistry.ShareAllocation::quantity).sum());
            long due=17*3_600_000L+3000;
            world.advanceTo(due+1);
            var notice=world.snapshot().delivered().stream().filter(r->r.taskId().equals("resident-life:3:living:0"))
                    .findFirst().orElseThrow();
            assertFalse(notice.accepted());
            assertEquals(new BigDecimal("451.84"),notice.amount());
            assertEquals(old,world.snapshot().accounts().get(account).cash());
            var offer=world.autonomyRoleObservation("omar").at("/engineering/householdLife/serviceOffer");
            assertEquals(notice.amount().toPlainString(),offer.required("amount").textValue());
            String ref=offer.required("id").textValue();
            var failed=PersonalMarketTest.decide(world,"omar","unfunded",HouseholdLife.PAY,JSON.createObjectNode().put("offerId",ref));
            assertNotNull(failed);
            world.advanceTo(failed.dueMillis()+1);
            assertFalse(world.snapshot().delivered().stream().filter(r->failed.taskId().equals(r.taskId())).findFirst().orElseThrow().accepted());
            assertEquals(ref,world.autonomyRoleObservation("omar").at("/engineering/householdLife/serviceOffer/id").asText());
            long dueFromWork=5*HouseholdLife.DAY+8*3_600_000L+3000;
            world.advanceTo(dueFromWork+1);
            var before=world.snapshot().accounts().get(account).cash();
            assertEquals(old.add(new BigDecimal("520.07")),before);
            var paid=PersonalMarketTest.decide(world,"omar","funded",HouseholdLife.PAY,JSON.createObjectNode().put("offerId",ref));
            assertNotNull(paid);
            world.advanceTo(paid.dueMillis()+1);
            assertEquals(before.subtract(notice.amount()),world.snapshot().accounts().get(account).cash());
            assertFalse(ref.equals(world.autonomyRoleObservation("omar").at("/engineering/householdLife/serviceOffer/id").asText()));
            assertNull(HouseholdLife.offer(100,2,3*HouseholdLife.DAY));
            assertTrue(world.snapshot().exchange().orElseThrow().trades().isEmpty());
            end=world.snapshot();
        }
        try (var restored=ComposedIndustryScenario.openHouseholdMarket(file,100)) {
            assertEquals(end,restored.snapshot());
        }
    }
}
