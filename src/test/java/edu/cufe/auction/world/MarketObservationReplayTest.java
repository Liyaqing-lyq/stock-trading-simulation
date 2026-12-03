package edu.cufe.auction.world;

import com.fasterxml.jackson.databind.ObjectMapper;
import edu.cufe.auction.world.composed.ComposedIndustryScenario;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class MarketObservationReplayTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    @TempDir Path dir;

    @Test void sameJournalRebuildsEachVersionAndChargesForExactlyTheInputSent() throws Exception {
        Path journal = dir.resolve("world.journal");
        var route = new DecisionModel.Route("media", "key-1", "deepseek-flash", 1, 20, 1_000_000, 2048, 4);
        String enhanced;
        String original;
        long position;
        try (var world = ComposedIndustryScenario.openBoardAudienceTenCompanyStudy(journal)) {
            world.beginDecisionSession("session");
            world.openDecisions("decisions", List.of(new DecisionRun.Request("investor", "household", "wake", route,
                            DecisionRun.MARKET_OBSERVATION_V1), new DecisionRun.Request("nina", "prior-policy", "wake", route),
                    new DecisionRun.Request("carol", "fund", "wake", route, DecisionRun.MARKET_OBSERVATION_V1)));
            var run = world.snapshot().decisions().orElseThrow();
            var household = DecisionModel.decision(run.state(), "household").orElseThrow();
            var legacy = DecisionModel.decision(run.state(), "prior-policy").orElseThrow();
            var fund = DecisionModel.decision(run.state(), "fund").orElseThrow();
            enhanced = household.inputText();
            original = legacy.inputText();
            assertEquals(10, JSON.readTree(enhanced).at("/engineering/marketDecisionFacts/market").size());
            assertTrue(JSON.readTree(original).at("/engineering/marketDecisionFacts").isMissingNode());
            var costs = JSON.readTree(fund.inputText()).at("/engineering/marketDecisionFacts/holdingCosts");
            assertEquals(10, costs.size());
            costs.forEach(cost -> assertEquals("ACC-FUND", cost.path("accountId").asText()));
            for (var d : List.of(household, legacy, fund)) {
                assertEquals(d.inputText().getBytes(StandardCharsets.UTF_8).length, d.plan().inputBytes());
            }
            position = world.snapshot().position();
        }
        try (var reopened = ComposedIndustryScenario.openBoardAudienceTenCompanyStudy(journal)) {
            assertEquals(position, reopened.snapshot().position());
            var run = reopened.snapshot().decisions().orElseThrow();
            assertEquals(enhanced, DecisionModel.decision(run.state(), "household").orElseThrow().inputText());
            assertEquals(original, DecisionModel.decision(run.state(), "prior-policy").orElseThrow().inputText());
        }
    }

    @Test void optionalMarketFactsCannotCrowdOutTheOriginalRoleContract() throws Exception {
        var root = JSON.createObjectNode().put("person", "investor");
        var fields = root.putObject("engineering").put("existing", "original");
        String original = JSON.writeValueAsString(root);
        fields.putObject("marketDecisionFacts").put("volume", 500);
        assertEquals(original, DecisionRun.renderInput(root, null, original.length()));
    }
}
