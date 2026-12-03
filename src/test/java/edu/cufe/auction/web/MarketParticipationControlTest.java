package edu.cufe.auction.web;

import com.fasterxml.jackson.databind.ObjectMapper;
import edu.cufe.auction.world.DecisionModel;
import edu.cufe.auction.world.DecisionRun;
import edu.cufe.auction.world.LiveCompletionInbox;
import edu.cufe.auction.world.RoleAccess;
import edu.cufe.auction.world.FounderTradingMandates;
import edu.cufe.auction.world.RunManifest;
import edu.cufe.auction.world.WorldRuntime;
import edu.cufe.auction.world.composed.ComposedIndustryScenario;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

/** 验证正式网页入口的调度、归属与适用场景。供调度使用的测试回执只选择等待。 */
class MarketParticipationControlTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final long OPEN = 34_200_000L;
    private static final Set<String> HOUSEHOLDS = Set.of("investor", "nina", "omar");
    private static final Set<String> MARKET = Set.of("investor","nina","omar","alice","bob","carol","dave");
    @TempDir Path dir;
    private final HttpClient client = HttpClient.newHttpClient();

    @Test void frozenPaidTapeAndFreeObservationShareWakeFactsUntilNewPermissionArrives() throws Exception {
        var runtime = new java.util.concurrent.atomic.AtomicReference<WorldRuntime>();
        try (var host = new WorldWebHost(() -> {
            var world = ComposedIndustryScenario.openBoardAudienceTenCompanyStudy(dir.resolve("wake.journal"));
            runtime.set(world);
            return opened(world);
        })) {
            host.adminSnapshot();
            host.call(() -> {
                var world = runtime.get();
                world.beginDecisionSession("session");
                var free = world.autonomyRoleObservation("investor");
                var route = new DecisionModel.Route("trading", "key-1", "deepseek-flash", 1, 20, 1_000_000, 2048, 4);
                world.openDecisions("open", List.of(new DecisionRun.Request(
                        "investor", "paid", "wake", route, DecisionRun.MARKET_OBSERVATION_V1)));
                var paid = DecisionModel.decision(world.snapshot().decisions().orElseThrow().state(), "paid").orElseThrow();
                var sent = JSON.readTree(paid.inputText());
                assertTrue(sent.at("/engineering/marketDecisionFacts/market").isArray());
                assertTrue(free.at("/engineering/marketDecisionFacts").isMissingNode());
                var prior = host.wakeFacts(sent);
                assertEquals(prior, host.wakeFacts(free));
                long now = world.snapshot().timeMillis();
                assertFalse(host.newFactsRequireWake(free, prior, now, now + 60_000));
                var seat = FounderTradingMandates.SEATS.get(0);
                var grant = new FounderTradingMandates.Grant("founder-wake", seat.ownerId(), seat.accountId(),
                        seat.symbol(), "investor", List.of(FounderTradingMandates.Permission.LIMIT_SELL), now, now + 60_000, null);
                world.registerFounderMandate(world.snapshot().position(), grant);
                var changed = world.autonomyRoleObservation("investor");
                assertEquals(grant.grantId(), changed.at("/engineering/founderTradingMandate/grantId").asText());
                assertTrue(host.newFactsRequireWake(changed, prior, now, now + 60_000));
                return null;
            });
        }
    }

    @Test void marketRosterFollowsMandatesTermsAndPersonalAccountOverlap() throws Exception {
        try (var world = ComposedIndustryScenario.openBoardAudienceTenCompanyStudy(dir.resolve("eligibility.journal"))) {
            var access = world.snapshot().roles().orElseThrow().access();
            var appointments = new ArrayList<RoleAccess.Appointment>();
            for (var appt : access.appointments()) {
                if (appt.personPartyId().equals("dave")) appointments.add(new RoleAccess.Appointment(appt.id(),
                        appt.personPartyId(), appt.organizationPartyId(), appt.role(), appt.startsAt(), appt.endsAt(), OPEN));
                else if (appt.personPartyId().equals("alice") && appt.role() == RoleAccess.Role.RESEARCHER) {
                    appointments.add(new RoleAccess.Appointment(appt.id(), "nina", appt.organizationPartyId(),
                            appt.role(), appt.startsAt(), appt.endsAt(), null));
                }
                else appointments.add(appt);
            }
            var scoped = new RoleAccess.State(access.accounts(), access.personAccounts(), access.mandates(), appointments);
            assertEquals(Set.of("investor","nina","omar","bob","carol","dave"), WorldWebHost.marketParticipants(scoped, OPEN - 1));
            assertEquals(Set.of("investor","nina","omar","bob","carol"), WorldWebHost.marketParticipants(scoped, OPEN));
            assertEquals(HOUSEHOLDS, WorldWebHost.marketParticipants(scoped, Long.MAX_VALUE));
            var withoutProduct = new RoleAccess.State(access.accounts(), access.personAccounts(), List.of(), appointments);
            assertEquals(HOUSEHOLDS, WorldWebHost.marketParticipants(withoutProduct, OPEN));
            var seat = FounderTradingMandates.SEATS.get(0);
            var replacement = new FounderTradingMandates.Grant("replacement",seat.ownerId(),seat.accountId(),
                    seat.symbol(),"grace",List.of(FounderTradingMandates.Permission.LIMIT_SELL),OPEN,OPEN+1_000,null);
            var replaced = new RoleAccess.State(access.accounts(),access.personAccounts(),List.of(),appointments,List.of(replacement));
            assertEquals(HOUSEHOLDS, WorldWebHost.marketParticipants(replaced, OPEN-1));
            assertEquals(Set.of("grace","omar","investor","nina"), WorldWebHost.marketParticipants(replaced, OPEN));
            assertEquals(HOUSEHOLDS, WorldWebHost.marketParticipants(replaced, OPEN+1_000));
        }
    }

    @Test void scheduledReplacementKeepsItsOwnNameAndBlocksOverlappingRegistration() throws Exception {
        try (var world = ComposedIndustryScenario.openBoardAudienceTenCompanyStudy(dir.resolve("future.journal"))) {
            var seat = FounderTradingMandates.SEATS.get(0);
            var grant = new FounderTradingMandates.Grant("scheduled", seat.ownerId(), seat.accountId(), seat.symbol(),
                    "grace", List.of(FounderTradingMandates.Permission.LIMIT_SELL), OPEN, OPEN + 1_000, null);
            world.registerFounderMandate(world.snapshot().position(), grant);
            var row = JSON.valueToTree(FounderMandateAdministration.view(world)).required("seats").get(0);
            assertTrue(row.required("activeGrant").isNull());
            assertFalse(row.required("canRegister").booleanValue());
            assertEquals("grace", row.required("displayGrant").required("personPartyId").asText());
            assertNotEquals(row.required("candidateName"), row.required("grantPersonName"));
            assertThrows(IllegalStateException.class, () -> FounderMandateAdministration.change(world,
                    world.snapshot().position(), "register", seat.ownerId(), null));
            world.revokeFounderMandate(world.snapshot().position(), grant.grantId());
            var after = JSON.valueToTree(FounderMandateAdministration.view(world)).required("seats").get(0);
            assertTrue(after.required("canRegister").booleanValue());
            assertEquals(row.required("grantPersonName"), after.required("grantPersonName"));
            assertFalse(after.required("displayGrant").required("revokedAt").isNull());
        }
    }

    @Test void adminSignsEachFounderAndPersonalSessionsCannotSign() throws Exception {
        Path file = dir.resolve("founders.journal");
        try (var existing = ComposedIndustryScenario.openBoardAudienceTenCompanyStudy(file)) { existing.advanceTo(OPEN); }
        Set<String> called = ConcurrentHashMap.newKeySet();
        try (var routes = routes(); var host = new WorldWebHost(
                () -> opened(ComposedIndustryScenario.openBoardAudienceTenCompanyStudy(file)), routes,
                (c,t) -> waitFromFrozenRole(c, called)); var server = server(host, routes)) {
            String url = server.baseUrl(), admin = login(url), endpoint = "/api/admin/founder-mandates";
            var registry = JSON.readTree(client.send(HttpRequest.newBuilder(URI.create(url + endpoint))
                    .header("Cookie",admin).GET().build(), HttpResponse.BodyHandlers.ofString()).body());
            assertEquals(9,registry.required("seats").size());
            String initial = registry.required("position").textValue(), position = initial;
            String firstOwner = registry.required("seats").get(0).required("ownerId").textValue(), firstGrant = "";
            var firstRequest = JSON.createObjectNode().put("action","register").put("ownerId",firstOwner).put("expectedPosition",initial);
            assertEquals(400,post(url,endpoint,admin,firstRequest.deepCopy().put("personPartyId","investor").toString()).statusCode());
            for (var seat : registry.required("seats")) {
                String owner = seat.required("ownerId").textValue();
                var req = JSON.createObjectNode().put("action","register").put("ownerId",owner).put("expectedPosition",position);
                if (!position.equals(initial)) assertEquals(409,post(url,endpoint,admin,req.deepCopy().put("expectedPosition",initial).toString()).statusCode());
                var reply = post(url,endpoint,admin,req.toString());
                assertEquals(200,reply.statusCode(),reply.body());
                var updated = JSON.readTree(reply.body());
                assertEquals(Long.parseLong(position)+1,updated.required("position").asLong());
                position = updated.required("position").textValue();
                var retry = post(url,endpoint,admin,req.toString());
                assertEquals(200,retry.statusCode(),retry.body());
                assertEquals(position,JSON.readTree(retry.body()).required("position").textValue());
                var signed = updated.required("grants").findParents("grantId").stream()
                        .filter(g -> g.required("ownerId").asText().equals(owner)).findFirst().orElseThrow();
                assertEquals(OPEN,signed.required("startsAt").asLong());
                assertEquals(89L*86_400_000L+54_000_000L,signed.required("endsAt").asLong());
                assertEquals(3,signed.required("permissions").size());
                if (owner.equals(firstOwner)) firstGrant=signed.required("grantId").textValue();
            }
            String personalLogin = login(url);
            var switched = post(url,"/api/session/person",personalLogin,"{\"personId\":\"omar\"}");
            assertEquals(200,switched.statusCode());
            String personal = switched.headers().firstValue("Set-Cookie").orElseThrow().split(";",2)[0];
            var revoke=JSON.createObjectNode().put("action","revoke").put("ownerId",firstOwner)
                    .put("grantId",firstGrant).put("expectedPosition",position);
            assertEquals(403,post(url,endpoint,personal,revoke.toString()).statusCode());
            admin = login(url);
            var focus = start(url,admin,"startMarket",host.autonomyStatus(),routes,OPEN+2_000);
            assertEquals(200,focus.statusCode(),focus.body());
            assertEquals(16,JSON.readTree(focus.body()).required("persons").intValue());
            assertEquals("TARGET_REACHED",finished(host).reason());
            assertEquals(16,called.size());
            revoke.put("expectedPosition",host.autonomyStatus().position());
            assertEquals(200,post(url,endpoint,admin,revoke.toString()).statusCode());
        }
        try (var reopened = ComposedIndustryScenario.openBoardAudienceTenCompanyStudy(file)) {
            var snapshot = reopened.snapshot();
            assertEquals(9,snapshot.roles().orElseThrow().access().founderGrants().size());
            assertEquals(15,WorldWebHost.marketParticipants(snapshot.roles().orElseThrow().access(),snapshot.timeMillis()).size());
        }
    }

    @Test void marketAndFullControlsContinueTheSameExistingTenCompanyJournal() throws Exception {
        Path file = dir.resolve("world.journal");
        try (var existing = ComposedIndustryScenario.openBoardAudienceTenCompanyStudy(file)) {
            existing.advanceTo(OPEN);
        }
        Set<String> called = ConcurrentHashMap.newKeySet();
        try (var routes = routes(); var host = new WorldWebHost(
                () -> opened(ComposedIndustryScenario.openBoardAudienceTenCompanyStudy(file)), routes,
                (c, t) -> waitFromFrozenRole(c, called));
             var server = server(host, routes)) {
            String url = server.baseUrl(), cookie = login(url);
            var focus = start(url, cookie, "startMarket", host.autonomyStatus(), routes, OPEN + 2_000);
            assertEquals(200, focus.statusCode(), focus.body());
            assertEquals(7, JSON.readTree(focus.body()).required("persons").intValue());
            var finish = finished(host);
            assertEquals("TARGET_REACHED", finish.reason());
            assertEquals(MARKET, Set.copyOf(called));
            assertEquals(0, finish.failures());
            called.clear();
            var all = start(url, cookie, "start", finish, routes, OPEN + 4_000);
            assertEquals(200, all.statusCode(), all.body());
            assertEquals(61, JSON.readTree(all.body()).required("persons").intValue());
            assertEquals("TARGET_REACHED", finished(host).reason());
            assertTrue(called.stream().anyMatch(person -> !MARKET.contains(person)));
        }
        try (var reopened = ComposedIndustryScenario.openBoardAudienceTenCompanyStudy(file)) {
            assertEquals(RunManifest.BOARD_AUDIENCE_RUN_ID, reopened.profile().manifest().runId());
            assertEquals(OPEN + 4_000, reopened.snapshot().timeMillis());
            var decisions = reopened.snapshot().decisions().orElseThrow().state().decisions();
            var early = decisions.stream().filter(d -> d.decisionAtMillis() < OPEN + 2_000)
                    .map(DecisionModel.Decision::personPartyId).collect(java.util.stream.Collectors.toSet());
            assertEquals(MARKET, early);
            assertTrue(decisions.stream().anyMatch(d -> !HOUSEHOLDS.contains(d.personPartyId())));
        }
    }

    @Test void anotherLiveWorldRejectsMarketControlBeforeSessionOrDispatch() throws Exception {
        try (var routes = routes(); var host = new WorldWebHost(
                () -> opened(ComposedIndustryScenario.openAutonomous(dir.resolve("other.journal"))),
                routes, (c, t) -> { throw new AssertionError("不适用的运行竟调用了提供方"); });
             var server = server(host, routes)) {
            var original = host.autonomyStatus();
            var response = start(server.baseUrl(), login(server.baseUrl()), "startMarket", original, routes, OPEN);
            assertEquals(400, response.statusCode(), response.body());
            assertEquals(original, host.autonomyStatus());
        }
    }

    private static LiveCompletionInbox.Completion waitFromFrozenRole(DecisionRun.Call call, Set<String> called) {
        var input = assertDoesNotThrow(() -> JSON.readTree(call.inputText()));
        String person = input.required("person").textValue();
        called.add(person);
        var body = JSON.createObjectNode().put("tool", "role.wait");
        body.putObject("decision").put("objective", input.at("/engineering/deliberation/objectives/0/id").textValue())
                .put("basis", "下一工作日核对个人安排").put("reviewAfterMillis", 86_400_000L);
        return LiveCompletionInbox.Completion.business(new DecisionModel.Reply(call.runId(), call.actionId(),
                call.attemptId(), call.attemptNo(), call.recoveryGeneration(), body.toString(),
                DecisionModel.Usage.unknownCost(1, 10, 8), "CONTROL_TEST"));
    }

    private SceneRoutes routes() throws Exception {
        var routes = SceneRoutes.open(dir);
        routes.replace(0, AutonomousLifecycleProbe.probeRoutes(routes.view(), "TEN_COMPANY_BOARD_AUDIENCE_STUDY"));
        return routes;
    }

    private static WorldWebHost.Opened opened(WorldRuntime world) {
        return new WorldWebHost.Opened(world, world.profile().manifest().runId());
    }

    private WorldWebServer server(WorldWebHost host, SceneRoutes routes) throws Exception {
        Path keyFile = dir.resolve("dummy-keys.txt");
        Files.write(keyFile, java.util.stream.IntStream.rangeClosed(1, 5)
                .mapToObj(i -> "sk-market-control-test-000" + i).toList());
        var server = new WorldWebServer(host, KeySlots.load(keyFile), routes, 0, "dummy-bootstrap", null, s -> {});
        server.enableLocalAccess();
        server.start();
        return server;
    }

    private String login(String url) throws Exception {
        var response = post(url, "/api/session/local", null, "{}");
        assertEquals(200, response.statusCode(), response.body());
        return response.headers().firstValue("Set-Cookie").orElseThrow().split(";", 2)[0];
    }

    private HttpResponse<String> start(String url, String cookie, String action, WorldWebHost.AutonomyStatus at,
                                       SceneRoutes routes, long target) throws Exception {
        var body = JSON.createObjectNode().put("action", action).put("expectedPosition", at.position())
                .put("expectedRevision", Long.toString(routes.view().revision())).put("targetMillis", Long.toString(target))
                .put("stepMillis", "3600000");
        return post(url, "/api/admin/autonomy", cookie, body.toString());
    }

    private HttpResponse<String> post(String url, String path, String cookie, String body) throws Exception {
        var request = HttpRequest.newBuilder(URI.create(url + path)).header("Origin", url)
                .header("X-World-Request", "1").header("Content-Type", "application/json");
        if (cookie != null) request.header("Cookie", cookie);
        return client.send(request.POST(HttpRequest.BodyPublishers.ofString(body)).build(), HttpResponse.BodyHandlers.ofString());
    }

    private static WorldWebHost.AutonomyStatus finished(WorldWebHost host) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
        var status = host.autonomyStatus();
        while (status.running() && System.nanoTime() < deadline) {
            Thread.sleep(20);
            status = host.autonomyStatus();
        }
        assertFalse(status.running(), status.toString());
        return status;
    }
}
