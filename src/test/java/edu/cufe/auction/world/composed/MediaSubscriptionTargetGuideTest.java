package edu.cufe.auction.world.composed;

import com.fasterxml.jackson.databind.JsonNode;
import edu.cufe.auction.world.DecisionRun;
import edu.cufe.auction.world.MediaSubscriptionsTest;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static edu.cufe.auction.world.composed.IssuerCreditDecisionTest.*;
import static org.junit.jupiter.api.Assertions.*;

class MediaSubscriptionTargetGuideTest {
    @TempDir Path dir;
    private static final String GUIDE = DecisionRun.MEDIA_SUBSCRIPTION_TARGET_GUIDE_V1;
    private static final String RELEASE = "media.subscription.releaseTurn";
    private static final String TURN = "engineering.mediaSubscriptions.releasableTurns[].turnId";
    private static final String PAPER = "engineering.mediaSubscriptions.offers[].organization";

    private static JsonNode entry(JsonNode input, String tool) {
        for (var row : input.required("tools")) if (row.required("name").asText().equals(tool)) return row;
        throw new AssertionError(tool);
    }

    @Test void onlyTheSpeakerCanAuthorizeAnEndedTurnAndTheFrozenMenuIdentifiesTheRequiredKey() throws Exception {
        Path file = dir.resolve("speaker.journal");
        try (var w = ComposedIndustryScenario.openBoardAudienceTenCompanyStudy(file)) {
            w.advanceTo(34_200_000L);
            w.scheduleMediaSubscription("nina", "JOIN", "wire", "subscribe");
            w.advanceTo(w.snapshot().timeMillis() + 1_000);
            String turn = MediaSubscriptionsTest.closedTurn(w);
            var old = w.autonomyRoleObservation("rita", null, null, null, DecisionRun.BOARD_BUDGET_SCOPE_GUIDE_V1);
            assertFalse(entry(old, RELEASE).has("targetSource"));
            var input = w.autonomyRoleObservation("rita", null, null, null, GUIDE);
            assertEquals(TURN, entry(input, RELEASE).required("targetSource").asText());
            for (String tool : new String[]{"media.subscription.join", "media.subscription.leave"})
                assertEquals(PAPER, entry(input, tool).required("targetSource").asText());
            var visible = input.at("/engineering/mediaSubscriptions/releasableTurns/0");
            assertEquals(turn, visible.required("turnId").asText());
            String paper = visible.required("organization").asText();
            assertEquals("wire", paper);
            assertFalse(tool(w.autonomyRoleObservation("nina", null, null, null, GUIDE), RELEASE));
            assertThrows(IllegalArgumentException.class, () -> w.scheduleMediaSubscription("rita", "RELEASE_TURN", paper, "not-a-turn"));
            assertNull(decide(w, "rita", "wrong-paper", RELEASE, JSON.createObjectNode().put("target", paper), GUIDE));
            assertTrue(view(w, "rita").at("/engineering/deliberation/lastActionResult/protocolReason").asText().contains(TURN));
            assertNull(decide(w, "investor", "others-words", RELEASE, JSON.createObjectNode().put("target", turn), GUIDE));
            assertTrue(JSON.valueToTree(w.mediaSubscriptionsOf("nina")).required("deliveries").isEmpty());
            var ref = decide(w, "rita", "speaker-consent", RELEASE, JSON.createObjectNode().put("target", turn), GUIDE);
            assertNotNull(ref);
            w.advanceTo(ref.dueMillis());
            assertTrue(w.snapshot().trading().orElseThrow().report(ref.taskId()).accepted());
        }
        try (var w = ComposedIndustryScenario.openBoardAudienceTenCompanyStudy(file)) {
            var deliveries = JSON.valueToTree(w.mediaSubscriptionsOf("nina")).required("deliveries");
            assertEquals(1, deliveries.size());
            assertEquals("rita", deliveries.get(0).required("speakerPartyId").asText());
            assertTrue(JSON.valueToTree(w.mediaSubscriptionsOf("rita")).required("releasableTurns").isEmpty());
        }
    }
}
