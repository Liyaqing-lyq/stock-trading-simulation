package edu.cufe.auction.web;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import edu.cufe.auction.world.composed.NamedLaborFixture;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static edu.cufe.auction.web.WorldWebMediaHttpTest.*;
import static org.junit.jupiter.api.Assertions.*;

class NamedLaborHttpTest {
    @TempDir Path dir;
    private static final String PATH = "/api/me/labor";
    private final AtomicReference<String> bootstrap = new AtomicReference<>("labor-http");

    private void select(String person) throws Exception {
        cookie = null;
        remember(post("/api/session", JSON.createObjectNode().put("bootstrap", bootstrap.get()).toString()));
        remember(post("/api/session/person", JSON.createObjectNode().put("personId", person).toString()));
    }

    private JsonNode page() throws Exception {
        var response = get(PATH);
        assertEquals(200, response.statusCode(), response.body());
        return JSON.readTree(response.body());
    }

    private ObjectNode command(String id, String tool, ObjectNode args) throws Exception {
        return JSON.createObjectNode().put("commandId", id).put("tool", tool)
                .put("observedMillis", page().required("observedMillis").asText()).set("args", args);
    }

    private void apply(WorldWebHost host, ObjectNode command) throws Exception {
        var sent = post(PATH, command.toString());
        assertEquals(200, sent.statusCode(), sent.body());
        var pending = page().required("pending").get(0);
        assertEquals(command.path("commandId"), pending.path("commandId"));
        host.advance(host.adminSnapshot().position(), JSON.readTree(sent.body()).required("dueTimeMillis").asLong());
        long position = host.adminSnapshot().position();
        assertEquals(sent.body(), post(PATH, command.toString()).body());
        assertEquals(position, host.adminSnapshot().position());
    }

    @Test void aPublicPostingLeadsToAnInvitationOnlyAfterTheNamedReaderApplies() throws Exception {
        var fixture = NamedLaborFixture.prepare(dir);
        byte[] original = Files.readAllBytes(fixture.parent());
        var keys = Files.writeString(dir.resolve("keys"),
                "sk-fixture-labor-01\nsk-fixture-labor-02\nsk-fixture-labor-03\nsk-fixture-labor-04\nsk-fixture-labor-05");
        try (var routes = SceneRoutes.open(dir);
             var host = new WorldWebHost(() -> new WorldWebHost.Opened(fixture.open(), "labor-branch"));
             var server = new WorldWebServer(host, KeySlots.load(keys), routes, 0, bootstrap.get(), null, line -> {
                 if (line.contains("引导凭据")) bootstrap.set(line.substring(line.indexOf('：') + 1).trim());
             })) {
            server.start(); base = server.baseUrl(); cookie = null;
            assertEquals(401, get(PATH).statusCode());
            remember(post("/api/session", JSON.createObjectNode().put("bootstrap", bootstrap.get()).toString()));
            assertEquals(403, get(PATH).statusCode());
            select("bob");
            long start = page().required("observedMillis").asLong();
            var company = page().at("/companies/0");
            assertTrue(company.required("canPublish").asBoolean());
            assertFalse(company.required("contacts").toString().contains("\"rita\""));
            var contacts = JSON.readTree(get("/api/me/social").body()).required("contacts");
            var terms = JSON.createObjectNode().put("postingId", "check-a1").put("companyPartyId", "eng-a")
                    .put("opportunityId", "A1").put("wage", "75.00").put("applyByMillis", Long.toString(start + 600000));
            var bad = terms.deepCopy(); bad.remove("wage");
            assertEquals(400, post(PATH, command("missing", "labor.publish", bad).toString()).statusCode());
            assertEquals(400, post(PATH, command("forged", "labor.publish", terms.deepCopy().put("publisherPartyId","bob")).toString()).statusCode());
            apply(host, command("publish", "labor.publish", terms));
            var ref = JSON.createObjectNode().put("postingId", "check-a1");
            assertFalse(page().at("/postings/0/canApply").asBoolean());
            select("rita");
            var job = page().at("/postings/0");
            String doc = job.required("docId").asText();
            assertEquals("labor-posting:check-a1", doc);
            assertFalse(job.required("read").asBoolean());
            assertFalse(job.has("wage") || job.has("applicants"));
            assertEquals(400, post(PATH, command("impostor", "labor.publish", terms).toString()).statusCode());
            assertEquals(400, post(PATH, command("unread", "labor.apply", ref).toString()).statusCode());
            String library = "/api/me/library?q=" + doc;
            var entry = JSON.readTree(get(library).body()).at("/rows/0");
            assertEquals(doc, entry.required("docId").asText());
            assertFalse(entry.has("body"));
            var eng = JSON.readTree(get("/api/me/engineering").body());
            long readingStart = eng.required("timeMillis").asLong() + 1000;
            var read = JSON.createObjectNode().put("commandId", "job-read").put("taskId", "job-read-task")
                    .put("docId", doc).put("version", entry.required("version").asText())
                    .put("dueTimeMillis", Long.toString(readingStart)).put("expectedPosition", eng.required("observationToken").asText());
            var queued = post("/api/me/read", read.toString());
            assertEquals(200, queued.statusCode(), queued.body());
            host.advance(host.adminSnapshot().position(), readingStart);
            var reading = JSON.readTree(get(library).body()).at("/rows/0");
            assertFalse(reading.has("body"));
            host.advance(host.adminSnapshot().position(), reading.required("readingDueMillis").asLong());
            assertFalse(JSON.readTree(get(library).body()).at("/rows/0/body").asText().isBlank());
            job = page().at("/postings/0");
            assertTrue(job.required("read").asBoolean() && job.required("canApply").asBoolean());
            assertEquals("75.00", job.required("wage").asText());
            assertEquals(400, post(PATH, command("other-worker", "labor.apply", ref.deepCopy().put("workerPartyId", "nina")).toString()).statusCode());
            apply(host, command("apply", "labor.apply", ref));
            assertTrue(page().at("/postings/0/applied").asBoolean());
            assertTrue(page().required("contracts").isEmpty());
            select("nina");
            assertFalse(page().at("/postings/0").has("applicants"));
            assertFalse(page().at("/postings/0/applied").asBoolean());
            select("bob");
            job = page().at("/postings/0");
            assertEquals(JSON.createArrayNode().add("rita"), job.required("eligibleApplicants"));
            assertEquals(job.required("applicants"), job.required("eligibleApplicants"));
            assertEquals(contacts, JSON.readTree(get("/api/me/social").body()).required("contacts"));
            assertEquals(company.required("contacts"), page().at("/companies/0/contacts"));
            var offer = ref.deepCopy().put("offerId", "job-offer").put("companyPartyId", "eng-a")
                    .put("opportunityId", "A1").put("workerPartyId", "rita").put("wage", "75.00")
                    .put("acceptByMillis", Long.toString(start + 900000)).put("deliverByMillis", Long.toString(start + 3600000));
            assertEquals(400, post(PATH, command("wrong-worker", "labor.propose", offer.deepCopy().put("workerPartyId","nina")).toString()).statusCode());
            apply(host, command("invite", "labor.propose", offer));
            select("rita");
            assertEquals("OFFERED", page().at("/contracts/0/status").asText());
            assertEquals("rita", page().at("/contracts/0/workerPartyId").asText());
            assertEquals("75.00", page().at("/contracts/0/wage").asText());
        }
        assertArrayEquals(original, Files.readAllBytes(fixture.parent()));
    }

    @Test void theNamedWorkerCanDeliverAndOthersCannotInspectOrWriteTheirContract() throws Exception {
        var fixture = NamedLaborFixture.prepare(dir);
        byte[] parent = Files.readAllBytes(fixture.parent());
        var ref = JSON.createObjectNode().put("offerId", "http-report");
        var report = ref.deepCopy().put("findings", "已逐段核对公开资料中的数量和单价。");
        try (var world = fixture.open()) {
            NamedLaborFixture.read(world, "nina", "engineering-opportunity:A1");
            var plan = world.snapshot().engineering().orElseThrow().config().specOf("eng-a").contracts()
                    .stream().filter(p -> p.contractId().equals("A1")).findFirst().orElseThrow();
            report.put("unitPrice", plan.unitPrice().toPlainString())
                    .put("totalUnits", Long.toString(plan.trancheUnits().stream().mapToLong(Long::longValue).sum()));
        }
        var keys = Files.writeString(dir.resolve("keys"), "sk-fixture-labor-01\nsk-fixture-labor-02\nsk-fixture-labor-03\nsk-fixture-labor-04\nsk-fixture-labor-05");
        try (var routes = SceneRoutes.open(dir);
             var host = new WorldWebHost(() -> new WorldWebHost.Opened(fixture.open(), "labor-branch"));
             var server = new WorldWebServer(host, KeySlots.load(keys), routes, 0, bootstrap.get(), null, line -> {
                 if (line.contains("引导凭据")) bootstrap.set(line.substring(line.indexOf('：') + 1).trim());
             })) {
            server.start(); base = server.baseUrl(); cookie = null;
            assertEquals(401, get(PATH).statusCode());
            select("bob");
            long now = page().required("observedMillis").asLong();
            var proposal = ref.deepCopy().put("companyPartyId", "eng-a").put("workerPartyId", "nina")
                    .put("opportunityId", "A1").put("wage", "75.00").put("acceptByMillis", Long.toString(now + 900000))
                    .put("deliverByMillis", Long.toString(now + 3600000));
            var propose = command("offer", "labor.propose", proposal);
            assertEquals(400, post(PATH, command("foreign", "labor.propose", proposal.deepCopy().put("actor","alice")).toString()).statusCode());
            assertEquals(409, post(PATH, propose.deepCopy().put("observedMillis","0").toString()).statusCode());
            apply(host, propose);
            select("omar");
            assertTrue(page().required("contracts").isEmpty());
            assertEquals(400, post(PATH, command("wrong", "labor.accept", ref).toString()).statusCode());
            select("nina");
            assertFalse(page().toString().contains("availableCash"));
            apply(host, command("accept", "labor.accept", ref));
            apply(host, command("write", "labor.perform", report));
            assertEquals("PAID", page().at("/contracts/0/status").asText());
            assertEquals(report.get("findings"), page().at("/contracts/0/report/findings"));
            select("bob");
            assertEquals("4925.00", page().at("/companies/0/availableCash").asText());
        }
        assertArrayEquals(parent, Files.readAllBytes(fixture.parent()));
    }
}
