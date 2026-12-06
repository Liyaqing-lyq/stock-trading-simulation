package edu.cufe.auction.world;

import com.fasterxml.jackson.databind.JsonNode;
import edu.cufe.auction.world.composed.CompanyOpeningDocuments;
import edu.cufe.auction.world.composed.ComposedIndustryScenario;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static edu.cufe.auction.world.composed.ComposedManufacturingThreeScenario.*;
import static org.junit.jupiter.api.Assertions.*;

class HouseholdIssuerReadingTest {
    private static final String READER = "household-018";

    @Test void joinsOnlyCompletedPublicReadingsToTheirOwnIssuer(@TempDir Path temp) throws Exception {
        Path journal = temp.resolve("residents.journal");
        JsonNode finalSources;
        try (var world = ComposedIndustryScenario.openHouseholdMarket(journal, 30)) {
            world.advanceTo(34_200_000);
            long now = world.snapshot().timeMillis(), cutoff = now + 100;
            world.openRoleSession(TECH_DIRECTORS.get(0)).reportOrders("orders", "orders-task", now + 2,
                    new WorldRoleSession.ReportDraft(TECH, cutoff));
            world.schedulePublishDocument("private", "private-task", now + 3, "private-note", "investor",
                    InformationModel.Audience.direct(READER), "经营情况", "本人交流", "私信", 1, List.of());
            world.advanceTo(cutoff + 1);
            String orders = world.beliefRun().orElseThrow().factClaims().get(0).docId();
            assertEquals(0, readings(world, READER).size());
            read(world, "private-note");
            assertEquals(0, readings(world, READER).size());
            read(world, CompanyOpeningDocuments.documentId(TECH));
            assertEquals("开局章程", readings(world, READER).get(0).required("kind").asText());
            read(world, orders);
            finalSources = readings(world, READER);
            assertEquals(2, finalSources.size());
            for (var row : finalSources) {
                assertEquals(TECH_SYMBOL, row.required("symbol").textValue());
                assertEquals(1, row.required("version").intValue());
                assertTrue(row.required("completedAt").longValue() > cutoff);
                assertFalse(row.has("body"));
            }
            assertTrue(finalSources.toString().contains("订单公告"));
            assertEquals(0, readings(world, "household-017").size());
            assertTrue(world.autonomyRoleObservation(READER, null, null, null, DecisionRun.LABOR_RECRUITMENT_GUIDE_V1)
                    .at("/engineering/householdValuation").isMissingNode());
        }
        try (var restored = ComposedIndustryScenario.openHouseholdMarket(journal, 30)) {
            assertEquals(finalSources, readings(restored, READER));
        }
    }

    private static JsonNode readings(WorldRuntime world, String person) throws Exception {
        return world.autonomyRoleObservation(person, null, null, null, DecisionRun.HOUSEHOLD_MARKET_GUIDE_V1)
                .required("engineering").required("householdValuation").required("issuerReadings");
    }

    private static void read(WorldRuntime world, String doc) throws Exception {
        long start = world.snapshot().timeMillis() + 1;
        String id = "read-" + start;
        world.openRoleSession(READER).startReading(id, id, start, doc, 1);
        world.advanceTo(start);
        long due = world.roleView(READER).readings().stream().filter(row -> row.ref().docId().equals(doc))
                .findFirst().orElseThrow().dueAt();
        world.advanceTo(due);
        assertTrue(world.canCite(READER, doc, 1));
    }
}
