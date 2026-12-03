package edu.cufe.auction.world;

import edu.cufe.auction.world.composed.ComposedIndustryScenario;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.math.BigDecimal;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class PersonalAccountOpeningTest {
    @TempDir Path dir;

    @Test void aFutureCallCanChooseToApplyAndTheOriginalCallAndApplicationStrictlyReplay() throws Exception {
        Path file = dir.resolve("decision-application.journal");
        long arrived;
        String input;
        try (var world = ComposedIndustryScenario.openBoardAudienceTenCompanyStudy(file)) {
            var legacy = world.autonomyRoleObservation("rita", null, null, null, DecisionRun.DECISION_FIELD_GUIDE_V1);
            assertFalse(legacy.at("/tools").toString().contains("personal.account.open"));
            var route = new DecisionModel.Route("governance", "key-1", "deepseek-flash", 1, 20, 1_000_000, 2048, 1);
            world.beginDecisionSession("account-session");
            world.openDecisions("open-decision", java.util.List.of(new DecisionRun.Request("rita", "apply", "wake", route,
                    null, null, null, DecisionRun.PERSONAL_ACCOUNT_GUIDE_V1)));
            var call = world.dispatchLiveDecision("dispatch", "apply").call();
            assertTrue(call.allowedTools().contains("personal.account.open"));
            assertTrue(call.allowedTools().contains("role.wait"));
            input = call.inputText();
            var json = new com.fasterxml.jackson.databind.ObjectMapper();
            var reply = json.createObjectNode().put("tool", "personal.account.open");
            reply.putObject("args");
            reply.putObject("decision").put("objective", json.readTree(input).at("/engineering/deliberation/objectives/0/id").asText())
                    .put("basis", "自愿为以后投资开立本人账户").put("reviewAfterMillis", 60_000);
            var observation = new DecisionModel.Reply(call.runId(), "apply", call.attemptId(), call.attemptNo(), call.recoveryGeneration(),
                    reply.toString(), DecisionModel.Usage.unknownCost(1, 10, 5), "fixture");
            world.offerLiveDecisionCompletion(LiveCompletionInbox.Completion.business(observation));
            world.drainDecisionCallbacks();
            var decisions = world.snapshot().decisions().orElseThrow();
            var ref = decisions.actionRef("apply");
            assertNotNull(ref, decisions.state().decisions().get(0).lastAttempt().reason());
            assertFalse(world.snapshot().accounts().containsKey("PERSON-SEC-rita"));
            world.advanceTo(ref.dueMillis());
            arrived = world.snapshot().position();
            assertEquals(PersonalAccountOpening.RESULT, world.taskCommitResult(ref.taskId()));
            assertEquals(new BigDecimal("0.00"), world.snapshot().accounts().get("PERSON-SEC-rita").cash());
            assertFalse(world.autonomyRoleObservation("rita", null, null, null, DecisionRun.PERSONAL_ACCOUNT_GUIDE_V1)
                    .at("/tools").toString().contains("personal.account.open"));
        }
        try (var reopened = ComposedIndustryScenario.openBoardAudienceTenCompanyStudy(file)) {
            assertEquals(arrived, reopened.snapshot().position());
            assertEquals(input, reopened.snapshot().decisions().orElseThrow().state().decisions().get(0).inputText());
            long applied = reopened.openRoleSession("rita").openPersonalSecuritiesAccount();
            assertTrue(applied <= arrived);
            assertEquals(arrived, reopened.snapshot().position());
        }
    }

    @Test void takeoverChildMayOpenAnAccountAndReopenWithoutChangingTheParent() throws Exception {
        Path parentFile = dir.resolve("quarter.journal");
        WorldRuntime.BranchReceipt branch;
        BranchProfile profile;
        long cut;
        try (var parent = ComposedIndustryScenario.openBoardAudienceTenCompanyStudy(parentFile)) {
            cut = parent.snapshot().position();
            profile = parent.profile();
            branch = parent.createBranch("account-takeover", cut, BranchOrigin.Kind.OPERATOR_BRANCH, "本人开户分项");
        }
        try (var child = WorldRuntime.openBranch(branch.childFile(), id -> branch.sealedPrefix(), profile, branch.profileDigest())) {
            assertEquals(RunManifest.BOARD_AUDIENCE_RUN_ID, child.profile().manifest().policyRunId());
            assertTrue(child.mayOpenPersonalSecuritiesAccount("alice"));
            assertTrue(child.autonomyRoleObservation("alice", null, null, null, DecisionRun.PERSONAL_ACCOUNT_GUIDE_V1)
                    .at("/tools").toString().contains("personal.account.open"));
            child.openRoleSession("alice").openPersonalSecuritiesAccount();
            assertFalse(child.snapshot().accounts().containsKey("PERSON-SEC-alice"));
        }
        try (var child = WorldRuntime.openBranch(branch.childFile(), id -> branch.sealedPrefix(), profile, branch.profileDigest())) {
            child.advanceTo(child.pendingPersonalAccountOpening("alice"));
            assertEquals(new BigDecimal("0.00"), child.snapshot().accounts().get("PERSON-SEC-alice").cash());
        }
        try (var parent = ComposedIndustryScenario.openBoardAudienceTenCompanyStudy(parentFile)) {
            assertEquals(cut, parent.snapshot().position());
            assertFalse(parent.snapshot().accounts().containsKey("PERSON-SEC-alice"));
        }
    }

    @Test void anEligibleInterviewerCanApplyBeforeTheTalkButCannotOpenAnAccountOnTheInterviewTurn() throws Exception {
        try (var world = ComposedIndustryScenario.openBoardAudienceTenCompanyStudy(dir.resolve("interview.journal"))) {
            world.advanceTo(9 * 3_600_000L);
            long read = world.snapshot().timeMillis() + 1;
            world.openRoleSession("sam").startReading("read-contact", "task-read", read, "contact:investor-public", 1);
            world.advanceTo(read);
            world.advanceTo(world.roleView("sam").readings().get(0).dueAt());
            long now = world.snapshot().timeMillis();
            var timing = world.interviewRun().config();
            long start = now + 10 * 60_000L;
            assertTrue(world.autonomyRoleObservation("sam", null, null, null, DecisionRun.PERSONAL_ACCOUNT_GUIDE_V1)
                    .at("/tools").toString().contains(PersonalAccountOpening.TOOL));
            world.openRoleSession("sam").inviteInterview("invite", "task-invite", now + timing.inviteMillis(),
                    new WorldRoleSession.InterviewInviteDraft("published", "investor", "采访预约", start, start + 61_000, 60_000));
            world.advanceTo(now + timing.inviteMillis());
            long due = world.snapshot().timeMillis() + timing.respondMillis();
            String request = InterviewModel.requestId("sam", "published");
            world.openRoleSession("investor").respondInterview("accept", "task-accept", due,
                    new WorldRoleSession.InterviewRespondDraft(request, true, start));
            world.advanceTo(start);
            var turn = world.autonomyRoleObservation("sam", null, null, null, DecisionRun.PERSONAL_ACCOUNT_GUIDE_V1);
            assertTrue(turn.at("/tools").toString().contains("interview.end"), turn.at("/interview").toString());
            assertTrue(world.mayOpenPersonalSecuritiesAccount("sam"));
            assertFalse(turn.at("/tools").toString().contains(PersonalAccountOpening.TOOL));
            assertFalse(world.canSchedulePersonalAccountOpening("sam"));
            assertThrows(IllegalArgumentException.class, () -> world.openRoleSession("sam").openPersonalSecuritiesAccount());
            assertNull(world.pendingPersonalAccountOpening("sam"));
        }
    }

    @Test void strictReopenRejectsAnAuthenticallyFramedRegistrationForADifferentOwner() throws Exception {
        Path original = dir.resolve("original.journal");
        try (var world = ComposedIndustryScenario.openBoardAudienceTenCompanyStudy(original)) {
            world.openRoleSession("alice").openPersonalSecuritiesAccount();
            world.advanceTo(world.pendingPersonalAccountOpening("alice"));
        }
        Path forged = dir.resolve("forged.journal");
        var json = new com.fasterxml.jackson.databind.ObjectMapper();
        try (var source = new WorldJournal(original, RunManifest.BOARD_AUDIENCE_RUN_ID);
             var target = new WorldJournal(forged, RunManifest.BOARD_AUDIENCE_RUN_ID)) {
            for (var frame : source.commits()) {
                var events = new java.util.ArrayList<WorldEvent>();
                for (var event : frame.events()) {
                    if (PersonalAccountOpening.EVENT.equals(event.type())) {
                        var receipt = (com.fasterxml.jackson.databind.node.ObjectNode) json.readTree(event.payload());
                        receipt.put("ownerId", "fund-a");
                        events.add(new WorldEvent(event.eventId(), event.type(), receipt.toString()));
                    } else events.add(event);
                }
                target.commit(frame.commandId(), frame.commandContent(), frame.result(), events);
            }
        }
        assertThrows(java.io.IOException.class, () -> ComposedIndustryScenario.openBoardAudienceTenCompanyStudy(forged));
        try (var world = ComposedIndustryScenario.openBoardAudienceTenCompanyStudy(original)) {
            assertEquals("alice", world.snapshot().accounts().get("PERSON-SEC-alice").ownerId());
        }
    }

    @Test void completedConflictKeepsTheFirstReceiptAndAFreshApplicationCanSucceedAfterReading() throws Exception {
        Path file = dir.resolve("busy-application.journal");
        long firstDue, observed;
        BranchProfile profile;
        WorldRuntime.BranchReceipt branch;
        try (var world = ComposedIndustryScenario.openBoardAudienceTenCompanyStudy(file)) {
            world.advanceTo(9 * 3_600_000L);
            profile = world.profile();
            branch = world.createBranch("opening-focus", world.snapshot().position(), BranchOrigin.Kind.GOD_TAKEOVER, "检查开户正工时");
        }
        try (var world = WorldRuntime.openBranch(branch.childFile(), id -> branch.sealedPrefix(), profile, branch.profileDigest())) {
            observed = world.snapshot().timeMillis();
            firstDue = Long.parseLong(PersonalOrderDesk.openAccount(world, "sam", observed, "first").get("dueTimeMillis"));
            assertTrue(world.autonomyRoleBusy("sam"));
            assertThrows(IllegalArgumentException.class, () -> PersonalOrderDesk.openAccount(world, "sam", observed, "duplicate"));
            world.scheduleStartReading("actual-read", "reading-start", observed + 1, "sam", "contact:investor-public", 1);
            world.advanceTo(firstDue);
            assertEquals("REJECTED:FOCUS_CONFLICT", world.taskCommitResult(PersonalOrderDesk.prefix("sam") + "first:task"));
            assertFalse(world.snapshot().accounts().containsKey("PERSON-SEC-sam"));
        }
        try (var world = WorldRuntime.openBranch(branch.childFile(), id -> branch.sealedPrefix(), profile, branch.profileDigest())) {
            long previous = world.snapshot().position();
            assertEquals(Long.toString(firstDue), PersonalOrderDesk.openAccount(world, "sam", observed, "first").get("dueTimeMillis"));
            assertEquals(previous, world.snapshot().position());
            assertNull(world.pendingPersonalAccountOpening("sam"));
            assertFalse(world.canSchedulePersonalAccountOpening("sam"));
            var rejected = PersonalOrderDesk.view(world, "sam").required("latestAccountOpeningResult");
            assertEquals("first", rejected.required("commandId").asText());
            assertEquals("REJECTED:FOCUS_CONFLICT", rejected.required("result").asText());
            assertEquals(firstDue, rejected.required("timeMillis").asLong());
            assertFalse(PersonalOrderDesk.view(world, "alice").has("latestAccountOpeningResult"));
            world.advanceTo(world.roleView("sam").readings().get(0).dueAt());
            PersonalOrderDesk.openAccount(world, "sam", world.snapshot().timeMillis(), "second");
            world.advanceTo(world.pendingPersonalAccountOpening("sam"));
            assertEquals(new BigDecimal("0.00"), world.snapshot().accounts().get("PERSON-SEC-sam").cash());
            var completed = PersonalOrderDesk.view(world, "sam").required("latestAccountOpeningResult");
            assertEquals("second", completed.required("commandId").asText());
            assertEquals(PersonalAccountOpening.RESULT, completed.required("result").asText());
            assertTrue(completed.required("timeMillis").asLong() > rejected.required("timeMillis").asLong());
            assertFalse(completed.has("position"));
        }
    }

    @Test void simultaneousSamePersonApplicationsShareOneConfirmedFrame() throws Exception {
        var writer = java.util.concurrent.Executors.newSingleThreadExecutor();
        var clients = java.util.concurrent.Executors.newFixedThreadPool(2);
        var world = writer.submit(() -> ComposedIndustryScenario.openBoardAudienceTenCompanyStudy(dir.resolve("race.journal"))).get();
        try {
            var before = world.snapshot().position();
            var owner = world.openRoleSession("carol", before);
            assertThrows(IllegalStateException.class, owner::openPersonalSecuritiesAccount);
            var gate = new java.util.concurrent.CountDownLatch(1);
            java.util.concurrent.Callable<Long> apply = () -> {
                gate.await();
                return writer.submit(owner::openPersonalSecuritiesAccount).get();
            };
            var first = clients.submit(apply);
            var second = clients.submit(apply);
            gate.countDown();
            assertEquals(before + 1, first.get(10, java.util.concurrent.TimeUnit.SECONDS));
            assertEquals(before + 1, second.get(10, java.util.concurrent.TimeUnit.SECONDS));
            assertEquals(before + 1, world.snapshot().position());
        } finally {
            writer.submit(() -> { world.close(); return null; }).get();
            clients.shutdownNow();
            writer.shutdownNow();
        }
    }

    @Test void onlyExistingUnbankedNaturalOwnersCanOpenAndStrictReopenKeepsTheZeroAccount() throws Exception {
        Path file = dir.resolve("application.journal");
        long registered;
        try (var world = ComposedIndustryScenario.openBoardAudienceTenCompanyStudy(file)) {
            var before = world.snapshot();
            var bank = world.bankOf();
            var alice = world.openRoleSession("alice", before.position());
            var oldRita = world.openRoleSession("rita", before.position());
            assertTrue(world.mayOpenPersonalSecuritiesAccount("alice"));
            for (String wrong : java.util.List.of("nina", "fund-a", "research-system", "judy", "absent"))
                assertFalse(world.mayOpenPersonalSecuritiesAccount(wrong));
            registered = alice.openPersonalSecuritiesAccount();
            assertEquals(before.position() + 1, registered);
            assertEquals(registered, alice.openPersonalSecuritiesAccount());
            assertThrows(IllegalStateException.class, oldRita::openPersonalSecuritiesAccount);
            assertThrows(IllegalArgumentException.class, () -> world.openRoleSession("judy").openPersonalSecuritiesAccount());
            assertEquals(registered, world.snapshot().position());
            long due = world.pendingPersonalAccountOpening("alice");
            assertEquals(before.timeMillis() + before.decisions().orElseThrow().state().config().actionMillisByTool().get(PersonalMarket.SUBMIT), due);
            assertFalse(world.snapshot().accounts().containsKey("PERSON-SEC-alice"));
            assertFalse(world.autonomyRoleObservation("alice", null, null, null, DecisionRun.PERSONAL_ACCOUNT_GUIDE_V1)
                    .at("/tools").toString().contains(PersonalAccountOpening.TOOL));
            world.advanceTo(due);
            registered = world.openRoleSession("alice").openPersonalSecuritiesAccount();
            assertNull(world.pendingPersonalAccountOpening("alice"));
            var account = world.snapshot().accounts().get("PERSON-SEC-alice");
            assertEquals("alice", account.ownerId());
            assertEquals(new BigDecimal("0.00"), account.cash());
            assertEquals(before.securities(), world.snapshot().securities());
            assertEquals(bank, world.bankOf());
            assertFalse(world.mayOpenPersonalSecuritiesAccount("alice"));
            assertTrue(world.autonomyRoleObservation("alice").at("/profile/accounts").toString().contains("PERSON-SEC-alice"));
            assertFalse(world.autonomyRoleObservation("rita").at("/profile/accounts").toString().contains("PERSON-SEC-alice"));
        }
        try (var world = ComposedIndustryScenario.openBoardAudienceTenCompanyStudy(file)) {
            assertEquals(registered, world.openRoleSession("alice").openPersonalSecuritiesAccount());
            assertThrows(IllegalArgumentException.class, () -> world.openRoleSession("nina").openPersonalSecuritiesAccount());
            assertTrue(registered <= world.snapshot().position());
        }
    }
}
