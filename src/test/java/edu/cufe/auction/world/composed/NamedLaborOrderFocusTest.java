package edu.cufe.auction.world.composed;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import edu.cufe.auction.model.Side;
import edu.cufe.auction.world.PersonalOrderDesk;
import edu.cufe.auction.world.WorldRuntime;
import java.math.BigDecimal;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;

class NamedLaborOrderFocusTest {
    @TempDir Path dir;

    private static PersonalOrderDesk.Instruction bid(String account) {
        return new PersonalOrderDesk.Instruction("LIMIT", account, "AGED", Side.BUY, new BigDecimal("9.00"), 1, null);
    }

    private static void invite(WorldRuntime world, String opportunity) throws Exception {
        long now = world.snapshot().timeMillis();
        var terms = JsonNodeFactory.instance.objectNode().put("companyPartyId","eng-a").put("offerId",opportunity)
                .put("workerPartyId","nina").put("opportunityId",opportunity).put("wage","75.00")
                .put("acceptByMillis",now + 900_000).put("deliverByMillis",now + 3_600_000);
        var receipt = world.scheduleNamedLabor(world.openRoleSession("bob"), now, "invite-" + opportunity, "labor.propose", terms);
        world.advanceTo(Long.parseLong(receipt.get("dueTimeMillis")));
    }

    @Test void signedLaborAndStockOrdersRespectOnePersonsTimeInEitherOrder() throws Exception {
        var fixture = NamedLaborFixture.prepare(dir);
        var first = JsonNodeFactory.instance.objectNode().put("offerId","A1");
        var second = JsonNodeFactory.instance.objectNode().put("offerId","A2");
        try (var w = fixture.open()) {
            w.advanceTo(34_200_000);
            invite(w, "A1");
            long start = w.snapshot().timeMillis();
            var sign = w.scheduleNamedLabor(w.openRoleSession("nina"),start,"sign-first","labor.accept",first);
            assertEquals(sign, w.scheduleNamedLabor(w.openRoleSession("nina"),start,"sign-first","labor.accept",first));
            assertThrows(IllegalArgumentException.class, () -> PersonalOrderDesk.schedule(w,"nina",start,"own-bid",bid("HOUSE-NINA")));
            var other = PersonalOrderDesk.schedule(w,"omar",start,"other-bid",bid("HOUSE-OMAR"));
            w.advanceTo(Long.parseLong(sign.get("dueTimeMillis")));
            assertEquals("ACCEPTED", w.taskCommitResult(other.get("receipt").substring("SCHEDULED:".length())));
            var order = PersonalOrderDesk.schedule(w,"nina",w.snapshot().timeMillis(),"own-bid",bid("HOUSE-NINA"));
            w.advanceTo(Long.parseLong(order.get("dueTimeMillis")));
            invite(w, "A2");
            long next = w.snapshot().timeMillis();
            String orderRef = PersonalOrderDesk.view(w,"nina").at("/openOrders/0/orderRef").asText();
            var cancel = new PersonalOrderDesk.Instruction("CANCEL","HOUSE-NINA",null,null,null,0,orderRef);
            var receipt = PersonalOrderDesk.schedule(w,"nina",next,"cancel",cancel);
            assertThrows(IllegalArgumentException.class, () -> w.scheduleNamedLabor(w.openRoleSession("nina"),next,"sign-next","labor.accept",second));
            assertEquals(receipt, PersonalOrderDesk.schedule(w,"nina",next,"cancel",cancel));
            w.advanceTo(Long.parseLong(receipt.get("dueTimeMillis")));
            long free = w.snapshot().timeMillis();
            var signed = w.scheduleNamedLabor(w.openRoleSession("nina"),free,"sign-next","labor.accept",second);
            assertEquals(receipt, PersonalOrderDesk.schedule(w,"nina",next,"cancel",cancel));
            w.advanceTo(Long.parseLong(signed.get("dueTimeMillis")));
        }
        try (var w = fixture.open()) {
            assertEquals("ACCEPTED",w.namedLaborView("nina").at("/contracts/1/status").asText());
            assertTrue(PersonalOrderDesk.view(w,"nina").path("openOrders").isEmpty());
        }
    }
}
