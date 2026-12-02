package edu.cufe.auction.web;

import com.fasterxml.jackson.databind.ObjectMapper;
import edu.cufe.auction.world.DecisionModel;
import edu.cufe.auction.world.DecisionRun;
import edu.cufe.auction.world.LiveCompletionInbox;
import edu.cufe.auction.world.RoleAccess;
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
