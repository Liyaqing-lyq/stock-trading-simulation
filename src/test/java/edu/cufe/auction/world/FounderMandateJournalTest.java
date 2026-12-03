package edu.cufe.auction.world;

import edu.cufe.auction.world.composed.ComposedIndustryScenario;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class FounderMandateJournalTest {
    @TempDir Path dir;

    private static FounderTradingMandates.Grant grant(FounderTradingMandates.Seat seat, long now, long end) {
        return new FounderTradingMandates.Grant("signed-" + seat.accountId(), seat.ownerId(), seat.accountId(),
                seat.symbol(), seat.personPartyId(), List.of(FounderTradingMandates.Permission.LIMIT_BUY,
                FounderTradingMandates.Permission.LIMIT_SELL, FounderTradingMandates.Permission.CANCEL), now, end, null);
    }

    @Test void eachPrincipalRegistersOnceWithoutAlteringPropertyOrAnEarlierByte() throws Exception {
        var journal = dir.resolve("world.journal");
        try (var ignored = ComposedIndustryScenario.openBoardAudienceTenCompanyStudy(journal)) {
            assertTrue(ignored.snapshot().roles().orElseThrow().access().founderGrants().isEmpty());
        }
        byte[] original = Files.readAllBytes(journal);
        long cutoff;
        List<FounderTradingMandates.Grant> recorded;
        try (var world = ComposedIndustryScenario.openBoardAudienceTenCompanyStudy(journal)) {
            var opening = world.snapshot();
            long now = opening.timeMillis();
            var seats = FounderTradingMandates.SEATS;
            assertEquals(9, seats.size());
            for (var seat : seats) {
                var authorization = grant(seat, now, now + 90L * 86_400_000L);
                long before = world.snapshot().position();
                long registered = world.registerFounderMandate(before, authorization);
                assertEquals(before + 1, registered);
                assertEquals(registered, world.registerFounderMandate(before, authorization));
            }
            var finish = world.snapshot();
            assertEquals(opening.accounts(), finish.accounts());
            assertEquals(opening.securities(), finish.securities());
            assertEquals(opening.exchange(), finish.exchange());
            assertEquals(opening.pending(), finish.pending());
            assertEquals(opening.roles().orElseThrow().access().personAccounts(),
                    finish.roles().orElseThrow().access().personAccounts());
            cutoff = finish.position();
            recorded = finish.roles().orElseThrow().access().founderGrants();
            assertEquals(9, recorded.size());
        }
        assertArrayEquals(original, Arrays.copyOf(Files.readAllBytes(journal), original.length));
        try (var world = ComposedIndustryScenario.openBoardAudienceTenCompanyStudy(journal)) {
            assertEquals(cutoff, world.snapshot().position());
            assertEquals(recorded, world.snapshot().roles().orElseThrow().access().founderGrants());
        }
    }

    @Test void staleAndConflictingCommandsCannotGrantAndRevocationReplaysAtItsOriginalTime() throws Exception {
        var journal = dir.resolve("revoke.journal");
        var seat = FounderTradingMandates.SEATS.get(0);
        long revokedAt, cut;
        try (var world = ComposedIndustryScenario.openBoardAudienceTenCompanyStudy(journal)) {
            long p = world.snapshot().position(), now = world.snapshot().timeMillis();
            var authorization = grant(seat, now, now + 5_000);
            assertThrows(IllegalStateException.class, () -> world.registerFounderMandate(p - 1, authorization));
            assertEquals(p, world.snapshot().position());
            world.registerFounderMandate(p, authorization);
            assertThrows(IllegalStateException.class, () -> world.registerFounderMandate(p, grant(seat, now, now + 10_000)));
            world.advanceTo(now + 1);
            revokedAt = world.snapshot().timeMillis();
            long before = world.snapshot().position();
            cut = world.revokeFounderMandate(before, authorization.grantId());
            assertEquals(cut, world.revokeFounderMandate(before, authorization.grantId()));
        }
        try (var world = ComposedIndustryScenario.openBoardAudienceTenCompanyStudy(journal)) {
            var access = world.snapshot().roles().orElseThrow().access();
            assertEquals(cut, world.snapshot().position());
            assertEquals(revokedAt, access.founderGrants().get(0).revokedAt().longValue());
            assertTrue(FounderTradingMandates.activeFor(access, seat.personPartyId(), revokedAt).isEmpty());
        }
    }

    @Test void aReencodedGrantFrameStillNeedsTheRegisteredDocument() throws Exception {
        Path source = dir.resolve("source.journal"), altered = dir.resolve("changed.journal");
        var seat = FounderTradingMandates.SEATS.get(0);
        try (var world = ComposedIndustryScenario.openBoardAudienceTenCompanyStudy(source)) {
            var initial = world.snapshot();
            world.registerFounderMandate(initial.position(), grant(seat, initial.timeMillis(), initial.timeMillis() + 10_000));
        }
        var scan = WorldJournalScanner.scan(source);
        try (var writer = new WorldJournal(altered, scan.runId())) {
            for (var commit : scan.commits()) {
                var events = commit.events().stream().map(e -> e.type().equals("FOUNDER_TRADING_MANDATE_V1")
                        ? new WorldEvent(e.eventId(), e.type(), e.payload().replace(seat.personPartyId(), "nina")) : e).toList();
                writer.commit(commit.commandId(), commit.commandContent(), commit.result(), events);
            }
        }
        assertThrows(IOException.class, () -> ComposedIndustryScenario.openBoardAudienceTenCompanyStudy(altered));
    }

    @Test void onlyTheNamedRepresentativeSeesThePrincipalsCostInTheFrozenDecision() throws Exception {
        var source = dir.resolve("visible.journal");
        var seat = FounderTradingMandates.SEATS.get(0);
        var outsider = FounderTradingMandates.SEATS.get(1);
        try (var world = ComposedIndustryScenario.openBoardAudienceTenCompanyStudy(source)) {
            var at = world.snapshot();
            world.registerFounderMandate(at.position(), grant(seat, at.timeMillis(), at.timeMillis() + 60_000));
            world.beginDecisionSession("named-office");
            var route = new DecisionModel.Route("trading","key-1","deepseek-flash",1,25,1_000_000,2048,1);
            world.openDecisions("visible",List.of(new DecisionRun.Request(seat.personPartyId(),"representative","wake",route,
                    DecisionRun.MARKET_OBSERVATION_V1),new DecisionRun.Request(outsider.personPartyId(),"neighbour","wake",route,
                    DecisionRun.MARKET_OBSERVATION_V1)));
            var decisions = world.snapshot().decisions().orElseThrow().state();
            var mapper = new ObjectMapper();
            var representative = mapper.readTree(DecisionModel.decision(decisions,"representative").orElseThrow().inputText());
            var costs = representative.at("/engineering/marketDecisionFacts/holdingCosts");
            assertEquals(1, costs.size());
            assertEquals(seat.accountId(), costs.get(0).required("accountId").textValue());
            assertEquals(seat.symbol(), costs.get(0).required("symbol").textValue());
            assertNotNull(costs.get(0).required("bookCost").textValue());
            assertTrue(representative.at("/profile/accounts").isEmpty());
            var other = mapper.readTree(DecisionModel.decision(decisions,"neighbour").orElseThrow().inputText());
            assertTrue(other.at("/engineering/marketDecisionFacts/holdingCosts").isMissingNode());
        }
    }
}
