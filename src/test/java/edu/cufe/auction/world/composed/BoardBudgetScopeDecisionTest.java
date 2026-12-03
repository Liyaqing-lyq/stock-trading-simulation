package edu.cufe.auction.world.composed;

import com.fasterxml.jackson.databind.JsonNode;
import edu.cufe.auction.world.DecisionRun;
import edu.cufe.auction.world.WorldRuntime;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static edu.cufe.auction.world.composed.IssuerCreditDecisionTest.*;
import static org.junit.jupiter.api.Assertions.*;

class BoardBudgetScopeDecisionTest {
    @TempDir Path dir;

    private static final String GUIDE = DecisionRun.BOARD_BUDGET_SCOPE_GUIDE_V1;
    private static final String BUDGET = "board.proposeBudget";
    private static final String REASON = "COMPANY_GOVERNANCE_TOPIC_NOT_SUPPORTED";

    private static JsonNode seat(JsonNode observation, String company) {
        for (var seat : observation.at("/engineering/directorships"))
            if (company.equals(seat.required("companyPartyId").asText())) return seat;
        throw new AssertionError(company);
    }

    private static JsonNode guard(JsonNode seat) {
        return seat.at("/meetings/0/planningPrerequisites/board.proposeBudget");
    }

    @Test void budgetTopicsAndGuardsBelongToEachBoardEvenWhenAliceHasTwoSeats() throws Exception {
        var file = dir.resolve("seats.journal");
        String legacy;
        try (var w = ComposedIndustryScenario.openBoardAudienceTenCompanyStudy(file)) {
            w.advanceTo(34_200_000L);
            long at = w.snapshot().timeMillis() + 2_000;
            for (String company : List.of(BANK, "eng-a")) {
                ConnectedWorldBootstrap.convene(w, "call-" + company, "call-" + company,
                        at, company, "alice", "M-" + company, at + 500_000, at + 600_000, at + 900_000, false);
                ConnectedWorldBootstrap.attend(w, "attend-" + company, "attend-" + company,
                        at + 5, company, "alice", "M-" + company);
                at += 10;
            }
            w.advanceTo(at);
            var old = w.autonomyRoleObservation("alice", null, null, null, DecisionRun.NAMED_LABOR_GUIDE_V5);
            legacy = old.toString();
            assertEquals("NECESSARY_CONDITIONS_MET", guard(seat(old, BANK)).path("status").asText());
            assertFalse(seat(old, BANK).has("budgetProposalSupported"));
            var current = w.autonomyRoleObservation("alice", null, null, null, GUIDE);
            assertTrue(tool(current, BUDGET), "Alice 仍可为 eng-a 提案");
            assertTrue(tool(current, "board.convene"));
            var north = seat(current, BANK);
            assertEquals(JSON.createArrayNode().add("MANAGER_APPOINTMENT"), north.required("ordinaryConveningTopics"));
            assertFalse(north.required("budgetProposalSupported").asBoolean());
            assertEquals("BLOCKED", guard(north).path("status").asText());
            assertEquals(REASON, guard(north).path("blockers").get(0).textValue());
            var eng = seat(current, "eng-a");
            assertTrue(eng.required("budgetProposalSupported").asBoolean());
            assertEquals("BUDGET", eng.at("/ordinaryConveningTopics/0").asText());
            assertEquals("NECESSARY_CONDITIONS_MET", guard(eng).path("status").asText());
            assertTrue(tool(w.autonomyRoleObservation("aged-company-director-1", null, null, null, GUIDE), "personal.property.register"));
            assertFalse(w.companyBoardSupportsBudget(BANK));
            assertFalse(w.companyBoardSupportsBudget("cufe"));
            assertFalse(w.companyBoardSupportsBudget("unregistered"));
            assertFalse(w.companyBoardSupportsBudget(null));
        }
        try (var w = ComposedIndustryScenario.openBoardAudienceTenCompanyStudy(file)) {
            assertEquals(legacy, w.autonomyRoleObservation("alice", null, null, null, DecisionRun.NAMED_LABOR_GUIDE_V5).toString());
        }
    }

    @Test void typedPlanRejectsAnUnsupportedTargetBeforeSchedulingAndKeepsValidZeroProposal() throws Exception {
        var file = dir.resolve("actions.journal");
        try (var w = ComposedIndustryScenario.openBoardAudienceTenCompanyStudy(file)) {
            w.advanceTo(34_200_000L);
            long at = w.snapshot().timeMillis() + 1;
            var convene = JSON.createObjectNode().put("companyPartyId", BANK).put("meetingId", "north-budget")
                    .put("topic", "BUDGET").put("materialDeadline", at + 500_000)
                    .put("opensAt", at + 600_000).put("closesAt", at + 900_000);
            assertNull(decide(w, "alice", "north-call", "board.convene", convene, GUIDE));
            assertEquals(REASON, view(w, "alice").at("/engineering/deliberation/lastActionResult/businessReject").asText());
            var args = JSON.createObjectNode().put("companyPartyId", BANK).put("meetingId", "old-bank-meeting");
            var lines = args.putArray("lines");
            for (var category : List.of("PROCUREMENT", "PRODUCTION_LABOR"))
                lines.addObject().put("period", 0).put("category", category).put("amount", "0.00");
            assertNull(decide(w, "alice", "north-propose", BUDGET, args, GUIDE));
            assertEquals(REASON, view(w, "alice").at("/engineering/deliberation/lastActionResult/businessReject").asText());
            assertFalse(w.isPaused());
            String doc = CompanyOpeningDocuments.documentId("eng-a");
            EditorialReviewFeedbackTest.read(w, "alice", doc, 1);
            long when = w.snapshot().timeMillis() + 2_000;
            ConnectedWorldBootstrap.convene(w, "eng-call", "eng-call", when, "eng-a", "alice", "eng-budget",
                    when + 500_000, when + 600_000, when + 900_000, false);
            ConnectedWorldBootstrap.attend(w, "eng-attend", "eng-attend", when + 5, "eng-a", "alice", "eng-budget");
            ConnectedWorldBootstrap.material(w, "eng-material", "eng-material", when + 8, "eng-a", "alice", "eng-budget", "doc", doc, 1);
            w.advanceTo(when + 10);
            args.put("companyPartyId", "eng-a").put("meetingId", "eng-budget");
            var accepted = decide(w, "alice", "eng-propose", BUDGET, args, GUIDE);
            assertNotNull(accepted);
            w.advanceTo(accepted.dueMillis() + 1_000);
            assertTrue(seat(w.autonomyRoleObservation("alice", null, null, null, GUIDE), "eng-a")
                    .at("/meetings/0/proposalPresent").asBoolean());
        }
        try (var w = ComposedIndustryScenario.openBoardAudienceTenCompanyStudy(file)) {
            var decisions = w.snapshot().decisions().orElseThrow();
            assertNull(decisions.actionRef("north-call"));
            assertNull(decisions.actionRef("north-propose"));
            assertNotNull(decisions.actionRef("eng-propose"));
        }
    }
}
