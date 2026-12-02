package edu.cufe.auction.world;

import edu.cufe.auction.model.OrderType;
import edu.cufe.auction.model.Side;
import edu.cufe.auction.world.FounderTradingMandates.Grant;
import edu.cufe.auction.world.FounderTradingMandates.Permission;
import edu.cufe.auction.world.FounderTradingMandates.Seat;
import edu.cufe.auction.world.composed.ComposedIndustryScenario;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.List;

import static edu.cufe.auction.world.FounderTradingMandates.*;
import static org.junit.jupiter.api.Assertions.*;

class FounderTradingMandatesTest {
    @TempDir Path dir;
    OpeningRegistry opening;
    RoleAccess.State initial;
    Seat seat = SEATS.get(0);

    @BeforeEach void openActualRegistry() throws Exception {
        try (var world = ComposedIndustryScenario.openBoardAudienceTenCompanyStudy(dir.resolve("opening.journal"))) {
            opening = world.openingRegistry().orElseThrow();
            initial = world.snapshot().roles().orElseThrow().access();
        }
    }

    Grant grant(Seat source, String id, String person, long start, long end) {
        return new Grant(id, source.ownerId(), source.accountId(), source.symbol(), person,
                List.of(Permission.LIMIT_SELL, Permission.CANCEL), start, end, null);
    }

    @Test void allNineHaveOriginalFloatAndDistinctRegisteredPeopleAndLegacyStateKeepsItsBytes() {
        var original = RoleAccess.toJson(initial);
        assertFalse(original.contains("founderGrants"));
        assertEquals(original, RoleAccess.toJson(RoleAccess.fromJson(original)));
        var state = initial;
        for (Seat row : SEATS) {
            state = register(opening, state, grant(row,row.ownerId(),row.personPartyId(),12,55),12);
        }
        assertEquals(9, state.founderGrants().size());
        assertEquals(9, state.founderGrants().stream().map(Grant::personPartyId).distinct().count());
        assertEquals(9, state.founderGrants().stream().map(Grant::accountId).distinct().count());
        assertEquals(state, RoleAccess.fromJson(RoleAccess.toJson(state)));
        assertTrue(initial.founderGrants().isEmpty());
    }

    @Test void expiryDirectionOwnerSymbolPersonAndCancellationAreCheckedAtExecution() {
        Grant g = grant(seat,"first",seat.personPartyId(),10,30);
        var state = register(opening, initial, g,5);
        for (long denied : List.of(9L,30L,31L)) assertTrue(activeFor(state,g.personPartyId(),denied).isEmpty());
        assertEquals(g, activeFor(state,g.personPartyId(),10).orElseThrow());
        assertTrue(canOrder(state,g.grantId(),g.personPartyId(),g.ownerId(),g.accountId(),g.symbol(),Side.SELL,29));
        assertFalse(canOrder(state,g.grantId(),g.personPartyId(),g.ownerId(),g.accountId(),g.symbol(),Side.BUY,10));
        assertFalse(canOrder(state,"other",g.personPartyId(),g.ownerId(),g.accountId(),g.symbol(),Side.SELL,10));
        assertFalse(canOrder(state,g.grantId(),"nina",g.ownerId(),g.accountId(),g.symbol(),Side.SELL,10));
        assertFalse(canOrder(state,g.grantId(),g.personPartyId(),"investor",g.accountId(),g.symbol(),Side.SELL,10));
        assertFalse(canOrder(state,g.grantId(),g.personPartyId(),g.ownerId(),"INV",g.symbol(),Side.SELL,10));
        assertFalse(canOrder(state,g.grantId(),g.personPartyId(),g.ownerId(),g.accountId(),"CUFE-A",Side.SELL,10));
        assertTrue(canCancel(state,g.grantId(),g.personPartyId(),order(g.accountId(),g.symbol(),true),10));
        assertFalse(canCancel(state,g.grantId(),g.personPartyId(),order("INV",g.symbol(),true),10));
        assertFalse(canCancel(state,g.grantId(),g.personPartyId(),order(g.accountId(),"CUFE-A",true),10));
        assertFalse(canCancel(state,g.grantId(),g.personPartyId(),order(g.accountId(),g.symbol(),false),10));
        assertFalse(canCancel(state,g.grantId(),g.personPartyId(),order(g.accountId(),g.symbol(),true),30));
        Grant buy = new Grant("buy",g.ownerId(),g.accountId(),g.symbol(),g.personPartyId(),
                List.of(Permission.LIMIT_BUY),30,50,null);
        var next = register(opening,state,buy,30);
        assertTrue(canOrder(next,buy.grantId(),g.personPartyId(),g.ownerId(),g.accountId(),g.symbol(),Side.BUY,30));
        assertFalse(canCancel(next,buy.grantId(),g.personPartyId(),order(g.accountId(),g.symbol(),true),30));
    }

    WorldExchange.Order order(String account, String symbol, boolean active) {
        return new WorldExchange.Order(1,"task","cmd",account,symbol,Side.BUY,OrderType.LIMIT,BigDecimal.TEN,
                2,0,1,null,active ? WorldExchange.OrderStatus.ACTIVE : WorldExchange.OrderStatus.CANCELLED,10);
    }

    @Test void newRegistrationCannotBackdateTakeAnotherAccountOrReuseAnActiveSeatOrPerson() {
        Grant g=grant(seat,"active",seat.personPartyId(),10,30);
        assertThrows(IllegalArgumentException.class,()->register(opening,initial,g,11));
        assertThrows(IllegalArgumentException.class,()->register(opening,initial,grant(seat,"x","unknown",10,30),10));
        assertThrows(IllegalArgumentException.class,()->register(opening,initial,grant(seat,"x","research-system",10,30),10));
        assertThrows(IllegalArgumentException.class,()->register(opening,initial,grant(seat,"x","aged-company",10,30),10));
        assertThrows(IllegalArgumentException.class,()->new Grant("x",g.ownerId(),"ACC-FUND",g.symbol(),
                g.personPartyId(),g.permissions(),10,30,null));
        var locked = opening.allocations().stream().map(a -> a.accountId().equals(g.accountId())
                ? new OpeningRegistry.ShareAllocation(a.accountId(),a.symbol(),a.quantity(),a.costPrice(),OpeningRegistry.ShareClass.LOCKED)
                : a).toList();
        var untradeable = new OpeningRegistry(opening.parties(),opening.owners(),opening.securities(),locked);
        assertThrows(IllegalArgumentException.class,()->register(untradeable,initial,g,10));
        assertThrows(IllegalArgumentException.class,()->new RoleAccess.State(List.of(),List.of(),List.of(),List.of(),List.of(g)));
        var state=register(opening,initial,g,10);
        assertThrows(IllegalArgumentException.class,()->register(opening,state,grant(seat,"overlap","nina",29,40),20));
        assertThrows(IllegalArgumentException.class,()->register(opening,state,grant(SEATS.get(1),"other",g.personPartyId(),20,40),20));
        assertThrows(IllegalArgumentException.class,()->register(opening,state,grant(seat,"active","nina",30,40),30));
        assertThrows(IllegalArgumentException.class,()->revoke(state,"unknown",20));
        assertThrows(IllegalArgumentException.class,()->revoke(state,"active",30));
        var revoked=revoke(state,"active",20);
        assertEquals(g.grantId(),activeFor(revoked,g.personPartyId(),19).orElseThrow().grantId());
        assertTrue(activeFor(revoked,g.personPartyId(),20).isEmpty());
        assertThrows(IllegalArgumentException.class,()->revoke(revoked,"active",20));
        assertEquals("nina",activeFor(register(opening,revoked,grant(seat,"next","nina",20,40),20),"nina",20)
                .orElseThrow().personPartyId());
    }

    @Test void unrelatedAppointmentChangesKeepGrantsAndWithdrawnFutureGrantNeverActivates() {
        var future=grant(seat,"future",seat.personPartyId(),25,50);
        var state=register(opening,initial,future,0);
        var ap=state.appointments().stream().filter(a->a.activeAt(1)).findFirst().orElseThrow();
        var moved=RoleAccess.revoke(state,ap.id(),1);
        var restored=RoleAccess.appoint(opening,moved,"replacement",ap.personPartyId(),ap.organizationPartyId(),
                ap.role(),1,2,1);
        assertEquals(state.founderGrants(),restored.founderGrants());
        var revoked=revoke(restored,"future",2);
        assertTrue(activeFor(revoked,seat.personPartyId(),25).isEmpty());
        assertEquals(2L,revoked.founderGrants().get(0).revokedAt());
    }
}
